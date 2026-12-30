package com.miofeather.neoplay.viewer

import com.miofeather.neoplay.ServerReplay
import net.minecraft.network.protocol.Packet
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket
import net.minecraft.network.protocol.common.custom.CustomPacketPayload

/**
 * Timeless and Classics Zero clears its client-side gun pack index on every
 * network login and only refills it from the server's gun pack sync.
 *
 * Neoplay replaces the connection's player without a real server login, so the
 * TaCZ sync has to be re-sent after each replay login and after returning to
 * the live game. Reflection keeps Neoplay independent from a specific TaCZ build.
 */
internal object TaczPackSync {
    private const val ASSETS_MANAGER = "com.tacz.guns.resource.CommonAssetsManager"
    private const val SYNC_MESSAGE = "com.tacz.guns.network.message.ServerMessageSyncGunPack"

    private val assetsManager: Class<*>? by lazy {
        try {
            Class.forName(ASSETS_MANAGER)
        } catch (_: ClassNotFoundException) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    private val createMessages: java.lang.reflect.Method? by lazy {
        try {
            Class.forName(SYNC_MESSAGE).getMethod("createMessages", Map::class.java)
        } catch (_: ReflectiveOperationException) {
            null
        } catch (_: LinkageError) {
            null
        }
    }

    fun createPackets(): List<Packet<*>> {
        val managerClass = this.assetsManager ?: return emptyList()
        val create = this.createMessages ?: return emptyList()
        return try {
            val manager = managerClass.getMethod("getInstance").invoke(null) ?: return emptyList()
            val cache = managerClass.getMethod("getNetworkCache").invoke(manager) as? Map<*, *>
                ?: return emptyList()
            val messages = create.invoke(null, cache) as? List<*> ?: return emptyList()
            messages.mapNotNull { message ->
                (message as? CustomPacketPayload)?.let { ClientboundCustomPayloadPacket(it) }
            }
        } catch (exception: ReflectiveOperationException) {
            ServerReplay.logger.warn("Failed to prepare TaCZ gun pack sync for replay viewer", exception)
            emptyList()
        } catch (exception: LinkageError) {
            ServerReplay.logger.warn("Failed to prepare TaCZ gun pack sync for replay viewer", exception)
            emptyList()
        }
    }
}
