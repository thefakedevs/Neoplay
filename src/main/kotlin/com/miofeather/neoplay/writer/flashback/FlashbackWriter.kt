package com.miofeather.neoplay.writer.flashback

import com.google.common.collect.HashMultimap
import it.unimi.dsi.fastutil.longs.Long2IntOpenHashMap
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap
import it.unimi.dsi.fastutil.objects.Object2ObjectOpenHashMap
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.encodeToStream
import com.miofeather.neoplay.ServerReplay
import com.miofeather.neoplay.recorder.ReplayRecorder
import com.miofeather.neoplay.util.DateTimeUtils
import com.miofeather.neoplay.util.FileUtils
import com.miofeather.neoplay.util.ReplayMarker
import com.miofeather.neoplay.util.flashback.FlashbackAction
import com.miofeather.neoplay.util.flashback.FlashbackIO
import com.miofeather.neoplay.util.flashback.FlashbackMarker.Location
import com.miofeather.neoplay.writer.ReplayWriter
import com.miofeather.neoplay.writer.ReplayWriter.Companion.closeWithFeedback
import com.miofeather.neoplay.writer.ReplayWriter.Companion.encodePacket
import net.minecraft.network.ConnectionProtocol
import net.minecraft.network.ProtocolInfo
import net.minecraft.network.RegistryFriendlyByteBuf
import net.minecraft.network.chat.Component
import net.minecraft.network.codec.ByteBufCodecs
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundCustomReportDetailsPacket
import net.minecraft.network.protocol.common.ClientboundDisconnectPacket
import net.minecraft.network.protocol.common.ClientboundKeepAlivePacket
import net.minecraft.network.protocol.common.ClientboundPingPacket
import net.minecraft.network.protocol.common.ClientboundServerLinksPacket
import net.minecraft.network.protocol.common.ClientboundStoreCookiePacket
import net.minecraft.network.protocol.common.ClientboundTransferPacket
import net.minecraft.network.protocol.configuration.ClientboundFinishConfigurationPacket
import net.minecraft.network.protocol.cookie.ClientboundCookieRequestPacket
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ClientboundAwardStatsPacket
import net.minecraft.network.protocol.game.ClientboundBlockChangedAckPacket
import net.minecraft.network.protocol.game.ClientboundChunkBatchFinishedPacket
import net.minecraft.network.protocol.game.ClientboundChunkBatchStartPacket
import net.minecraft.network.protocol.game.ClientboundCommandSuggestionsPacket
import net.minecraft.network.protocol.game.ClientboundCommandsPacket
import net.minecraft.network.protocol.game.ClientboundContainerClosePacket
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetDataPacket
import net.minecraft.network.protocol.game.ClientboundCooldownPacket
import net.minecraft.network.protocol.game.ClientboundCustomChatCompletionsPacket
import net.minecraft.network.protocol.game.ClientboundDebugSamplePacket
import net.minecraft.network.protocol.game.ClientboundDeleteChatPacket
import net.minecraft.network.protocol.game.ClientboundForgetLevelChunkPacket
import net.minecraft.network.protocol.game.ClientboundHorseScreenOpenPacket
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket
import net.minecraft.network.protocol.game.ClientboundMerchantOffersPacket
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket
import net.minecraft.network.protocol.game.ClientboundOpenBookPacket
import net.minecraft.network.protocol.game.ClientboundOpenScreenPacket
import net.minecraft.network.protocol.game.ClientboundOpenSignEditorPacket
import net.minecraft.network.protocol.game.ClientboundPlaceGhostRecipePacket
import net.minecraft.network.protocol.game.ClientboundPlayerAbilitiesPacket
import net.minecraft.network.protocol.game.ClientboundPlayerChatPacket
import net.minecraft.network.protocol.game.ClientboundPlayerCombatEndPacket
import net.minecraft.network.protocol.game.ClientboundPlayerCombatEnterPacket
import net.minecraft.network.protocol.game.ClientboundPlayerCombatKillPacket
import net.minecraft.network.protocol.game.ClientboundPlayerPositionPacket
import net.minecraft.network.protocol.game.ClientboundRecipePacket
import net.minecraft.network.protocol.game.ClientboundSelectAdvancementsTabPacket
import net.minecraft.network.protocol.game.ClientboundSetCameraPacket
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheCenterPacket
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket
import net.minecraft.network.protocol.game.ClientboundSetSimulationDistancePacket
import net.minecraft.network.protocol.game.ClientboundStartConfigurationPacket
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket
import net.minecraft.network.protocol.game.ClientboundTagQueryPacket
import net.minecraft.network.protocol.game.ClientboundTickingStatePacket
import net.minecraft.network.protocol.game.ClientboundTickingStepPacket
import net.minecraft.network.protocol.game.ClientboundUpdateAdvancementsPacket
import net.minecraft.network.protocol.game.ClientboundUpdateRecipesPacket
import net.minecraft.network.protocol.ping.ClientboundPongResponsePacket
import net.minecraft.resources.ResourceKey
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.Level
import net.neoforged.neoforge.registries.RegistryManager
import net.neoforged.neoforge.registries.RegistrySnapshot
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.Executors
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.io.path.pathString

