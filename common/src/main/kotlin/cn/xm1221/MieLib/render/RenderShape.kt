package cn.xm1221.MieLib.render

import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.DoubleTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.Tag
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.resources.ResourceLocation
import net.minecraft.world.phys.Vec3
import kotlin.math.max

/**
 * 服务端定义的世界内自定义渲染几何/全息/观察窗形态。
 */
sealed class RenderShape {
    data class Polyline(val points: List<Vec3>) : RenderShape()

    data class Polygon(val points: List<Vec3>) : RenderShape()

    data class Surface(
        val cols: Int,
        val rows: Int,
        val points: List<Vec3>,
    ) : RenderShape()

    data class Vista(val sceneId: Long, val origin: Vec3, val scale: Double) : RenderShape()

    data class Window(
        val mesh: WindowMesh,
        val origin: Vec3,
        val right: Vec3,
        val up: Vec3,
        val isPlanar: Boolean,
        val targetOrigin: Vec3,
        val targetRight: Vec3,
        val targetUp: Vec3,
        val vistaId: Long = -1L,
        val targetDimension: ResourceLocation? = null,
    ) : RenderShape()

    fun anchorPos(): Vec3 = when (this) {
        is Polyline -> centroid(points)
        is Polygon -> centroid(points)
        is Surface -> centroid(points)
        is Vista -> origin
        is Window -> origin
    }

    fun maxExtent(): Double = when (this) {
        is Polyline -> boundingMaxExtent(points)
        is Polygon -> boundingMaxExtent(points)
        is Surface -> boundingMaxExtent(points)
        is Vista -> scale
        is Window -> boundingMaxExtent(mesh.allPoints())
    }

    fun toTag(): CompoundTag {
        val tag = CompoundTag()
        when (this) {
            is Polyline -> {
                tag.putByte(KEY_TYPE, TYPE_POLYLINE)
                tag.put(KEY_POINTS, writePoints(points))
            }
            is Polygon -> {
                tag.putByte(KEY_TYPE, TYPE_POLYGON)
                tag.put(KEY_POINTS, writePoints(points))
            }
            is Surface -> {
                tag.putByte(KEY_TYPE, TYPE_SURFACE)
                tag.putInt(KEY_COLS, cols)
                tag.putInt(KEY_ROWS, rows)
                tag.put(KEY_POINTS, writePoints(points))
            }
            is Vista -> {
                tag.putByte(KEY_TYPE, TYPE_VISTA)
                tag.putLong(KEY_SCENE_ID, sceneId)
                tag.put(KEY_ORIGIN, writeVec3(origin))
                tag.putDouble(KEY_SCALE, scale)
            }
            is Window -> {
                tag.putByte(KEY_TYPE, TYPE_WINDOW)
                tag.put(KEY_MESH, mesh.toTag())
                tag.put(KEY_ORIGIN, writeVec3(origin))
                tag.put(KEY_RIGHT, writeVec3(right))
                tag.put(KEY_UP, writeVec3(up))
                tag.putBoolean(KEY_PLANAR, isPlanar)
                tag.put(KEY_TARGET_ORIGIN, writeVec3(targetOrigin))
                tag.put(KEY_TARGET_RIGHT, writeVec3(targetRight))
                tag.put(KEY_TARGET_UP, writeVec3(targetUp))
                tag.putLong(KEY_VISTA_ID, vistaId)
                if (targetDimension != null) {
                    tag.putString(KEY_TARGET_DIM, targetDimension.toString())
                }
            }
        }
        return tag
    }

