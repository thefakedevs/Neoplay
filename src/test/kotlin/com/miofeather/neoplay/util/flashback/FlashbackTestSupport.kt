package com.miofeather.neoplay.util.flashback

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.OutputStream
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.security.MessageDigest
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.inputStream
import kotlin.io.path.outputStream

internal data class TestAction(
    val id: String,
    val payload: ByteArray,
    val localTick: Int,
    val snapshot: Boolean,
) {
    val nextTick: Boolean get() = this.id.endsWith("/next_tick")
    val cacheChunk: Boolean get() = this.id.endsWith("/level_chunk_cached")
}

internal data class TestChunk(
    val name: String,
    val duration: Int,
    val snapshot: List<TestAction>,
    val timeline: List<TestAction>,
)

internal data class TestSignature(val id: String, val payload: ByteArray) {
    override fun equals(other: Any?): Boolean =
        other is TestSignature && this.id == other.id && this.payload.contentEquals(other.payload)

    override fun hashCode(): Int = 31 * this.id.hashCode() + this.payload.contentHashCode()
    override fun toString(): String = "TestSignature(id=$id, bytes=${this.payload.size})"
}

internal data class TestReplay(
    val metadata: JsonObject,
    val chunks: List<TestChunk>,
    val cache: Map<Int, ByteArray>,
) {
    val totalTicks: Int get() = this.metadata["total_ticks"]!!.jsonPrimitive.long.toInt()

    /** State at the beginning of [tick], including trailing actions from the preceding chunk. */
    fun stateAt(tick: Int): List<TestSignature> {
        require(tick >= 0 && tick <= this.totalTicks)
        var start = 0
        var selected: TestChunk? = null
        var selectedIndex = -1
        var localTick = 0
        for ((index, chunk) in this.chunks.withIndex()) {
            if (tick >= start && tick < start + chunk.duration || tick == this.totalTicks && start + chunk.duration == tick) {
                selected = chunk
                selectedIndex = index
                localTick = tick - start
                break
            }
            start += chunk.duration
        }
        val chunk = checkNotNull(selected) { "No chunk for tick $tick" }
        val precedingTrailing = if (localTick > 0 && selectedIndex > 0) {
            val preceding = this.chunks[selectedIndex - 1]
            preceding.timeline.filter { it.localTick == preceding.duration }
        } else {
            emptyList()
        }
        val actions = chunk.snapshot + precedingTrailing + chunk.timeline.filter { it.localTick < localTick }
        return actions.filter { !it.nextTick }.map { action ->
            if (action.cacheChunk) {
                val index = TestBinary.readVarInt(DataInputStream(ByteArrayInputStream(action.payload))).value
                val content = this.cache[index] ?: throw AssertionError("Missing cache index $index in ${chunk.name}")
                TestSignature("cache-content", content)
            } else {
                TestSignature(action.id, action.payload)
            }
        }
    }
}

internal data class FixtureAction(val id: String, val payload: ByteArray)
internal data class FixtureChunk(
    val duration: Int,
    val snapshot: List<FixtureAction>,
    val timeline: List<FixtureAction>,
    val ids: List<String> = FlashbackTestSupport.actionIds,
)

internal object FlashbackTestSupport {
    val actionIds = listOf(
        "flashback:action/level_chunk_cached",
        "flashback:action/configuration_packet",
        "flashback:action/create_local_player",
        "flashback:action/game_packet",
        "flashback:action/move_entities",
        "flashback:action/next_tick",
        "flashback:action/simple_voice_chat_sound_optional",
        "flashback_neoforge_fixed:action/neoforge_registry_snapshot_v1_optional",
    )

