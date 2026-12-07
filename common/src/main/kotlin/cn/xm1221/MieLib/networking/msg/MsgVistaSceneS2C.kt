package cn.xm1221.MieLib.networking.msg

import cn.xm1221.MieLib.render.VistaScene
import net.minecraft.network.FriendlyByteBuf

data class MsgVistaSceneS2C(val scene: VistaScene) : MielibMessageS2C {
    companion object : MielibMessageCompanion<MsgVistaSceneS2C> {
        override val type = MsgVistaSceneS2C::class.java

        override fun decode(buf: FriendlyByteBuf) = MsgVistaSceneS2C(
            scene = VistaScene.decode(buf),
        )

        override fun MsgVistaSceneS2C.encode(buf: FriendlyByteBuf) {
            scene.encode(buf)
        }
    }
}
