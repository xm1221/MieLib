package cn.xm1221.MieLib.client.render

import cn.xm1221.MieLib.render.RenderEntry
import cn.xm1221.MieLib.render.RenderShape
import cn.xm1221.MieLib.render.RenderStyle
import cn.xm1221.MieLib.render.WindowMesh
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexConsumer
import net.minecraft.client.renderer.MultiBufferSource
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import kotlin.math.abs
import kotlin.math.roundToLong

internal object ShapeRenderer {
    fun resolveColor(style: RenderStyle, worldPos: Vec3, timeFloat: Float): Triple<Float, Float, Float> {
        val rgb = style.rgb
        if (rgb != null) {
            return Triple(
                rgb.x.toFloat().coerceIn(0f, 1f),
                rgb.y.toFloat().coerceIn(0f, 1f),
                rgb.z.toFloat().coerceIn(0f, 1f),
            )
        }
        val packed = style.pigment.colorProvider.getColor(timeFloat, worldPos)
        val r = ((packed ushr 16) and 0xFF) / 255f
        val g = ((packed ushr 8) and 0xFF) / 255f
        val b = (packed and 0xFF) / 255f
        return Triple(r, g, b)
    }

    fun render(
        poseStack: PoseStack,
        bufferSource: MultiBufferSource,
        camPos: Vec3,
        timeFloat: Float,
        entry: RenderEntry,
    ) {
        val style = entry.style
        val alpha = style.alpha.coerceIn(0f, 1f)
        if (alpha <= 0.002f) return

        val anchor = entry.shape.anchorPos()
        val (r, g, b) = resolveColor(style, anchor, timeFloat)
        val renderType = if (style.glow > 0f) MieRenderTypes.ADDITIVE_QUADS else MieRenderTypes.TRANSLUCENT_QUADS
        val consumer = bufferSource.getBuffer(renderType)
        val mat = poseStack.last().pose()

        when (val shape = entry.shape) {
            is RenderShape.Polyline -> drawPolyline(mat, consumer, camPos, shape.points, style, r, g, b, alpha)
            is RenderShape.Polygon -> drawPolygon(mat, consumer, camPos, shape.points, style, r, g, b, alpha)
            is RenderShape.Surface -> drawSurface(mat, consumer, camPos, shape.cols, shape.rows, shape.points, style, r, g, b, alpha)
            is RenderShape.Window -> drawWindowFrame(mat, consumer, camPos, shape, style, r, g, b, alpha)
            is RenderShape.Vista -> Unit
        }
    }

    private fun drawPolyline(
        mat: Matrix4f,
        consumer: VertexConsumer,
        camPos: Vec3,
        points: List<Vec3>,
        style: RenderStyle,
        r: Float,
        g: Float,
        b: Float,
        alpha: Float,
    ) {
        if (points.size < 2) return
        val halfW = style.width.toDouble()
        for (i in 0 until points.size - 1) {
            emitBillboardSegment(mat, consumer, camPos, points[i], points[i + 1], halfW, r, g, b, alpha)
        }
        for (i in 1 until points.size - 1) {
            emitJointCap(mat, consumer, camPos, points[i], halfW * 1.05, r, g, b, alpha)
        }
        if (style.glow > 0f) {
            val haloAlpha = haloAlpha(alpha, style.glow)
            if (haloAlpha > 0.002f) {
                val haloW = halfW * haloWidthScale(style.glow)
                for (i in 0 until points.size - 1) {
                    emitBillboardSegment(mat, consumer, camPos, points[i], points[i + 1], haloW, r, g, b, haloAlpha)
                }
                for (i in 1 until points.size - 1) {
                    emitJointCap(mat, consumer, camPos, points[i], haloW * 1.05, r, g, b, haloAlpha)
                }
            }
        }
    }

    private fun drawPolygon(
        mat: Matrix4f,
        consumer: VertexConsumer,
        camPos: Vec3,
        points: List<Vec3>,
        style: RenderStyle,
        r: Float,
        g: Float,
        b: Float,
        alpha: Float,
    ) {
        val triCount = points.size / 3
        val glow = style.glow
        val haloAlpha = if (glow > 0f) haloAlpha(alpha, glow) else 0f
        val edgeW = style.width.toDouble() * haloWidthScale(glow)

        for (t in 0 until triCount) {
            val p0 = points[t * 3]
            val p1 = points[t * 3 + 1]
            val p2 = points[t * 3 + 2]
            emitTriangleAsQuad(mat, consumer, camPos, p0, p1, p2, r, g, b, alpha)
            if (glow > 0f && haloAlpha > 0.002f) {
                emitBillboardSegment(mat, consumer, camPos, p0, p1, edgeW, r, g, b, haloAlpha)
                emitBillboardSegment(mat, consumer, camPos, p1, p2, edgeW, r, g, b, haloAlpha)
                emitBillboardSegment(mat, consumer, camPos, p2, p0, edgeW, r, g, b, haloAlpha)
            }
        }
    }

