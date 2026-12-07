package cn.xm1221.MieLib.client.render

import cn.xm1221.MieLib.client.registerWorldRender
import cn.xm1221.MieLib.render.RenderShape
import com.mojang.blaze3d.vertex.PoseStack
import dev.architectury.event.events.client.ClientPlayerEvent
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.MultiBufferSource

internal object MieWorldRenderer {
    fun init() {
        registerWorldRender(::render)
        ClientPlayerEvent.CLIENT_PLAYER_QUIT.register {
            ClientRenderStore.clear()
            VistaRenderer.clearCache()
            WindowPortalRenderer.clearCache()
        }
    }

    private fun render(
        poseStack: PoseStack,
        bufferSource: MultiBufferSource,
        camera: Camera,
        partialTick: Float,
    ) {
        val level = Minecraft.getInstance().level ?: return
        val currentDim = level.dimension().location()
        if (ClientRenderStore.dimension != currentDim) {
            if (!WindowPortalRenderer.isRenderingPortal && ClientRenderStore.dimension != null) {
                ClientRenderStore.clear()
                VistaRenderer.clearCache()
                WindowPortalRenderer.clearCache()
            }
            return
        }

        val snapshot = ClientRenderStore.entriesSnapshot()
        if (snapshot.isEmpty()) return

        val gameTime = level.gameTime
        val timeFloat = gameTime.toFloat() + partialTick
        val camPos = camera.position

        for (entry in snapshot) {
            if (entry.isExpired(gameTime)) continue
            when (val shape = entry.shape) {
                is RenderShape.Vista -> {
                    val scene = ClientRenderStore.getVista(shape.sceneId) ?: continue
                    VistaRenderer.render(poseStack, camPos, timeFloat, entry, shape, scene)
                }
                is RenderShape.Window -> {
                    WindowPortalRenderer.drawWindowSurface(poseStack, camPos, entry, shape)
                }
                else -> Unit
            }
        }

        var drewAdditive = false
        var drewTranslucent = false
        for (entry in snapshot) {
            if (entry.isExpired(gameTime)) continue
            if (entry.shape is RenderShape.Vista) continue
            if (entry.shape is RenderShape.Window && WindowPortalRenderer.shouldSkipWindowInPortalPass(entry.shape)) continue
            if (entry.style.glow > 0f) drewAdditive = true else drewTranslucent = true
            ShapeRenderer.render(poseStack, bufferSource, camPos, timeFloat, entry)
        }

        if (bufferSource is MultiBufferSource.BufferSource) {
            if (drewTranslucent) bufferSource.endBatch(MieRenderTypes.TRANSLUCENT_QUADS)
            if (drewAdditive) bufferSource.endBatch(MieRenderTypes.ADDITIVE_QUADS)
        }
    }
}
