package cn.xm1221.MieLib.render

import net.minecraft.core.BlockPos
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.nbt.NbtUtils
import net.minecraft.network.FriendlyByteBuf
import net.minecraft.resources.ResourceLocation
import net.minecraft.server.level.ServerLevel
import net.minecraft.world.level.ChunkPos
import net.minecraft.world.level.LightLayer
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.chunk.LevelChunk
import net.minecraft.world.level.chunk.status.ChunkStatus
import net.minecraft.world.phys.Vec3
import kotlin.math.floor

/**
 * 远程（跨维度或超客户端视距）观察窗的服务端实景方块+光照+群系快照。
 *
 * 仅在服务端内存中缓存并按内容哈希增量同步给观者，不占用玩家全息景配额。
 */
class RemoteWindowSnapshot(
    val entryId: Long,
    val dimension: ResourceLocation,
    val originX: Int,
    val originY: Int,
    val originZ: Int,
    val sizeX: Int,
    val sizeY: Int,
    val sizeZ: Int,
    val palette: List<BlockState>,
    val blocks: IntArray,
    val light: ByteArray,
    val biomeIds: List<ResourceLocation>,
    val columnBiomes: IntArray,
    val dayTime: Long,
    val rainLevel: Float,
    val hasSkyLight: Boolean,
    val hasCeiling: Boolean,
    val contentHash: Long,
) {
    fun getBlockState(x: Int, y: Int, z: Int): BlockState {
        if (x < 0 || x >= sizeX || y < 0 || y >= sizeY || z < 0 || z >= sizeZ) {
            return Blocks.AIR.defaultBlockState()
        }
        val idx = blocks[(y * sizeZ + z) * sizeX + x]
        return palette.getOrNull(idx) ?: Blocks.AIR.defaultBlockState()
    }

    fun getPackedLight(x: Int, y: Int, z: Int): Int {
        val cx = x.coerceIn(0, sizeX - 1)
        val cy = y.coerceIn(0, sizeY - 1)
        val cz = z.coerceIn(0, sizeZ - 1)
        return light[(cy * sizeZ + cz) * sizeX + cx].toInt() and 0xFF
    }

    fun getSkyLight(x: Int, y: Int, z: Int): Int = (getPackedLight(x, y, z) ushr 4) and 0xF

    fun getBlockLight(x: Int, y: Int, z: Int): Int = getPackedLight(x, y, z) and 0xF

    fun getBiomeId(x: Int, z: Int): ResourceLocation {
        val cx = x.coerceIn(0, sizeX - 1)
        val cz = z.coerceIn(0, sizeZ - 1)
        val idx = columnBiomes[cz * sizeX + cx]
        return biomeIds.getOrNull(idx) ?: DEFAULT_BIOME
    }

    fun encode(buf: FriendlyByteBuf) {
        buf.writeVarLong(entryId)
        buf.writeResourceLocation(dimension)
        buf.writeInt(originX)
        buf.writeInt(originY)
        buf.writeInt(originZ)
        buf.writeVarInt(sizeX)
        buf.writeVarInt(sizeY)
        buf.writeVarInt(sizeZ)

        buf.writeVarInt(palette.size)
        for (state in palette) {
            buf.writeNbt(NbtUtils.writeBlockState(state))
        }
        writeRleInts(buf, blocks)
        writeRleBytes(buf, light)

        buf.writeVarInt(biomeIds.size)
        for (id in biomeIds) {
            buf.writeResourceLocation(id)
        }
        writeRleInts(buf, columnBiomes)

        buf.writeLong(dayTime)
        buf.writeFloat(rainLevel)
        buf.writeBoolean(hasSkyLight)
        buf.writeBoolean(hasCeiling)
        buf.writeLong(contentHash)
    }

    companion object {
        val DEFAULT_BIOME: ResourceLocation = ResourceLocation.fromNamespaceAndPath("minecraft", "plains")

        fun capture(
            level: ServerLevel,
            entryId: Long,
            center: Vec3,
            radius: Int,
            forceLoadOnce: Boolean,
        ): RemoteWindowSnapshot? {
            val r = radius.coerceIn(4, 24)
            val cxCenter = floor(center.x).toInt()
            val cyCenter = floor(center.y).toInt()
            val czCenter = floor(center.z).toInt()

            val minX = cxCenter - r
            val maxX = cxCenter + r
            val minY = (cyCenter - r).coerceAtLeast(level.minBuildHeight)
            val maxY = (cyCenter + r).coerceAtMost(level.maxBuildHeight - 1)
            val minZ = czCenter - r
            val maxZ = czCenter + r
            if (minY > maxY) return null

            val centerChunkX = cxCenter shr 4
            val centerChunkZ = czCenter shr 4
            val centerChunk = getChunk(level, centerChunkX, centerChunkZ, forceLoadOnce) ?: return null

            val chunkCache = HashMap<Long, LevelChunk?>()
            chunkCache[ChunkPos.asLong(centerChunkX, centerChunkZ)] = centerChunk

            val sizeX = maxX - minX + 1
            val sizeY = maxY - minY + 1
            val sizeZ = maxZ - minZ + 1
            val total = sizeX * sizeY * sizeZ

            val palette = ArrayList<BlockState>()
            val indexMap = HashMap<BlockState, Int>()
            val air = Blocks.AIR.defaultBlockState()
            palette.add(air)
            indexMap[air] = 0

            val blocks = IntArray(total)
            val light = ByteArray(total)
            val biomeIds = ArrayList<ResourceLocation>()
            val biomeMap = HashMap<ResourceLocation, Int>()
            val columnBiomes = IntArray(sizeX * sizeZ)

            val cursor = BlockPos.MutableBlockPos()
            val dimType = level.dimensionType()
            val hasSky = dimType.hasSkyLight()
            val hasCeiling = dimType.hasCeiling()
            val lightEngine = level.lightEngine

            // 采样 2D 列群系
            var colIdx = 0
            for (z in minZ..maxZ) {
                for (x in minX..maxX) {
                    val chX = x shr 4
                    val chZ = z shr 4
                    val key = ChunkPos.asLong(chX, chZ)
                    val chunk = chunkCache.getOrPut(key) { getChunk(level, chX, chZ, forceLoadOnce) }
                    val biomeLoc = if (chunk != null) {
                        cursor.set(x, cyCenter.coerceIn(minY, maxY), z)
                        level.getBiome(cursor).unwrapKey().map { it.location() }.orElse(DEFAULT_BIOME)
                    } else {
                        DEFAULT_BIOME
                    }
                    val bIdx = biomeMap.getOrPut(biomeLoc) {
                        biomeIds.add(biomeLoc)
                        biomeIds.size - 1
                    }
                    columnBiomes[colIdx++] = bIdx
                }
            }

            // 采样方块状态与光照
            var outIdx = 0
            for (y in minY..maxY) {
                for (z in minZ..maxZ) {
                    for (x in minX..maxX) {
                        val chX = x shr 4
                        val chZ = z shr 4
                        val chunk = chunkCache[ChunkPos.asLong(chX, chZ)]
                        if (chunk == null) {
                            blocks[outIdx] = 0
                            light[outIdx] = if (hasSky) 0xF0.toByte() else 0x05.toByte()
                            outIdx++
                            continue
                        }
                        cursor.set(x, y, z)
                        val state = chunk.getBlockState(cursor)
                        val pIdx = if (state.isAir) {
                            0
                        } else {
                            indexMap.getOrPut(state) {
                                palette.add(state)
                                palette.size - 1
                            }
                        }
                        blocks[outIdx] = pIdx

                        val sky = if (hasSky) lightEngine.getLayerListener(LightLayer.SKY).getLightValue(cursor) else 0
                        val blk = lightEngine.getLayerListener(LightLayer.BLOCK).getLightValue(cursor)
                        light[outIdx] = (((sky and 0xF) shl 4) or (blk and 0xF)).toByte()
                        outIdx++
                    }
                }
            }

            val dayTime = level.dayTime
            val rainLevel = level.getRainLevel(1.0f)
            val hash = computeHash(
                level.dimension().location(),
                minX, minY, minZ,
                sizeX, sizeY, sizeZ,
                palette, blocks, light, biomeIds, columnBiomes,
                dayTime / 200L,
                (rainLevel * 10f).toInt(),
            )

            return RemoteWindowSnapshot(
                entryId = entryId,
                dimension = level.dimension().location(),
                originX = minX,
                originY = minY,
                originZ = minZ,
                sizeX = sizeX,
                sizeY = sizeY,
                sizeZ = sizeZ,
                palette = palette,
                blocks = blocks,
                light = light,
                biomeIds = biomeIds,
                columnBiomes = columnBiomes,
                dayTime = dayTime,
                rainLevel = rainLevel,
                hasSkyLight = hasSky,
                hasCeiling = hasCeiling,
                contentHash = hash,
            )
        }

        private fun getChunk(level: ServerLevel, cx: Int, cz: Int, forceLoadOnce: Boolean): LevelChunk? {
            val loaded = level.chunkSource.getChunkNow(cx, cz)
            if (loaded != null || !forceLoadOnce) return loaded
            return level.getChunk(cx, cz, ChunkStatus.FULL, true) as? LevelChunk
        }

        fun decode(buf: FriendlyByteBuf): RemoteWindowSnapshot {
            val entryId = buf.readVarLong()
            val dimension = buf.readResourceLocation()
            val originX = buf.readInt()
            val originY = buf.readInt()
            val originZ = buf.readInt()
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

            val total = sizeX * sizeY * sizeZ
            val blocks = readRleInts(buf, total)
            val light = readRleBytes(buf, total)

            val biomeCount = buf.readVarInt()
            val biomeIds = ArrayList<ResourceLocation>(biomeCount)
            for (i in 0 until biomeCount) {
                biomeIds.add(buf.readResourceLocation())
            }
            if (biomeIds.isEmpty()) biomeIds.add(DEFAULT_BIOME)
            val columnBiomes = readRleInts(buf, sizeX * sizeZ)

            val dayTime = buf.readLong()
            val rainLevel = buf.readFloat()
            val hasSkyLight = buf.readBoolean()
            val hasCeiling = buf.readBoolean()
            val contentHash = buf.readLong()

            return RemoteWindowSnapshot(
                entryId = entryId,
                dimension = dimension,
                originX = originX,
                originY = originY,
                originZ = originZ,
                sizeX = sizeX,
                sizeY = sizeY,
                sizeZ = sizeZ,
                palette = palette,
                blocks = blocks,
                light = light,
                biomeIds = biomeIds,
                columnBiomes = columnBiomes,
                dayTime = dayTime,
                rainLevel = rainLevel,
                hasSkyLight = hasSkyLight,
                hasCeiling = hasCeiling,
                contentHash = contentHash,
            )
        }

        private fun writeRleInts(buf: FriendlyByteBuf, data: IntArray) {
            val rle = VistaScene.encodeRle(data)
            val pairCount = rle.size / 2
            buf.writeVarInt(pairCount)
            for (i in 0 until pairCount) {
                buf.writeVarInt(rle[i * 2])
                buf.writeVarInt(rle[i * 2 + 1])
            }
        }

        private fun readRleInts(buf: FriendlyByteBuf, total: Int): IntArray {
            val pairCount = buf.readVarInt()
            val rle = IntArray(pairCount * 2)
            for (i in 0 until pairCount) {
                rle[i * 2] = buf.readVarInt()
                rle[i * 2 + 1] = buf.readVarInt()
            }
            return VistaScene.decodeRle(rle, total)
        }

        private fun writeRleBytes(buf: FriendlyByteBuf, data: ByteArray) {
            if (data.isEmpty()) {
                buf.writeVarInt(0)
                return
            }
            val runs = ArrayList<Int>(data.size / 4 + 2)
            val vals = ArrayList<Byte>(data.size / 4 + 2)
            var current = data[0]
            var run = 1
            for (i in 1 until data.size) {
                val v = data[i]
                if (v == current) {
                    run++
                } else {
                    runs.add(run)
                    vals.add(current)
                    current = v
                    run = 1
                }
            }
            runs.add(run)
            vals.add(current)

            buf.writeVarInt(runs.size)
            for (i in runs.indices) {
                buf.writeVarInt(runs[i])
                buf.writeByte(vals[i].toInt() and 0xFF)
            }
        }

        private fun readRleBytes(buf: FriendlyByteBuf, total: Int): ByteArray {
            val pairCount = buf.readVarInt()
            val out = ByteArray(total)
            var idx = 0
            for (i in 0 until pairCount) {
                val run = buf.readVarInt()
                val v = buf.readByte()
                val end = (idx + run).coerceAtMost(total)
                while (idx < end) {
                    out[idx++] = v
                }
            }
            return out
        }

        private fun computeHash(
            dim: ResourceLocation,
            ox: Int, oy: Int, oz: Int,
            sx: Int, sy: Int, sz: Int,
            palette: List<BlockState>,
            blocks: IntArray,
            light: ByteArray,
            biomeIds: List<ResourceLocation>,
            columnBiomes: IntArray,
            timeBucket: Long,
            rainBucket: Int,
        ): Long {
            var h = -0x340d631b7bdddcdbL
            fun mix(v: Long) {
                h = (h xor v) * 0x100000001b3L
            }
            mix(dim.hashCode().toLong())
            mix(ox.toLong()); mix(oy.toLong()); mix(oz.toLong())
            mix(sx.toLong()); mix(sy.toLong()); mix(sz.toLong())
            mix(timeBucket); mix(rainBucket.toLong())
            for (s in palette) mix(s.hashCode().toLong())
            for (b in blocks) mix(b.toLong())
            for (l in light) mix(l.toLong())
            for (id in biomeIds) mix(id.hashCode().toLong())
            for (cb in columnBiomes) mix(cb.toLong())
            return h
        }
    }
}
