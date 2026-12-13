package cn.xm1221.MieLib.client.render

import cn.xm1221.MieLib.render.RemoteWindowSnapshot
import cn.xm1221.MieLib.render.RenderEntry
import cn.xm1221.MieLib.render.RenderShape
import cn.xm1221.MieLib.render.VistaScene
import com.mojang.blaze3d.systems.RenderSystem
import com.mojang.blaze3d.vertex.BufferBuilder
import com.mojang.blaze3d.vertex.ByteBufferBuilder
import com.mojang.blaze3d.vertex.DefaultVertexFormat
import com.mojang.blaze3d.vertex.MeshData
import com.mojang.blaze3d.vertex.PoseStack
import com.mojang.blaze3d.vertex.VertexBuffer
import com.mojang.blaze3d.vertex.VertexConsumer
import com.mojang.blaze3d.vertex.VertexFormat
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.ItemBlockRenderTypes
import net.minecraft.client.renderer.RenderType
import net.minecraft.core.BlockPos
import net.minecraft.core.Direction
import net.minecraft.core.registries.Registries
import net.minecraft.util.RandomSource
import net.minecraft.world.level.BlockAndTintGetter
import net.minecraft.world.level.ColorResolver
import net.minecraft.world.level.Level
import net.minecraft.world.level.LightLayer
import net.minecraft.world.level.biome.Biome
import net.minecraft.world.level.block.RenderShape as BlockRenderShape
import net.minecraft.world.level.block.entity.BlockEntity
import net.minecraft.world.level.block.state.BlockState
import net.minecraft.world.level.lighting.LevelLightEngine
import net.minecraft.world.level.material.FluidState
import net.minecraft.world.phys.Vec3
import org.joml.Matrix4f
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.roundToInt

internal object VistaRenderer {
    data class CachedBlockMesh(
        val revision: Int,
        val opaqueVbo: VertexBuffer?,
        val translucentVbo: VertexBuffer?,
        val backdropR: Float = 0.05f,
        val backdropG: Float = 0.06f,
        val backdropB: Float = 0.10f,
    ) {
        val isEmpty: Boolean get() = opaqueVbo == null && translucentVbo == null

        fun close() {
            opaqueVbo?.close()
            translucentVbo?.close()
        }
    }

    private val meshCache = HashMap<Long, CachedBlockMesh>()
    private val remoteCache = HashMap<Long, CachedBlockMesh>()

    fun getOrBuildVistaMesh(sceneId: Long, scene: VistaScene): CachedBlockMesh {
        val revision = ClientRenderStore.vistaRevision(sceneId)
        var cached = meshCache[sceneId]
        if (cached == null || cached.revision != revision) {
            cached?.close()
            cached = buildVistaMesh(scene, revision)
            meshCache[sceneId] = cached
        }
        return cached
    }

    fun getOrBuildRemoteMesh(snapshot: RemoteWindowSnapshot): CachedBlockMesh {
        val revision = ClientRenderStore.remoteSnapshotRevision(snapshot.entryId)
        var cached = remoteCache[snapshot.entryId]
        if (cached == null || cached.revision != revision) {
            cached?.close()
            cached = buildRemoteMesh(snapshot, revision)
            remoteCache[snapshot.entryId] = cached
        }
        return cached
    }

    fun pruneRemoteCache(activeEntryIds: Set<Long>) {
        val iter = remoteCache.entries.iterator()
        while (iter.hasNext()) {
            val (id, mesh) = iter.next()
            if (id !in activeEntryIds) {
                mesh.close()
                iter.remove()
            }
        }
    }

