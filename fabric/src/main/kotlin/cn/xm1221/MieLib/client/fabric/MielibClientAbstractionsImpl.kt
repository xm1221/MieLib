@file:JvmName("MielibClientAbstractionsImpl")

package cn.xm1221.MieLib.client.fabric

import com.mojang.blaze3d.vertex.PoseStack
import net.fabricmc.fabric.api.client.rendering.v1.WorldRenderEvents
import net.minecraft.client.Camera
import net.minecraft.client.Minecraft
import net.minecraft.client.renderer.MultiBufferSource

fun registerWorldRender(callback: (PoseStack, MultiBufferSource, Camera, Float) -> Unit) {
    WorldRenderEvents.AFTER_TRANSLUCENT.register { context ->
        val buffers = context.consumers() ?: Minecraft.getInstance().renderBuffers().bufferSource()
        callback(context.matrixStack(), buffers, context.camera(), context.tickDelta())
    }
}
