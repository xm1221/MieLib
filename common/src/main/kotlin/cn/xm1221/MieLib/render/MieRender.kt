package cn.xm1221.MieLib.render

import cn.xm1221.MieLib.config.MielibServerConfig
import dev.architectury.event.events.common.CommandRegistrationEvent
import dev.architectury.event.events.common.LifecycleEvent
import dev.architectury.event.events.common.PlayerEvent
import dev.architectury.event.events.common.TickEvent
import net.minecraft.core.BlockPos
import net.minecraft.server.MinecraftServer
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.phys.Vec3
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * MieLib 自定义世界渲染的公共服务端入口。
 */
object MieRender {
    internal fun init() {
        TickEvent.SERVER_LEVEL_POST.register { level ->
            RenderSyncManager.tickLevel(level)
        }
        PlayerEvent.PLAYER_JOIN.register { player ->
            RenderSyncManager.fullSyncPlayer(player)
        }
        PlayerEvent.CHANGE_DIMENSION.register { player, _, newLevel ->
            val target = player.server.getLevel(newLevel) ?: player.serverLevel()
            RenderSyncManager.fullSyncPlayer(player, target)
        }
        PlayerEvent.PLAYER_QUIT.register { player ->
            RenderSyncManager.onPlayerQuit(player)
        }
        LifecycleEvent.SERVER_STOPPING.register {
            RenderSyncManager.onServerStopping()
        }
        CommandRegistrationEvent.EVENT.register { dispatcher, _, _ ->
            RenderCommands.register(dispatcher)
        }
    }

    /**
     * 登记一个限时（`durationTicks > 0`）或永久（`durationTicks == -1L`）自定义渲染条目。
     *
     * @throws MieRenderException 参数非法或超出服务端限额时抛出
     */
    @JvmStatic
    fun add(
        level: ServerLevel,
        owner: UUID,
        shape: RenderShape,
        style: RenderStyle = RenderStyle(),
        durationTicks: Long,
    ): Long {
        val cfg = MielibServerConfig.config
        val global = RenderGlobalData.get(level.server)

        val normalizedShape = validateAndNormalizeShape(shape, global, cfg.renderMaxShapeExtent, cfg.renderMaxPointsPerShape.coerceAtLeast(2))

        val maxTicks = cfg.renderMaxDurationSeconds.coerceAtLeast(1) * 20L
        val expireGameTime = when {
            durationTicks == -1L -> -1L
            durationTicks in 1L..maxTicks -> level.gameTime + durationTicks
            else -> throw MieRenderException(
                MieRenderException.Reason.DURATION_INVALID,
                "Duration ticks $durationTicks must be -1 (permanent) or in 1..$maxTicks",
            )
        }

        if (expireGameTime < 0L) {
            val permLimit = cfg.renderMaxPermanentPerPlayer.coerceAtLeast(0)
            val existingPerm = level.server.allLevels.sumOf {
                RenderShapeStore.get(it).countPermanentByOwner(owner)
            }
            if (existingPerm >= permLimit) {
                throw MieRenderException(
                    MieRenderException.Reason.PERMANENT_LIMIT_EXCEEDED,
                    "Player $owner reached permanent render limit ($existingPerm/$permLimit)",
                )
            }
        }

        val minWidth = if (normalizedShape is RenderShape.Window) 0.0f else 0.005f
        val maxAlpha = if (normalizedShape is RenderShape.Window) 1.0f else cfg.renderMaxAlpha.toFloat().coerceIn(0f, 1f)
        val clampedStyle = style.copy(
            alpha = style.alpha.coerceIn(0f, maxAlpha),
            width = style.width.coerceIn(minWidth, 2.0f),
            glow = style.glow.coerceIn(0f, 4.0f),
        )

        val id = global.allocateEntryId()
        val entry = RenderEntry(
            id = id,
            owner = owner,
            dimension = level.dimension().location(),
            shape = normalizedShape,
            style = clampedStyle,
            expireGameTime = expireGameTime,
        )

        val store = RenderShapeStore.get(level)
        val evicted = store.add(entry, cfg.renderMaxTempPerPlayer)
        if (evicted.isNotEmpty()) {
            RenderSyncManager.onEntriesRemoved(level, evicted)
        }
        RenderSyncManager.onEntryAdded(level, entry)
        return id
    }