    private fun drawSurface(
        mat: Matrix4f,
        consumer: VertexConsumer,
        camPos: Vec3,
        cols: Int,
        rows: Int,
        points: List<Vec3>,
        style: RenderStyle,
        r: Float,
        g: Float,
        b: Float,
        alpha: Float,
    ) {
        if (cols < 2 || rows < 2 || points.size < cols * rows) return
        for (row in 0 until rows - 1) {
            val rowBase = row * cols
            val nextBase = (row + 1) * cols
            for (col in 0 until cols - 1) {
                val p00 = points[rowBase + col]
                val p10 = points[rowBase + col + 1]
                val p11 = points[nextBase + col + 1]
                val p01 = points[nextBase + col]
                emitQuadRaw(
                    mat, consumer,
                    p00.x - camPos.x, p00.y - camPos.y, p00.z - camPos.z,
                    p10.x - camPos.x, p10.y - camPos.y, p10.z - camPos.z,
                    p11.x - camPos.x, p11.y - camPos.y, p11.z - camPos.z,
                    p01.x - camPos.x, p01.y - camPos.y, p01.z - camPos.z,
                    r, g, b, alpha,
                )
            }
        }

        if (style.glow > 0f) {
            val haloAlpha = haloAlpha(alpha, style.glow)
            if (haloAlpha > 0.002f) {
                val edgeW = style.width.toDouble() * haloWidthScale(style.glow)
                for (col in 0 until cols - 1) {
                    emitBillboardSegment(mat, consumer, camPos, points[col], points[col + 1], edgeW, r, g, b, haloAlpha)
                    val bot = (rows - 1) * cols + col
                    emitBillboardSegment(mat, consumer, camPos, points[bot], points[bot + 1], edgeW, r, g, b, haloAlpha)
                }
                for (row in 0 until rows - 1) {
                    emitBillboardSegment(mat, consumer, camPos, points[row * cols], points[(row + 1) * cols], edgeW, r, g, b, haloAlpha)
                    emitBillboardSegment(mat, consumer, camPos, points[row * cols + cols - 1], points[(row + 1) * cols + cols - 1], edgeW, r, g, b, haloAlpha)
                }
            }
        }
    }

    private data class VKey(val x: Long, val y: Long, val z: Long) : Comparable<VKey> {
        override fun compareTo(other: VKey): Int {
            val dx = x.compareTo(other.x)
            if (dx != 0) return dx
            val dy = y.compareTo(other.y)
            return if (dy != 0) dy else z.compareTo(other.z)
        }
    }

    private fun quantize(v: Vec3): VKey =
        VKey((v.x * 1000.0).roundToLong(), (v.y * 1000.0).roundToLong(), (v.z * 1000.0).roundToLong())

