package cn.xm1221.MieLib.render

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.DoubleTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.world.phys.Vec3
import kotlin.math.abs

/**
 * 观察窗的几何网格描述，支持任意平面多边形轮廓、任意 3D 三角网格或参数曲面网格。
 */
sealed class WindowMesh {
    data class Outline(val points: List<Vec3>) : WindowMesh()

    data class Triangles(val points: List<Vec3>) : WindowMesh()

    data class Grid(val cols: Int, val rows: Int, val points: List<Vec3>) : WindowMesh()

    data class PlaneBasis(
        val origin: Vec3,
        val right: Vec3,
        val up: Vec3,
        val normal: Vec3,
        val isPlanar: Boolean,
    )

    fun allPoints(): List<Vec3> = when (this) {
        is Outline -> points
        is Triangles -> points
        is Grid -> points
    }

    fun computeBasis(): PlaneBasis {
        val pts = allPoints()
        if (pts.isEmpty()) {
            return PlaneBasis(Vec3.ZERO, Vec3(1.0, 0.0, 0.0), Vec3(0.0, 1.0, 0.0), Vec3(0.0, 0.0, 1.0), true)
        }
        var sx = 0.0
        var sy = 0.0
        var sz = 0.0
        for (p in pts) {
            sx += p.x
            sy += p.y
            sz += p.z
        }
        val origin = Vec3(sx / pts.size, sy / pts.size, sz / pts.size)

        var nx = 0.0
        var ny = 0.0
        var nz = 0.0
        when (this) {
            is Outline -> {
                for (i in points.indices) {
                    val a = points[i].subtract(origin)
                    val b = points[(i + 1) % points.size].subtract(origin)
                    val c = a.cross(b)
                    nx += c.x
                    ny += c.y
                    nz += c.z
                }
            }
            is Triangles -> {
                for (i in 0 until points.size / 3) {
                    val e1 = points[i * 3 + 1].subtract(points[i * 3])
                    val e2 = points[i * 3 + 2].subtract(points[i * 3])
                    val c = e1.cross(e2)
                    nx += c.x
                    ny += c.y
                    nz += c.z
                }
            }
            is Grid -> {
                for (r in 0 until rows - 1) {
                    for (c in 0 until cols - 1) {
                        val p00 = points[r * cols + c]
                        val p10 = points[r * cols + c + 1]
                        val p01 = points[(r + 1) * cols + c]
                        val cross = p10.subtract(p00).cross(p01.subtract(p00))
                        nx += cross.x
                        ny += cross.y
                        nz += cross.z
                    }
                }
            }
        }

        val nVec = Vec3(nx, ny, nz)
        val hasNormal = nVec.lengthSqr() >= 1.0e-8
        val normal = if (hasNormal) nVec.normalize() else Vec3(0.0, 0.0, 1.0)
        val isPlanar = hasNormal && pts.all { abs(it.subtract(origin).dot(normal)) < 0.05 }

        val refUp = if (abs(normal.y) < 0.98) Vec3(0.0, 1.0, 0.0) else Vec3(1.0, 0.0, 0.0)
        val right = refUp.cross(normal).normalize()
        val up = normal.cross(right).normalize()
        return PlaneBasis(origin, right, up, normal, isPlanar)
    }

    fun toTag(): CompoundTag = CompoundTag().apply {
        when (this@WindowMesh) {
            is Outline -> {
                putByte(KEY_TYPE, TYPE_OUTLINE)
                put(KEY_POINTS, writePoints(points))
            }
            is Triangles -> {
                putByte(KEY_TYPE, TYPE_TRIANGLES)
                put(KEY_POINTS, writePoints(points))
            }
            is Grid -> {
                putByte(KEY_TYPE, TYPE_GRID)
                putInt(KEY_COLS, cols)
                putInt(KEY_ROWS, rows)
                put(KEY_POINTS, writePoints(points))
            }
        }
    }

    fun encode(buf: FriendlyByteBuf) {
        when (this) {
            is Outline -> {
                buf.writeByte(TYPE_OUTLINE.toInt())
                buf.writeVarInt(points.size)
                for (p in points) writeVec3Buf(buf, p)
            }
            is Triangles -> {
                buf.writeByte(TYPE_TRIANGLES.toInt())
                buf.writeVarInt(points.size)
                for (p in points) writeVec3Buf(buf, p)
            }
            is Grid -> {
                buf.writeByte(TYPE_GRID.toInt())
                buf.writeVarInt(cols)
                buf.writeVarInt(rows)
                buf.writeVarInt(points.size)
                for (p in points) writeVec3Buf(buf, p)
            }
        }
    }

    companion object {
        private const val TYPE_OUTLINE: Byte = 0
        private const val TYPE_TRIANGLES: Byte = 1
        private const val TYPE_GRID: Byte = 2

        private const val KEY_TYPE = "type"
        private const val KEY_POINTS = "points"
        private const val KEY_COLS = "cols"
        private const val KEY_ROWS = "rows"

        fun fromTag(tag: CompoundTag): WindowMesh {
            return when (tag.getByte(KEY_TYPE)) {
                TYPE_OUTLINE -> Outline(readPoints(tag.getList(KEY_POINTS, Tag.TAG_LIST.toInt())))
                TYPE_TRIANGLES -> Triangles(readPoints(tag.getList(KEY_POINTS, Tag.TAG_LIST.toInt())))
                TYPE_GRID -> Grid(
                    cols = tag.getInt(KEY_COLS).coerceAtLeast(2),
                    rows = tag.getInt(KEY_ROWS).coerceAtLeast(2),
                    points = readPoints(tag.getList(KEY_POINTS, Tag.TAG_LIST.toInt())),
                )
                else -> throw IllegalArgumentException("Unknown WindowMesh type: ${tag.getByte(KEY_TYPE)}")
            }
        }

        fun decode(buf: FriendlyByteBuf): WindowMesh {
            return when (val type = buf.readByte()) {
                TYPE_OUTLINE -> {
                    val n = buf.readVarInt()
                    Outline(List(n) { readVec3Buf(buf) })
                }
                TYPE_TRIANGLES -> {
                    val n = buf.readVarInt()
                    Triangles(List(n) { readVec3Buf(buf) })
                }
                TYPE_GRID -> {
                    val cols = buf.readVarInt()
                    val rows = buf.readVarInt()
                    val n = buf.readVarInt()
                    Grid(cols, rows, List(n) { readVec3Buf(buf) })
                }
                else -> throw IllegalArgumentException("Unknown WindowMesh packet type: $type")
            }
        }

        private fun writePoints(points: List<Vec3>): ListTag = ListTag().apply {
            for (p in points) {
                add(ListTag().apply {
                    add(DoubleTag.valueOf(p.x))
                    add(DoubleTag.valueOf(p.y))
                    add(DoubleTag.valueOf(p.z))
                })
            }
        }

        private fun readPoints(list: ListTag): List<Vec3> = List(list.size) { i ->
            val l = list.getList(i)
            if (l.size < 3) Vec3.ZERO else Vec3(l.getDouble(0), l.getDouble(1), l.getDouble(2))
        }

        private fun writeVec3Buf(buf: FriendlyByteBuf, v: Vec3) {
            buf.writeDouble(v.x)
            buf.writeDouble(v.y)
            buf.writeDouble(v.z)
        }

        private fun readVec3Buf(buf: FriendlyByteBuf): Vec3 =
            Vec3(buf.readDouble(), buf.readDouble(), buf.readDouble())
    }
}