    /**
     * 按 ID 移除条目的主人权限接口；先检查 [level]，再检查同服务器其他维度。
     */
    @JvmStatic
    fun remove(level: ServerLevel, owner: UUID, id: Long): Boolean {
        val localStore = RenderShapeStore.get(level)
        if (localStore.removeById(id, owner) != null) {
            RenderSyncManager.onEntriesRemoved(level, listOf(id))
            return true
        }
        for (other in level.server.allLevels) {
            if (other === level) continue
            val store = RenderShapeStore.get(other)
            if (store.removeById(id, owner) != null) {
                RenderSyncManager.onEntriesRemoved(other, listOf(id))
                return true
            }
        }
        return false
    }

    @JvmStatic
    fun removeAll(server: MinecraftServer, owner: UUID): Int {
        var count = 0
        for (level in server.allLevels) {
            val removed = RenderShapeStore.get(level).removeAllByOwner(owner)
            if (removed.isNotEmpty()) {
                count += removed.size
                RenderSyncManager.onEntriesRemoved(level, removed)
            }
        }
        return count
    }

    @JvmStatic
    fun removeAll(level: ServerLevel, owner: UUID): Int = removeAll(level.server, owner)

    /**
     * 拍摄一块区域内的方块状态快照作为全息景。
     * 若提供 [overwriteId]，必须属于 [owner] 且存在。
     */
    @JvmStatic
    @JvmOverloads
    fun captureVista(
        level: ServerLevel,
        owner: UUID,
        cornerA: BlockPos,
        cornerB: BlockPos,
        overwriteId: Long? = null,
    ): Long {
        val cfg = MielibServerConfig.config
        val maxSide = cfg.renderMaxVistaSide.coerceAtLeast(1)

        val sizeX = max(cornerA.x, cornerB.x) - min(cornerA.x, cornerB.x) + 1
        val sizeY = max(cornerA.y, cornerB.y) - min(cornerA.y, cornerB.y) + 1
        val sizeZ = max(cornerA.z, cornerB.z) - min(cornerA.z, cornerB.z) + 1
        if (sizeX > maxSide || sizeY > maxSide || sizeZ > maxSide) {
            throw MieRenderException(
                MieRenderException.Reason.VISTA_TOO_LARGE,
                "Vista region ${sizeX}x${sizeY}x${sizeZ} exceeds max side $maxSide",
            )
        }

        val global = RenderGlobalData.get(level.server)
        val sceneId = if (overwriteId != null) {
            val existing = global.getVista(overwriteId)
                ?: throw MieRenderException(
                    MieRenderException.Reason.VISTA_NOT_FOUND,
                    "Vista scene $overwriteId not found",
                )
            if (existing.owner != owner) {
                throw MieRenderException(
                    MieRenderException.Reason.VISTA_NOT_OWNED,
                    "Vista scene $overwriteId is not owned by $owner",
                )
            }
            overwriteId
        } else {
            val perPlayer = cfg.renderMaxVistaScenesPerPlayer.coerceAtLeast(0)
            val totalMax = cfg.renderMaxVistaScenesTotal.coerceAtLeast(0)
            if (global.countVistasByOwner(owner) >= perPlayer || global.totalVistas() >= totalMax) {
                throw MieRenderException(
                    MieRenderException.Reason.VISTA_LIMIT_EXCEEDED,
                    "Vista scene storage limit reached",
                )
            }
            global.allocateVistaId()
        }

        val scene = VistaScene.capture(level, sceneId, owner, cornerA, cornerB)
        global.putVista(scene)
        if (overwriteId != null) {
            RenderSyncManager.onVistaUpdated(level.server, scene)
        }
        return scene.id
    }

    @JvmStatic
    fun getVista(server: MinecraftServer, id: Long): VistaScene? =
        RenderGlobalData.get(server).getVista(id)

    @JvmStatic
    fun get(server: MinecraftServer, id: Long): RenderEntry? {
        for (level in server.allLevels) {
            val entry = RenderShapeStore.get(level).get(id) ?: continue
            if (!entry.isExpired(level.gameTime)) return entry
        }
        return null
    }