    fun drawDualMesh(
        mesh: CachedBlockMesh,
        mvMatrix: Matrix4f,
        projMatrix: Matrix4f,
        r: Float,
        g: Float,
        b: Float,
        alpha: Float,
        opaqueBase: Boolean,
    ) {
        if (opaqueBase) {
            val opaque = mesh.opaqueVbo
            if (opaque != null) {
                val rt = RenderType.cutoutMipped()
                rt.setupRenderState()
                try {
                    val shader = RenderSystem.getShader()
                    if (shader != null) {
                        RenderSystem.setShaderColor(r, g, b, 1.0f)
                        opaque.bind()
                        opaque.drawWithShader(mvMatrix, projMatrix, shader)
                        VertexBuffer.unbind()
                    }
                } finally {
                    RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
                    rt.clearRenderState()
                }
            }
            val trans = mesh.translucentVbo
            if (trans != null) {
                val rt = RenderType.translucent()
                rt.setupRenderState()
                try {
                    val shader = RenderSystem.getShader()
                    if (shader != null) {
                        RenderSystem.setShaderColor(r, g, b, alpha)
                        trans.bind()
                        trans.drawWithShader(mvMatrix, projMatrix, shader)
                        VertexBuffer.unbind()
                    }
                } finally {
                    RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
                    rt.clearRenderState()
                }
            }
        } else {
            val rt = RenderType.translucent()
            rt.setupRenderState()
            try {
                val shader = RenderSystem.getShader()
                if (shader != null) {
                    RenderSystem.setShaderColor(r, g, b, alpha)
                    mesh.opaqueVbo?.let {
                        it.bind()
                        it.drawWithShader(mvMatrix, projMatrix, shader)
                        VertexBuffer.unbind()
                    }
                    mesh.translucentVbo?.let {
                        it.bind()
                        it.drawWithShader(mvMatrix, projMatrix, shader)
                        VertexBuffer.unbind()
                    }
                }
            } finally {
                RenderSystem.setShaderColor(1f, 1f, 1f, 1f)
                rt.clearRenderState()
            }
        }
    }

    fun render(
        poseStack: PoseStack,
        camPos: Vec3,
        timeFloat: Float,
        entry: RenderEntry,
        vista: RenderShape.Vista,
        scene: VistaScene,
    ) {
        val alpha = entry.style.alpha.coerceIn(0f, 1f)
        if (alpha <= 0.002f) return

        val mesh = getOrBuildVistaMesh(vista.sceneId, scene)
        if (mesh.isEmpty) return

        val (r, g, b) = ShapeRenderer.resolveColor(entry.style, vista.origin, timeFloat)
        val scale = vista.scale.toFloat()

        poseStack.pushPose()
        try {
            poseStack.translate(
                vista.origin.x - camPos.x,
                vista.origin.y - camPos.y,
                vista.origin.z - camPos.z,
            )
            poseStack.scale(scale, scale, scale)
            val mvMatrix = Matrix4f(RenderSystem.getModelViewMatrix()).mul(poseStack.last().pose())
            drawDualMesh(
                mesh = mesh,
                mvMatrix = mvMatrix,
                projMatrix = RenderSystem.getProjectionMatrix(),
                r = r,
                g = g,
                b = b,
                alpha = alpha,
                opaqueBase = alpha >= 0.98f,
            )
        } finally {
            poseStack.popPose()
        }
    }

    fun clearCache() {
        for (cached in meshCache.values) {
            cached.close()
        }
        meshCache.clear()
        for (cached in remoteCache.values) {
            cached.close()
        }
        remoteCache.clear()
    }

    private fun buildVistaMesh(scene: VistaScene, revision: Int): CachedBlockMesh {
        val getter = VistaBlockAndTintGetter(scene)
        val (opaqueVbo, transVbo) = buildDualVbos(
            sizeX = scene.sizeX,
            sizeY = scene.sizeY,
            sizeZ = scene.sizeZ,
            getter = getter,
            stateAt = { x, y, z -> scene.getBlockState(x, y, z) },
        )
        return CachedBlockMesh(
            revision = revision,
            opaqueVbo = opaqueVbo,
            translucentVbo = transVbo,
        )
    }