class FlashbackWriter(
    override val recorder: ReplayRecorder,
    override val path: Path
): ReplayWriter {
    private val executor = Executors.newSingleThreadExecutor()

    private val writer = FlashbackChunkedWriter(this.path, this.recorder.server.registryAccess())
    private val registrySnapshots = RegistryManager.takeSnapshot(RegistryManager.SnapshotType.SYNC_TO_CLIENT)

    private val movement = HashMultimap.create<ResourceKey<Level>, EntityMovement>()
    private val chunks = Object2IntOpenHashMap<ChunkPacketIdentity>()
    private val recent = Object2ObjectOpenHashMap<ResourceKey<Level>, Long2IntOpenHashMap>()

    private var dimension: ResourceKey<Level>? = null

    private var ticks = 1
    private var last = 0

    override var markers: Int = 0
        private set

    override val cacheChunksOnUnload: Boolean
        get() = true

    override val requiresLocalPlayerSpawn: Boolean
        get() = true

    override val serverViewable: Boolean
        get() = false

    override val closed: Boolean
        get() = this.executor.isShutdown

    init {
        this.chunks.defaultReturnValue(-1)

        this.executor.execute {
            this.startSnapshot()
            this.writer.endSnapshot()
            this.writer.writeAction(FlashbackAction.NextTick)
        }
    }

    override fun tick() {
        this.writeEntityMovement()
        if (this.recorder.paused) {
            return
        }

        val previous = this.dimension
        this.dimension = this.recorder.level.dimension()

        this.writeActionAsync(FlashbackAction.NextTick)
        this.ticks++
        val ticks = this.ticks
        val chunkTicks = ticks - this.last
        if (chunkTicks < FlashbackIO.CHUNK_LENGTH && (previous == null || previous == this.dimension)) {
            return
        }
        this.last = ticks

        this.executor.execute {
            this.writer.endChunk(ticks)
            this.startSnapshot()
        }
        this.recorder.takeSnapshot()
        this.executor.execute {
            this.writer.endSnapshot()
        }
    }

    private fun startSnapshot() {
        this.writer.startSnapshot()
        // Flashback NeoForge Fixed applies this optional action before decoding packets
        // with numeric registry IDs, including when seeking to a later chunk.
        this.writer.writeAction(FlashbackAction.NeoForgeRegistrySnapshot) { buffer ->
            buffer.writeVarInt(this.registrySnapshots.size)
            for ((registry, snapshot) in this.registrySnapshots) {
                buffer.writeResourceLocation(registry)
                val ids = snapshot.ids.int2ObjectEntrySet()
                if (ids.none { it.intKey < 0 || it.value == null }) {
                    RegistrySnapshot.STREAM_CODEC.encode(buffer, snapshot)
                } else {
                    val mappedIds = ids.filter { it.intKey >= 0 && it.value != null }
                    buffer.writeVarInt(mappedIds.size)
                    for (entry in mappedIds) {
                        buffer.writeVarInt(entry.intKey)
                        buffer.writeResourceLocation(entry.value)
                    }
                    buffer.writeVarInt(snapshot.aliases.size)
                    for ((alias, target) in snapshot.aliases) {
                        buffer.writeResourceLocation(alias)
                        buffer.writeResourceLocation(target)
                    }
                }
            }
        }
    }

    override fun prePacketRecord(packet: Packet<*>): Boolean {
        return IGNORED_PACKETS.contains(packet::class.java)
    }

    override fun writePacket(
        packet: Packet<*>,
        protocol: ProtocolInfo<*>,
        timestamp: Long,
        offThread: Boolean
    ): CompletableFuture<Int?> {
        // Flashback replays cannot re-enter configuration under NeoForge: the
        // recorded configuration packets are replayed on every seek and trigger
        // Flashback's reconfiguration path, which skips NeoForge's handshake.
        // The replay server already performs a real configuration phase on
        // login, so only PLAY packets are exported into the Flashback ZIP.
        if (protocol.id() == ConnectionProtocol.CONFIGURATION) {
            return CompletableFuture.completedFuture(null)
        }
        // Flashback's ReplayGamePacketHandler rejects these packets with
        // UnsupportedPacketException (for example minecraft:recipe and
        // minecraft:keep_alive), and Flashback's own recorder never stores them.
        if (FLASHBACK_UNSUPPORTED_PACKETS.contains(packet::class.java)) {
            return CompletableFuture.completedFuture(null)
        }
        val action = when (protocol.id()) {
            ConnectionProtocol.PLAY -> FlashbackAction.GamePacket
            else -> return CompletableFuture.completedFuture(null)
        }

        val replacement = when (packet) {
            is ClientboundLevelChunkWithLightPacket -> return this.writeCachedChunk(packet, protocol)
            is ClientboundMoveEntityPacket -> return this.writeMovement(packet)
            is ClientboundPlayerChatPacket -> {
                val content = packet.unsignedContent ?: Component.literal(packet.body.content)
                ClientboundSystemChatPacket(packet.chatType.decorate(content), false)
            }
            else -> packet
        }

        return this.writeActionAsync(action) { buf ->
            val start = buf.writerIndex()
            encodePacket(replacement, protocol, buf)
            buf.writerIndex() - start
        }
    }

    override fun writePlayer(player: ServerPlayer, packets: Collection<Packet<*>>) {
        this.writeLocalPlayerSpawn(player)
        for (packet in packets) {
            if (this.shouldRecordPlayerPacket(packet)) {
                this.recorder.record(packet)
            }
        }
    }

    override fun writeLocalPlayerSpawn(player: ServerPlayer): Boolean {
        val uuid = player.uuid
        val position = player.position()
        val rotation = player.rotationVector
        val headRot = player.yHeadRot
        val velocity = player.deltaMovement
        val profile = player.gameProfile
        val gamemode = player.gameMode.gameModeForPlayer.id
        this.writeActionAsync(FlashbackAction.CreatePlayer) { buf ->
            buf.writeUUID(uuid)
            buf.writeDouble(position.x)
            buf.writeDouble(position.y)
            buf.writeDouble(position.z)
            buf.writeFloat(rotation.x)
            buf.writeFloat(rotation.y)
            buf.writeFloat(headRot)
            buf.writeVec3(velocity)
            ByteBufCodecs.GAME_PROFILE.encode(buf, profile)
            buf.writeVarInt(gamemode)
        }
        return true
    }

    override fun shouldRecordPlayerPacket(packet: Packet<*>): Boolean {
        return packet !is ClientboundAddEntityPacket
    }

    override fun writeCachedChunk(pos: ChunkPos): Boolean {
        val dimension = this.recorder.level.dimension()
        val chunks = this.recent[dimension] ?: return false
        val posAsLong = pos.toLong()
        if (!chunks.containsKey(posAsLong)) {
            return false
        }
        val index = chunks.get(posAsLong)
        this.writeActionAsync(FlashbackAction.CacheChunk) { buf ->
            buf.writeVarInt(index)
        }
        return true
    }

    override fun writeMarker(marker: ReplayMarker) {
        this.markers++
        this.executor.execute {
            val location = Location.from(marker.position, this.recorder.level.dimension())
            this.writer.addMarker(this.ticks, marker.name, marker.color, location)
        }
    }

    override fun getRawRecordingSize(): Long {
        return this.path.toFile().walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    override fun getOutputPath(): Path {
        return this.path.parent.resolve(this.path.name + ".zip")
    }

    override fun close(duration: Long, save: Boolean): CompletableFuture<Long> {
        val future = CompletableFuture.supplyAsync({
            fun write() {
                this.writer.endChunk(this.ticks)
                this.writeCustomMeta()
                FileUtils.zip(this.path, this.getOutputPath())
            }
            this.closeWithFeedback(save, ::write, this.writer::close)
        }, this.executor)
        this.executor.shutdown()
        return future
    }

    private fun writeCachedChunk(
        packet: ClientboundLevelChunkWithLightPacket,
        protocol: ProtocolInfo<*>
    ): CompletableFuture<Int?> {
        val dimension = this.recorder.level.dimension()
        return this.writeActionAsync(FlashbackAction.CacheChunk) { buf ->
            val identity = ChunkPacketIdentity.of(packet)
            var index = this.chunks.getInt(identity)
            var size = -buf.writerIndex()
            if (index == -1) {
                index = this.chunks.size
                val fileIndex = FlashbackIO.getChunkCacheFileIndex(index)
                this.writer.writeLevelChunk(fileIndex) { chunkBuf ->
                    val start = chunkBuf.writerIndex()
                    encodePacket(packet, protocol, chunkBuf)
                    size += chunkBuf.writerIndex() - start
                }
                this.chunks.put(identity, index)
            }
            val map = this.recent.getOrPut(dimension, ::Long2IntOpenHashMap)
            map.put(ChunkPos.asLong(packet.x, packet.z), index)
            buf.writeVarInt(index)
            size + buf.writerIndex()
        }
    }

    private fun writeActionAsync(action: FlashbackAction) {
        this.executor.execute {
            this.writer.writeAction(action)
        }
    }

    private fun <T> writeActionAsync(
        action: FlashbackAction,
        block: (RegistryFriendlyByteBuf) -> T
    ): CompletableFuture<T?> {
        return CompletableFuture.supplyAsync({
            this.writer.writeAction(action, block)
        }, this.executor).exceptionally { exception ->
            ServerReplay.logger.error("Something went wrong writing action $action", exception)
            null
        }
    }

    @OptIn(ExperimentalSerializationApi::class)
    private fun writeCustomMeta() {
        try {
            val meta = HashMap<String, JsonElement>()
            this.recorder.addMetadata(meta)
            meta["location"] = JsonPrimitive(this.path.pathString)
            val path = this.path.resolve(ReplayWriter.ENTRY_SERVER_REPLAY_META)
            path.outputStream().use {
                Json.encodeToStream(meta, it)
            }
        } catch (exception: Exception) {
            ServerReplay.logger.error("Failed to write Neoplay meta!", exception)
        }
    }

    private fun writeEntityMovement() {
        this.executor.execute {
            if (this.movement.keySet().isNotEmpty()) {
                this.writer.writeAction(FlashbackAction.MoveEntities) { buf ->
                    buf.writeVarInt(this.movement.keySet().size)
                    for ((dimension, deltas) in this.movement.asMap()) {
                        buf.writeResourceKey(dimension)
                        buf.writeVarInt(deltas.size)
                        for (movement in deltas) {
                            movement.write(buf)
                        }
                    }
                    this.movement.clear()
                }
            }
        }
    }

    private fun writeMovement(packet: ClientboundMoveEntityPacket): CompletableFuture<Int?> {
        val level = this.recorder.level
        val entity = packet.getEntity(level) ?: return CompletableFuture.completedFuture(null)
        val id = entity.id
        val position = entity.position()
        val rotation = entity.rotationVector
        val headRot = entity.yHeadRot
        val onGround = entity.onGround()
        this.executor.execute {
            this.movement.put(level.dimension(), EntityMovement(id, position, rotation, headRot, onGround))
        }
        return CompletableFuture.completedFuture(EntityMovement.size())
    }

    companion object {
        // Mirrors the packets that Flashback's ReplayGamePacketHandler throws
        // UnsupportedPacketException for, excluding packets handled specially
        // by Flashback's replay server (custom payloads, bundles, movement and
        // player chat, which Neoplay converts).
        private val FLASHBACK_UNSUPPORTED_PACKETS = setOf(
            ClientboundAwardStatsPacket::class.java,
            ClientboundRecipePacket::class.java,
            ClientboundUpdateRecipesPacket::class.java,
            ClientboundOpenSignEditorPacket::class.java,
            ClientboundContainerClosePacket::class.java,
            ClientboundContainerSetContentPacket::class.java,
            ClientboundHorseScreenOpenPacket::class.java,
            ClientboundContainerSetDataPacket::class.java,
            ClientboundPlayerAbilitiesPacket::class.java,
            ClientboundPlayerCombatEndPacket::class.java,
            ClientboundPlayerCombatEnterPacket::class.java,
            ClientboundPlayerCombatKillPacket::class.java,
            ClientboundSetCameraPacket::class.java,
            ClientboundUpdateAdvancementsPacket::class.java,
            ClientboundSelectAdvancementsTabPacket::class.java,
            ClientboundPlaceGhostRecipePacket::class.java,
            ClientboundCommandsPacket::class.java,
            ClientboundCommandSuggestionsPacket::class.java,
            ClientboundTagQueryPacket::class.java,
            ClientboundOpenBookPacket::class.java,
            ClientboundOpenScreenPacket::class.java,
            ClientboundMerchantOffersPacket::class.java,
            ClientboundBlockChangedAckPacket::class.java,
            ClientboundCustomChatCompletionsPacket::class.java,
            ClientboundChunkBatchStartPacket::class.java,
            ClientboundChunkBatchFinishedPacket::class.java,
            ClientboundDebugSamplePacket::class.java,
            ClientboundKeepAlivePacket::class.java,
            ClientboundPingPacket::class.java,
            ClientboundStoreCookiePacket::class.java,
            ClientboundTransferPacket::class.java,
            ClientboundCustomReportDetailsPacket::class.java,
            ClientboundServerLinksPacket::class.java,
            ClientboundCookieRequestPacket::class.java,
            ClientboundPongResponsePacket::class.java
        )

        private val IGNORED_PACKETS = setOf(
            ClientboundStartConfigurationPacket::class.java,
            ClientboundFinishConfigurationPacket::class.java,
            ClientboundSetChunkCacheCenterPacket::class.java,
            ClientboundSetSimulationDistancePacket::class.java,
            ClientboundSetChunkCacheRadiusPacket::class.java,
            ClientboundDisconnectPacket::class.java,
            ClientboundCooldownPacket::class.java,
            ClientboundTickingStepPacket::class.java,
            ClientboundTickingStatePacket::class.java,
            ClientboundPlayerPositionPacket::class.java,
            ClientboundForgetLevelChunkPacket::class.java,
            ClientboundDeleteChatPacket::class.java
        )

        fun dated(recordings: Path, fileNamePrefix: String = ""): (ReplayRecorder) -> FlashbackWriter {
            val date = fileNamePrefix + DateTimeUtils.getFormattedDate()
            return { FlashbackWriter(it, FileUtils.findNextAvailable(recordings.resolve(date))) }
        }
    }
}
