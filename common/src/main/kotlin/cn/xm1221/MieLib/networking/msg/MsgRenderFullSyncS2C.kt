package cn.xm1221.MieLib.networking.msg

import cn.xm1221.MieLib.render.RenderEntry
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.resources.ResourceLocation

data class MsgRenderFullSyncS2C(
    val dimension: ResourceLocation,
    val entries: List<RenderEntry>,
) : MielibMessageS2C {
    companion object : MielibMessageCompanion<MsgRenderFullSyncS2C> {
        override val type = MsgRenderFullSyncS2C::class.java

        override fun decode(buf: FriendlyByteBuf): MsgRenderFullSyncS2C {
            val dim = buf.readResourceLocation()
            val count = buf.readVarInt()
            return MsgRenderFullSyncS2C(dim, List(count) { RenderEntry.decode(buf) })
        }

        override fun MsgRenderFullSyncS2C.encode(buf: FriendlyByteBuf) {
            buf.writeResourceLocation(dimension)
            buf.writeVarInt(entries.size)
            for (entry in entries) entry.encode(buf)
        }
    }
}