    private fun buildRemoteMesh(snapshot: RemoteWindowSnapshot, revision: Int): CachedBlockMesh {
        val mc = Minecraft.getInstance()
        val level = mc.level
        val biomeRegistry = level?.registryAccess()?.registry(Registries.BIOME)?.orElse(null)
        val resolvedBiomes = Array<Biome?>(snapshot.biomeIds.size) { i ->
            biomeRegistry?.get(snapshot.biomeIds[i])
        }
        val viewerHasSky = level?.dimensionType()?.hasSkyLight() == true
        val targetSkyFactor = computeSkyFactor(snapshot.hasSkyLight, snapshot.dayTime, snapshot.rainLevel)

        val getter = RemoteBlockAndTintGetter(
            snapshot = snapshot,
            resolvedBiomes = resolvedBiomes,
            viewerHasSky = viewerHasSky,
            targetSkyFactor = targetSkyFactor,
        )
        val (opaqueVbo, transVbo) = buildDualVbos(
            sizeX = snapshot.sizeX,
            sizeY = snapshot.sizeY,
            sizeZ = snapshot.sizeZ,
            getter = getter,
            stateAt = { x, y, z -> snapshot.getBlockState(x, y, z) },
        )

        val centerColIdx = (snapshot.sizeZ / 2) * snapshot.sizeX + (snapshot.sizeX / 2)
        val centerBiome = resolvedBiomes.getOrNull(snapshot.columnBiomes.getOrElse(centerColIdx) { 0 })
        val (bgR, bgG, bgB) = computeBackdropRgb(snapshot, centerBiome, targetSkyFactor)

        return CachedBlockMesh(
            revision = revision,
            opaqueVbo = opaqueVbo,
            translucentVbo = transVbo,
            backdropR = bgR,
            backdropG = bgG,
            backdropB = bgB,
        )
    }

    private fun buildDualVbos(
        sizeX: Int,
        sizeY: Int,
        sizeZ: Int,
        getter: BlockAndTintGetter,
        stateAt: (Int, Int, Int) -> BlockState,
    ): Pair<VertexBuffer?, VertexBuffer?> {
        val mc = Minecraft.getInstance()
        val dispatcher = mc.blockRenderer
        val localPose = PoseStack()
        val random = RandomSource.create()
        val cursor = BlockPos.MutableBlockPos()

        ByteBufferBuilder(262144).use { opaqueByteBuf ->
            ByteBufferBuilder(65536).use { transByteBuf ->
                val opaqueBuilder = BufferBuilder(opaqueByteBuf, VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK)
                val transBuilder = BufferBuilder(transByteBuf, VertexFormat.Mode.QUADS, DefaultVertexFormat.BLOCK)

                for (y in 0 until sizeY) {
                    for (z in 0 until sizeZ) {
                        for (x in 0 until sizeX) {
                            val state = stateAt(x, y, z)
                            if (state.isAir) continue
                            cursor.set(x, y, z)

                            val fluid = state.fluidState
                            if (!fluid.isEmpty) {
                                val targetBuilder = if (ItemBlockRenderTypes.getRenderLayer(fluid) == RenderType.translucent()) {
                                    transBuilder
                                } else {
                                    opaqueBuilder
                                }
                                val ox = (x - (x and 15)).toFloat()
                                val oy = (y - (y and 15)).toFloat()
                                val oz = (z - (z and 15)).toFloat()
                                dispatcher.renderLiquid(
                                    cursor,
                                    getter,
                                    OffsetVertexConsumer(targetBuilder, ox, oy, oz),
                                    state,
                                    fluid,
                                )
                            }

                            if (state.renderShape != BlockRenderShape.INVISIBLE) {
                                val targetBuilder = if (ItemBlockRenderTypes.getChunkRenderType(state) == RenderType.translucent()) {
                                    transBuilder
                                } else {
                                    opaqueBuilder
                                }
                                localPose.pushPose()
                                localPose.translate(x.toDouble(), y.toDouble(), z.toDouble())
                                dispatcher.renderBatched(state, cursor, getter, localPose, targetBuilder, true, random)
                                localPose.popPose()
                            }
                        }
                    }
                }

                val opaqueVbo = uploadVbo(opaqueBuilder.build())
                val transVbo = uploadVbo(transBuilder.build())
                return opaqueVbo to transVbo
            }
        }
    }

