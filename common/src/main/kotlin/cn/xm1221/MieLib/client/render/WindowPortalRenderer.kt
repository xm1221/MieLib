package cn.xm1221.MieLib.client.render

import cn.xm1221.MieLib.Mielib
import cn.xm1221.MieLib.config.MielibServerConfig
import cn.xm1221.MieLib.mixin.MinecraftAccessor
import cn.xm1221.MieLib.render.RenderEntry
import cn.xm1221.MieLib.render.RenderShape
import cn.xm1221.MieLib.render.WindowMesh
import com.mojang.blaze3d.pipeline.RenderTarget
import com.mojang.blaze3d.pipeline.TextureTarget
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.BufferUploader
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.Tesselator
import com.mojang.blaze3d.vertex.VertexBuffer
import com.mojang.blaze3d.vertex.VertexFormat
import com.mojang.blaze3d.vertex.VertexSorting
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.gui.screens.ReceivingLevelScreen
import net.minecraft.client.renderer.GameRenderer
import net.minecraft.client.renderer.RenderType
import net.minecraft.core.BlockPos
import net.minecraft.world.entity.Entity
import net.minecraft.world.level.BlockGetter
import net.minecraft.world.phys.Vec3
import org.joml.Matrix3f
import org.joml.Matrix4f
import org.joml.Vector4f
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.sign

/**
 * 真·视差传送门观察窗渲染器。
 *
 * 支持平面任意多边形轮廓（耳切法三角剖分 + 重心细分）、任意 3D 三角网格及参数曲面网格；
 * 保留目标轴长度以支持视野缩放，仅在窗口近似共面时启用斜裁近平面。
 */
internal object WindowPortalRenderer {
    private const val MAX_PORTALS_PER_FRAME = 3

    @Volatile
    var isRenderingPortal: Boolean = false
        private set

    private class PortalBufferPair(
        var front: TextureTarget,
        var back: TextureTarget,
        var hasFront: Boolean = false,
        var renderedThisFrame: Boolean = false,
    ) {
        fun destroy() {
            front.destroyBuffers()
            back.destroyBuffers()
        }
    }

    private val fboCache = HashMap<Long, PortalBufferPair>()
    private val loggedErrors = HashSet<Long>()
    private var activeTargetOrigin: Vec3? = null
    private var activeIntoNormal: Vec3? = null
    private var activeClipPlaneValid: Boolean = false

    fun shouldSkipWindowInPortalPass(window: RenderShape.Window): Boolean {
        if (!isRenderingPortal) return false
        val tOrigin = activeTargetOrigin ?: return false
        if (activeClipPlaneValid) {
            val normal = activeIntoNormal ?: return false
            return window.origin.subtract(tOrigin).dot(normal) <= 0.15
        }
        return window.origin.distanceToSqr(tOrigin) < 0.25
    }

    private class PortalCamera : Camera() {
        fun setupPortal(
            level: BlockGetter,
            entity: Entity,
            pos: Vec3,
            virtLook: Vec3,
            virtUp: Vec3,
            yRot: Float,
            xRot: Float,
            partialTick: Float,
        ) {
            val detached = pos.distanceToSqr(entity.getEyePosition(partialTick)) > 0.25
            super.setup(level, entity, detached, false, partialTick)
            setPosition(pos)
            setRotation(yRot, xRot)

            val left = virtUp.cross(virtLook)
            if (left.lengthSqr() > 1.0e-8) {
                val l = left.normalize()
                val u = virtLook.cross(l).normalize()
                val f = virtLook.normalize()
                val basis = Matrix3f(
                    l.x.toFloat(), l.y.toFloat(), l.z.toFloat(),
                    u.x.toFloat(), u.y.toFloat(), u.z.toFloat(),
                    f.x.toFloat(), f.y.toFloat(), f.z.toFloat(),
                )
                rotation().setFromNormalized(basis)
                lookVector.set(f.x.toFloat(), f.y.toFloat(), f.z.toFloat())
                upVector.set(u.x.toFloat(), u.y.toFloat(), u.z.toFloat())
                leftVector.set(l.x.toFloat(), l.y.toFloat(), l.z.toFloat())
            }
        }
    }

