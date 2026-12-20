package dev.kizuna.meridian.human.fabric.mixin;

import dev.kizuna.meridian.human.fabric.client.HumanDrillCamera;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(AvatarRenderer.class)
public abstract class DrillBodyMixin {
    @Inject(method = "getRenderOffset(Lnet/minecraft/client/renderer/entity/state/AvatarRenderState;)"
            + "Lnet/minecraft/world/phys/Vec3;", at = @At("RETURN"), cancellable = true)
    private void meridian$followDrillCamera(AvatarRenderState state, CallbackInfoReturnable<Vec3> callback) {
        // PA 画第一人称身体时取这个位移；身体跟镜头走同样一段，起伏只体现在地面和台阶上。
        Vec3 offset = callback.getReturnValue();
        Vec3 followed = HumanDrillCamera.follow(offset);
        if (followed != offset) {
            callback.setReturnValue(followed);
        }
    }
}
