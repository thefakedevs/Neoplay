package com.miofeather.neoplay.util.flashback

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.long
import java.io.BufferedInputStream
import java.io.BufferedOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.StandardCharsets
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardOpenOption
import java.util.SortedSet
import java.util.TreeSet
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.io.path.inputStream
import kotlin.io.path.outputStream

internal data class FlashbackMetadata(
    val json: JsonObject,
    val totalTicks: Int,
    val chunks: List<FlashbackChunk>,
)

internal data class FlashbackChunk(
    val name: String,
    val duration: Int,
    val forcePlayerSnapshot: Boolean,
    val startTick: Int,
    val json: JsonObject,
)

internal data class FlashbackChunkPlan(
    val source: FlashbackChunk,
    val outputName: String,
    val localStart: Int,
    val localEnd: Int,
    val reconstructSnapshot: Boolean,
    val keepTrailing: Boolean,
    val preceding: FlashbackChunk? = null,
) {
    val outputDuration: Int
        get() = this.localEnd - this.localStart
}

internal data class FlashbackExportPlan(
    val chunks: List<FlashbackChunkPlan>,
    val usedCacheIndices: SortedSet<Int>,
)

private enum class ActionRegion {
    SOURCE_SNAPSHOT,
    REBUILT_SNAPSHOT,
    TIMELINE,
    TRAILING,
    EXCLUDED,
}

private data class ChunkHeader(val actionIds: MutableList<String>)

private data class ActionHeader(
    val ordinal: Int,
    val ordinalBytes: Int,
    val id: String,
    val payloadSize: Int,
)

private data class ActionView(
    val header: ActionHeader,
    val region: ActionRegion,
    val localTick: Int,
    val nextTick: Boolean,
    val cacheChunk: Boolean,
)

private interface ChunkVisitor {
    fun onHeader(newHeader: ChunkHeader) {}
    fun onAction(action: ActionView, payload: Payload)
}

/** A bounded payload stream. Reading past the declared action size is impossible. */
private class Payload(
    private val input: DataInputStream,
    size: Int,
) : InputStream() {
    var remaining: Int = size
        private set

    override fun read(): Int {
        if (this.remaining == 0) return -1
        val value = this.input.read()
        if (value < 0) throw EOFException("Unexpected EOF inside action payload")
        this.remaining--
        return value
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (this.remaining == 0) return -1
        if (length == 0) return 0
        val count = this.input.read(buffer, offset, minOf(length, this.remaining))
        if (count < 0) throw EOFException("Unexpected EOF inside action payload")
        this.remaining -= count
        return count
    }

    fun skipRemaining() {
        if (this.remaining == 0) return
        this.input.skipNBytes(this.remaining.toLong())
        this.remaining = 0
    }

    fun copyTo(output: OutputStream) {
        val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
        while (this.remaining > 0) {
            val count = this.read(buffer, 0, minOf(buffer.size, this.remaining))
            if (count < 0) break
            output.write(buffer, 0, count)
        }
    }
}

internal object FlashbackFormat {
    private const val MAX_METADATA_BYTES = 16 * 1024 * 1024
    private const val MAX_ACTIONS = 4096
    private const val MAX_ACTION_ID_BYTES = 64 * 1024
    private const val CACHE_GROUP_SIZE = FlashbackIO.LEVEL_CHUNK_CACHE_SIZE
    private const val CACHE_DIRECTORY = FlashbackIO.CHUNK_CACHES
    private const val NEXT_TICK_SUFFIX = "/next_tick"
    private const val CACHE_CHUNK_SUFFIX = "/level_chunk_cached"

    private val knownActions = setOf(
        "flashback:action/level_chunk_cached",
        "flashback:action/configuration_packet",
        "flashback:action/create_local_player",
        "flashback:action/game_packet",
        "flashback:action/move_entities",
        "flashback:action/next_tick",
        "flashback:action/simple_voice_chat_sound_optional",
        "flashback:action/accurate_player_position",
        "flashback_neoforge_fixed:action/neoforge_registry_snapshot_v1_optional",
    )