    @JvmStatic
    fun renderPendingWindows(gameRenderer: GameRenderer, partialTick: Float, finishTimeNano: Long) {
        if (isRenderingPortal) return
        for (pair in fboCache.values) {
            pair.renderedThisFrame = false
        }

        val mc = Minecraft.getInstance()
        val level = mc.level ?: return
        val player = mc.player ?: return
        val camEntity = mc.cameraEntity ?: return
        if (mc.screen is ReceivingLevelScreen || mc.overlay != null) return
        if (!mc.levelRenderer.isChunkCompiled(player.blockPosition())) return
        if (ClientRenderStore.dimension != level.dimension().location()) return

        val snapshot = ClientRenderStore.entriesSnapshot()
        if (snapshot.isEmpty()) return

        val gameTime = level.gameTime
        val activeIds = HashSet<Long>()
        val windows = ArrayList<Pair<RenderEntry, RenderShape.Window>>()
        for (entry in snapshot) {
            if (entry.isExpired(gameTime)) continue
            val w = entry.shape as? RenderShape.Window ?: continue
            if (w.mesh.allPoints().size < 3) continue
            activeIds.add(entry.id)
            windows.add(entry to w)
        }

        val cacheIter = fboCache.entries.iterator()
        while (cacheIter.hasNext()) {
            val (id, pair) = cacheIter.next()
            if (id !in activeIds) {
                pair.destroy()
                cacheIter.remove()
            }
        }
        VistaRenderer.pruneRemoteCache(activeIds)
        if (windows.isEmpty()) return

        val origTarget: RenderTarget = mc.mainRenderTarget
        if (origTarget.width <= 0 || origTarget.height <= 0) return

        val origProj = Matrix4f(RenderSystem.getProjectionMatrix())
        if (!isFiniteMat(origProj)) return

        val mainCam = gameRenderer.mainCamera
        val camPos = mainCam.position
        val camLook = Vec3(
            mainCam.lookVector.x.toDouble(),
            mainCam.lookVector.y.toDouble(),
            mainCam.lookVector.z.toDouble(),
        )
        val camUp = Vec3(
            mainCam.upVector.x.toDouble(),
            mainCam.upVector.y.toDouble(),
            mainCam.upVector.z.toDouble(),
        )
        if (!isFiniteVec(camPos) || !isFiniteVec(camLook) || !isFiniteVec(camUp)) return
        if (camLook.lengthSqr() < 1.0e-8 || camUp.lengthSqr() < 1.0e-8) return

        val maxDistSq = (MielibServerConfig.config.renderSyncDistance * 1.2).let { it * it }

        val primary = windows
            .filter { (_, w) ->
                if (!isFiniteVec(w.origin)) return@filter false
                val toWin = w.origin.subtract(camPos)
                val distSq = toWin.lengthSqr()
                distSq <= maxDistSq && (distSq < 9.0 || toWin.normalize().dot(camLook) > -0.25)
            }
            .sortedBy { (_, w) -> w.origin.distanceToSqr(camPos) }
            .take(MAX_PORTALS_PER_FRAME)

        if (primary.isEmpty()) return

        val visible = if (primary.size < MAX_PORTALS_PER_FRAME) {
            val primaryIds = primary.mapTo(HashSet()) { it.first.id }
            val primaryTargets = primary.mapNotNull { (_, w) ->
                if (isFiniteVec(w.targetOrigin)) w.targetOrigin else null
            }
            val secondary = if (primaryTargets.isEmpty()) {
                emptyList()
            } else {
                windows
                    .filter { (entry, w) ->
                        entry.id !in primaryIds &&
                            isFiniteVec(w.origin) &&
                            primaryTargets.any { t -> w.origin.distanceToSqr(t) <= maxDistSq }
                    }
                    .sortedBy { (_, w) -> primaryTargets.minOf { t -> w.origin.distanceToSqr(t) } }
                    .take(MAX_PORTALS_PER_FRAME - primary.size)
            }
            primary + secondary
        } else {
            primary
        }

        val origSorting = RenderSystem.getVertexSorting()
        val origInvView = Matrix3f(RenderSystem.getInverseViewRotationMatrix())
        val targetW = origTarget.width.coerceAtLeast(1)
        val targetH = origTarget.height.coerceAtLeast(1)

        for ((entry, w) in visible) {
            try {
                if (!isFiniteVec(w.origin) || !isFiniteVec(w.right) || !isFiniteVec(w.up) ||
                    !isFiniteVec(w.targetOrigin) || !isFiniteVec(w.targetRight) || !isFiniteVec(w.targetUp)
                ) {
                    continue
                }
                if (w.right.length() <= 1.0e-4 || w.up.length() <= 1.0e-4 ||
                    w.targetRight.length() <= 1.0e-4 || w.targetUp.length() <= 1.0e-4
                ) {
                    continue
                }

                val wR = w.right.normalize()
                val wNCross = wR.cross(w.up)
                if (wNCross.lengthSqr() < 1.0e-8) continue
                val wN = wNCross.normalize()
                val wU = wN.cross(wR).normalize()

                val scaleR = w.targetRight.length()
                val scaleU = w.targetUp.length()
                val scaleN = (scaleR + scaleU) * 0.5
                val tR = w.targetRight.normalize()
                val tNCross = tR.cross(w.targetUp)
                if (tNCross.lengthSqr() < 1.0e-8) continue
                val tN = tNCross.normalize()
                val tU = tN.cross(tR).normalize()

                val rel = camPos.subtract(w.origin)
                val xl = rel.dot(wR)
                val yl = rel.dot(wU)
                val zl = rel.dot(wN)

                val virtPos = w.targetOrigin
                    .add(tR.scale(xl * scaleR))
                    .add(tU.scale(yl * scaleU))
                    .add(tN.scale(zl * scaleN))
                if (!isFiniteVec(virtPos)) continue

                val lookX = camLook.dot(wR)
                val lookY = camLook.dot(wU)
                val lookZ = camLook.dot(wN)
                val virtLookRaw = tR.scale(lookX).add(tU.scale(lookY)).add(tN.scale(lookZ))
                if (virtLookRaw.lengthSqr() < 1.0e-8) continue
                val virtLook = virtLookRaw.normalize()

                val upX = camUp.dot(wR)
                val upY = camUp.dot(wU)
                val upZ = camUp.dot(wN)
                val virtUpProj = tR.scale(upX).add(tU.scale(upY)).add(tN.scale(upZ))
                var virtUpOrtho = virtUpProj.subtract(virtLook.scale(virtUpProj.dot(virtLook)))
                if (virtUpOrtho.lengthSqr() < 1.0e-6) {
                    val fallback = if (abs(virtLook.y) < 0.9) Vec3(0.0, 1.0, 0.0) else Vec3(1.0, 0.0, 0.0)
                    virtUpOrtho = fallback.subtract(virtLook.scale(fallback.dot(virtLook)))
                }
                if (virtUpOrtho.lengthSqr() < 1.0e-8) continue
                val virtUp = virtUpOrtho.normalize()

                val viewRot = Matrix4f().lookAt(
                    0f, 0f, 0f,
                    virtLook.x.toFloat(), virtLook.y.toFloat(), virtLook.z.toFloat(),
                    virtUp.x.toFloat(), virtUp.y.toFloat(), virtUp.z.toFloat(),
                )
                if (!isFiniteMat(viewRot)) continue

                val intoPortalNormal = if (zl >= 0.0) tN.scale(-1.0) else tN
                val clipActive = w.isPlanar && abs(zl) > 0.12
                val portalProj = if (clipActive) {
                    applyObliqueClip(origProj, viewRot, w.targetOrigin, intoPortalNormal, virtPos)
                } else {
                    Matrix4f(origProj)
                }
                if (!isFiniteMat(portalProj)) continue

                val frustumViewVec = Matrix4f(origProj).mul(viewRot).transformTranspose(Vector4f(0f, 0f, 1f, 0f))
                val fvvLenSq = frustumViewVec.x * frustumViewVec.x +
                    frustumViewVec.y * frustumViewVec.y +
                    frustumViewVec.z * frustumViewVec.z
                if (!fvvLenSq.isFinite() || fvvLenSq < 1.0e-4f) continue

                val virtYaw = Math.toDegrees(atan2(-virtLook.x, virtLook.z)).toFloat()
                val virtPitch = Math.toDegrees(asin((-virtLook.y).coerceIn(-1.0, 1.0))).toFloat()
                val portalCam = PortalCamera()
                portalCam.setupPortal(level, camEntity, virtPos, virtLook, virtUp, virtYaw, virtPitch, partialTick)
                val viewNormal = Matrix3f().set(viewRot)
                val portalPose = PoseStack().apply {
                    mulPoseMatrix(viewRot)
                    last().normal().set(viewNormal)
                }
                val invViewRot = Matrix3f(viewNormal).transpose()

                val pair = getOrCreateBufferPair(entry.id, targetW, targetH)
                val backFbo = pair.back
                activeTargetOrigin = w.targetOrigin
                activeIntoNormal = intoPortalNormal
                activeClipPlaneValid = clipActive
                isRenderingPortal = true
                try {
                    val targetDim = w.targetDimension ?: entry.dimension
                    val isSameDim = targetDim == level.dimension().location()
                    if (w.vistaId >= 0L) {
                        val scene = ClientRenderStore.getVista(w.vistaId)
                        if (scene != null) {
                            renderVistaIntoFbo(backFbo, w.vistaId, scene, portalPose, portalProj, virtPos, w)
                            pair.renderedThisFrame = true
                        }
                    } else if (isSameDim && level.isLoaded(BlockPos.containing(w.targetOrigin))) {
                        (mc as MinecraftAccessor).`mielib$setMainRenderTarget`(backFbo)
                        backFbo.setClearColor(0f, 0f, 0f, 1f)
                        backFbo.clear(Minecraft.ON_OSX)
                        backFbo.bindWrite(true)
                        RenderSystem.setProjectionMatrix(portalProj, VertexSorting.DISTANCE_TO_ORIGIN)
                        RenderSystem.setInverseViewRotationMatrix(invViewRot)
                        mc.levelRenderer.prepareCullFrustum(portalPose, virtPos, origProj)
                        mc.levelRenderer.renderLevel(
                            portalPose,
                            partialTick,
                            finishTimeNano,
                            false,
                            portalCam,
                            gameRenderer,
                            gameRenderer.lightTexture(),
                            portalProj,
                        )
                        pair.renderedThisFrame = true
                    } else {
                        val snap = ClientRenderStore.getRemoteSnapshot(entry.id)
                        if (snap != null) {
                            renderRemoteIntoFbo(backFbo, snap, portalPose, portalProj, virtPos)
                            pair.renderedThisFrame = true
                        }
                    }
                } finally {
                    (mc as MinecraftAccessor).`mielib$setMainRenderTarget`(origTarget)
                    RenderSystem.setProjectionMatrix(origProj, origSorting)
                    RenderSystem.setInverseViewRotationMatrix(origInvView)
                    RenderSystem.clearColor(0f, 0f, 0f, 0f)
                    origTarget.bindWrite(true)
                    isRenderingPortal = false
                    activeTargetOrigin = null
                    activeIntoNormal = null
                    activeClipPlaneValid = false
                }
            } catch (t: Throwable) {
                isRenderingPortal = false
                activeTargetOrigin = null
                activeIntoNormal = null
                activeClipPlaneValid = false
                if (loggedErrors.add(entry.id)) {
                    Mielib.LOGGER.warn("Portal window render skipped for entry {}", entry.id, t)
                }
            }
        }

        for (pair in fboCache.values) {
            if (pair.renderedThisFrame) {
                val tmp = pair.front
                pair.front = pair.back
                pair.back = tmp
                pair.hasFront = true
            }
        }
    }

