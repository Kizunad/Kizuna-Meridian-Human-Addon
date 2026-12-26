package dev.kizuna.meridian.human.fabric.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import dev.kizuna.meridian.human.fabric.HumanWornArms;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/** 空手普通左键也吃手上穿着的拳套、指套、爪：加伤、破甲只在这一次攻击里生效，打中了才磨。 */
@Mixin(Player.class)
public abstract class WornArmsAttackMixin {
    @WrapMethod(method = "attack")
    private void meridian$wornArms(Entity target, Operation<Void> original) {
        HumanWornArms.plainAttack((Player) (Object) this, target, () -> original.call(target));
    }

    @ModifyExpressionValue(method = "attack", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/player/Player;getAttributeValue(Lnet/minecraft/core/Holder;)D"))
    private double meridian$wornDamage(double attackDamage) {
        return attackDamage + HumanWornArms.plainDamage((Player) (Object) this);
    }

    @ModifyExpressionValue(method = "attack", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;hurtOrSimulate(Lnet/minecraft/world/damagesource/DamageSource;F)Z"))
    private boolean meridian$wornLanded(boolean hurt) {
        if (hurt) {
            HumanWornArms.plainLanded((Player) (Object) this);
        }
        return hurt;
    }
}
