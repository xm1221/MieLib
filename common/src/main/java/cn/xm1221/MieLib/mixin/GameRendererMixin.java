package cn.xm1221.MieLib.mixin;

import cn.xm1221.MieLib.client.render.WindowPortalRenderer;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.renderer.GameRenderer;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(GameRenderer.class)
public class GameRendererMixin {
    @Inject(
        method = "renderLevel",
        at = @At(
            value = "INVOKE",
            target = "Lnet/minecraft/client/renderer/LevelRenderer;prepareCullFrustum(Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/world/phys/Vec3;Lorg/joml/Matrix4f;)V"
        )
    )
    private void mielib$renderPortalWindows(
        float partialTick,
        long finishTimeNano,
        PoseStack poseStack,
        CallbackInfo ci
    ) {
        WindowPortalRenderer.INSTANCE.renderPendingWindows((GameRenderer) (Object) this, partialTick, finishTimeNano);
    }
}
