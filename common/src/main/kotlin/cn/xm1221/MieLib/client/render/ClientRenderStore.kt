package cn.xm1221.MieLib.client.render

import cn.xm1221.MieLib.render.RemoteWindowSnapshot
import cn.xm1221.MieLib.render.RenderEntry
import cn.xm1221.MieLib.render.VistaScene
import net.minecraft.resources.ResourceLocation

/**
 * 纯数据结构形式的客户端渲染条目、全息景与远程观察窗快照缓存。
 *
 * 刻意不引入任何 `net.minecraft.client.*` 渲染类，以便服务端加载 `ClientMessageHandler` 类字节码时
 * 不会触发客户端渲染类的解析。
 */
object ClientRenderStore {
    var dimension: ResourceLocation? = null
        private set

    private val entries = LinkedHashMap<Long, RenderEntry>()
    private val vistas = HashMap<Long, VistaScene>()
    private val vistaRevisions = HashMap<Long, Int>()
    private val remoteSnapshots = HashMap<Long, RemoteWindowSnapshot>()
    private val remoteRevisions = HashMap<Long, Int>()

    fun replaceAll(dim: ResourceLocation, list: List<RenderEntry>) {
        dimension = dim
        entries.clear()
        val keepIds = HashSet<Long>(list.size)
        for (entry in list) {
            entries[entry.id] = entry
            keepIds.add(entry.id)
        }
        remoteSnapshots.keys.retainAll(keepIds)
        remoteRevisions.keys.retainAll(keepIds)
    }

    fun addEntries(list: List<RenderEntry>) {
        for (entry in list) {
            if (dimension == null || dimension == entry.dimension) {
                dimension = entry.dimension
                entries[entry.id] = entry
            }
        }
    }

    fun removeEntries(ids: List<Long>) {
        for (id in ids) {
            entries.remove(id)
            remoteSnapshots.remove(id)
            remoteRevisions.remove(id)
        }
    }

    fun putVista(scene: VistaScene) {
        vistas[scene.id] = scene
        vistaRevisions[scene.id] = (vistaRevisions[scene.id] ?: 0) + 1
    }

    fun getVista(id: Long): VistaScene? = vistas[id]

    fun vistaRevision(id: Long): Int = vistaRevisions[id] ?: 0

    fun putRemoteSnapshot(snapshot: RemoteWindowSnapshot) {
        remoteSnapshots[snapshot.entryId] = snapshot
        remoteRevisions[snapshot.entryId] = (remoteRevisions[snapshot.entryId] ?: 0) + 1
    }

    fun getRemoteSnapshot(entryId: Long): RemoteWindowSnapshot? = remoteSnapshots[entryId]

    fun remoteSnapshotRevision(entryId: Long): Int = remoteRevisions[entryId] ?: 0

    fun entriesSnapshot(): List<RenderEntry> = entries.values.toList()

    fun clear() {
        dimension = null
        entries.clear()
        vistas.clear()
        vistaRevisions.clear()
        remoteSnapshots.clear()
        remoteRevisions.clear()
    }
}
