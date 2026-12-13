package cn.xm1221.MieLib.networking.msg

import cn.xm1221.MieLib.render.RenderEntry
import net.minecraft.network.FriendlyByteBuf

data class MsgRenderAddS2C(val entries: List<RenderEntry>) : MielibMessageS2C {
    companion object : MielibMessageCompanion<MsgRenderAddS2C> {
        override val type = MsgRenderAddS2C::class.java

        override fun decode(buf: FriendlyByteBuf): MsgRenderAddS2C {
            val count = buf.readVarInt()
            return MsgRenderAddS2C(List(count) { RenderEntry.decode(buf) })
        }

        override fun MsgRenderAddS2C.encode(buf: FriendlyByteBuf) {
            buf.writeVarInt(entries.size)
            for (entry in entries) entry.encode(buf)
        }
    }
}
