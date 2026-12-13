@file:JvmName("MielibClientAbstractionsImpl")

package cn.xm1221.MieLib.client.neoforge

import com.mojang.blaze3d.vertex.PoseStack
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.MultiBufferSource
import net.neoforged.neoforge.client.event.RenderLevelStageEvent
import net.neoforged.neoforge.common.NeoForge

fun registerWorldRender(callback: (PoseStack, MultiBufferSource, Camera, Float) -> Unit) {
    NeoForge.EVENT_BUS.addListener { event: RenderLevelStageEvent ->
        if (event.stage != RenderLevelStageEvent.Stage.AFTER_TRANSLUCENT_BLOCKS) return@addListener
        val buffers = Minecraft.getInstance().renderBuffers().bufferSource()
        val partialTick = event.partialTick.getGameTimeDeltaPartialTick(false)
        callback(event.poseStack, buffers, event.camera, partialTick)
    }
}