    private fun drawWindowFrame(
        mat: Matrix4f,
        consumer: VertexConsumer,
        camPos: Vec3,
        window: RenderShape.Window,
        style: RenderStyle,
        r: Float,
        g: Float,
        b: Float,
        alpha: Float,
    ) {
        if (style.width <= 0.001f) return
        val halfW = style.width.toDouble()
        val haloAlpha = if (style.glow > 0f) haloAlpha(alpha, style.glow) else 0f
        val haloW = halfW * haloWidthScale(style.glow)

        when (val mesh = window.mesh) {
            is WindowMesh.Outline -> {
                val pts = mesh.points
                if (pts.size < 2) return
                for (i in pts.indices) {
                    emitBillboardSegment(mat, consumer, camPos, pts[i], pts[(i + 1) % pts.size], halfW, r, g, b, alpha)
                    emitJointCap(mat, consumer, camPos, pts[i], halfW * 1.1, r, g, b, alpha)
                }
                if (haloAlpha > 0.002f) {
                    for (i in pts.indices) {
                        emitBillboardSegment(mat, consumer, camPos, pts[i], pts[(i + 1) % pts.size], haloW, r, g, b, haloAlpha)
                        emitJointCap(mat, consumer, camPos, pts[i], haloW * 1.1, r, g, b, haloAlpha)
                    }
                }
            }
            is WindowMesh.Grid -> {
                val cols = mesh.cols
                val rows = mesh.rows
                val pts = mesh.points
                if (cols < 2 || rows < 2 || pts.size < cols * rows) return
                val edges = ArrayList<Pair<Vec3, Vec3>>()
                for (c in 0 until cols - 1) {
                    edges.add(pts[c] to pts[c + 1])
                    val bot = (rows - 1) * cols + c
                    edges.add(pts[bot] to pts[bot + 1])
                }
                for (row in 0 until rows - 1) {
                    edges.add(pts[row * cols] to pts[(row + 1) * cols])
                    edges.add(pts[row * cols + cols - 1] to pts[(row + 1) * cols + cols - 1])
                }
                for ((p, q) in edges) {
                    emitBillboardSegment(mat, consumer, camPos, p, q, halfW, r, g, b, alpha)
                }
                if (haloAlpha > 0.002f) {
                    for ((p, q) in edges) {
                        emitBillboardSegment(mat, consumer, camPos, p, q, haloW, r, g, b, haloAlpha)
                    }
                }
            }
            is WindowMesh.Triangles -> {
                val pts = mesh.points
                val edgeCounts = LinkedHashMap<Pair<VKey, VKey>, Pair<Int, Pair<Vec3, Vec3>>>()
                for (i in 0 until pts.size / 3) {
                    val p0 = pts[i * 3]
                    val p1 = pts[i * 3 + 1]
                    val p2 = pts[i * 3 + 2]
                    val pairs = arrayOf(p0 to p1, p1 to p2, p2 to p0)
                    for ((a, z) in pairs) {
                        val ka = quantize(a)
                        val kz = quantize(z)
                        val edgeKey = if (ka <= kz) ka to kz else kz to ka
                        val prev = edgeCounts[edgeKey]
                        edgeCounts[edgeKey] = if (prev == null) 1 to (a to z) else (prev.first + 1) to prev.second
                    }
                }
                for ((_, entryPair) in edgeCounts) {
                    if (entryPair.first != 1) continue
                    val (a, z) = entryPair.second
                    emitBillboardSegment(mat, consumer, camPos, a, z, halfW, r, g, b, alpha)
                    if (haloAlpha > 0.002f) {
                        emitBillboardSegment(mat, consumer, camPos, a, z, haloW, r, g, b, haloAlpha)
                    }
                }
            }
        }
    }

    private fun emitBillboardSegment(
        mat: Matrix4f,
        consumer: VertexConsumer,
        camPos: Vec3,
        a: Vec3,
        b: Vec3,
        halfWidth: Double,
        r: Float,
        g: Float,
        blue: Float,
        alpha: Float,
    ) {
        val dir = b.subtract(a)
        if (dir.lengthSqr() < 1.0e-8) return
        val mid = a.add(b).scale(0.5)
        val toCam = camPos.subtract(mid)
        var side = dir.cross(toCam)
        if (side.lengthSqr() < 1.0e-8) {
            side = dir.cross(Vec3(0.0, 1.0, 0.0))
            if (side.lengthSqr() < 1.0e-8) {
                side = dir.cross(Vec3(1.0, 0.0, 0.0))
            }
        }
        side = side.normalize().scale(halfWidth)

        val ax = a.x - camPos.x
        val ay = a.y - camPos.y
        val az = a.z - camPos.z
        val bx = b.x - camPos.x
        val by = b.y - camPos.y
        val bz = b.z - camPos.z

        emitQuadRaw(
            mat, consumer,
            ax + side.x, ay + side.y, az + side.z,
            bx + side.x, by + side.y, bz + side.z,
            bx - side.x, by - side.y, bz - side.z,
            ax - side.x, ay - side.y, az - side.z,
            r, g, blue, alpha,
        )
    }

