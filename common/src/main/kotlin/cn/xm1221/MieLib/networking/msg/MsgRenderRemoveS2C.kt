package cn.xm1221.MieLib.networking.msg

import net.minecraft.network.FriendlyByteBuf

data class MsgRenderRemoveS2C(val ids: List<Long>) : MielibMessageS2C {
    companion object : MielibMessageCompanion<MsgRenderRemoveS2C> {
        override val type = MsgRenderRemoveS2C::class.java

        override fun decode(buf: FriendlyByteBuf): MsgRenderRemoveS2C {
            val count = buf.readVarInt()
            return MsgRenderRemoveS2C(List(count) { buf.readVarLong() })
        }

        override fun MsgRenderRemoveS2C.encode(buf: FriendlyByteBuf) {
            buf.writeVarInt(ids.size)
            for (id in ids) buf.writeVarLong(id)
        }
    }
}