    fun encode(buf: FriendlyByteBuf) {
        when (this) {
            is Polyline -> {
                buf.writeByte(TYPE_POLYLINE.toInt())
                buf.writeVarInt(points.size)
                for (p in points) writeVec3Buf(buf, p)
            }
            is Polygon -> {
                buf.writeByte(TYPE_POLYGON.toInt())
                buf.writeVarInt(points.size)
                for (p in points) writeVec3Buf(buf, p)
            }
            is Surface -> {
                buf.writeByte(TYPE_SURFACE.toInt())
                buf.writeVarInt(cols)
                buf.writeVarInt(rows)
                buf.writeVarInt(points.size)
                for (p in points) writeVec3Buf(buf, p)
            }
            is Vista -> {
                buf.writeByte(TYPE_VISTA.toInt())
                buf.writeVarLong(sceneId)
                writeVec3Buf(buf, origin)
                buf.writeDouble(scale)
            }
            is Window -> {
                buf.writeByte(TYPE_WINDOW.toInt())
                mesh.encode(buf)
                writeVec3Buf(buf, origin)
                writeVec3Buf(buf, right)
                writeVec3Buf(buf, up)
                buf.writeBoolean(isPlanar)
                writeVec3Buf(buf, targetOrigin)
                writeVec3Buf(buf, targetRight)
                writeVec3Buf(buf, targetUp)
                buf.writeLong(vistaId)
                buf.writeBoolean(targetDimension != null)
                if (targetDimension != null) {
                    buf.writeResourceLocation(targetDimension)
                }
            }
        }
    }