    /**
     * 在折线拐点绘制面向镜头的正八边形衔接片，消除锐角外侧缺口。
     */
    private fun emitJointCap(
        mat: Matrix4f,
        consumer: VertexConsumer,
        camPos: Vec3,
        p: Vec3,
        radius: Double,
        r: Float,
        g: Float,
        b: Float,
        alpha: Float,
    ) {
        val toCam = camPos.subtract(p)
        if (toCam.lengthSqr() < 1.0e-8) return
        val n = toCam.normalize()
        val ref = if (abs(n.y) < 0.9) Vec3(0.0, 1.0, 0.0) else Vec3(1.0, 0.0, 0.0)
        val u = n.cross(ref).normalize().scale(radius)
        val v = u.cross(n).normalize().scale(radius)

        val cx = p.x - camPos.x
        val cy = p.y - camPos.y
        val cz = p.z - camPos.z

        val d = 0.7071067811865476
        val pts = arrayOf(
            Vec3(cx + u.x, cy + u.y, cz + u.z),
            Vec3(cx + (u.x + v.x) * d, cy + (u.y + v.y) * d, cz + (u.z + v.z) * d),
            Vec3(cx + v.x, cy + v.y, cz + v.z),
            Vec3(cx + (-u.x + v.x) * d, cy + (-u.y + v.y) * d, cz + (-u.z + v.z) * d),
            Vec3(cx - u.x, cy - u.y, cz - u.z),
            Vec3(cx + (-u.x - v.x) * d, cy + (-u.y - v.y) * d, cz + (-u.z - v.z) * d),
            Vec3(cx - v.x, cy - v.y, cz - v.z),
            Vec3(cx + (u.x - v.x) * d, cy + (u.y - v.y) * d, cz + (u.z - v.z) * d),
        )
        // 用 3 个扇形四边形拼出完整正八边形
        for (k in intArrayOf(0, 2, 4)) {
            val p1 = pts[k]
            val p2 = pts[(k + 1) % 8]
            val p3 = pts[(k + 2) % 8]
            emitQuadRaw(
                mat, consumer,
                cx, cy, cz,
                p1.x, p1.y, p1.z,
                p2.x, p2.y, p2.z,
                p3.x, p3.y, p3.z,
                r, g, b, alpha,
            )
        }
        val p6 = pts[6]
        val p7 = pts[7]
        val p0 = pts[0]
        emitQuadRaw(
            mat, consumer,
            cx, cy, cz,
            p6.x, p6.y, p6.z,
            p7.x, p7.y, p7.z,
            p0.x, p0.y, p0.z,
            r, g, b, alpha,
        )
    }

    private fun emitTriangleAsQuad(
        mat: Matrix4f,
        consumer: VertexConsumer,
        camPos: Vec3,
        p0: Vec3,
        p1: Vec3,
        p2: Vec3,
        r: Float,
        g: Float,
        b: Float,
        alpha: Float,
    ) {
        val x0 = p0.x - camPos.x
        val y0 = p0.y - camPos.y
        val z0 = p0.z - camPos.z
        val x1 = p1.x - camPos.x
        val y1 = p1.y - camPos.y
        val z1 = p1.z - camPos.z
        val x2 = p2.x - camPos.x
        val y2 = p2.y - camPos.y
        val z2 = p2.z - camPos.z
        emitQuadRaw(mat, consumer, x0, y0, z0, x1, y1, z1, x2, y2, z2, x2, y2, z2, r, g, b, alpha)
    }

    private fun emitQuadRaw(
        mat: Matrix4f,
        consumer: VertexConsumer,
        x0: Double, y0: Double, z0: Double,
        x1: Double, y1: Double, z1: Double,
        x2: Double, y2: Double, z2: Double,
        x3: Double, y3: Double, z3: Double,
        r: Float, g: Float, b: Float, a: Float,
    ) {
        consumer.vertex(mat, x0.toFloat(), y0.toFloat(), z0.toFloat()).color(r, g, b, a).endVertex()
        consumer.vertex(mat, x1.toFloat(), y1.toFloat(), z1.toFloat()).color(r, g, b, a).endVertex()
        consumer.vertex(mat, x2.toFloat(), y2.toFloat(), z2.toFloat()).color(r, g, b, a).endVertex()
        consumer.vertex(mat, x3.toFloat(), y3.toFloat(), z3.toFloat()).color(r, g, b, a).endVertex()
    }

    private fun haloAlpha(alpha: Float, glow: Float): Float =
        (alpha * 0.3f * glow.coerceIn(0f, 1f)).coerceIn(0f, 1f)

    private fun haloWidthScale(glow: Float): Double =
        1.8 + 0.6 * glow.coerceAtMost(2f).toDouble()
}