    fun readMetadata(archive: ZipFile): FlashbackMetadata {
        val names = HashSet<String>()
        val entries = archive.entries()
        while (entries.hasMoreElements()) {
            val entry = entries.nextElement()
            if (!names.add(entry.name)) {
                throw FlashbackExportException("Duplicate ZIP entry: ${entry.name}")
            }
        }

        val entry = archive.getEntry(FlashbackIO.METADATA)
            ?: throw FlashbackExportException("Missing ${FlashbackIO.METADATA}")
        if (entry.isDirectory) throw FlashbackExportException("${FlashbackIO.METADATA} is a directory")
        if (entry.size > MAX_METADATA_BYTES) throw FlashbackExportException("metadata.json is too large")
        val bytes = archive.getInputStream(entry).buffered().use { it.readNBytes(MAX_METADATA_BYTES + 1) }
        if (bytes.size > MAX_METADATA_BYTES) throw FlashbackExportException("metadata.json is too large")

        val root = try {
            val text = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            Json.parseToJsonElement(text).jsonObject
        } catch (exception: Exception) {
            throw FlashbackExportException("Invalid metadata.json: ${exception.message}", exception)
        }

        val totalTicks = root.requiredInt("total_ticks")
        if (totalTicks <= 0) throw FlashbackExportException("metadata total_ticks must be positive")
        val chunksJson = root["chunks"] as? JsonObject
            ?: throw FlashbackExportException("metadata chunks must be an object")
        if (chunksJson.isEmpty()) throw FlashbackExportException("metadata chunks is empty")

        val distantHorizons = root["distantHorizonPaths"] as? JsonObject
        if (distantHorizons?.isNotEmpty() == true) {
            throw FlashbackExportException("External distantHorizonPaths are not self-contained and are not supported")
        }

        val chunks = ArrayList<FlashbackChunk>(chunksJson.size)
        var cumulative = 0L
        for ((name, element) in chunksJson) {
            validateChunkName(name)
            val chunkJson = element as? JsonObject
                ?: throw FlashbackExportException("Chunk metadata $name must be an object")
            val duration = chunkJson.requiredInt("duration")
            if (duration <= 0) throw FlashbackExportException("Chunk $name has non-positive duration $duration")
            val force = chunkJson["forcePlaySnapshot"]?.jsonPrimitive?.boolean
                ?: chunkJson["forcePlayerSnapshot"]?.jsonPrimitive?.boolean
                ?: false
            val start = cumulative
            cumulative += duration.toLong()
            if (cumulative > Int.MAX_VALUE) throw FlashbackExportException("Recording is too long")
            val zipEntry = archive.getEntry(name)
                ?: throw FlashbackExportException("Missing chunk data: $name")
            if (zipEntry.isDirectory) throw FlashbackExportException("Chunk data is a directory: $name")
            chunks += FlashbackChunk(name, duration, force, start.toInt(), chunkJson)
        }
        if (cumulative != totalTicks.toLong()) {
            throw FlashbackExportException(
                "metadata total_ticks=$totalTicks does not equal chunk duration sum=$cumulative",
            )
        }
        return FlashbackMetadata(root, totalTicks, chunks)
    }

