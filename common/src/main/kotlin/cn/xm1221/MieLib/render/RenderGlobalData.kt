package cn.xm1221.MieLib.render

import net.minecraft.core.HolderLookup
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.server.MinecraftServer
import net.minecraft.world.level.saveddata.SavedData
import java.util.UUID

/**
 * 存储在主世界的全局自定义渲染元数据（全局递增 ID + 持久化的全息景快照）。
 */
class RenderGlobalData : SavedData() {
    var nextEntryId: Long = 1L
        private set
    var nextVistaId: Long = 1L
        private set
    private val vistas = LinkedHashMap<Long, VistaScene>()

    fun allocateEntryId(): Long {
        val id = nextEntryId++
        setDirty()
        return id
    }

    fun allocateVistaId(): Long {
        val id = nextVistaId++
        setDirty()
        return id
    }

    fun getVista(id: Long): VistaScene? = vistas[id]

    fun putVista(scene: VistaScene) {
        vistas[scene.id] = scene
        setDirty()
    }

    fun removeVista(id: Long): VistaScene? {
        val removed = vistas.remove(id)
        if (removed != null) setDirty()
        return removed
    }

    fun countVistasByOwner(owner: UUID): Int = vistas.values.count { it.owner == owner }

    fun totalVistas(): Int = vistas.size

    fun allVistas(): Collection<VistaScene> = vistas.values

    override fun save(tag: CompoundTag, registries: HolderLookup.Provider): CompoundTag {
        tag.putLong(KEY_NEXT_ENTRY_ID, nextEntryId)
        tag.putLong(KEY_NEXT_VISTA_ID, nextVistaId)
        val vistaList = ListTag()
        for (scene in vistas.values) {
            vistaList.add(scene.toTag())
        }
        tag.put(KEY_VISTAS, vistaList)
        return tag
    }

    companion object {
        private const val DATA_NAME = "mielib_render_global"
        private const val KEY_NEXT_ENTRY_ID = "nextEntryId"
        private const val KEY_NEXT_VISTA_ID = "nextVistaId"
        private const val KEY_VISTAS = "vistas"

        private val FACTORY = Factory(::RenderGlobalData, ::load, null)

        fun get(server: MinecraftServer): RenderGlobalData =
            server.overworld().dataStorage.computeIfAbsent(FACTORY, DATA_NAME)

        private fun load(tag: CompoundTag, registries: HolderLookup.Provider): RenderGlobalData =
            RenderGlobalData().apply {
                nextEntryId = tag.getLong(KEY_NEXT_ENTRY_ID).coerceAtLeast(1L)
                nextVistaId = tag.getLong(KEY_NEXT_VISTA_ID).coerceAtLeast(1L)
                val vistaList = tag.getList(KEY_VISTAS, Tag.TAG_COMPOUND.toInt())
                for (i in 0 until vistaList.size) {
                    val scene = VistaScene.fromTag(vistaList.getCompound(i))
                    vistas[scene.id] = scene
                }
            }
    }
}
