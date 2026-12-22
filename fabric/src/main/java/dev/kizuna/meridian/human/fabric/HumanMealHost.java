package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.human.server.HumanErrors;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.food.FoodProperties;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 饮食长身体的宿主：玩家吃完一样食物时记账，并按脾的进食收益多给饱和度。只管玩家，NPC 不走这里。 */
public final class HumanMealHost {
    private static final Logger LOG = LoggerFactory.getLogger(HumanMealHost.class);

    private HumanMealHost() {
        // 只有静态入口。
    }

    /** 原版已经给完这份食物的饱食度和饱和度之后调用；记账被拒只写日志，饭照样算吃了。 */
    public static void eaten(ServerPlayer player, ItemStack stack, FoodProperties food) {
        // 没绑定人体身体的玩家完全照原版。
        HumanPlayerBody body = HumanTechniqueHost.effectBody(player.getUUID());
        if (body == null) {
            return;
        }
        try {
            var meal = body.recordMeal(HumanTechniqueHost.nowMillis(),
                    BuiltInRegistries.ITEM.getKey(stack.getItem()).toString(),
                    HumanTimedMethods.day(player.level().getServer()));
            if (meal.digestion() > 0) {
                // 只加饱和度，不加饱食度；原版的封顶（不超过饱食度）照旧由 eat 处理。
                addSaturation(player, (float) (food.saturation() * meal.digestion()));
            }
            if (meal.recorded()) {
                HumanTechniqueHost.bodyChanged(player.getUUID());
            }
        } catch (HumanErrors.HostRejected rejected) {
            LOG.warn(HumanErrors.TRAINING_REJECTED, rejected);
        }
    }

    private static void addSaturation(ServerPlayer player, float extra) {
        // 走原版吃东西的入口，饱食度给 0。
        player.getFoodData().eat(new FoodProperties(0, extra, true));
    }
}
