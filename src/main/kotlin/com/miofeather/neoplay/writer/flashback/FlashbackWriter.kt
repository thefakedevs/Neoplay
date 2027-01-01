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
import com.miofeather.neoplay.util.flashback.FlashbackMarkerResult
import com.miofeather.neoplay.util.flashback.FlashbackOutputResult
import com.miofeather.neoplay.util.flashback.FlashbackOutputStatus
import com.miofeather.neoplay.util.flashback.FlashbackReportCapture
import com.miofeather.neoplay.util.flashback.validateFlashbackReportId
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
import com.mojang.datafixers.util.Pair
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.network.protocol.game.ClientboundAnimatePacket
import net.minecraft.network.protocol.game.ClientboundAwardStatsPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.network.protocol.game.GameProtocols
import net.minecraft.network.protocol.game.ClientboundSetCarriedItemPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket
import net.minecraft.network.protocol.game.ClientboundSetExperiencePacket
import net.minecraft.network.protocol.game.ClientboundSetHealthPacket
import net.minecraft.network.syncher.SynchedEntityData
import net.minecraft.world.InteractionHand
import net.minecraft.world.entity.EquipmentSlot
import net.minecraft.world.item.ItemStack
import java.lang.reflect.Field
import java.util.EnumMap
import java.util.Objects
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
import net.minecraft.network.protocol.game.ClientboundLoginPacket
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
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import kotlin.io.path.fileSize
import kotlin.io.path.isRegularFile
import kotlin.io.path.name
import kotlin.io.path.outputStream
import kotlin.io.path.pathString

