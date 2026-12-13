package cn.xm1221.MieLib.render

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.CompoundTag
import net.minecraft.nbt.ListTag
import net.minecraft.nbt.NbtUtils
import net.minecraft.nbt.Tag
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import java.util.UUID
import kotlin.math.max
import kotlin.math.min

/**
 * 方块全息快照（Vista Scene），记录某区域的压缩调色板与方块状态索引。
 */
class VistaScene(
    val id: Long,
    val owner: UUID,
    val sizeX: Int,
    val sizeY: Int,
    val sizeZ: Int,
    val palette: List<BlockState>,
    val blocks: IntArray,
) {
    fun getBlockState(x: Int, y: Int, z: Int): BlockState {
        if (x < 0 || x >= sizeX || y < 0 || y >= sizeY || z < 0 || z >= sizeZ) {
            return Blocks.AIR.defaultBlockState()
        }
        val idx = blocks[(y * sizeZ + z) * sizeX + x]
        return palette.getOrNull(idx) ?: Blocks.AIR.defaultBlockState()
    }

    fun toTag(): CompoundTag {
        val tag = CompoundTag()
        tag.putLong(KEY_ID, id)
        tag.putUUID(KEY_OWNER, owner)
        tag.putInt(KEY_SIZE_X, sizeX)
        tag.putInt(KEY_SIZE_Y, sizeY)
        tag.putInt(KEY_SIZE_Z, sizeZ)

        val paletteList = ListTag()
        for (state in palette) {
            paletteList.add(NbtUtils.writeBlockState(state))
        }
        tag.put(KEY_PALETTE, paletteList)
        tag.putIntArray(KEY_RLE, encodeRle(blocks))
        return tag
    }

    fun encode(buf: FriendlyByteBuf) {
        buf.writeVarLong(id)
        buf.writeUUID(owner)
        buf.writeVarInt(sizeX)
        buf.writeVarInt(sizeY)
        buf.writeVarInt(sizeZ)

        buf.writeVarInt(palette.size)
        for (state in palette) {
            buf.writeNbt(NbtUtils.writeBlockState(state))
        }

        val rle = encodeRle(blocks)
        val pairCount = rle.size / 2
        buf.writeVarInt(pairCount)
        for (i in 0 until pairCount) {
            buf.writeVarInt(rle[i * 2])
            buf.writeVarInt(rle[i * 2 + 1])
        }
    }

    companion object {
        private const val KEY_ID = "id"
        private const val KEY_OWNER = "owner"
        private const val KEY_SIZE_X = "sx"
        private const val KEY_SIZE_Y = "sy"
        private const val KEY_SIZE_Z = "sz"
        private const val KEY_PALETTE = "palette"
        private const val KEY_RLE = "rle"

        fun capture(
            level: ServerLevel,
            id: Long,
            owner: UUID,
            cornerA: BlockPos,
            cornerB: BlockPos,
        ): VistaScene {
            val minX = min(cornerA.x, cornerB.x)
            val minY = min(cornerA.y, cornerB.y)
            val minZ = min(cornerA.z, cornerB.z)
            val maxX = max(cornerA.x, cornerB.x)
            val maxY = max(cornerA.y, cornerB.y)
            val maxZ = max(cornerA.z, cornerB.z)

            val sizeX = maxX - minX + 1
            val sizeY = maxY - minY + 1
            val sizeZ = maxZ - minZ + 1

            val palette = ArrayList<BlockState>()
            val indexMap = HashMap<BlockState, Int>()
            val air = Blocks.AIR.defaultBlockState()
            palette.add(air)
            indexMap[air] = 0

            val blocks = IntArray(sizeX * sizeY * sizeZ)
            val cursor = BlockPos.MutableBlockPos()
            var outIdx = 0
            for (y in minY..maxY) {
                for (z in minZ..maxZ) {
                    for (x in minX..maxX) {
                        cursor.set(x, y, z)
                        val state = level.getBlockState(cursor)
                        val pIdx = if (state.isAir) {
                            0
                        } else {
                            indexMap.getOrPut(state) {
                                palette.add(state)
                                palette.size - 1
                            }
                        }
                        blocks[outIdx++] = pIdx
                    }
                }
            }

            return VistaScene(id, owner, sizeX, sizeY, sizeZ, palette, blocks)
        }

        fun fromTag(tag: CompoundTag): VistaScene {
            val id = tag.getLong(KEY_ID)
            val owner = tag.getUUID(KEY_OWNER)
            val sizeX = tag.getInt(KEY_SIZE_X).coerceAtLeast(1)
            val sizeY = tag.getInt(KEY_SIZE_Y).coerceAtLeast(1)
            val sizeZ = tag.getInt(KEY_SIZE_Z).coerceAtLeast(1)

            val lookup = BuiltInRegistries.BLOCK.asLookup()
            val paletteList = tag.getList(KEY_PALETTE, Tag.TAG_COMPOUND.toInt())
            val palette = ArrayList<BlockState>(paletteList.size)
            for (i in 0 until paletteList.size) {
                palette.add(NbtUtils.readBlockState(lookup, paletteList.getCompound(i)))
            }
            if (palette.isEmpty()) palette.add(Blocks.AIR.defaultBlockState())

            val rle = tag.getIntArray(KEY_RLE)
            val blocks = decodeRle(rle, sizeX * sizeY * sizeZ)
            return VistaScene(id, owner, sizeX, sizeY, sizeZ, palette, blocks)
        }

        fun decode(buf: FriendlyByteBuf): VistaScene {
            val id = buf.readVarLong()
            val owner = buf.readUUID()
            val sizeX = buf.readVarInt().coerceAtLeast(1)
            val sizeY = buf.readVarInt().coerceAtLeast(1)
            val sizeZ = buf.readVarInt().coerceAtLeast(1)

            val lookup = BuiltInRegistries.BLOCK.asLookup()
            val paletteSize = buf.readVarInt()
            val palette = ArrayList<BlockState>(paletteSize)
            for (i in 0 until paletteSize) {
                val nbt = buf.readNbt()
                palette.add(if (nbt != null) NbtUtils.readBlockState(lookup, nbt) else Blocks.AIR.defaultBlockState())
            }
            if (palette.isEmpty()) palette.add(Blocks.AIR.defaultBlockState())

            val pairCount = buf.readVarInt()
            val rle = IntArray(pairCount * 2)
            for (i in 0 until pairCount) {
                rle[i * 2] = buf.readVarInt()
                rle[i * 2 + 1] = buf.readVarInt()
            }
            val blocks = decodeRle(rle, sizeX * sizeY * sizeZ)
            return VistaScene(id, owner, sizeX, sizeY, sizeZ, palette, blocks)
        }

        fun encodeRle(blocks: IntArray): IntArray {
            if (blocks.isEmpty()) return IntArray(0)
            val out = ArrayList<Int>(blocks.size / 2 + 2)
            var current = blocks[0]
            var run = 1
            for (i in 1 until blocks.size) {
                val v = blocks[i]
                if (v == current) {
                    run++
                } else {
                    out.add(run)
                    out.add(current)
                    current = v
                    run = 1
                }
            }
            out.add(run)
            out.add(current)
            return out.toIntArray()
        }

        fun decodeRle(rle: IntArray, total: Int): IntArray {
            val blocks = IntArray(total)
            var pos = 0
            var i = 0
            while (i + 1 < rle.size && pos < total) {
                val count = rle[i].coerceAtLeast(0)
                val value = rle[i + 1].coerceAtLeast(0)
                val end = min(pos + count, total)
                while (pos < end) {
                    blocks[pos++] = value
                }
                i += 2
            }
            return blocks
        }
    }
}
