package cn.xm1221.MieLib.render

import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.resources.ResourceLocation
import java.util.UUID

/**
 * 单个已登记的自定义渲染条目（限时或永久）。
 *
 * [expireGameTime] `< 0` 表示永久条目；`>= 0` 表示在该游戏刻过期移除。
 */
data class RenderEntry(
    val id: Long,
    val owner: UUID,
    val dimension: ResourceLocation,
    val shape: RenderShape,
    val style: RenderStyle,
    val expireGameTime: Long,
) {
    val isPermanent: Boolean get() = expireGameTime < 0L

    fun isExpired(gameTime: Long): Boolean = !isPermanent && gameTime >= expireGameTime

    @JvmOverloads
    fun toTag(registries: HolderLookup.Provider? = null): CompoundTag = CompoundTag().apply {
        putLong(KEY_ID, this@RenderEntry.id)
        putUUID(KEY_OWNER, owner)
        put(KEY_SHAPE, shape.toTag())
        put(KEY_STYLE, style.toTag(registries))
        putLong(KEY_EXPIRE, expireGameTime)
    }

    fun encode(buf: FriendlyByteBuf) {
        buf.writeVarLong(id)
        buf.writeUUID(owner)
        buf.writeResourceLocation(dimension)
        shape.encode(buf)
        style.encode(buf)
        buf.writeLong(expireGameTime)
    }

    companion object {
        private const val KEY_ID = "id"
        private const val KEY_OWNER = "owner"
        private const val KEY_SHAPE = "shape"
        private const val KEY_STYLE = "style"
        private const val KEY_EXPIRE = "expire"

        @JvmOverloads
        fun fromTag(
            tag: CompoundTag,
            dimension: ResourceLocation,
            registries: HolderLookup.Provider? = null,
        ): RenderEntry = RenderEntry(
            id = tag.getLong(KEY_ID),
            owner = tag.getUUID(KEY_OWNER),
            dimension = dimension,
            shape = RenderShape.fromTag(tag.getCompound(KEY_SHAPE)),
            style = RenderStyle.fromTag(tag.getCompound(KEY_STYLE), registries),
            expireGameTime = tag.getLong(KEY_EXPIRE),
        )

        fun decode(buf: FriendlyByteBuf): RenderEntry = RenderEntry(
            id = buf.readVarLong(),
            owner = buf.readUUID(),
            dimension = buf.readResourceLocation(),
            shape = RenderShape.decode(buf),
            style = RenderStyle.decode(buf),
            expireGameTime = buf.readLong(),
        )
    }
}
