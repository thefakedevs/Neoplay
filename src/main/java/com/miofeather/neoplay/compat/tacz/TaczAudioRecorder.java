package com.miofeather.neoplay.compat.tacz;

import com.miofeather.neoplay.ServerReplay;
import com.miofeather.neoplay.chunk.ChunkRecorder;
import com.miofeather.neoplay.chunk.ChunkRecorders;
import com.miofeather.neoplay.player.PlayerRecorder;
import com.miofeather.neoplay.player.PlayerRecorders;
import java.util.concurrent.atomic.AtomicBoolean;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ChunkPos;

/** Records the canonical TaCZ sound event without changing live packet recipients. */
public final class TaczAudioRecorder {
    private static final AtomicBoolean WARNED = new AtomicBoolean();

    private TaczAudioRecorder() {
    }

    public static void record(
            LivingEntity sourceEntity,
            int distance,
            ResourceLocation gunId,
            ResourceLocation gunDisplayId,
            String soundName,
            float volume,
            float pitch) {
        try {
            CustomPacketPayload message = newMessage(
                    sourceEntity.getId(), gunId, gunDisplayId, soundName, volume, pitch, distance);
            recordSelfPlayer(sourceEntity, message);
            recordContainingChunks(sourceEntity, message);
        } catch (ReflectiveOperationException exception) {
            if (WARNED.compareAndSet(false, true)) {
                ServerReplay.logger.warn("Failed to capture TaCZ sound {} for {}", soundName, gunId, exception);
            }
        }
    }

    private static CustomPacketPayload newMessage(
            int entityId,
            ResourceLocation gunId,
            ResourceLocation gunDisplayId,
            String soundName,
            float volume,
            float pitch,
            int distance) throws ReflectiveOperationException {
        Class<?> messageClass = Class.forName("com.tacz.guns.network.message.ServerMessageSound");
        return (CustomPacketPayload) messageClass.getConstructor(
                int.class,
                ResourceLocation.class,
                ResourceLocation.class,
                String.class,
                float.class,
                float.class,
                int.class)
                .newInstance(entityId, gunId, gunDisplayId, soundName, volume, pitch, distance);
    }

    private static void recordSelfPlayer(LivingEntity sourceEntity, CustomPacketPayload message) {
        for (PlayerRecorder recorder : PlayerRecorders.recorders()) {
            ServerPlayer recordedPlayer = recorder.getRecordedPlayer();
            if (recordedPlayer != null && recordedPlayer.getId() == sourceEntity.getId()) {
                // The vanilla TaCZ filter excludes the shooter, so this is the only copy.
                recorder.record(new ClientboundCustomPayloadPacket(message));
            }
        }
    }

    private static void recordContainingChunks(LivingEntity sourceEntity, CustomPacketPayload message) {
        if (!(sourceEntity.level() instanceof ServerLevel level)) {
            return;
        }
        ChunkPos chunkPos = new ChunkPos(sourceEntity.blockPosition());
        for (ChunkRecorder recorder : ChunkRecorders.containing(level.dimension(), chunkPos)) {
            recorder.record(new ClientboundCustomPayloadPacket(message));
        }
    }
}