    @JvmStatic
    @JvmOverloads
    fun findInRadius(
        level: ServerLevel,
        center: Vec3,
        radius: Double,
        viewer: UUID? = null,
    ): List<RenderEntry> {
        val rSq = radius * radius
        val now = level.gameTime
        return RenderShapeStore.get(level).allEntries()
            .filter { entry ->
                !entry.isExpired(now) &&
                    (viewer == null || entry.style.isVisibleTo(viewer)) &&
                    entry.shape.anchorPos().distanceToSqr(center) <= rSq
            }
            .sortedBy { it.shape.anchorPos().distanceToSqr(center) }
            .toList()
    }

    @JvmStatic
    fun findByOwner(level: ServerLevel, owner: UUID): List<RenderEntry> {
        val now = level.gameTime
        return RenderShapeStore.get(level).allEntries()
            .filter { !it.isExpired(now) && it.owner == owner }
            .toList()
    }

    @JvmStatic
    fun clearByPlayer(server: MinecraftServer, target: UUID): Int = removeAll(server, target)

    @JvmStatic
    fun clearInRadius(level: ServerLevel, center: Vec3, radius: Double): Int {
        val removed = RenderShapeStore.get(level).removeInRadius(center, radius)
        if (removed.isNotEmpty()) {
            RenderSyncManager.onEntriesRemoved(level, removed)
        }
        return removed.size
    }

    private fun isFiniteVec(v: Vec3): Boolean =
        v.x.isFinite() && v.y.isFinite() && v.z.isFinite()

    private fun dedupPolyline(points: List<Vec3>): List<Vec3> {
        if (points.isEmpty()) return emptyList()
        val out = ArrayList<Vec3>(points.size)
        for (p in points) {
            if (out.isEmpty() || out.last().distanceToSqr(p) >= 1.0e-10) {
                out.add(p)
            }
        }
        return out
    }

    private fun validateAndNormalizeShape(
        shape: RenderShape,
        global: RenderGlobalData,
        maxExtent: Double,
        maxPoints: Int,
    ): RenderShape {
        val normalized = when (shape) {
            is RenderShape.Polyline -> {
                if (shape.points.any { !isFiniteVec(it) }) {
                    throw MieRenderException(
                        MieRenderException.Reason.INVALID_SHAPE,
                        "Polyline contains non-finite coordinates",
                    )
                }
                val deduped = dedupPolyline(shape.points)
                if (deduped.size < 2 || deduped.size > maxPoints) {
                    throw MieRenderException(
                        MieRenderException.Reason.INVALID_SHAPE,
                        "Polyline vertex count ${deduped.size} must be in 2..$maxPoints",
                    )
                }
                RenderShape.Polyline(deduped)
            }
            is RenderShape.Polygon -> {
                val maxPolyPoints = maxPoints * 3
                if (shape.points.size < 3 || shape.points.size % 3 != 0 || shape.points.size > maxPolyPoints) {
                    throw MieRenderException(
                        MieRenderException.Reason.INVALID_SHAPE,
                        "Polygon vertex count ${shape.points.size} must be a multiple of 3 in 3..$maxPolyPoints",
                    )
                }
                if (shape.points.any { !isFiniteVec(it) }) {
                    throw MieRenderException(
                        MieRenderException.Reason.INVALID_SHAPE,
                        "Polygon contains non-finite coordinates",
                    )
                }
                shape
            }
            is RenderShape.Surface -> {
                if (shape.cols < 2 || shape.rows < 2 ||
                    shape.points.size != shape.cols * shape.rows ||
                    shape.points.size > maxPoints
                ) {
                    throw MieRenderException(
                        MieRenderException.Reason.INVALID_SHAPE,
                        "Surface ${shape.cols}x${shape.rows} (${shape.points.size} pts) is invalid or exceeds $maxPoints",
                    )
                }
                if (shape.points.any { !isFiniteVec(it) }) {
                    throw MieRenderException(
                        MieRenderException.Reason.INVALID_SHAPE,
                        "Surface contains non-finite coordinates",
                    )
                }
                shape
            }
            is RenderShape.Vista -> {
                if (!isFiniteVec(shape.origin) || !shape.scale.isFinite() || shape.scale <= 0.0) {
                    throw MieRenderException(
                        MieRenderException.Reason.INVALID_SHAPE,
                        "Vista origin/scale is invalid",
                    )
                }
                val scene = global.getVista(shape.sceneId)
                    ?: throw MieRenderException(
                        MieRenderException.Reason.VISTA_NOT_FOUND,
                        "Vista scene ${shape.sceneId} does not exist",
                    )
                val maxSide = max(scene.sizeX, max(scene.sizeY, scene.sizeZ))
                if (maxSide * shape.scale > maxExtent) {
                    throw MieRenderException(
                        MieRenderException.Reason.EXTENT_EXCEEDED,
                        "Vista extent ${maxSide * shape.scale} exceeds limit $maxExtent",
                    )
                }
                return shape
            }
            is RenderShape.Window -> {
                val normalizedMesh = validateWindowMesh(shape.mesh, maxPoints)
                if (!isFiniteVec(shape.origin) || !isFiniteVec(shape.right) || !isFiniteVec(shape.up) ||
                    !isFiniteVec(shape.targetOrigin) || !isFiniteVec(shape.targetRight) || !isFiniteVec(shape.targetUp)
                ) {
                    throw MieRenderException(
                        MieRenderException.Reason.INVALID_SHAPE,
                        "Window contains non-finite vectors",
                    )
                }
                if (shape.right.length() <= 1.0e-3 || shape.up.length() <= 1.0e-3 ||
                    shape.right.cross(shape.up).length() <= 1.0e-4 ||
                    shape.targetRight.length() <= 1.0e-3 || shape.targetUp.length() <= 1.0e-3 ||
                    shape.targetRight.cross(shape.targetUp).length() <= 1.0e-4
                ) {
                    throw MieRenderException(
                        MieRenderException.Reason.INVALID_SHAPE,
                        "Window axes must be non-zero and non-collinear",
                    )
                }
                if (shape.vistaId >= 0L && global.getVista(shape.vistaId) == null) {
                    throw MieRenderException(
                        MieRenderException.Reason.VISTA_NOT_FOUND,
                        "Vista scene ${shape.vistaId} does not exist",
                    )
                }
                shape.copy(mesh = normalizedMesh)
            }
        }

        val extent = normalized.maxExtent()
        if (!extent.isFinite() || extent > maxExtent) {
            throw MieRenderException(
                MieRenderException.Reason.EXTENT_EXCEEDED,
                "Shape extent $extent exceeds limit $maxExtent",
            )
        }
        return normalized
    }