    companion object {
        private const val TYPE_POLYLINE: Byte = 0
        private const val TYPE_POLYGON: Byte = 1
        private const val TYPE_VISTA: Byte = 4
        private const val TYPE_SURFACE: Byte = 5
        private const val TYPE_WINDOW: Byte = 6

        private const val KEY_TYPE = "type"
        private const val KEY_POINTS = "points"
        private const val KEY_COLS = "cols"
        private const val KEY_ROWS = "rows"
        private const val KEY_SCENE_ID = "sceneId"
        private const val KEY_ORIGIN = "origin"
        private const val KEY_SCALE = "scale"
        private const val KEY_MESH = "mesh"
        private const val KEY_RIGHT = "right"
        private const val KEY_UP = "up"
        private const val KEY_PLANAR = "planar"
        private const val KEY_TARGET_ORIGIN = "tOrigin"
        private const val KEY_TARGET_RIGHT = "tRight"
        private const val KEY_TARGET_UP = "tUp"
        private const val KEY_VISTA_ID = "vistaId"
        private const val KEY_TARGET_DIM = "tDim"

        fun fromTag(tag: CompoundTag): RenderShape {
            return when (tag.getByte(KEY_TYPE)) {
                TYPE_POLYLINE -> Polyline(readPoints(tag.getList(KEY_POINTS, Tag.TAG_LIST.toInt())))
                TYPE_POLYGON -> Polygon(readPoints(tag.getList(KEY_POINTS, Tag.TAG_LIST.toInt())))
                TYPE_SURFACE -> Surface(
                    cols = tag.getInt(KEY_COLS).coerceAtLeast(2),
                    rows = tag.getInt(KEY_ROWS).coerceAtLeast(2),
                    points = readPoints(tag.getList(KEY_POINTS, Tag.TAG_LIST.toInt())),
                )
                TYPE_VISTA -> Vista(
                    tag.getLong(KEY_SCENE_ID),
                    readVec3(tag.getList(KEY_ORIGIN, Tag.TAG_DOUBLE.toInt())),
                    tag.getDouble(KEY_SCALE),
                )
                TYPE_WINDOW -> {
                    val origin = readVec3(tag.getList(KEY_ORIGIN, Tag.TAG_DOUBLE.toInt()))
                    val right = readVec3(tag.getList(KEY_RIGHT, Tag.TAG_DOUBLE.toInt()))
                    val up = readVec3(tag.getList(KEY_UP, Tag.TAG_DOUBLE.toInt()))
                    val targetOrigin = readVec3(tag.getList(KEY_TARGET_ORIGIN, Tag.TAG_DOUBLE.toInt()))
                    val targetRight = readVec3(tag.getList(KEY_TARGET_RIGHT, Tag.TAG_DOUBLE.toInt()))
                    val targetUp = readVec3(tag.getList(KEY_TARGET_UP, Tag.TAG_DOUBLE.toInt()))
                    val vistaId = if (tag.contains(KEY_VISTA_ID)) tag.getLong(KEY_VISTA_ID) else -1L
                    val targetDim = if (tag.contains(KEY_TARGET_DIM, Tag.TAG_STRING.toInt())) {
                        ResourceLocation.tryParse(tag.getString(KEY_TARGET_DIM))
                    } else {
                        null
                    }
                    val hasMesh = tag.contains(KEY_MESH, Tag.TAG_COMPOUND.toInt())
                    val mesh = if (hasMesh) {
                        WindowMesh.fromTag(tag.getCompound(KEY_MESH))
                    } else {
                        WindowMesh.Outline(
                            listOf(
                                origin.subtract(right).subtract(up),
                                origin.add(right).subtract(up),
                                origin.add(right).add(up),
                                origin.subtract(right).add(up),
                            ),
                        )
                    }
                    val isPlanar = if (hasMesh) tag.getBoolean(KEY_PLANAR) else true
                    Window(
                        mesh = mesh,
                        origin = origin,
                        right = right,
                        up = up,
                        isPlanar = isPlanar,
                        targetOrigin = targetOrigin,
                        targetRight = targetRight,
                        targetUp = targetUp,
                        vistaId = vistaId,
                        targetDimension = targetDim,
                    )
                }
                else -> throw IllegalArgumentException("Unknown RenderShape type: ${tag.getByte(KEY_TYPE)}")
            }
        }

        fun decode(buf: FriendlyByteBuf): RenderShape {
            return when (val type = buf.readByte()) {
                TYPE_POLYLINE -> {
                    val count = buf.readVarInt()
                    Polyline(List(count) { readVec3Buf(buf) })
                }
                TYPE_POLYGON -> {
                    val count = buf.readVarInt()
                    Polygon(List(count) { readVec3Buf(buf) })
                }
                TYPE_SURFACE -> {
                    val cols = buf.readVarInt()
                    val rows = buf.readVarInt()
                    val count = buf.readVarInt()
                    Surface(cols, rows, List(count) { readVec3Buf(buf) })
                }
                TYPE_VISTA -> Vista(buf.readVarLong(), readVec3Buf(buf), buf.readDouble())
                TYPE_WINDOW -> Window(
                    mesh = WindowMesh.decode(buf),
                    origin = readVec3Buf(buf),
                    right = readVec3Buf(buf),
                    up = readVec3Buf(buf),
                    isPlanar = buf.readBoolean(),
                    targetOrigin = readVec3Buf(buf),
                    targetRight = readVec3Buf(buf),
                    targetUp = readVec3Buf(buf),
                    vistaId = buf.readLong(),
                    targetDimension = if (buf.readBoolean()) buf.readResourceLocation() else null,
                )
                else -> throw IllegalArgumentException("Unknown RenderShape packet type: $type")
            }
        }

        private fun centroid(points: List<Vec3>): Vec3 {
            if (points.isEmpty()) return Vec3.ZERO
            var sx = 0.0
            var sy = 0.0
            var sz = 0.0
            for (p in points) {
                sx += p.x
                sy += p.y
                sz += p.z
            }
            val n = points.size.toDouble()
            return Vec3(sx / n, sy / n, sz / n)
        }

        private fun boundingMaxExtent(points: List<Vec3>): Double {
            if (points.isEmpty()) return 0.0
            var minX = Double.POSITIVE_INFINITY
            var minY = Double.POSITIVE_INFINITY
            var minZ = Double.POSITIVE_INFINITY
            var maxX = Double.NEGATIVE_INFINITY
            var maxY = Double.NEGATIVE_INFINITY
            var maxZ = Double.NEGATIVE_INFINITY
            for (p in points) {
                if (p.x < minX) minX = p.x
                if (p.y < minY) minY = p.y
                if (p.z < minZ) minZ = p.z
                if (p.x > maxX) maxX = p.x
                if (p.y > maxY) maxY = p.y
                if (p.z > maxZ) maxZ = p.z
            }
            return max(max(maxX - minX, maxY - minY), maxZ - minZ)
        }

        private fun writeVec3(v: Vec3): ListTag = ListTag().apply {
            add(DoubleTag.valueOf(v.x))
            add(DoubleTag.valueOf(v.y))
            add(DoubleTag.valueOf(v.z))
        }

        private fun readVec3(list: ListTag): Vec3 {
            if (list.size < 3) return Vec3.ZERO
            return Vec3(list.getDouble(0), list.getDouble(1), list.getDouble(2))
        }

        private fun writePoints(points: List<Vec3>): ListTag = ListTag().apply {
            for (p in points) add(writeVec3(p))
        }

        private fun readPoints(list: ListTag): List<Vec3> = List(list.size) { i ->
            readVec3(list.getList(i))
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