    private fun renderVistaIntoFbo(
        fbo: TextureTarget,
        vistaId: Long,
        scene: cn.xm1221.MieLib.render.VistaScene,
        portalPose: PoseStack,
        portalProj: Matrix4f,
        virtPos: Vec3,
        w: RenderShape.Window,
    ) {
        val mesh = VistaRenderer.getOrBuildVistaMesh(vistaId, scene)
        fbo.setClearColor(mesh.backdropR, mesh.backdropG, mesh.backdropB, 1.0f)
        fbo.clear(Minecraft.ON_OSX)
        fbo.bindWrite(true)
        if (mesh.isEmpty) return

        val vistaPose = PoseStack()
        vistaPose.mulPoseMatrix(portalPose.last().pose())
        vistaPose.translate(
            w.targetOrigin.x - scene.sizeX * 0.5 - virtPos.x,
            w.targetOrigin.y - scene.sizeY * 0.5 - virtPos.y,
            w.targetOrigin.z - scene.sizeZ * 0.5 - virtPos.z,
        )
        val mv = Matrix4f(RenderSystem.getModelViewMatrix()).mul(vistaPose.last().pose())
        VistaRenderer.drawDualMesh(
            mesh = mesh,
            mvMatrix = mv,
            projMatrix = portalProj,
            r = 1f,
            g = 1f,
            b = 1f,
            alpha = 1f,
            opaqueBase = true,
        )
    }