    private fun validateWindowMesh(mesh: WindowMesh, maxPoints: Int): WindowMesh {
        return when (mesh) {
            is WindowMesh.Outline -> {
                if (mesh.points.any { !isFiniteVec(it) }) {
                    throw MieRenderException(MieRenderException.Reason.INVALID_SHAPE, "Window outline has non-finite coords")
                }
                val deduped = dedupPolyline(mesh.points).toMutableList()
                if (deduped.size > 1 && deduped.first().distanceToSqr(deduped.last()) < 1.0e-10) {
                    deduped.removeLast()
                }
                if (deduped.size < 3 || deduped.size > maxPoints) {
                    throw MieRenderException(
                        MieRenderException.Reason.INVALID_SHAPE,
                        "Window outline needs 3..$maxPoints distinct vertices",
                    )
                }
                WindowMesh.Outline(deduped)
            }
            is WindowMesh.Triangles -> {
                val maxPoly = maxPoints * 3
                if (mesh.points.size < 3 || mesh.points.size % 3 != 0 || mesh.points.size > maxPoly) {
                    throw MieRenderException(
                        MieRenderException.Reason.INVALID_SHAPE,
                        "Window triangles need a multiple of 3 in 3..$maxPoly",
                    )
                }
                if (mesh.points.any { !isFiniteVec(it) }) {
                    throw MieRenderException(MieRenderException.Reason.INVALID_SHAPE, "Window triangles have non-finite coords")
                }
                mesh
            }
            is WindowMesh.Grid -> {
                if (mesh.cols < 2 || mesh.rows < 2 ||
                    mesh.points.size != mesh.cols * mesh.rows ||
                    mesh.points.size > maxPoints
                ) {
                    throw MieRenderException(
                        MieRenderException.Reason.INVALID_SHAPE,
                        "Window grid ${mesh.cols}x${mesh.rows} is invalid or exceeds $maxPoints",
                    )
                }
                if (mesh.points.any { !isFiniteVec(it) }) {
                    throw MieRenderException(MieRenderException.Reason.INVALID_SHAPE, "Window grid has non-finite coords")
                }
                mesh
            }
        }
    }
}