    fun plan(archive: ZipFile, metadata: FlashbackMetadata, start: Long, end: Long): FlashbackExportPlan {
        require(start >= 0L && end > start && end <= metadata.totalTicks.toLong())
        val selected = metadata.chunks.mapNotNull { chunk ->
            val chunkStart = chunk.startTick.toLong()
            val chunkEnd = chunkStart + chunk.duration
            if (chunkStart >= end || chunkEnd <= start) return@mapNotNull null
            val localStart = maxOf(0L, start - chunkStart).toInt()
            val localEnd = minOf(chunk.duration.toLong(), end - chunkStart).toInt()
            FlashbackChunkPlan(
                source = chunk,
                outputName = "",
                localStart = localStart,
                localEnd = localEnd,
                reconstructSnapshot = localStart > 0,
                keepTrailing = chunkEnd < end,
            )
        }
        if (selected.isEmpty()) throw FlashbackExportException("The requested range contains no chunks")
        if (selected.sumOf { it.outputDuration.toLong() } != end - start) {
            throw FlashbackExportException("Internal error while calculating fragment chunk durations")
        }

        val used = TreeSet<Int>()
        val plans = selected.mapIndexed { index, chunk -> chunk.copy(outputName = "c$index.flashback") }.toMutableList()
        val first = plans.first()
        if (first.source.startTick > 0) {
            val preceding = metadata.chunks.first {
                it.startTick + it.duration == first.source.startTick
            }
            plans[0] = first.copy(preceding = preceding)
        }
        for (plan in plans) {
            readChunk(archive, plan.source, plan, object : ChunkVisitor {
                override fun onAction(action: ActionView, payload: Payload) {
                    if (!action.cacheChunk) return
                    val index = readCacheIndex(payload, plan.source.name)
                    if (action.region != ActionRegion.EXCLUDED) used += index
                }
            })
            val preceding = plan.preceding ?: continue
            val trailingPlan = FlashbackChunkPlan(
                source = preceding,
                outputName = "",
                localStart = preceding.duration,
                localEnd = preceding.duration,
                reconstructSnapshot = false,
                keepTrailing = true,
            )
            readChunk(archive, preceding, trailingPlan, object : ChunkVisitor {
                override fun onAction(action: ActionView, payload: Payload) {
                    if (action.region != ActionRegion.TRAILING || !action.cacheChunk) return
                    used += readCacheIndex(payload, preceding.name)
                }
            })
        }
        return FlashbackExportPlan(plans, used)
    }

    fun write(
        archive: ZipFile,
        metadata: FlashbackMetadata,
        plan: FlashbackExportPlan,
        start: Long,
        end: Long,
        markerTick: Long,
        reportId: String,
        temporaryDirectory: Path,
        temporaryZip: Path,
    ) {
        val cacheMapping = plan.usedCacheIndices.mapIndexed { index, old -> old to index }.toMap()
        ZipOutputStream(BufferedOutputStream(Files.newOutputStream(temporaryZip, StandardOpenOption.CREATE_NEW))).use { output ->
            writeCaches(archive, plan.usedCacheIndices, cacheMapping, output)
            for ((index, chunk) in plan.chunks.withIndex()) {
                writeChunk(archive, chunk, cacheMapping, temporaryDirectory, index, output)
            }
            putEntry(output, FlashbackIO.METADATA)
            output.write(createMetadata(metadata, plan, start, end, markerTick, reportId).toString().toByteArray(StandardCharsets.UTF_8))
            output.closeEntry()

            val icon = archive.getEntry("icon.png")
            if (icon != null && !icon.isDirectory) {
                putEntry(output, "icon.png")
                archive.getInputStream(icon).use { it.copyTo(output) }
                output.closeEntry()
            }
        }
    }

