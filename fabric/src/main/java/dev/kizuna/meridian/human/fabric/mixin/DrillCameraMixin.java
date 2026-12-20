package dev.kizuna.meridian.human.fabric.mixin;

import dev.kizuna.meridian.human.fabric.client.HumanDrillCamera;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Camera.class)
public abstract class DrillCameraMixin {
    @Shadow private Vec3 position;

    @Shadow protected abstract void setPosition(Vec3 position);

    @Inject(method = "alignWithEntity", at = @At("TAIL"))
    private void meridian$drillLift(float partialTick, CallbackInfo callback) {
        // 镜头已经摆在眼位，只在竖直方向叠一小段练功的起伏。
        Vec3 raised = HumanDrillCamera.raise(position, partialTick);
        if (raised != position) {
            setPosition(raised);
        }
    }
}