    private fun uploadVbo(mesh: MeshData?): VertexBuffer? {
        if (mesh == null) return null
        return mesh.use { data ->
            val vbo = VertexBuffer(VertexBuffer.Usage.STATIC)
            vbo.bind()
            vbo.upload(data)
            VertexBuffer.unbind()
            vbo
        }
    }

    private fun computeSkyFactor(hasSkyLight: Boolean, dayTime: Long, rainLevel: Float): Float {
        if (!hasSkyLight) return 0.0f
        val dayFrac = ((dayTime % 24000L + 24000L) % 24000L) / 24000.0
        val angle = (dayFrac - 0.25) * Math.PI * 2.0
        val sunCos = cos(angle)
        val baseSky = (sunCos * 2.0 + 0.5).coerceIn(0.08, 1.0).toFloat()
        val rainDim = 1.0f - rainLevel.coerceIn(0f, 1f) * 0.35f
        return (baseSky * rainDim).coerceIn(0.08f, 1.0f)
    }

    private fun computeBackdropRgb(
        snapshot: RemoteWindowSnapshot,
        centerBiome: Biome?,
        targetSkyFactor: Float,
    ): Triple<Float, Float, Float> {
        if (snapshot.dimension == Level.NETHER.location() || (!snapshot.hasSkyLight && snapshot.hasCeiling)) {
            val rgb = centerBiome?.fogColor ?: 0x330808
            return unpackRgb(rgb)
        }
        if (snapshot.dimension == Level.END.location() || !snapshot.hasSkyLight) {
            return Triple(0.05f, 0.03f, 0.08f)
        }
        val baseRgb = centerBiome?.skyColor ?: 0x78A7FF
        val (sr, sg, sb) = unpackRgb(baseRgb)
        val rain = snapshot.rainLevel.coerceIn(0f, 1f)
        val r = (sr * targetSkyFactor) * (1f - rain * 0.45f) + (0.42f * targetSkyFactor) * (rain * 0.45f)
        val g = (sg * targetSkyFactor) * (1f - rain * 0.45f) + (0.46f * targetSkyFactor) * (rain * 0.45f)
        val b = (sb * targetSkyFactor) * (1f - rain * 0.45f) + (0.54f * targetSkyFactor) * (rain * 0.45f)
        return Triple(r.coerceIn(0f, 1f), g.coerceIn(0f, 1f), b.coerceIn(0f, 1f))
    }

    private fun unpackRgb(rgb: Int): Triple<Float, Float, Float> = Triple(
        ((rgb ushr 16) and 0xFF) / 255.0f,
        ((rgb ushr 8) and 0xFF) / 255.0f,
        (rgb and 0xFF) / 255.0f,
    )

    private class OffsetVertexConsumer(
        private val delegate: VertexConsumer,
        private val dx: Float,
        private val dy: Float,
        private val dz: Float,
    ) : VertexConsumer by delegate {
        override fun addVertex(x: Float, y: Float, z: Float): VertexConsumer =
            delegate.addVertex(x + dx, y + dy, z + dz)

        override fun addVertex(
            x: Float,
            y: Float,
            z: Float,
            color: Int,
            u: Float,
            v: Float,
            packedOverlay: Int,
            packedLight: Int,
            normalX: Float,
            normalY: Float,
            normalZ: Float,
        ) {
            delegate.addVertex(x + dx, y + dy, z + dz, color, u, v, packedOverlay, packedLight, normalX, normalY, normalZ)
        }
    }

    private class VistaBlockAndTintGetter(private val scene: VistaScene) : BlockAndTintGetter {
        override fun getBlockState(pos: BlockPos): BlockState =
            scene.getBlockState(pos.x, pos.y, pos.z)

        override fun getFluidState(pos: BlockPos): FluidState =
            getBlockState(pos).fluidState

