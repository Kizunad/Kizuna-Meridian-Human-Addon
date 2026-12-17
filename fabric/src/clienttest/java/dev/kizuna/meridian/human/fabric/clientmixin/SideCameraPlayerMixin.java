package dev.kizuna.meridian.human.fabric.clientmixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.kizuna.meridian.human.fabric.SideCamera;
import net.minecraft.client.renderer.extract.LevelExtractor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 只在客户端测试里用：拍侧面机位时让原版照样画本地玩家。 */
@Mixin(LevelExtractor.class)
abstract class SideCameraPlayerMixin {
    /** 原版镜头挂在别的实体上时不画本地玩家；侧面拍片开着时把“是本地玩家”当成否，人就照常画出来。 */
    @ModifyExpressionValue(method = "extractVisibleEntities", at = @At(value = "CONSTANT",
            args = "classValue=net/minecraft/client/player/LocalPlayer"))
    private boolean meridianHumanTest$showLocalPlayer(boolean localPlayer) {
        return localPlayer && !SideCamera.active;
    }
}