    private fun renderRemoteIntoFbo(
        fbo: TextureTarget,
        snapshot: cn.xm1221.MieLib.render.RemoteWindowSnapshot,
        portalPose: PoseStack,
        portalProj: Matrix4f,
        virtPos: Vec3,
    ) {
        val mesh = VistaRenderer.getOrBuildRemoteMesh(snapshot)
        fbo.setClearColor(mesh.backdropR, mesh.backdropG, mesh.backdropB, 1.0f)
        fbo.clear(Minecraft.ON_OSX)
        fbo.bindWrite(true)
        if (mesh.isEmpty) return

        val remotePose = PoseStack()
        remotePose.mulPoseMatrix(portalPose.last().pose())
        remotePose.translate(
            snapshot.originX.toDouble() - virtPos.x,
            snapshot.originY.toDouble() - virtPos.y,
            snapshot.originZ.toDouble() - virtPos.z,
        )
        val mv = Matrix4f(RenderSystem.getModelViewMatrix()).mul(remotePose.last().pose())
        VistaRenderer.drawDualMesh(
            mesh = mesh,
            mvMatrix = mv,
            projMatrix = portalProj,
            r = 1f,
            g = 1f,
            b = 1f,
            alpha = 1f,
            opaqueBase = true,
        )
    }