    fun verify(
        temporaryZip: Path,
        sourcePlan: FlashbackExportPlan,
        start: Long,
        end: Long,
        markerTick: Long,
        reportId: String,
    ) {
        ZipFile(temporaryZip.toFile()).use { archive ->
            val metadata = readMetadata(archive)
            val expectedDuration = end - start
            if (metadata.totalTicks.toLong() != expectedDuration) {
                throw FlashbackExportException("Verification failed: incorrect output total_ticks")
            }
            if (metadata.chunks.size != sourcePlan.chunks.size) {
                throw FlashbackExportException("Verification failed: incorrect output chunk count")
            }
            for ((actual, expected) in metadata.chunks.zip(sourcePlan.chunks)) {
                if (actual.name != expected.outputName || actual.duration != expected.outputDuration) {
                    throw FlashbackExportException("Verification failed: incorrect metadata for ${expected.outputName}")
                }
            }
            val markers = metadata.json["markers"] as? JsonObject
                ?: throw FlashbackExportException("Verification failed: markers are missing")
            val marker = markers[markerTick.toString()] as? JsonObject
                ?: throw FlashbackExportException("Verification failed: report marker is missing")
            if (marker["description"]?.jsonPrimitive?.content != reportId) {
                throw FlashbackExportException("Verification failed: report marker ID mismatch")
            }

            val outputPlan = plan(archive, metadata, 0L, expectedDuration)
            val expectedIndices = (0 until sourcePlan.usedCacheIndices.size).toSortedSet()
            if (outputPlan.usedCacheIndices != expectedIndices) {
                throw FlashbackExportException("Verification failed: compacted cache indices are inconsistent")
            }
            validateCaches(archive, outputPlan.usedCacheIndices)

            if (archive.getEntry(FlashbackIO.METADATA_OLD) != null || archive.getEntry("server_replay_meta.json") != null) {
                throw FlashbackExportException("Verification failed: stale source metadata was copied")
            }
        }
    }

    private fun createMetadata(
        metadata: FlashbackMetadata,
        plan: FlashbackExportPlan,
        start: Long,
        end: Long,
        markerTick: Long,
        reportId: String,
    ): JsonObject {
        val root = LinkedHashMap<String, JsonElement>(metadata.json)
        root["uuid"] = JsonPrimitive(UUID.randomUUID().toString())
        root["total_ticks"] = JsonPrimitive(end - start)

        val chunks = LinkedHashMap<String, JsonElement>()
        for (chunk in plan.chunks) {
            val json = LinkedHashMap<String, JsonElement>(chunk.source.json)
            json["duration"] = JsonPrimitive(chunk.outputDuration)
            chunks[chunk.outputName] = JsonObject(json)
        }
        root["chunks"] = JsonObject(chunks)

        val markers = sortedMapOf<Int, JsonElement>()
        val oldMarkers = metadata.json["markers"] as? JsonObject
        if (oldMarkers != null) {
            for ((key, value) in oldMarkers) {
                val tick = key.toLongOrNull()
                    ?: throw FlashbackExportException("Invalid marker tick: $key")
                if (tick >= start && tick < end) markers[(tick - start).toInt()] = value
            }
        }
        markers[markerTick.toInt()] = JsonObject(
            linkedMapOf(
                "colour" to JsonPrimitive(0xFF0000),
                "position" to JsonNull,
                "description" to JsonPrimitive(reportId),
            ),
        )
        root["markers"] = JsonObject(markers.mapKeys { it.key.toString() })
        return JsonObject(root)
    }

