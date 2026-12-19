package dev.kizuna.meridian.human.fabric.clientmixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import dev.kizuna.meridian.human.fabric.FixedCamera;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 只在客户端测试里用：摆了定死机位时，镜头的位置、朝向和视场角都按机位来。 */
@Mixin(Camera.class)
abstract class FixedCameraMixin {
    @Shadow
    protected abstract void setPosition(Vec3 position);

    @Shadow
    protected abstract void setRotation(float yaw, float pitch);

    /** 原版跟着实体摆完镜头后再挪到机位上，绕开眼高渐变和拉远碰撞，每一刻的背景都不动。 */
    @Inject(method = "alignWithEntity", at = @At("TAIL"))
    private void meridianHumanTest$fixPose(float partialTick, CallbackInfo info) {
        var pose = FixedCamera.pose;
        if (pose != null) {
            setRotation(pose.yaw(), pose.pitch());
            setPosition(pose.position());
        }
    }

    /** 机位自带视场角：窄视角从远处拍，人够大又不像贴脸拍那样变形。 */
    @ModifyReturnValue(method = "calculateFov", at = @At("RETURN"))
    private float meridianHumanTest$fixFov(float fov) {
        var pose = FixedCamera.pose;
        return pose == null ? fov : pose.fov();
    }
}