    fun drawWindowSurface(
        poseStack: PoseStack,
        camPos: Vec3,
        entry: RenderEntry,
        window: RenderShape.Window,
    ) {
        if (shouldSkipWindowInPortalPass(window)) return
        val pair = fboCache[entry.id] ?: return
        if (!pair.hasFront) return
        if (!isRenderingPortal && !pair.renderedThisFrame) return
        val fbo = pair.front
        val alpha = entry.style.alpha.coerceIn(0f, 1f)
        if (alpha <= 0.002f) return

        val mv = Matrix4f(RenderSystem.getModelViewMatrix()).mul(poseStack.last().pose())
        val clipMat = Matrix4f(RenderSystem.getProjectionMatrix()).mul(mv)
        val mat = poseStack.last().pose()

        val tesselator = Tesselator.getInstance()
        val builder = tesselator.builder
        builder.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.POSITION_TEX_COLOR)

        var emitted = false
        when (val mesh = window.mesh) {
            is WindowMesh.Outline -> {
                val tris = triangulateOutline(mesh.points, window.origin, window.right.normalize(), window.up.normalize())
                val triCount = tris.size / 3
                val subdiv = if (triCount <= 24) 4 else 2
                for (i in 0 until triCount) {
                    if (emitSubdividedTriangle(builder, mat, clipMat, camPos, tris[i * 3], tris[i * 3 + 1], tris[i * 3 + 2], subdiv, alpha)) {
                        emitted = true
                    }
                }
            }
            is WindowMesh.Triangles -> {
                val triCount = mesh.points.size / 3
                val subdiv = when {
                    triCount <= 16 -> 4
                    triCount <= 64 -> 2
                    else -> 1
                }
                for (i in 0 until triCount) {
                    if (emitSubdividedTriangle(
                            builder, mat, clipMat, camPos,
                            mesh.points[i * 3], mesh.points[i * 3 + 1], mesh.points[i * 3 + 2],
                            subdiv, alpha,
                        )
                    ) {
                        emitted = true
                    }
                }
            }
            is WindowMesh.Grid -> {
                val quadCount = (mesh.cols - 1) * (mesh.rows - 1)
                val subdiv = when {
                    quadCount <= 16 -> 4
                    quadCount <= 64 -> 2
                    else -> 1
                }
                for (r in 0 until mesh.rows - 1) {
                    val rowBase = r * mesh.cols
                    val nextBase = (r + 1) * mesh.cols
                    for (c in 0 until mesh.cols - 1) {
                        val p00 = mesh.points[rowBase + c]
                        val p10 = mesh.points[rowBase + c + 1]
                        val p11 = mesh.points[nextBase + c + 1]
                        val p01 = mesh.points[nextBase + c]
                        if (emitSubdividedTriangle(builder, mat, clipMat, camPos, p00, p10, p11, subdiv, alpha)) emitted = true
                        if (emitSubdividedTriangle(builder, mat, clipMat, camPos, p00, p11, p01, subdiv, alpha)) emitted = true
                    }
                }
            }
        }