    private fun writeChunk(
        archive: ZipFile,
        plan: FlashbackChunkPlan,
        cacheMapping: Map<Int, Int>,
        temporaryDirectory: Path,
        index: Int,
        output: ZipOutputStream,
    ) {
        val snapshot = temporaryDirectory.resolve("chunk-$index.snapshot")
        val timeline = temporaryDirectory.resolve("chunk-$index.timeline")
        val assembled = temporaryDirectory.resolve("chunk-$index.flashback")
        try {
            var header: ChunkHeader? = null
            var prefixWritten = false
            fun writePrecedingTrailing(destination: DataOutputStream) {
                if (prefixWritten) return
                prefixWritten = true
                val preceding = plan.preceding ?: return
                val trailingPlan = FlashbackChunkPlan(
                    source = preceding,
                    outputName = "",
                    localStart = preceding.duration,
                    localEnd = preceding.duration,
                    reconstructSnapshot = false,
                    keepTrailing = true,
                )
                readChunk(archive, preceding, trailingPlan, object : ChunkVisitor {
                    private var ordinalMapping = IntArray(0)

                    override fun onHeader(newHeader: ChunkHeader) {
                        val currentIds = header?.actionIds
                            ?: throw FlashbackExportException("Missing current chunk header")
                        ordinalMapping = newHeader.actionIds.map { id ->
                            val existing = currentIds.indexOf(id)
                            if (existing >= 0) existing else {
                                currentIds += id
                                currentIds.size - 1
                            }
                        }.toIntArray()
                    }

                    override fun onAction(action: ActionView, payload: Payload) {
                        if (action.region == ActionRegion.TRAILING) {
                            val ordinal = ordinalMapping[action.header.ordinal]
                            val remapped = action.copy(header = action.header.copy(ordinal = ordinal))
                            writeAction(destination, remapped, payload, cacheMapping)
                        }
                    }
                })
            }

            DataOutputStream(BufferedOutputStream(snapshot.outputStream(StandardOpenOption.CREATE_NEW))).use { snapshotOutput ->
                DataOutputStream(BufferedOutputStream(timeline.outputStream(StandardOpenOption.CREATE_NEW))).use { timelineOutput ->
                    val visitor = object : ChunkVisitor {
                        override fun onHeader(newHeader: ChunkHeader) {
                            header = newHeader
                        }

                        override fun onAction(action: ActionView, payload: Payload) {
                            if (action.region != ActionRegion.SOURCE_SNAPSHOT) {
                                writePrecedingTrailing(if (plan.localStart == 0) timelineOutput else snapshotOutput)
                            }
                            val destination = when (action.region) {
                                ActionRegion.SOURCE_SNAPSHOT, ActionRegion.REBUILT_SNAPSHOT -> snapshotOutput
                                ActionRegion.TIMELINE, ActionRegion.TRAILING -> timelineOutput
                                ActionRegion.EXCLUDED -> return
                            }
                            writeAction(destination, action, payload, cacheMapping)
                        }
                    }
                    readChunk(archive, plan.source, plan, visitor)
                    writePrecedingTrailing(if (plan.localStart == 0) timelineOutput else snapshotOutput)
                }
            }
            writeAssembledChunk(assembled, header ?: throw FlashbackExportException("Missing chunk header"), snapshot, timeline)
            putEntry(output, plan.outputName)
            assembled.inputStream().buffered().use { it.copyTo(output) }
            output.closeEntry()
        } finally {
            Files.deleteIfExists(snapshot)
            Files.deleteIfExists(timeline)
            Files.deleteIfExists(assembled)
        }
    }

    private fun writeAssembledChunk(path: Path, header: ChunkHeader, snapshot: Path, timeline: Path) {
        val snapshotSize = Files.size(snapshot)
        if (snapshotSize > Int.MAX_VALUE) throw FlashbackExportException("Rebuilt snapshot is too large")
        DataOutputStream(BufferedOutputStream(path.outputStream(StandardOpenOption.CREATE_NEW))).use { output ->
            writeHeader(output, header)
            output.writeInt(snapshotSize.toInt())
            snapshot.inputStream().buffered().use { it.copyTo(output) }
            timeline.inputStream().buffered().use { it.copyTo(output) }
        }
    }

    private fun writeAction(
        output: DataOutputStream,
        action: ActionView,
        payload: Payload,
        cacheMapping: Map<Int, Int>,
    ) {
        Binary.writeVarInt(output, action.header.ordinal)
        if (!action.cacheChunk) {
            output.writeInt(action.header.payloadSize)
            payload.copyTo(output)
            return
        }
        val oldIndex = readCacheIndex(payload, action.header.id)
        val newIndex = cacheMapping[oldIndex]
            ?: throw FlashbackExportException("Internal error: no compacted index for cache entry $oldIndex")
        output.writeInt(Binary.varIntSize(newIndex))
        Binary.writeVarInt(output, newIndex)
    }

