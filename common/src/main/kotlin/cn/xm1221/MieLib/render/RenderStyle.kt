package cn.xm1221.MieLib.render

import at.petrak.hexcasting.api.pigment.FrozenPigment
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.NbtUtils
import net.minecraft.nbt.Tag
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.world.phys.Vec3
import java.util.UUID

/**
 * 自定义渲染的样式配置。
 *
 * - [rgb] 为 null 时，客户端使用 [pigment] 随时间动态取色；非 null 时按 0..1 固定 RGB 染色。
 * - [glow] > 0 时启用全亮加法混合与外晕；<= 0 时使用普通半透明渲染。
 * - [viewers] 为 null 时所有人可见；非 null 时仅列表内的玩家可见。
 */
data class RenderStyle(
    val rgb: Vec3? = null,
    val alpha: Float = 1.0f,
    val width: Float = 0.06f,
    val glow: Float = 1.0f,
    val viewers: Set<UUID>? = null,
    val pigment: FrozenPigment = FrozenPigment.DEFAULT.get(),
) {
    fun isVisibleTo(playerUuid: UUID): Boolean = viewers == null || playerUuid in viewers

    fun toTag(): CompoundTag {
        val tag = CompoundTag()
        if (rgb != null) {
            tag.putDouble(KEY_R, rgb.x)
            tag.putDouble(KEY_G, rgb.y)
            tag.putDouble(KEY_B, rgb.z)
        }
        tag.putFloat(KEY_ALPHA, alpha)
        tag.putFloat(KEY_WIDTH, width)
        tag.putFloat(KEY_GLOW, glow)
        if (viewers != null) {
            val list = ListTag()
            for (uuid in viewers) {
                list.add(NbtUtils.createUUID(uuid))
            }
            tag.put(KEY_VIEWERS, list)
        }
        tag.put(KEY_PIGMENT, pigment.serializeToNBT())
        return tag
    }

    fun encode(buf: FriendlyByteBuf) {
        if (rgb != null) {
            buf.writeBoolean(true)
            buf.writeDouble(rgb.x)
            buf.writeDouble(rgb.y)
            buf.writeDouble(rgb.z)
        } else {
            buf.writeBoolean(false)
        }
        buf.writeFloat(alpha)
        buf.writeFloat(width)
        buf.writeFloat(glow)
        buf.writeNbt(pigment.serializeToNBT())
    }

    companion object {
        private const val KEY_R = "r"
        private const val KEY_G = "g"
        private const val KEY_B = "b"
        private const val KEY_ALPHA = "alpha"
        private const val KEY_WIDTH = "width"
        private const val KEY_GLOW = "glow"
        private const val KEY_VIEWERS = "viewers"
        private const val KEY_PIGMENT = "pigment"

        fun fromTag(tag: CompoundTag): RenderStyle {
            val rgb = if (tag.contains(KEY_R) && tag.contains(KEY_G) && tag.contains(KEY_B)) {
                Vec3(tag.getDouble(KEY_R), tag.getDouble(KEY_G), tag.getDouble(KEY_B))
            } else {
                null
            }
            val alpha = if (tag.contains(KEY_ALPHA)) tag.getFloat(KEY_ALPHA) else 1.0f
            val width = if (tag.contains(KEY_WIDTH)) tag.getFloat(KEY_WIDTH) else 0.06f
            val glow = if (tag.contains(KEY_GLOW)) tag.getFloat(KEY_GLOW) else 1.0f
            val viewers = if (tag.contains(KEY_VIEWERS, Tag.TAG_LIST.toInt())) {
                val list = tag.getList(KEY_VIEWERS, Tag.TAG_INT_ARRAY.toInt())
                buildSet<UUID>(list.size) {
                    for (i in 0 until list.size) {
                        add(NbtUtils.loadUUID(list[i]))
                    }
                }
            } else {
                null
            }
            val pigment = if (tag.contains(KEY_PIGMENT, Tag.TAG_COMPOUND.toInt())) {
                FrozenPigment.fromNBT(tag.getCompound(KEY_PIGMENT))
            } else {
                FrozenPigment.DEFAULT.get()
            }
            return RenderStyle(
                rgb = rgb,
                alpha = alpha,
                width = width,
                glow = glow,
                viewers = viewers,
                pigment = pigment,
            )
        }

        fun decode(buf: FriendlyByteBuf): RenderStyle {
            val rgb = if (buf.readBoolean()) {
                Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble())
            } else {
                null
            }
            val alpha = buf.readFloat()
            val width = buf.readFloat()
            val glow = buf.readFloat()
            val pigmentTag = buf.readNbt()
            val pigment = if (pigmentTag != null) FrozenPigment.fromNBT(pigmentTag) else FrozenPigment.DEFAULT.get()
            return RenderStyle(
                rgb = rgb,
                alpha = alpha,
                width = width,
                glow = glow,
                viewers = null,
                pigment = pigment,
            )
        }
    }
}
