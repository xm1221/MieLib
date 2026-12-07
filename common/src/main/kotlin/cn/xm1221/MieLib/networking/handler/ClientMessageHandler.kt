package cn.xm1221.MieLib.networking.handler

import cn.xm1221.MieLib.client.render.ClientRenderStore
import dev.architectury.networking.NetworkManager.PacketContext
import cn.xm1221.MieLib.config.MielibServerConfig
import cn.xm1221.MieLib.networking.msg.*

fun MielibMessageS2C.applyOnClient(ctx: PacketContext) = ctx.queue {
    when (this) {
        is MsgSyncConfigS2C -> {
            MielibServerConfig.onSyncConfig(serverConfig)
        }
        is MsgRenderAddS2C -> {
            ClientRenderStore.addEntries(entries)
        }
        is MsgRenderRemoveS2C -> {
            ClientRenderStore.removeEntries(ids)
        }
        is MsgRenderFullSyncS2C -> {
            ClientRenderStore.replaceAll(dimension, entries)
        }
        is MsgVistaSceneS2C -> {
            ClientRenderStore.putVista(scene)
        }
        is MsgRemoteWindowSnapshotS2C -> {
            ClientRenderStore.putRemoteSnapshot(snapshot)
        }
    }
}