    private fun writeCaches(
        archive: ZipFile,
        used: SortedSet<Int>,
        mapping: Map<Int, Int>,
        output: ZipOutputStream,
    ) {
        var written = 0
        var openGroup: Int? = null
        scanCaches(archive, used) { oldIndex, payload ->
            val newIndex = mapping.getValue(oldIndex)
            if (newIndex != written) {
                throw FlashbackExportException("Internal error: cache compaction order is inconsistent")
            }
            val group = newIndex / CACHE_GROUP_SIZE
            if (openGroup != group) {
                if (openGroup != null) output.closeEntry()
                putEntry(output, "$CACHE_DIRECTORY/$group")
                openGroup = group
            }
            Binary.writeInt(output, payload.remaining)
            payload.copyTo(output)
            written++
        }
        if (openGroup != null) output.closeEntry()
        if (written != used.size) throw FlashbackExportException("Verification failed: not all cache entries were written")
    }

    private fun validateCaches(archive: ZipFile, used: SortedSet<Int>) {
        scanCaches(archive, used) { _, _ -> }
    }

    private fun scanCaches(archive: ZipFile, used: SortedSet<Int>, consumer: (Int, Payload) -> Unit) {
        if (used.isEmpty()) return
        val found = HashSet<Int>()
        val groups = used.groupBy { it / CACHE_GROUP_SIZE }.toSortedMap()
        for ((group, indices) in groups) {
            val name = "$CACHE_DIRECTORY/$group"
            val entry = archive.getEntry(name)
                ?: throw FlashbackExportException("Missing chunk cache $name required by active references")
            DataInputStream(BufferedInputStream(archive.getInputStream(entry))).use { input ->
                var record = 0
                while (true) {
                    val size = Binary.readIntOrEof(input) ?: break
                    if (size <= 0) throw FlashbackExportException("Invalid record size $size in $name at index $record")
                    if (record >= CACHE_GROUP_SIZE) throw FlashbackExportException("Too many records in $name")
                    val oldIndex = group * CACHE_GROUP_SIZE + record
                    val payload = Payload(input, size)
                    if (oldIndex in indices) {
                        consumer(oldIndex, payload)
                        found += oldIndex
                    }
                    payload.skipRemaining()
                    record++
                }
            }
        }
        val missing = used.filterNot { value -> found.contains(value) }
        if (missing.isNotEmpty()) {
            throw FlashbackExportException("Missing ${missing.size} referenced chunk cache entries; first indices: ${missing.take(10)}")
        }
    }

