package com.miofeather.neoplay.util.flashback

import net.minecraft.resources.ResourceLocation

enum class FlashbackAction(path: String, namespace: String = "flashback") {
    CacheChunk("action/level_chunk_cached"),
    ConfigurationPacket("action/configuration_packet"),
    CreatePlayer("action/create_local_player"),
    GamePacket("action/game_packet"),
    MoveEntities("action/move_entities"),
    NextTick("action/next_tick"),
    VoiceChat("action/simple_voice_chat_sound_optional"),
    NeoForgeRegistrySnapshot("action/neoforge_registry_snapshot_v1_optional", "flashback_neoforge_fixed");

    val id: ResourceLocation = ResourceLocation.fromNamespaceAndPath(namespace, path)

    companion object {
        private val idToAction = entries.associateBy { it.id }

        fun from(id: ResourceLocation): FlashbackAction? {
            return this.idToAction[id]
        }
    }
}