        if (!emitted) {
            builder.endOrDiscardIfEmpty()
            return
        }

        RenderSystem.enableDepthTest()
        RenderSystem.disableCull()
        if (alpha >= 0.999f) {
            RenderSystem.disableBlend()
        } else {
            RenderSystem.enableBlend()
            RenderSystem.defaultBlendFunc()
        }
        RenderSystem.setShader { GameRenderer.getPositionTexColorShader() }
        RenderSystem.setShaderTexture(0, fbo.colorTextureId)
        try {
            BufferUploader.drawWithShader(builder.end())
        } finally {
            RenderSystem.enableBlend()
            RenderSystem.defaultBlendFunc()
            RenderSystem.enableCull()
        }
    }

    private fun emitSubdividedTriangle(
        builder: BufferBuilder,
        mat: Matrix4f,
        clipMat: Matrix4f,
        camPos: Vec3,
        a: Vec3,
        b: Vec3,
        c: Vec3,
        n: Int,
        alpha: Float,
    ): Boolean {
        if (n <= 1) {
            return emitProjectedTri(builder, mat, clipMat, camPos, a, b, c, alpha)
        }
        val stride = n + 1
        val size = stride * stride
        val vx = FloatArray(size)
        val vy = FloatArray(size)
        val vz = FloatArray(size)
        val uu = FloatArray(size)
        val vv = FloatArray(size)
        val valid = BooleanArray(size)
        val tmp = Vector4f()

        for (row in 0..n) {
            for (col in 0..(n - row)) {
                val idx = row * stride + col
                val wb = col.toDouble() / n
                val wc = row.toDouble() / n
                val wa = 1.0 - wb - wc
                val x = (a.x * wa + b.x * wb + c.x * wc - camPos.x).toFloat()
                val y = (a.y * wa + b.y * wb + c.y * wc - camPos.y).toFloat()
                val z = (a.z * wa + b.z * wb + c.z * wc - camPos.z).toFloat()
                vx[idx] = x
                vy[idx] = y
                vz[idx] = z
                tmp.set(x, y, z, 1f).mul(clipMat)
                if (tmp.w > 0.01f) {
                    valid[idx] = true
                    uu[idx] = (tmp.x / tmp.w) * 0.5f + 0.5f
                    vv[idx] = (tmp.y / tmp.w) * 0.5f + 0.5f
                }
            }
        }

        var any = false
        for (row in 0 until n) {
            for (col in 0 until (n - row)) {
                val i0 = row * stride + col
                val i1 = i0 + 1
                val i2 = (row + 1) * stride + col
                if (valid[i0] && valid[i1] && valid[i2]) {
                    emitTriDegenerateQuad(builder, mat, vx, vy, vz, uu, vv, i0, i1, i2, alpha)
                    any = true
                }
                if (col + 1 < n - row) {
                    val i3 = (row + 1) * stride + col + 1
                    if (valid[i1] && valid[i3] && valid[i2]) {
                        emitTriDegenerateQuad(builder, mat, vx, vy, vz, uu, vv, i1, i3, i2, alpha)
                        any = true
                    }
                }
            }
        }
        return any
    }

    private fun emitProjectedTri(
        builder: BufferBuilder,
        mat: Matrix4f,
        clipMat: Matrix4f,
        camPos: Vec3,
        a: Vec3,
        b: Vec3,
        c: Vec3,
        alpha: Float,
    ): Boolean {
        val ax = (a.x - camPos.x).toFloat(); val ay = (a.y - camPos.y).toFloat(); val az = (a.z - camPos.z).toFloat()
        val bx = (b.x - camPos.x).toFloat(); val by = (b.y - camPos.y).toFloat(); val bz = (b.z - camPos.z).toFloat()
        val cx = (c.x - camPos.x).toFloat(); val cy = (c.y - camPos.y).toFloat(); val cz = (c.z - camPos.z).toFloat()
        val ca = Vector4f(ax, ay, az, 1f).mul(clipMat)
        val cb = Vector4f(bx, by, bz, 1f).mul(clipMat)
        val cc = Vector4f(cx, cy, cz, 1f).mul(clipMat)
        if (ca.w <= 0.01f || cb.w <= 0.01f || cc.w <= 0.01f) return false
        val ua = (ca.x / ca.w) * 0.5f + 0.5f; val va = (ca.y / ca.w) * 0.5f + 0.5f
        val ub = (cb.x / cb.w) * 0.5f + 0.5f; val vb = (cb.y / cb.w) * 0.5f + 0.5f
        val uc = (cc.x / cc.w) * 0.5f + 0.5f; val vc = (cc.y / cc.w) * 0.5f + 0.5f
        builder.vertex(mat, ax, ay, az).uv(ua, va).color(1f, 1f, 1f, alpha).endVertex()
        builder.vertex(mat, bx, by, bz).uv(ub, vb).color(1f, 1f, 1f, alpha).endVertex()
        builder.vertex(mat, cx, cy, cz).uv(uc, vc).color(1f, 1f, 1f, alpha).endVertex()
        builder.vertex(mat, cx, cy, cz).uv(uc, vc).color(1f, 1f, 1f, alpha).endVertex()
        return true
    }

    private fun emitTriDegenerateQuad(
        builder: BufferBuilder,
        mat: Matrix4f,
        vx: FloatArray, vy: FloatArray, vz: FloatArray,
        uu: FloatArray, vv: FloatArray,
        i0: Int, i1: Int, i2: Int,
        alpha: Float,
    ) {
        builder.vertex(mat, vx[i0], vy[i0], vz[i0]).uv(uu[i0], vv[i0]).color(1f, 1f, 1f, alpha).endVertex()
        builder.vertex(mat, vx[i1], vy[i1], vz[i1]).uv(uu[i1], vv[i1]).color(1f, 1f, 1f, alpha).endVertex()
        builder.vertex(mat, vx[i2], vy[i2], vz[i2]).uv(uu[i2], vv[i2]).color(1f, 1f, 1f, alpha).endVertex()
        builder.vertex(mat, vx[i2], vy[i2], vz[i2]).uv(uu[i2], vv[i2]).color(1f, 1f, 1f, alpha).endVertex()
    }

    /**
     * 在窗口局部 2D 平面用耳切法将任意简单多边形（含凹多边形）剖分为三角形顶点列表。
     */
    private fun triangulateOutline(
        points: List<Vec3>,
        origin: Vec3,
        right: Vec3,
        up: Vec3,
    ): List<Vec3> {
        val n = points.size
        if (n < 3) return emptyList()
        if (n == 3) return points

        val px = DoubleArray(n)
        val py = DoubleArray(n)
        for (i in 0 until n) {
            val d = points[i].subtract(origin)
            px[i] = d.dot(right)
            py[i] = d.dot(up)
        }

        var area2 = 0.0
        for (i in 0 until n) {
            val j = (i + 1) % n
            area2 += px[i] * py[j] - px[j] * py[i]
        }
        val order = if (area2 >= 0.0) (0 until n).toMutableList() else (n - 1 downTo 0).toMutableList()
        val out = ArrayList<Vec3>((n - 2) * 3)

        while (order.size > 3) {
            var clipped = false
            val m = order.size
            for (k in 0 until m) {
                val iPrev = order[(k - 1 + m) % m]
                val iCurr = order[k]
                val iNext = order[(k + 1) % m]
                val cross = cross2d(px[iPrev], py[iPrev], px[iCurr], py[iCurr], px[iNext], py[iNext])
                if (cross <= 1.0e-8) continue

                var containsOther = false
                for (t in 0 until m) {
                    val idx = order[t]
                    if (idx == iPrev || idx == iCurr || idx == iNext) continue
                    if (pointInTri2d(
                            px[idx], py[idx],
                            px[iPrev], py[iPrev],
                            px[iCurr], py[iCurr],
                            px[iNext], py[iNext],
                        )
                    ) {
                        containsOther = true
                        break
                    }
                }
                if (containsOther) continue

                out.add(points[iPrev])
                out.add(points[iCurr])
                out.add(points[iNext])
                order.removeAt(k)
                clipped = true
                break
            }
            if (!clipped) {
                // 退化/自交多边形兜底三角扇
                val root = order[0]
                for (k in 1 until order.size - 1) {
                    out.add(points[root])
                    out.add(points[order[k]])
                    out.add(points[order[k + 1]])
                }
                return out
            }
        }

        out.add(points[order[0]])
        out.add(points[order[1]])
        out.add(points[order[2]])
        return out
    }

    private fun cross2d(ax: Double, ay: Double, bx: Double, by: Double, cx: Double, cy: Double): Double =
        (bx - ax) * (cy - ay) - (by - ay) * (cx - ax)

    private fun pointInTri2d(
        px: Double, py: Double,
        ax: Double, ay: Double,
        bx: Double, by: Double,
        cx: Double, cy: Double,
    ): Boolean {
        val c1 = cross2d(ax, ay, bx, by, px, py)
        val c2 = cross2d(bx, by, cx, cy, px, py)
        val c3 = cross2d(cx, cy, ax, ay, px, py)
        return c1 >= -1.0e-7 && c2 >= -1.0e-7 && c3 >= -1.0e-7
    }

    fun clearCache() {
        for (pair in fboCache.values) {
            pair.destroy()
        }
        fboCache.clear()
        loggedErrors.clear()
        activeTargetOrigin = null
        activeIntoNormal = null
        activeClipPlaneValid = false
    }

    private fun isFiniteVec(v: Vec3): Boolean =
        v.x.isFinite() && v.y.isFinite() && v.z.isFinite()

    private fun isFiniteMat(m: Matrix4f): Boolean =
        m.m00().isFinite() && m.m01().isFinite() && m.m02().isFinite() && m.m03().isFinite() &&
            m.m10().isFinite() && m.m11().isFinite() && m.m12().isFinite() && m.m13().isFinite() &&
            m.m20().isFinite() && m.m21().isFinite() && m.m22().isFinite() && m.m23().isFinite() &&
            m.m30().isFinite() && m.m31().isFinite() && m.m32().isFinite() && m.m33().isFinite()

    private fun getOrCreateBufferPair(id: Long, w: Int, h: Int): PortalBufferPair {
        val existing = fboCache[id]
        if (existing != null) {
            if (existing.back.width != w || existing.back.height != h) {
                existing.back.resize(w, h, Minecraft.ON_OSX)
            }
            return existing
        }
        val created = PortalBufferPair(
            front = TextureTarget(w, h, true, Minecraft.ON_OSX),
            back = TextureTarget(w, h, true, Minecraft.ON_OSX),
        )
        fboCache[id] = created
        return created
    }

    private fun applyObliqueClip(
        origProj: Matrix4f,
        viewRot: Matrix4f,
        planePointWorld: Vec3,
        intoPortalNormalWorld: Vec3,
        virtPos: Vec3,
    ): Matrix4f {
        val pRel = planePointWorld.subtract(virtPos)
        val pView = Vector4f(pRel.x.toFloat(), pRel.y.toFloat(), pRel.z.toFloat(), 1f).mul(viewRot)
        val nView = Vector4f(
            intoPortalNormalWorld.x.toFloat(),
            intoPortalNormalWorld.y.toFloat(),
            intoPortalNormalWorld.z.toFloat(),
            0f,
        ).mul(viewRot)
        val len = kotlin.math.sqrt((nView.x * nView.x + nView.y * nView.y + nView.z * nView.z).toDouble()).toFloat()
        if (len < 1e-4f) return Matrix4f(origProj)
        nView.div(len)

        val d = -(nView.x * pView.x + nView.y * pView.y + nView.z * pView.z)
        val clipPlane = Vector4f(nView.x, nView.y, nView.z, d)
        if (clipPlane.z > -0.05f) return Matrix4f(origProj)

        val invProj = Matrix4f(origProj).invert()
        val qClip = Vector4f(sign(clipPlane.x), sign(clipPlane.y), 1f, 1f)
        val qView = qClip.mul(invProj)

        val row4 = Vector4f()
        origProj.getRow(3, row4)
        val denom = clipPlane.dot(qView)
        if (abs(denom) < 1e-5f) return Matrix4f(origProj)

        val scale = (2.0f * row4.dot(qView)) / denom
        if (!scale.isFinite() || scale <= 0f) return Matrix4f(origProj)

        val newRow3 = Vector4f(clipPlane).mul(scale).sub(row4)
        return Matrix4f(origProj).setRow(2, newRow3)
    }
}