    private fun readChunk(
        archive: ZipFile,
        chunk: FlashbackChunk,
        plan: FlashbackChunkPlan,
        visitor: ChunkVisitor,
    ) {
        val entry = archive.getEntry(chunk.name)
            ?: throw FlashbackExportException("Missing chunk data: ${chunk.name}")
        DataInputStream(BufferedInputStream(archive.getInputStream(entry))).use { input ->
            val header = readHeader(input, chunk.name)
            visitor.onHeader(header)
            val snapshotSize = input.readInt()
            if (snapshotSize < 0) throw FlashbackExportException("Negative snapshot size in ${chunk.name}")
            var snapshotRemaining = snapshotSize.toLong()
            while (snapshotRemaining > 0L) {
                val action = readActionHeader(input, header, chunk.name, false)!!
                val actionBytes = action.ordinalBytes.toLong() + 4L + action.payloadSize
                if (actionBytes > snapshotRemaining) {
                    throw FlashbackExportException("Action exceeds snapshot boundary in ${chunk.name}")
                }
                if (action.id.endsWith(NEXT_TICK_SUFFIX)) {
                    throw FlashbackExportException("NextTick is not allowed inside snapshot in ${chunk.name}")
                }
                validateAction(action, chunk.name)
                val view = ActionView(
                    header = action,
                    region = ActionRegion.SOURCE_SNAPSHOT,
                    localTick = 0,
                    nextTick = false,
                    cacheChunk = action.id.endsWith(CACHE_CHUNK_SUFFIX),
                )
                val payload = Payload(input, action.payloadSize)
                visitor.onAction(view, payload)
                payload.skipRemaining()
                snapshotRemaining -= actionBytes
            }

            var nextTicks = 0
            var includedNextTicks = 0
            while (true) {
                val action = readActionHeader(input, header, chunk.name, true) ?: break
                validateAction(action, chunk.name)
                val nextTick = action.id.endsWith(NEXT_TICK_SUFFIX)
                if (nextTick && action.payloadSize != 0) {
                    throw FlashbackExportException("NextTick payload must be empty in ${chunk.name}")
                }
                val localTick = nextTicks
                val region = classify(action, nextTick, localTick, plan, chunk.duration)
                val view = ActionView(
                    header = action,
                    region = region,
                    localTick = localTick,
                    nextTick = nextTick,
                    cacheChunk = action.id.endsWith(CACHE_CHUNK_SUFFIX),
                )
                val payload = Payload(input, action.payloadSize)
                visitor.onAction(view, payload)
                payload.skipRemaining()
                if (nextTick) {
                    nextTicks++
                    if (region == ActionRegion.TIMELINE) includedNextTicks++
                }
            }
            if (nextTicks != chunk.duration) {
                throw FlashbackExportException(
                    "Chunk ${chunk.name} declares ${chunk.duration} ticks but contains $nextTicks NextTick actions",
                )
            }
            if (includedNextTicks != plan.outputDuration) {
                throw FlashbackExportException(
                    "Chunk ${chunk.name} export requires ${plan.outputDuration} ticks but contains $includedNextTicks",
                )
            }
        }
    }

    private fun classify(
        action: ActionHeader,
        nextTick: Boolean,
        localTick: Int,
        plan: FlashbackChunkPlan,
        chunkDuration: Int,
    ): ActionRegion {
        if (nextTick) {
            return if (localTick >= plan.localStart && localTick < plan.localEnd) {
                ActionRegion.TIMELINE
            } else {
                ActionRegion.EXCLUDED
            }
        }
        if (plan.reconstructSnapshot && localTick < plan.localStart) return ActionRegion.REBUILT_SNAPSHOT
        if (localTick >= plan.localStart && localTick < plan.localEnd) return ActionRegion.TIMELINE
        if (plan.keepTrailing && plan.localEnd == chunkDuration && localTick == chunkDuration) {
            return ActionRegion.TRAILING
        }
        return ActionRegion.EXCLUDED
    }

    private fun validateAction(action: ActionHeader, chunkName: String) {
        if (action.id !in knownActions && !action.id.endsWith("optional")) {
            throw FlashbackExportException("Unsupported non-optional action ${action.id} in $chunkName")
        }
    }

    private fun readCacheIndex(payload: Payload, context: String): Int {
        val index = Binary.readVarInt(payload).value
        if (index < 0) throw FlashbackExportException("Negative chunk cache index in $context")
        if (payload.remaining != 0) {
            throw FlashbackExportException("Chunk cache action has trailing payload bytes in $context")
        }
        return index
    }

    private fun readHeader(input: DataInputStream, chunkName: String): ChunkHeader {
        val magic = input.readInt()
        if (magic != FlashbackIO.MAGIC_NUMBER) throw FlashbackExportException("Invalid Flashback magic in $chunkName")
        val count = Binary.readVarInt(input).value
        if (count < 0 || count > MAX_ACTIONS) throw FlashbackExportException("Invalid action count $count in $chunkName")
        val ids = ArrayList<String>(count)
        repeat(count) {
            val size = Binary.readVarInt(input).value
            if (size < 0 || size > MAX_ACTION_ID_BYTES) throw FlashbackExportException("Invalid action ID size in $chunkName")
            val bytes = ByteArray(size)
            input.readFully(bytes)
            val id = try {
                StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString()
            } catch (exception: Exception) {
                throw FlashbackExportException("Invalid action ID encoding in $chunkName", exception)
            }
            ids += id
        }
        return ChunkHeader(ids)
    }