class FlashbackWriter private constructor(
    override val recorder: ReplayRecorder,
    override val path: Path,
    private val recordingId: UUID,
    private val executor: ExecutorService,
    private val writer: FlashbackChunkedWriter,
    private val registrySnapshotWriter: ((RegistryFriendlyByteBuf) -> Unit)?,
    private val feedbackEnabled: Boolean,
    private val serverThread: () -> Boolean,
    private val dimensionSupplier: () -> ResourceKey<Level>,
): ReplayWriter {
    constructor(recorder: ReplayRecorder, path: Path) : this(
        recorder,
        path,
        recorder.recordingIdentity,
        Executors.newSingleThreadExecutor(),
        FlashbackChunkedWriter(path, recorder.server.registryAccess()),
        null,
        true,
        { recorder.server.isSameThread },
        { recorder.level.dimension() },
    )

    internal constructor(
        recorder: ReplayRecorder,
        path: Path,
        recordingId: UUID,
        executor: ExecutorService,
        writer: FlashbackChunkedWriter,
        serverThread: () -> Boolean,
        dimensionSupplier: () -> ResourceKey<Level>,
        registrySnapshotWriter: (RegistryFriendlyByteBuf) -> Unit,
    ) : this(
        recorder,
        path,
        recordingId,
        executor,
        writer,
        registrySnapshotWriter,
        false,
        serverThread,
        dimensionSupplier,
    )

    private val registrySnapshots = if (this.registrySnapshotWriter == null) {
        RegistryManager.takeSnapshot(RegistryManager.SnapshotType.SYNC_TO_CLIENT)
    } else {
        null
    }

    private val movement = HashMultimap.create<ResourceKey<Level>, EntityMovement>()
    private val chunks = Object2IntOpenHashMap<ChunkPacketIdentity>()
    private val recent = Object2ObjectOpenHashMap<ResourceKey<Level>, Long2IntOpenHashMap>()

    // The recorded player's first-person state. Servers do not send the owning client its own
    // hotbar, experience or swing updates, but Flashback's first-person spectate mode
    // (ReplayServer -> ReplayPlayer) reads exactly those packets from the recorded player entity.
    // Flashback's own client recorder synthesizes them in Recorder.writeLocalData; we do the
    // ServerPlayer equivalent here without consuming any server-side dirty state.
    private val playProtocol: ProtocolInfo<*> by lazy {
        GameProtocols.CLIENTBOUND_TEMPLATE.bind(
            RegistryFriendlyByteBuf.decorator(recorder.server.registryAccess())
        )
    }
    private val entityDataItemsField: Field = run {
        val fields = SynchedEntityData::class.java.declaredFields
        val field = fields.firstOrNull { it.name == "itemsById" }
            ?: fields.first { it.type.isArray && it.type.componentType.simpleName.contains("DataItem") }
        field.apply { isAccessible = true }
    }
    private val lastInventorySlots = arrayOfNulls<ItemStack>(36)
    private var lastSelectedSlot = -1
    private var lastEquipment: EnumMap<EquipmentSlot, ItemStack>? = null
    private var lastEntityData: Array<SynchedEntityData.DataValue<*>?>? = null
    private var lastExperienceProgress = -1.0f
    private var lastTotalExperience = -1
    private var lastExperienceLevel = -1
    private var lastFoodLevel = -1
    private var lastSaturationLevel = -1.0f
    private var lastHealth = -1.0f
    private var lastSwinging = false
    private var lastSwingTime = 0
    private var lastPlayer: ServerPlayer? = null
    private var lastPlayerId = -1

    private var dimension: ResourceKey<Level>? = null
    @Volatile
    private var writingSnapshot = false

    private var ticks = 1
    private var last = 0
    private var closeStarted = false

    private val reportCaptures = HashMap<String, FlashbackReportCapture>()
    private val confirmedReports = HashSet<String>()
    private val flashbackOutput = CompletableFuture<FlashbackOutputResult>()

    @Volatile
    private var closeFailure: Throwable? = null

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
        this.dimension = this.dimensionSupplier.invoke()
        if (previous != null && previous != this.dimension) {
            this.resetLocalPlayerCache()
        }

        this.writeLocalPlayerData()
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
        this.writingSnapshot = true
        try {
            this.recorder.takeSnapshot()
        } finally {
            this.writingSnapshot = false
        }
        // Rejoin recreates the replay player. Full state must follow that spawn and
        // precede endSnapshot, otherwise a direct seek restores default inventory data.
        this.writeLocalPlayerData(forceFull = true)
        this.executor.execute {
            this.writer.endSnapshot()
        }
    }

    private fun startSnapshot() {
        this.writer.startSnapshot()
        // Flashback NeoForge Fixed applies this optional action before decoding packets
        // with numeric registry IDs, including when seeking to a later chunk.
        this.writer.writeAction(FlashbackAction.NeoForgeRegistrySnapshot) { buffer ->
            val customWriter = this.registrySnapshotWriter
            if (customWriter != null) {
                customWriter.invoke(buffer)
                return@writeAction
            }
            val snapshots = checkNotNull(this.registrySnapshots)
            buffer.writeVarInt(snapshots.size)
            for ((registry, snapshot) in snapshots) {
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

        val result = this.writeActionAsync(action) { buf ->
            val start = buf.writerIndex()
            encodePacket(replacement, protocol, buf)
            buf.writerIndex() - start
        }
        if (this.writingSnapshot && packet is ClientboundLoginPacket) {
            // Flashback's own Recorder writes CreateLocalPlayer immediately after
            // every snapshot login. Without it, clearLevel removes the fake player
            // and the following full-state packets have no entity to update.
            this.recorder.getRecordedPlayer()?.let { player ->
                this.writeLocalPlayerSpawn(player)
            }
        }
        return result
    }

    override fun writePlayer(player: ServerPlayer, packets: Collection<Packet<*>>) {
        this.writeLocalPlayerSpawn(player)
        for (packet in packets) {
            if (this.shouldRecordPlayerPacket(packet)) {
                this.recorder.record(packet)
            }
        }
        this.writeLocalPlayerData(forceFull = true)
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
        val dimension = this.dimensionSupplier.invoke()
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
        val tick = this.currentTick()
        val location = Location.from(marker.position, this.dimensionSupplier.invoke())
        this.executor.execute {
            this.writer.addMarker(tick, marker.name, marker.color, location)
        }
    }

    override fun captureFlashbackReport(reportId: String): FlashbackReportCapture {
        check(this.serverThread.invoke()) { "Flashback report capture must run on the server thread" }
        check(!this.closed) { "Cannot capture a report after the Flashback writer starts closing" }
        validateFlashbackReportId(reportId)
        this.reportCaptures[reportId]?.let { return it }

        val capture = FlashbackReportCapture(this.recordingId, reportId, this.currentTick().toLong())
        this.reportCaptures[reportId] = capture
        return capture
    }

    override fun markFlashbackReport(capture: FlashbackReportCapture): FlashbackMarkerResult {
        check(this.serverThread.invoke()) { "Flashback report marking must run on the server thread" }
        require(capture.recordingId == this.recordingId) { "The report capture belongs to a different recording" }
        require(this.reportCaptures[capture.reportId] == capture) {
            "The report ID was not captured with these exact values"
        }
        if (capture.reportId in this.confirmedReports) {
            return FlashbackMarkerResult.ALREADY_MARKED
        }
        if (this.closed) {
            return FlashbackMarkerResult.SOURCE_CLOSED
        }

        this.confirmedReports += capture.reportId
        this.markers++
        val tick = Math.toIntExact(capture.tick)
        this.executor.execute {
            // The single writer executor preserves confirmation order. Flashback has one marker
            // per position, so the last confirmed report at a shared tick wins in the full ZIP.
            this.writer.addMarker(tick, capture.reportId, 0xFF0000, null)
        }
        return FlashbackMarkerResult.MARKED
    }

    override fun getFlashbackOutput(): CompletableFuture<FlashbackOutputResult> {
        return this.flashbackOutput
    }

    override fun getRawRecordingSize(): Long {
        return this.path.toFile().walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    override fun getOutputPath(): Path {
        return this.path.parent.resolve(this.path.name + ".zip")
    }

    override fun close(duration: Long, save: Boolean): CompletableFuture<Long> {
        if (this.closeStarted) {
            return CompletableFuture.failedFuture(IllegalStateException("Flashback writer is already closing"))
        }
        this.closeStarted = true
        val future = try {
            CompletableFuture.supplyAsync({
                var writeCompleted = false
                var closeAttempted = false
                try {
                    fun write() {
                        this.writer.endChunk(this.ticks)
                        this.writeCustomMeta()
                        FileUtils.zip(this.path, this.getOutputPath())
                        writeCompleted = true
                    }
                    fun close() {
                        closeAttempted = true
                        try {
                            this.writer.close()
                        } catch (throwable: Throwable) {
                            this.closeFailure = throwable
                            throw throwable
                        }
                    }
                    val size = if (this.feedbackEnabled) {
                        this.closeWithFeedback(save, ::write, ::close)
                    } else {
                        this.closeDirect(save, ::write, ::close)
                    }
                    this.flashbackOutput.complete(
                        inspectFlashbackOutput(
                            this.recordingId,
                            save,
                            this.closeFailure,
                            this.getOutputPath(),
                            writeCompleted,
                            closeAttempted,
                        ),
                    )
                    size
                } catch (throwable: Throwable) {
                    this.flashbackOutput.complete(
                        inspectFlashbackOutput(
                            this.recordingId,
                            save,
                            throwable,
                            this.getOutputPath(),
                            writeCompleted,
                            closeAttempted,
                        ),
                    )
                    throw throwable
                }
            }, this.executor)
        } catch (throwable: Throwable) {
            this.flashbackOutput.complete(
                inspectFlashbackOutput(this.recordingId, save, throwable, this.getOutputPath()),
            )
            throw throwable
        }
        this.executor.shutdown()
        return future
    }

    private fun currentTick(): Int {
        // ticks is the number of NextTick actions, including the service initial NextTick.
        // Therefore the latest zero-based frame is ticks - 1, not ticks.
        return this.ticks - 1
    }

    private fun closeDirect(save: Boolean, write: () -> Unit, close: () -> Unit): Long {
        var size = 0L
        if (save) {
            write.invoke()
            size = this.getOutputPath().fileSize()
        }
        close.invoke()
        return size
    }

    private fun writeCachedChunk(
        packet: ClientboundLevelChunkWithLightPacket,
        protocol: ProtocolInfo<*>
    ): CompletableFuture<Int?> {
        val dimension = this.dimensionSupplier.invoke()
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

    private fun writeLocalPlayerData(forceFull: Boolean = false) {
        val player = this.recorder.getRecordedPlayer()
        if (player == null) {
            this.resetLocalPlayerCache()
            return
        }
        if (forceFull || this.lastPlayer !== player || this.lastPlayerId != player.id) {
            this.resetLocalPlayerCache()
        }
        this.lastPlayer = player
        this.lastPlayerId = player.id
        val packets = ArrayList<Packet<*>>()

        if (player.experienceProgress != this.lastExperienceProgress ||
            player.totalExperience != this.lastTotalExperience ||
            player.experienceLevel != this.lastExperienceLevel
        ) {
            this.lastExperienceProgress = player.experienceProgress
            this.lastTotalExperience = player.totalExperience
            this.lastExperienceLevel = player.experienceLevel
            packets.add(
                ClientboundSetExperiencePacket(
                    player.experienceProgress,
                    player.totalExperience,
                    player.experienceLevel,
                )
            )
        }
        val foodData = player.foodData
        if (player.health != this.lastHealth ||
            foodData.foodLevel != this.lastFoodLevel || foodData.saturationLevel != this.lastSaturationLevel
        ) {
            this.lastHealth = player.health
            this.lastFoodLevel = foodData.foodLevel
            this.lastSaturationLevel = foodData.saturationLevel
            packets.add(ClientboundSetHealthPacket(player.health, foodData.foodLevel, foodData.saturationLevel))
        }
        val selectedSlot = player.inventory.selected
        if (selectedSlot != this.lastSelectedSlot) {
            this.lastSelectedSlot = selectedSlot
            packets.add(ClientboundSetCarriedItemPacket(selectedSlot))
        }

        @Suppress("UNCHECKED_CAST")
        val items = this.entityDataItemsField.get(player.entityData) as Array<SynchedEntityData.DataItem<*>?>
        val previousData = this.lastEntityData
        val currentData = arrayOfNulls<SynchedEntityData.DataValue<*>>(items.size)
        val changedData = ArrayList<SynchedEntityData.DataValue<*>>()
        for (index in items.indices) {
            val item = items[index] ?: continue
            val value = item.value()
            currentData[index] = value
            if (previousData == null || index >= previousData.size || !Objects.equals(previousData[index], value)) {
                changedData.add(value)
            }
        }
        this.lastEntityData = currentData

        val previousEquipment = this.lastEquipment
        val currentEquipment = EnumMap<EquipmentSlot, ItemStack>(EquipmentSlot::class.java)
        val changedSlots = ArrayList<Pair<EquipmentSlot, ItemStack>>()
        for (slot in EquipmentSlot.values()) {
            val stack = player.getItemBySlot(slot)
            currentEquipment[slot] = stack.copy()
            if (previousEquipment == null || !previousEquipment.containsKey(slot) ||
                !ItemStack.matches(previousEquipment.getValue(slot), stack)
            ) {
                changedSlots.add(Pair.of(slot, stack.copy()))
            }
        }
        this.lastEquipment = currentEquipment

        for (slot in 0 until 36) {
            val stack = player.inventory.getItem(slot)
            val previous = this.lastInventorySlots[slot]
            if (previous == null || !ItemStack.matches(previous, stack)) {
                this.lastInventorySlots[slot] = stack.copy()
                packets.add(
                    ClientboundContainerSetSlotPacket(
                        ClientboundContainerSetSlotPacket.PLAYER_INVENTORY, 0, slot, stack.copy()
                    )
                )
            }
        }

        // Mod callbacks must see the new stack before equipment/entity data.
        if (changedSlots.isNotEmpty()) {
            packets.add(ClientboundSetEquipmentPacket(player.id, changedSlots))
        }
        if (changedData.isNotEmpty()) {
            packets.add(ClientboundSetEntityDataPacket(player.id, changedData))
        }

        if (!forceFull && player.swinging && (!this.lastSwinging || this.lastSwingTime > player.swingTime)) {
            val animation = if (player.swingingArm == InteractionHand.MAIN_HAND) {
                ClientboundAnimatePacket.SWING_MAIN_HAND
            } else {
                ClientboundAnimatePacket.SWING_OFF_HAND
            }
            packets.add(ClientboundAnimatePacket(player, animation))
        }
        this.lastSwingTime = player.swingTime
        this.lastSwinging = player.swinging
        packets.add(ClientboundSetEntityMotionPacket(player.id, player.deltaMovement))

        for (packet in packets) {
            this.writeSyntheticGamePacket(packet)
        }
    }

    private fun resetLocalPlayerCache() {
        this.lastInventorySlots.fill(null)
        this.lastSelectedSlot = -1
        this.lastEquipment = null
        this.lastEntityData = null
        this.lastExperienceProgress = -1.0f
        this.lastTotalExperience = -1
        this.lastExperienceLevel = -1
        this.lastFoodLevel = -1
        this.lastSaturationLevel = -1.0f
        this.lastHealth = -1.0f
        this.lastSwinging = false
        this.lastSwingTime = 0
        this.lastPlayer = null
        this.lastPlayerId = -1
    }

    private fun writeSyntheticGamePacket(packet: Packet<*>) {
        this.writeActionAsync(FlashbackAction.GamePacket) { buf ->
            val start = buf.writerIndex()
            encodePacket(packet, this.playProtocol, buf)
            buf.writerIndex() - start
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

internal fun inspectFlashbackOutput(
    recordingId: UUID,
    save: Boolean,
    failure: Throwable?,
    output: Path,
    writeCompleted: Boolean = false,
    closeAttempted: Boolean = false,
): FlashbackOutputResult {
    if (failure != null && (closeAttempted || !writeCompleted)) {
        val detail = failure.message?.take(512) ?: failure.javaClass.simpleName
        return FlashbackOutputResult(
            recordingId,
            FlashbackOutputStatus.FAILED,
            message = "Flashback save/close failed: $detail",
        )
    }
    if (!save) {
        return FlashbackOutputResult(
            recordingId,
            FlashbackOutputStatus.CANCELLED,
            message = "Saving was cancelled with stop(false)",
        )
    }
    if (!output.isRegularFile() && (failure == null || writeCompleted)) {
        return FlashbackOutputResult(
            recordingId,
            FlashbackOutputStatus.MISSING,
            message = "Flashback output does not exist after close",
        )
    }
    if (failure != null) {
        val detail = failure.message?.take(512) ?: failure.javaClass.simpleName
        return FlashbackOutputResult(
            recordingId,
            FlashbackOutputStatus.FAILED,
            message = "Flashback save/close failed: $detail",
        )
    }
    val size = Files.size(output)
    if (size <= 0L) {
        return FlashbackOutputResult(
            recordingId,
            FlashbackOutputStatus.EMPTY,
            message = "Flashback output is empty after close",
        )
    }
    return FlashbackOutputResult(
        recordingId,
        FlashbackOutputStatus.SAVED,
        path = output,
        sizeBytes = size,
    )
}
