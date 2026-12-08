package dev.kizuna.meridian.human.fabric;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemUseAnimation;
import net.minecraft.world.level.Level;

/**
 * 磨石物品。只在副手、主手拿着待磨兵器时接手右键；读条在服务端开始，客户端跟着同步的「正在使用」标记走。
 */
final class WhetstoneItem extends Item {
    WhetstoneItem(Properties properties) {
        super(properties);
    }

    @Override
    public InteractionResult use(Level level, Player player, InteractionHand hand) {
        // 客户端只吞掉右键不挥手，等服务端结论。
        if (!(player instanceof ServerPlayer server)) {
            if (hand == InteractionHand.OFF_HAND) {
                return InteractionResult.CONSUME;
            }
            return InteractionResult.PASS;
        }
        return switch (HumanWhetstone.begin(server, hand)) {
            case START -> {
                player.startUsingItem(hand);
                yield InteractionResult.CONSUME;
            }
            case SLIP -> InteractionResult.CONSUME;
            case NONE -> InteractionResult.PASS;
        };
    }

    @Override
    public int getUseDuration(ItemStack stack, LivingEntity entity) {
        return HumanWhetstone.useTicks(entity.getUUID());
    }

    @Override
    public ItemUseAnimation getUseAnimation(ItemStack stack) {
        // 双臂全由 PA 的打磨剪辑画，不叠原版使用姿态。
        return ItemUseAnimation.NONE;
    }

    @Override
    public void onUseTick(Level level, LivingEntity entity, ItemStack stack, int remainingUseDuration) {
        if (entity instanceof ServerPlayer player) {
            HumanWhetstone.stroke(player, getUseDuration(stack, entity) - remainingUseDuration + 1);
        }
    }

    @Override
    public ItemStack finishUsingItem(ItemStack stack, Level level, LivingEntity entity) {
        // 读满且真的补上了才扣一块；创造模式不扣。
        if (entity instanceof ServerPlayer player && HumanWhetstone.finish(player) && !player.hasInfiniteMaterials()) {
            stack.shrink(1);
        }
        return stack;
    }

    @Override
    public boolean releaseUsing(ItemStack stack, Level level, LivingEntity entity, int remainingUseDuration) {
        if (entity instanceof ServerPlayer player) {
            HumanWhetstone.release(player);
        }
        return false;
    }
}
