package com.miofeather.neoplay.writer

import io.netty.buffer.ByteBuf
import com.miofeather.neoplay.ServerReplay
import com.miofeather.neoplay.api.network.RecordablePayload
import com.miofeather.neoplay.mixin.network.IdDispatchCodecAccessor
import com.miofeather.neoplay.recorder.ReplayRecorder
import com.miofeather.neoplay.util.FileUtils
import com.miofeather.neoplay.util.ReplayMarker
import com.miofeather.neoplay.util.flashback.FlashbackMarkerResult
import com.miofeather.neoplay.util.flashback.FlashbackOutputResult
import com.miofeather.neoplay.util.flashback.FlashbackReportCapture
import net.minecraft.ChatFormatting
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.network.ProtocolInfo
import net.minecraft.network.chat.ClickEvent
import net.minecraft.network.chat.Component
import net.minecraft.network.chat.HoverEvent
import net.minecraft.network.codec.StreamCodec
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.PacketType
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket
import net.minecraft.network.protocol.common.CommonPacketTypes
import net.minecraft.server.level.ServerPlayer
import net.minecraft.world.level.ChunkPos
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import kotlin.io.path.fileSize

interface ReplayWriter {
    val recorder: ReplayRecorder
    val path: Path
    val closed: Boolean

    val recoveryPaths: Collection<Path>
        get() = listOf(this.path)

    val markers: Int
        get() = 0

    val cacheChunksOnUnload: Boolean
        get() = false

    val requiresLocalPlayerSpawn: Boolean
        get() = false

    val serverViewable: Boolean
        get() = true

    fun tick() {
    }

    fun prePacketRecord(packet: Packet<*>): Boolean {
        return false
    }

    fun writePacket(
        packet: Packet<*>,
        protocol: ProtocolInfo<*>,
        timestamp: Long,
        offThread: Boolean
    ): CompletableFuture<Int?>

    fun postPacketRecord(packet: Packet<*>) {
    }

    fun writeLocalPlayerSpawn(player: ServerPlayer): Boolean {
        return false
    }

    fun shouldRecordPlayerPacket(packet: Packet<*>): Boolean {
        return true
    }

    fun writePlayer(player: ServerPlayer, packets: Collection<Packet<*>>) {
        this.writeLocalPlayerSpawn(player)
        for (packet in packets) {
            if (this.shouldRecordPlayerPacket(packet)) {
                this.recorder.record(packet)
            }
        }
    }

    fun writeCachedChunk(pos: ChunkPos): Boolean {
        return false
    }

    fun writeMarker(marker: ReplayMarker) {
    }

    fun captureFlashbackReport(reportId: String): FlashbackReportCapture {
        throw UnsupportedOperationException("This writer does not support Flashback report captures")
    }

    fun markFlashbackReport(capture: FlashbackReportCapture): FlashbackMarkerResult {
        throw UnsupportedOperationException("This writer does not support Flashback report markers")
    }

    fun getFlashbackOutput(): CompletableFuture<FlashbackOutputResult> {
        return CompletableFuture.completedFuture(
            FlashbackOutputResult.withoutFlashback(this.recorder.recordingIdentity),
        )
    }

    fun getRawRecordingSize(): Long

    fun getCompressedRecordingSize(): Long {
        return this.getRawRecordingSize()
    }

    fun getOutputPath(): Path

    fun close(duration: Long, save: Boolean): CompletableFuture<Long>

    companion object {
        const val ENTRY_SERVER_REPLAY_META = "server_replay_meta.json"

        val ReplayWriter.name: String
            get() = this.recorder.getName()

        fun ReplayWriter.broadcastToOps(message: Component) {
            if (!ServerReplay.config.notifyAdminsOfStatus) {
                return
            }
            this.recorder.server.execute {
                for (player in this.recorder.server.playerList.players) {
                    if (this.recorder.server.playerList.isOp(player.gameProfile)) {
                        player.sendSystemMessage(message)
                    }
                }
            }
        }

        fun ReplayWriter.broadcastToOpsAndConsole(message: String) {
            this.broadcastToOps(Component.literal(message))
            ServerReplay.logger.info(message)
        }

        fun ReplayWriter.broadcastToOpsAndConsole(message: Component) {
            this.broadcastToOps(message)
            ServerReplay.logger.info(message.string)
        }

        fun encodePacket(packet: Packet<*>, protocol: ProtocolInfo<*>, buf: FriendlyByteBuf) {
            @Suppress("UNCHECKED_CAST")
            val codec = protocol.codec() as StreamCodec<ByteBuf, Packet<*>>

            if (packet is ClientboundCustomPayloadPacket) {
                val payload = packet.payload
                if (payload is RecordablePayload) {
                    @Suppress("UNCHECKED_CAST")
                    codec as IdDispatchCodecAccessor<PacketType<*>>

                    val id = codec.typeToIdMap.getInt(CommonPacketTypes.CLIENTBOUND_CUSTOM_PAYLOAD)
                    buf.writeVarInt(id)
                    buf.writeResourceLocation(payload.type().id)
                    payload.record(buf)
                    return
                }
            }

            codec.encode(buf, packet)
        }

        internal fun ReplayWriter.closeWithFeedback(
            save: Boolean,
            writer: () -> Unit,
            closer: () -> Unit
        ): Long {
            var size = 0L
            try {
                val additional = Component.empty()
                if (save) {
                    this.broadcastToOpsAndConsole("Saving replay ${this.name}. Keep the server running until it finishes.")
                    writer.invoke()
                    val output = this.getOutputPath()
                    size = output.fileSize()

                    val path = Component.literal(output.toString()).withStyle { style ->
                        val base = style.withColor(ChatFormatting.GREEN)
                        if (this.serverViewable) {
                            base.withClickEvent(ClickEvent(
                                ClickEvent.Action.SUGGEST_COMMAND,
                                this.recorder.getViewingCommand()
                            )).withHoverEvent(HoverEvent(
                                HoverEvent.Action.SHOW_TEXT,
                                Component.literal("Click to view the replay")
                            ))
                        } else {
                            base.withHoverEvent(HoverEvent(
                                HoverEvent.Action.SHOW_TEXT,
                                Component.literal("Open Flashback replays with the Flashback client mod")
                            ))
                        }
                    }
                    additional.append(". Saved to ")
                        .append(path)
                        .append(" (${FileUtils.formatSize(size)} compressed)")
                }
                try {
                    closer.invoke()
                    this.broadcastToOpsAndConsole(
                        Component.literal("Closed replay ${this.name}").append(additional)
                    )
                } catch (exception: Exception) {
                    val message = "Could not close the replay writer"
                    this.broadcastToOps(Component.literal(message).append(additional))
                    ServerReplay.logger.error(message, exception)
                }
            } catch (exception: Exception) {
                val message = "Could not write replay ${this.name}"
                this.broadcastToOps(Component.literal(message).withStyle {
                    it.withHoverEvent(HoverEvent(
                        HoverEvent.Action.SHOW_TEXT,
                        Component.literal(exception.stackTraceToString())
                    ))
                })
                ServerReplay.logger.error(message, exception)
                throw exception
            }
            return size
        }
    }
}
