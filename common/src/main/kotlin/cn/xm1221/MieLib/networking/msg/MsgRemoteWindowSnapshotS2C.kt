package cn.xm1221.MieLib.networking.msg

import cn.xm1221.MieLib.render.RemoteWindowSnapshot
import net.minecraft.network.FriendlyByteBuf

data class MsgRemoteWindowSnapshotS2C(val snapshot: RemoteWindowSnapshot) : MielibMessageS2C {
    companion object : MielibMessageCompanion<MsgRemoteWindowSnapshotS2C> {
        override val type = MsgRemoteWindowSnapshotS2C::class.java

        override fun decode(buf: FriendlyByteBuf) = MsgRemoteWindowSnapshotS2C(
            snapshot = RemoteWindowSnapshot.decode(buf),
        )

        override fun MsgRemoteWindowSnapshotS2C.encode(buf: FriendlyByteBuf) {
            snapshot.encode(buf)
        }
    }
}