    private fun writeHeader(output: DataOutputStream, header: ChunkHeader) {
        output.writeInt(FlashbackIO.MAGIC_NUMBER)
        Binary.writeVarInt(output, header.actionIds.size)
        for (id in header.actionIds) {
            val bytes = id.toByteArray(StandardCharsets.UTF_8)
            Binary.writeVarInt(output, bytes.size)
            output.write(bytes)
        }
    }

    private fun readActionHeader(
        input: DataInputStream,
        header: ChunkHeader,
        chunkName: String,
        allowEof: Boolean,
    ): ActionHeader? {
        val first = input.read()
        if (first < 0) {
            if (allowEof) return null
            throw EOFException("Unexpected EOF in $chunkName")
        }
        val ordinal = Binary.readVarInt(input, first)
        if (ordinal.value !in header.actionIds.indices) {
            throw FlashbackExportException("Invalid action ordinal ${ordinal.value} in $chunkName")
        }
        val payloadSize = input.readInt()
        if (payloadSize < 0) throw FlashbackExportException("Negative action payload size in $chunkName")
        return ActionHeader(ordinal.value, ordinal.bytes, header.actionIds[ordinal.value], payloadSize)
    }

    private fun putEntry(output: ZipOutputStream, name: String) {
        val entry = ZipEntry(name)
        entry.time = 0L
        output.putNextEntry(entry)
    }

    private fun validateChunkName(name: String) {
        if (name.isBlank() || name == "." || name == ".." || name.contains('/') || name.contains('\\') ||
            !name.endsWith(".flashback")
        ) {
            throw FlashbackExportException("Unsafe or invalid chunk entry name: $name")
        }
    }

    private fun JsonObject.requiredInt(name: String): Int {
        val value = this[name]?.jsonPrimitive?.long
            ?: throw FlashbackExportException("Missing integer metadata field: $name")
        if (value !in Int.MIN_VALUE..Int.MAX_VALUE) {
            throw FlashbackExportException("Metadata field $name is outside Int range: $value")
        }
        return value.toInt()
    }
}

private object Binary {
    data class VarInt(val value: Int, val bytes: Int)

    fun readVarInt(input: InputStream, first: Int? = null): VarInt {
        var value = 0
        var current = first
        for (index in 0 until 5) {
            val next = if (current != null) {
                current.also { current = null }
            } else {
                input.read()
            }
            if (next < 0) throw EOFException("Unexpected EOF inside VarInt")
            if (index == 4 && next and 0xF0 != 0) throw IOException("VarInt exceeds 32 bits")
            value = value or ((next and 0x7F) shl (index * 7))
            if (next and 0x80 == 0) return VarInt(value, index + 1)
        }
        throw IOException("Unterminated VarInt")
    }

    fun writeVarInt(output: OutputStream, value: Int) {
        require(value >= 0) { "Only non-negative VarInts are supported here" }
        var remaining = value
        while (remaining and 0x7F.inv() != 0) {
            output.write((remaining and 0x7F) or 0x80)
            remaining = remaining ushr 7
        }
        output.write(remaining)
    }

    fun varIntSize(value: Int): Int {
        require(value >= 0)
        var remaining = value
        var size = 1
        while (remaining and 0x7F.inv() != 0) {
            remaining = remaining ushr 7
            size++
        }
        return size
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
        val bytes = ByteArray(4)
        bytes[0] = first.toByte()
        input.readFully(bytes, 1, 3)
        return ByteBuffer.wrap(bytes).int
    }
}