    fun readReplay(path: Path): TestReplay = ZipFile(path.toFile()).use { archive ->
        val metadata = Json.parseToJsonElement(
            archive.getInputStream(archive.getEntry("metadata.json")).buffered().use { it.readBytes().toString(Charsets.UTF_8) },
        ).jsonObject
        val chunks = metadata["chunks"]!!.jsonObject.map { (name, element) ->
            val duration = element.jsonObject["duration"]!!.jsonPrimitive.long.toInt()
            val data = archive.getInputStream(archive.getEntry(name)).buffered().use { it.readBytes() }
            readChunk(name, duration, data)
        }
        val cache = sortedMapOf<Int, ByteArray>()
        val entries = archive.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            val match = Regex("level_chunk_caches/(\\d+)").matchEntire(entry.name) ?: continue
            val group = match.groupValues[1].toInt()
            DataInputStream(archive.getInputStream(entry).buffered()).use { input ->
                var record = 0
                while (true) {
                    val size = TestBinary.readIntOrEof(input) ?: break
                    val payload = ByteArray(size)
                    input.readFully(payload)
                    cache[group * FlashbackIO.LEVEL_CHUNK_CACHE_SIZE + record] = payload
                    record++
                }
            }
        }
        TestReplay(metadata, chunks, cache)
    }

    fun createSynthetic(
        path: Path,
        totalTicks: Int,
        chunkLength: Int = 6000,
        markers: Map<Int, String> = emptyMap(),
        reverseFirstChunkActions: Boolean = false,
    ) {
        require(totalTicks > 0 && chunkLength > 0)
        val chunks = ArrayList<FixtureChunk>()
        var chunkStart = 0
        var chunkIndex = 0
        while (chunkStart < totalTicks) {
            val duration = minOf(chunkLength, totalTicks - chunkStart)
            val snapshot = listOf(
                registry("registry-$chunkIndex"),
                cacheChunk(chunkIndex * (chunkLength / 1000)),
                FixtureAction(actionIds[2], "player-$chunkIndex".toByteArray()),
                movement(1, chunkStart.toDouble()),
            )
            val timeline = ArrayList<FixtureAction>()
            if (chunkIndex == 0) timeline += nextTick() // Neoplay's service initial NextTick.
            val firstTick = if (chunkIndex == 0) 1 else 0
            for (localTick in firstTick until duration) {
                val globalTick = chunkStart + localTick
                timeline += movement(1, globalTick.toDouble())
                timeline += game("game-$globalTick")
                if (globalTick % 1000 == 0) timeline += cacheChunk(globalTick / 1000)
                timeline += nextTick()
            }
            timeline += game("trailing-${chunkStart + duration}")
            timeline += movement(1, (-chunkStart - duration).toDouble())
            val ids = if (chunkIndex == 0 && reverseFirstChunkActions) actionIds.reversed() else actionIds
            chunks += FixtureChunk(duration, snapshot, timeline, ids)
            chunkStart += duration
            chunkIndex++
        }
        val maxCache = maxOf(0, (totalTicks - 1) / 1000, (chunkIndex - 1) * (chunkLength / 1000))
        writeFixture(path, chunks, maxCache, { "world-$it".toByteArray() }, markers)
    }

    fun createCacheCompactionFixture(path: Path) {
        val snapshot = listOf(
            registry("registry-compaction"),
            cacheChunk(0),
            cacheChunk(10001),
            movement(1, 0.0),
        )
        val timeline = ArrayList<FixtureAction>()
        timeline += nextTick()
        for (tick in 1 until 300) {
            timeline += movement(1, tick.toDouble())
            timeline += game("game-$tick")
            if (tick == 100) timeline += cacheChunk(10001)
            timeline += nextTick()
        }
        timeline += game("trailing-300")
        writeFixture(path, listOf(FixtureChunk(300, snapshot, timeline)), 10001, { "world-$it".toByteArray() })
    }

    fun writeFixture(
        path: Path,
        chunks: List<FixtureChunk>,
        maxCacheIndex: Int,
        cachePayload: (Int) -> ByteArray,
        markers: Map<Int, String> = emptyMap(),
    ) {
        val metadataChunks = LinkedHashMap<String, JsonElement>()
        val totalTicks = chunks.sumOf { it.duration }
        chunks.forEachIndexed { index, chunk ->
            metadataChunks["c$index.flashback"] = JsonObject(
                linkedMapOf(
                    "duration" to JsonPrimitive(chunk.duration),
                    "forcePlayerSnapshot" to JsonPrimitive(false),
                ),
            )
        }
        val metadata = JsonObject(
            linkedMapOf(
                "uuid" to JsonPrimitive(UUID.nameUUIDFromBytes(path.toString().toByteArray()).toString()),
                "name" to JsonPrimitive("Synthetic"),
                "version" to JsonPrimitive("1.21.1"),
                "world_name" to JsonPrimitive("World"),
                "data_version" to JsonPrimitive(3955),
                "protocol_version" to JsonPrimitive(767),
                "total_ticks" to JsonPrimitive(totalTicks),
                "markers" to JsonObject(markers.mapValues { (_, description) -> marker(description) }.mapKeys { it.key.toString() }),
                "chunks" to JsonObject(metadataChunks),
            ),
        )

        ZipOutputStream(path.outputStream(StandardOpenOption.CREATE_NEW)).use { output ->
            putEntry(output, "metadata.json")
            output.write(metadata.toString().toByteArray())
            output.closeEntry()
            chunks.forEachIndexed { index, chunk ->
                putEntry(output, "c$index.flashback")
                writeChunk(output, chunk)
                output.closeEntry()
            }
            if (maxCacheIndex >= 0) {
                for (group in 0..maxCacheIndex / FlashbackIO.LEVEL_CHUNK_CACHE_SIZE) {
                    putEntry(output, "level_chunk_caches/$group")
                    val first = group * FlashbackIO.LEVEL_CHUNK_CACHE_SIZE
                    val last = minOf(maxCacheIndex, first + FlashbackIO.LEVEL_CHUNK_CACHE_SIZE - 1)
                    for (index in first..last) {
                        val payload = cachePayload(index)
                        TestBinary.writeInt(output, payload.size)
                        output.write(payload)
                    }
                    output.closeEntry()
                }
            }
        }
    }

    fun rewriteWithoutEntry(source: Path, destination: Path, excludedName: String) {
        ZipFile(source.toFile()).use { input ->
            ZipOutputStream(destination.outputStream(StandardOpenOption.CREATE_NEW)).use { output ->
                val entries = input.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    if (entry.name == excludedName) continue
                    putEntry(output, entry.name)
                    if (!entry.isDirectory) input.getInputStream(entry).use { it.copyTo(output) }
                    output.closeEntry()
                }
            }
        }
    }

    fun rewriteWithTruncatedEntry(source: Path, destination: Path, targetName: String) {
        ZipFile(source.toFile()).use { input ->
            ZipOutputStream(destination.outputStream(StandardOpenOption.CREATE_NEW)).use { output ->
                val entries = input.entries()
                while (entries.hasMoreElements()) {
                    val entry = entries.nextElement()
                    putEntry(output, entry.name)
                    if (!entry.isDirectory) {
                        input.getInputStream(entry).use { stream ->
                            if (entry.name == targetName) {
                                output.write(stream.readNBytes(5))
                            } else {
                                stream.copyTo(output)
                            }
                        }
                    }
                    output.closeEntry()
                }
            }
        }
    }

    fun sha256(path: Path): String {
        val digest = MessageDigest.getInstance("SHA-256")
        path.inputStream().buffered().use { input ->
            val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun marker(description: String): JsonObject = JsonObject(
        linkedMapOf(
            "colour" to JsonPrimitive(0xFF0000),
            "position" to JsonNull,
            "description" to JsonPrimitive(description),
        ),
    )

    fun nextTick() = FixtureAction(actionIds[5], ByteArray(0))
    fun cacheChunk(index: Int): FixtureAction {
        val bytes = ByteArrayOutputStream()
        TestBinary.writeVarInt(DataOutputStream(bytes), index)
        return FixtureAction(actionIds[0], bytes.toByteArray())
    }
    fun game(text: String) = FixtureAction(actionIds[3], text.toByteArray())
    fun registry(text: String) = FixtureAction(actionIds[7], text.toByteArray())

    fun movement(entity: Int, x: Double, y: Double = 100.0, z: Double = 0.0): FixtureAction {
        val bytes = ByteArrayOutputStream()
        val output = DataOutputStream(bytes)
        TestBinary.writeVarInt(output, entity)
        output.writeDouble(x)
        output.writeDouble(y)
        output.writeDouble(z)
        output.writeFloat(0f)
        output.writeFloat(0f)
        output.writeFloat(0f)
        output.writeBoolean(true)
        return FixtureAction(actionIds[4], bytes.toByteArray())
    }

    private fun readChunk(name: String, duration: Int, data: ByteArray): TestChunk {
        val input = DataInputStream(ByteArrayInputStream(data))
        check(input.readInt() == FlashbackIO.MAGIC_NUMBER)
        val count = TestBinary.readVarInt(input).value
        val ids = List(count) {
            val size = TestBinary.readVarInt(input).value
            ByteArray(size).also(input::readFully).toString(Charsets.UTF_8)
        }
        val snapshotSize = input.readInt()
        val snapshot = input.readNBytes(snapshotSize)
        val timeline = input.readNBytes(input.available())
        val timelineActions = parseActions(timeline, ids, false)
        check(timelineActions.count { it.nextTick } == duration) {
            "${name}: expected $duration NextTick actions, got ${timelineActions.count { it.nextTick }}"
        }
        return TestChunk(
            name,
            duration,
            parseActions(snapshot, ids, true),
            timelineActions,
        )
    }

    private fun parseActions(data: ByteArray, ids: List<String>, snapshot: Boolean): List<TestAction> {
        val input = DataInputStream(ByteArrayInputStream(data))
        val actions = ArrayList<TestAction>()
        var tick = 0
        while (input.available() > 0) {
            val ordinal = TestBinary.readVarInt(input).value
            val size = input.readInt()
            val payload = ByteArray(size)
            input.readFully(payload)
            val id = ids[ordinal]
            actions += TestAction(id, payload, if (snapshot) -1 else tick, snapshot)
            check(snapshot || id.endsWith("/next_tick") || size >= 0)
            if (!snapshot && id.endsWith("/next_tick")) tick++
        }
        check(snapshot || tick >= 0)
        return actions
    }

    private fun writeChunk(output: ZipOutputStream, chunk: FixtureChunk) {
        TestBinary.writeInt(output, FlashbackIO.MAGIC_NUMBER)
        TestBinary.writeVarInt(output, chunk.ids.size)
        for (id in chunk.ids) {
            val bytes = id.toByteArray()
            TestBinary.writeVarInt(output, bytes.size)
            output.write(bytes)
        }
        val snapshot = ByteArrayOutputStream()
        chunk.snapshot.forEach { writeAction(DataOutputStream(snapshot), it, chunk.ids) }
        TestBinary.writeInt(output, snapshot.size())
        output.write(snapshot.toByteArray())
        chunk.timeline.forEach { writeAction(output, it, chunk.ids) }
    }

    private fun writeAction(output: DataOutputStream, action: FixtureAction, ids: List<String>) {
        TestBinary.writeVarInt(output, ids.indexOf(action.id))
        TestBinary.writeInt(output, action.payload.size)
        output.write(action.payload)
    }

    private fun writeAction(output: ZipOutputStream, action: FixtureAction, ids: List<String>) {
        TestBinary.writeVarInt(output, ids.indexOf(action.id))
        TestBinary.writeInt(output, action.payload.size)
        output.write(action.payload)
    }

    private fun putEntry(output: ZipOutputStream, name: String) {
        val entry = ZipEntry(name)
        entry.time = 0L
        output.putNextEntry(entry)
    }
}

internal object TestBinary {
    data class VarInt(val value: Int)

    fun readVarInt(input: DataInputStream): VarInt {
        var value = 0
        for (index in 0 until 5) {
            val next = input.readUnsignedByte()
            value = value or ((next and 0x7F) shl (index * 7))
            if (next and 0x80 == 0) return VarInt(value)
        }
        throw IllegalArgumentException("Unterminated VarInt")
    }

    fun writeVarInt(output: OutputStream, value: Int) {
        var remaining = value
        while (remaining and 0x7F.inv() != 0) {
            output.write((remaining and 0x7F) or 0x80)
            remaining = remaining ushr 7
        }
        output.write(remaining)
    }

    fun writeInt(output: OutputStream, value: Int) {
        output.write(value ushr 24)
        output.write(value ushr 16)
        output.write(value ushr 8)
        output.write(value)
    }

    fun readIntOrEof(input: DataInputStream): Int? {
        val first = input.read()
        if (first < 0) return null
        return (first shl 24) or (input.readUnsignedByte() shl 16) or
            (input.readUnsignedByte() shl 8) or input.readUnsignedByte()
    }
}
