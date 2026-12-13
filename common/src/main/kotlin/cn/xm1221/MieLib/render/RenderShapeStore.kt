package cn.xm1221.MieLib.render

import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.saveddata.SavedData
import net.minecraft.world.phys.Vec3
import java.util.UUID

/**
 * 分维度的自定义渲染存储。
 *
 * - [permanent]：永久条目（`expireGameTime < 0`），随 `SavedData` 持久化。
 * - [temporary]：限时条目，仅驻留内存，服务器重启后自动丢弃。
 */
class RenderShapeStore(private val dimension: ResourceLocation) : SavedData() {
    private val permanent = LinkedHashMap<Long, RenderEntry>()
    private val temporary = LinkedHashMap<Long, RenderEntry>()

    fun allEntries(): Sequence<RenderEntry> = permanent.values.asSequence() + temporary.values.asSequence()

    fun permanentCount(): Int = permanent.size

    fun temporaryCount(): Int = temporary.size

    fun get(id: Long): RenderEntry? = permanent[id] ?: temporary[id]

    fun countPermanentByOwner(owner: UUID): Int = permanent.values.count { it.owner == owner }

    /**
     * 添加条目；若为限时条目且超出该玩家的上限，按最旧优先淘汰并返还被淘汰的 ID 列表。
     */
    fun add(entry: RenderEntry, maxTempPerPlayer: Int): List<Long> {
        if (entry.isPermanent) {
            permanent[entry.id] = entry
            setDirty()
            return emptyList()
        }
        temporary[entry.id] = entry
        val limit = maxTempPerPlayer.coerceAtLeast(1)
        val evicted = ArrayList<Long>()
        val iter = temporary.values.iterator()
        var ownerCount = temporary.values.count { it.owner == entry.owner }
        while (ownerCount > limit && iter.hasNext()) {
            val candidate = iter.next()
            if (candidate.owner == entry.owner && candidate.id != entry.id) {
                iter.remove()
                evicted.add(candidate.id)
                ownerCount--
            }
        }
        return evicted
    }

    fun removeById(id: Long, ownerFilter: UUID? = null): RenderEntry? {
        val perm = permanent[id]
        if (perm != null) {
            if (ownerFilter != null && perm.owner != ownerFilter) return null
            permanent.remove(id)
            setDirty()
            return perm
        }
        val temp = temporary[id]
        if (temp != null) {
            if (ownerFilter != null && temp.owner != ownerFilter) return null
            temporary.remove(id)
            return temp
        }
        return null
    }

    fun removeAllByOwner(owner: UUID): List<Long> {
        val removed = ArrayList<Long>()
        var dirty = false
        val pIter = permanent.values.iterator()
        while (pIter.hasNext()) {
            val e = pIter.next()
            if (e.owner == owner) {
                pIter.remove()
                removed.add(e.id)
                dirty = true
            }
        }
        val tIter = temporary.values.iterator()
        while (tIter.hasNext()) {
            val e = tIter.next()
            if (e.owner == owner) {
                tIter.remove()
                removed.add(e.id)
            }
        }
        if (dirty) setDirty()
        return removed
    }

    fun removeInRadius(center: Vec3, radius: Double): List<Long> {
        val rSq = radius * radius
        val removed = ArrayList<Long>()
        var dirty = false
        val pIter = permanent.values.iterator()
        while (pIter.hasNext()) {
            val e = pIter.next()
            if (e.shape.anchorPos().distanceToSqr(center) <= rSq) {
                pIter.remove()
                removed.add(e.id)
                dirty = true
            }
        }
        val tIter = temporary.values.iterator()
        while (tIter.hasNext()) {
            val e = tIter.next()
            if (e.shape.anchorPos().distanceToSqr(center) <= rSq) {
                tIter.remove()
                removed.add(e.id)
            }
        }
        if (dirty) setDirty()
        return removed
    }

    fun expire(gameTime: Long): List<Long> {
        if (temporary.isEmpty()) return emptyList()
        val removed = ArrayList<Long>()
        val iter = temporary.values.iterator()
        while (iter.hasNext()) {
            val e = iter.next()
            if (e.isExpired(gameTime)) {
                iter.remove()
                removed.add(e.id)
            }
        }
        return removed
    }

    override fun save(tag: CompoundTag, registries: HolderLookup.Provider): CompoundTag {
        val list = ListTag()
        for (entry in permanent.values) {
            list.add(entry.toTag(registries))
        }
        tag.put(KEY_ENTRIES, list)
        return tag
    }

    companion object {
        private const val DATA_NAME = "mielib_render_shapes"
        private const val KEY_ENTRIES = "entries"

        fun get(level: ServerLevel): RenderShapeStore {
            val dim = level.dimension().location()
            val factory = Factory(
                { RenderShapeStore(dim) },
                { tag, registries -> load(tag, dim, registries) },
                null,
            )
            return level.dataStorage.computeIfAbsent(factory, DATA_NAME)
        }

        private fun load(
            tag: CompoundTag,
            dimension: ResourceLocation,
            registries: HolderLookup.Provider,
        ): RenderShapeStore =
            RenderShapeStore(dimension).apply {
                val list = tag.getList(KEY_ENTRIES, Tag.TAG_COMPOUND.toInt())
                for (i in 0 until list.size) {
                    val entry = RenderEntry.fromTag(list.getCompound(i), dimension, registries)
                    permanent[entry.id] = entry
                }
            }
    }
}