        override fun getBlockEntity(pos: BlockPos): BlockEntity? = null

        override fun getHeight(): Int = scene.sizeY

        override fun getMinBuildHeight(): Int = 0

        override fun getShade(direction: Direction, shade: Boolean): Float {
            if (!shade) return 1.0f
            return when (direction) {
                Direction.DOWN -> 0.5f
                Direction.UP -> 1.0f
                Direction.NORTH, Direction.SOUTH -> 0.8f
                Direction.WEST, Direction.EAST -> 0.6f
            }
        }

        override fun getLightEngine(): LevelLightEngine =
            Minecraft.getInstance().level!!.lightEngine

        override fun getBrightness(layer: LightLayer, pos: BlockPos): Int = 15

        override fun getRawBrightness(pos: BlockPos, amount: Int): Int = 15

        override fun getBlockTint(pos: BlockPos, colorResolver: ColorResolver): Int {
            val level = Minecraft.getInstance().level ?: return 0xFFFFFF
            val biome = level.registryAccess().registry(Registries.BIOME).orElse(null)
                ?.get(RemoteWindowSnapshot.DEFAULT_BIOME) ?: return 0xFFFFFF
            return colorResolver.getColor(biome, pos.x.toDouble(), pos.z.toDouble())
        }
    }

    private class RemoteBlockAndTintGetter(
        private val snapshot: RemoteWindowSnapshot,
        private val resolvedBiomes: Array<Biome?>,
        private val viewerHasSky: Boolean,
        private val targetSkyFactor: Float,
    ) : BlockAndTintGetter {
        override fun getBlockState(pos: BlockPos): BlockState =
            snapshot.getBlockState(pos.x, pos.y, pos.z)

        override fun getFluidState(pos: BlockPos): FluidState =
            getBlockState(pos).fluidState

        override fun getBlockEntity(pos: BlockPos): BlockEntity? = null

        override fun getHeight(): Int = snapshot.sizeY

        override fun getMinBuildHeight(): Int = 0

        override fun getShade(direction: Direction, shade: Boolean): Float {
            if (!shade) return 1.0f
            return when (direction) {
                Direction.DOWN -> 0.5f
                Direction.UP -> 1.0f
                Direction.NORTH, Direction.SOUTH -> 0.8f
                Direction.WEST, Direction.EAST -> 0.6f
            }
        }

        override fun getLightEngine(): LevelLightEngine =
            Minecraft.getInstance().level!!.lightEngine

        override fun getBrightness(layer: LightLayer, pos: BlockPos): Int {
            val sky = snapshot.getSkyLight(pos.x, pos.y, pos.z)
            val blk = snapshot.getBlockLight(pos.x, pos.y, pos.z)
            if (!snapshot.hasSkyLight) {
                return if (layer == LightLayer.SKY) 0 else max(blk, 5)
            }
            if (!viewerHasSky) {
                return if (layer == LightLayer.SKY) {
                    0
                } else {
                    max(blk, (sky * targetSkyFactor).roundToInt()).coerceIn(0, 15)
                }
            }
            return if (layer == LightLayer.SKY) sky else blk
        }

        override fun getRawBrightness(pos: BlockPos, amount: Int): Int {
            val sky = getBrightness(LightLayer.SKY, pos)
            val blk = getBrightness(LightLayer.BLOCK, pos)
            return max(sky - amount, blk).coerceIn(0, 15)
        }

        override fun getBlockTint(pos: BlockPos, colorResolver: ColorResolver): Int {
            val cx = pos.x.coerceIn(0, snapshot.sizeX - 1)
            val cz = pos.z.coerceIn(0, snapshot.sizeZ - 1)
            val bIdx = snapshot.columnBiomes[cz * snapshot.sizeX + cx]
            val biome = resolvedBiomes.getOrNull(bIdx) ?: return 0xFFFFFF
            return colorResolver.getColor(
                biome,
                (snapshot.originX + pos.x).toDouble(),
                (snapshot.originZ + pos.z).toDouble(),
            )
        }
    }
}
