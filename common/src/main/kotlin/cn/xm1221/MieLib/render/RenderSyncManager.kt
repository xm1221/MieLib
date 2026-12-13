package cn.xm1221.MieLib.render

import cn.xm1221.MieLib.config.MielibServerConfig
import cn.xm1221.MieLib.networking.msg.MsgRemoteWindowSnapshotS2C
import cn.xm1221.MieLib.networking.msg.MsgRenderAddS2C
import cn.xm1221.MieLib.networking.msg.MsgRenderFullSyncS2C
import cn.xm1221.MieLib.networking.msg.MsgRenderRemoveS2C
import cn.xm1221.MieLib.networking.msg.MsgVistaSceneS2C
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.server.level.ServerPlayer
import java.util.UUID

/**
 * 服务端到客户端的渲染条目、全息景与远程观察窗快照按需同步管理器。
 */
internal object RenderSyncManager {
    private val trackedEntries = HashMap<UUID, MutableSet<Long>>()
    private val sentVistas = HashMap<UUID, MutableSet<Long>>()
    private val remoteSnapshots = HashMap<Long, RemoteWindowSnapshot>()
    private val sentSnapshotHashes = HashMap<UUID, MutableMap<Long, Long>>()

    private fun vistaIdOf(shape: RenderShape?): Long? = when (shape) {
        is RenderShape.Vista -> shape.sceneId
        is RenderShape.Window -> shape.vistaId.takeIf { it >= 0L }
        else -> null
    }

    private fun needsRemoteSnapshot(player: ServerPlayer, entry: RenderEntry, level: ServerLevel): Boolean {
        val w = entry.shape as? RenderShape.Window ?: return false
        if (w.vistaId >= 0L) return false
        val targetDim = w.targetDimension ?: entry.dimension
        if (targetDim != level.dimension().location()) return true
        val clientRange = ((level.server.playerList.viewDistance - 1).coerceAtLeast(2) * 16.0)
        return player.position().distanceToSqr(w.targetOrigin) > clientRange * clientRange
    }

    private fun captureOrReuseSnapshot(
        entry: RenderEntry,
        server: MinecraftServer,
        refreshedThisTick: MutableSet<Long>?,
        allowInitialLoad: Boolean,
    ): RemoteWindowSnapshot? {
        val w = entry.shape as? RenderShape.Window ?: return null
        if (w.vistaId >= 0L) return null
        if (refreshedThisTick != null && entry.id in refreshedThisTick) {
            return remoteSnapshots[entry.id]
        }
        val targetDim = w.targetDimension ?: entry.dimension
        val targetLevel = server.allLevels.firstOrNull { it.dimension().location() == targetDim }
            ?: return remoteSnapshots[entry.id]
        val existing = remoteSnapshots[entry.id]
        val radius = MielibServerConfig.config.renderRemoteWindowRadius.coerceIn(4, 24)
        val fresh = RemoteWindowSnapshot.capture(
            level = targetLevel,
            entryId = entry.id,
            center = w.targetOrigin,
            radius = radius,
            forceLoadOnce = (existing == null && allowInitialLoad),
        )
        refreshedThisTick?.add(entry.id)
        if (fresh != null) {
            remoteSnapshots[entry.id] = fresh
            return fresh
        }
        return existing
    }

    private fun ensureRemoteSnapshotSent(
        player: ServerPlayer,
        entry: RenderEntry,
        level: ServerLevel,
        refreshedThisTick: MutableSet<Long>? = null,
        allowInitialLoad: Boolean = false,
    ) {
        if (!needsRemoteSnapshot(player, entry, level)) return
        val snap = captureOrReuseSnapshot(entry, level.server, refreshedThisTick, allowInitialLoad) ?: return
        val sentMap = sentSnapshotHashes.getOrPut(player.uuid) { HashMap() }
        if (sentMap[entry.id] == snap.contentHash) return
        MsgRemoteWindowSnapshotS2C(snap).sendToPlayer(player)
        sentMap[entry.id] = snap.contentHash
    }

    private fun ensureVistaSent(player: ServerPlayer, sceneId: Long, server: MinecraftServer) {
        val sent = sentVistas.getOrPut(player.uuid) { HashSet() }
        if (sceneId in sent) return
        val scene = RenderGlobalData.get(server).getVista(sceneId) ?: return
        MsgVistaSceneS2C(scene).sendToPlayer(player)
        sent.add(sceneId)
    }

    fun onEntryAdded(level: ServerLevel, entry: RenderEntry) {
        val syncDist = MielibServerConfig.config.renderSyncDistance.coerceAtLeast(16.0)
        val syncDistSq = syncDist * syncDist
        val anchor = entry.shape.anchorPos()
        val server = level.server
        val refreshed = HashSet<Long>()

        for (player in level.players()) {
            if (!entry.style.isVisibleTo(player.uuid)) continue
            if (player.position().distanceToSqr(anchor) > syncDistSq) continue
            vistaIdOf(entry.shape)?.let { ensureVistaSent(player, it, server) }
            MsgRenderAddS2C(listOf(entry)).sendToPlayer(player)
            trackedEntries.getOrPut(player.uuid) { HashSet() }.add(entry.id)
            ensureRemoteSnapshotSent(player, entry, level, refreshed, allowInitialLoad = true)
        }
    }

