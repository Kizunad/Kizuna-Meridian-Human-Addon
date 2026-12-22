package dev.kizuna.meridian.human.fabric.mixin;

import dev.kizuna.meridian.human.fabric.HumanMealHost;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.Consumable;
import net.minecraft.world.level.Level;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 一份食物真正吃下去的那一刻（原版已加完饱食度，物品还没扣）。中途松手、NPC 吃、客户端预演都不算。 */
@Mixin(FoodProperties.class)
public abstract class FoodEatenMixin {
    @Inject(method = "onConsume", at = @At("RETURN"))
    private void meridian$eaten(Level level, LivingEntity entity, ItemStack stack, Consumable consumable,
                                CallbackInfo callback) {
        // 只有服务端玩家进这条路。
        if (entity instanceof ServerPlayer player) {
            HumanMealHost.eaten(player, stack, (FoodProperties) (Object) this);
        }
    }
}
