package dev.kizuna.meridian.human.fabric.mixin;

import dev.kizuna.meridian.human.server.HumanSleepRules;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.food.FoodData;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * 在床上躺着时，饱食度自然回血的计时走得更快：每 tick 多走「倍数 - 1」步，回血间隔按倍数缩短。
 * 每次回多少、扣多少饱食度、是否遵守自然恢复规则，都照原版或 Vanilla-Healing 的规矩不变。
 * 只在原版会走回血计时的条件下（饱食度至少 18 且受了伤）加快，挨饿扣血的计时不受影响。
 */
@Mixin(FoodData.class)
public abstract class SleepNaturalHealingMixin {
    private static final int REGENERATION_FOOD = 18;

    @Shadow private int foodLevel;
    @Shadow private int tickTimer;

    @Inject(method = "tick", at = @At("HEAD"))
    private void meridian$fasterInBed(ServerPlayer player, CallbackInfo callback) {
        if (player.isSleeping() && foodLevel >= REGENERATION_FOOD && player.isHurt()) {
            tickTimer += HumanSleepRules.configured().bedNaturalHealingSpeed() - 1;
        }
    }
}