    fun onEntriesRemoved(level: ServerLevel, ids: Collection<Long>) {
        if (ids.isEmpty()) return
        for (id in ids) {
            remoteSnapshots.remove(id)
        }
        for (player in level.players()) {
            val tracked = trackedEntries[player.uuid] ?: continue
            val sentMap = sentSnapshotHashes[player.uuid]
            val toRemove = ArrayList<Long>()
            for (id in ids) {
                sentMap?.remove(id)
                if (tracked.remove(id)) toRemove.add(id)
            }
            if (toRemove.isNotEmpty()) {
                MsgRenderRemoveS2C(toRemove).sendToPlayer(player)
            }
        }
    }

    fun onVistaUpdated(server: MinecraftServer, scene: VistaScene) {
        for (sent in sentVistas.values) {
            sent.remove(scene.id)
        }
        for (player in server.playerList.players) {
            val tracked = trackedEntries[player.uuid] ?: continue
            val store = RenderShapeStore.get(player.serverLevel())
            val needsScene = tracked.any { id ->
                vistaIdOf(store.get(id)?.shape) == scene.id
            }
            if (needsScene) {
                MsgVistaSceneS2C(scene).sendToPlayer(player)
                sentVistas.getOrPut(player.uuid) { HashSet() }.add(scene.id)
            }
        }
    }

    fun fullSyncPlayer(player: ServerPlayer, targetLevel: ServerLevel = player.serverLevel()) {
        val tracked = trackedEntries.getOrPut(player.uuid) { HashSet() }
        tracked.clear()
        sentSnapshotHashes[player.uuid]?.clear()

        val syncDist = MielibServerConfig.config.renderSyncDistance.coerceAtLeast(16.0)
        val syncDistSq = syncDist * syncDist
        val store = RenderShapeStore.get(targetLevel)
        val visible = ArrayList<RenderEntry>()
        val server = targetLevel.server
        val pPos = player.position()

        for (entry in store.allEntries()) {
            if (entry.isExpired(targetLevel.gameTime)) continue
            if (!entry.style.isVisibleTo(player.uuid)) continue
            if (pPos.distanceToSqr(entry.shape.anchorPos()) > syncDistSq) continue
            vistaIdOf(entry.shape)?.let { ensureVistaSent(player, it, server) }
            visible.add(entry)
            tracked.add(entry.id)
        }

        MsgRenderFullSyncS2C(targetLevel.dimension().location(), visible).sendToPlayer(player)

        val refreshed = HashSet<Long>()
        for (entry in visible) {
            ensureRemoteSnapshotSent(player, entry, targetLevel, refreshed, allowInitialLoad = true)
        }
    }

    fun tickLevel(level: ServerLevel) {
        val store = RenderShapeStore.get(level)
        val expired = store.expire(level.gameTime)
        if (expired.isNotEmpty()) {
            onEntriesRemoved(level, expired)
        }

        if (level.gameTime % 20L != 0L) return

        val players = level.players()
        if (players.isEmpty()) return

        val syncDist = MielibServerConfig.config.renderSyncDistance.coerceAtLeast(16.0)
        val enterSq = syncDist * syncDist
        val leaveDist = syncDist * 1.15
        val leaveSq = leaveDist * leaveDist
        val server = level.server
        val refreshedThisTick = HashSet<Long>()

        for (player in players) {
            val tracked = trackedEntries.getOrPut(player.uuid) { HashSet() }
            val sentMap = sentSnapshotHashes[player.uuid]
            val pPos = player.position()

            val toRemove = ArrayList<Long>()
            val iter = tracked.iterator()
            while (iter.hasNext()) {
                val id = iter.next()
                val entry = store.get(id)
                if (entry == null ||
                    !entry.style.isVisibleTo(player.uuid) ||
                    pPos.distanceToSqr(entry.shape.anchorPos()) > leaveSq
                ) {
                    iter.remove()
                    sentMap?.remove(id)
                    toRemove.add(id)
                }
            }
            if (toRemove.isNotEmpty()) {
                MsgRenderRemoveS2C(toRemove).sendToPlayer(player)
            }

            val toAdd = ArrayList<RenderEntry>()
            for (entry in store.allEntries()) {
                if (entry.id in tracked) continue
                if (entry.isExpired(level.gameTime)) continue
                if (!entry.style.isVisibleTo(player.uuid)) continue
                if (pPos.distanceToSqr(entry.shape.anchorPos()) > enterSq) continue
                vistaIdOf(entry.shape)?.let { ensureVistaSent(player, it, server) }
                tracked.add(entry.id)
                toAdd.add(entry)
            }
            if (toAdd.isNotEmpty()) {
                MsgRenderAddS2C(toAdd).sendToPlayer(player)
            }

            for (id in tracked) {
                val entry = store.get(id) ?: continue
                ensureRemoteSnapshotSent(
                    player = player,
                    entry = entry,
                    level = level,
                    refreshedThisTick = refreshedThisTick,
                    allowInitialLoad = (remoteSnapshots[id] == null),
                )
            }
        }
    }

    fun onPlayerQuit(player: ServerPlayer) {
        trackedEntries.remove(player.uuid)
        sentVistas.remove(player.uuid)
        sentSnapshotHashes.remove(player.uuid)
    }

    fun onServerStopping() {
        trackedEntries.clear()
        sentVistas.clear()
        remoteSnapshots.clear()
        sentSnapshotHashes.clear()
    }
}
