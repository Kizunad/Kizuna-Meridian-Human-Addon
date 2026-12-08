package dev.kizuna.meridian.human.fabric;

import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;

/**
 * 磨石：副手磨石、主手受损的剑，真实走物品的右键与读满入口（测试玩家不逐 tick 更新，读满由测试直接调用）。
 * 随包配置：普通兵器基准一成，每次少两成基准，最多五次。
 */
public final class HumanWhetstoneGameTest {
    private static final int TIMEOUT = 40;
    private static final int[] REPAIRS = {25, 20, 15, 10, 5};
    private static final int START_DAMAGE = 200;
    private static final int FRESH_USE_TICKS = 60;

    @GameTest(maxTicks = TIMEOUT)
    public void sharpeningRestoresLessEachTimeAndStopsAfterFive(GameTestHelper context) {
        // 铁剑最大耐久 250：五次依次补 25、20、15、10、5，第六次打滑不耗磨石。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            var player = fixture.player;
            player.setGameMode(GameType.SURVIVAL);
            var sword = new ItemStack(Items.IRON_SWORD);
            sword.setDamageValue(START_DAMAGE);
            player.setItemInHand(InteractionHand.MAIN_HAND, sword);
            player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(HumanWhetstone.WHETSTONE, REPAIRS.length + 1));
            int damage = START_DAMAGE;
            for (int index = 0; index < REPAIRS.length; index++) {
                grind(context, player);
                damage -= REPAIRS[index];
                var held = player.getMainHandItem();
                context.assertTrue(held.getDamageValue() == damage,
                        "第 " + (index + 1) + " 次磨后损耗 " + held.getDamageValue() + "，应为 " + damage);
                context.assertTrue(HumanWhetstone.sharpened(held) == index + 1, "磨过次数没记上");
                context.assertTrue(player.getOffhandItem().getCount() == REPAIRS.length - index,
                        "磨石没有每次用掉一块");
            }
            var result = player.getOffhandItem().use(player.level(), player, InteractionHand.OFF_HAND);
            context.assertTrue(result.consumesAction() && !player.isUsingItem(), "磨满五次后还在读条");
            context.assertTrue(player.getMainHandItem().getDamageValue() == damage, "磨不动时还补了耐久");
            context.assertTrue(player.getOffhandItem().getCount() == 1, "磨不动时耗了磨石");
            context.assertTrue(player.getCooldowns().isOnCooldown(player.getOffhandItem()), "打滑后磨石没有短暂冷却");
        }
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT)
    public void whetstoneOnlyWorksFromOffHandOnDamagedEdgedWeapons(GameTestHelper context) {
        // 主手拿磨石、主手是满耐久的剑、主手是不带刃的东西：都不接手，也不耗磨石。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            var player = fixture.player;
            player.setGameMode(GameType.SURVIVAL);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(HumanWhetstone.WHETSTONE));
            var damaged = new ItemStack(Items.IRON_SWORD);
            damaged.setDamageValue(START_DAMAGE);
            player.setItemInHand(InteractionHand.OFF_HAND, damaged);
            context.assertFalse(player.getMainHandItem().use(player.level(), player, InteractionHand.MAIN_HAND)
                    .consumesAction(), "主手拿磨石也开始磨了");
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_SWORD));
            player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(HumanWhetstone.WHETSTONE));
            context.assertFalse(player.getOffhandItem().use(player.level(), player, InteractionHand.OFF_HAND)
                    .consumesAction(), "满耐久的剑也开始磨了");
            var pickaxe = new ItemStack(Items.IRON_PICKAXE);
            pickaxe.setDamageValue(START_DAMAGE);
            player.setItemInHand(InteractionHand.MAIN_HAND, pickaxe);
            context.assertFalse(player.getOffhandItem().use(player.level(), player, InteractionHand.OFF_HAND)
                    .consumesAction(), "镐不在 sharpenable 标签里也开始磨了");
            context.assertTrue(player.getOffhandItem().getCount() == 1, "没磨也耗了磨石");
        }
        context.succeed();
    }

    @GameTest(maxTicks = TIMEOUT)
    public void releasingEarlyKeepsStoneAndDurability(GameTestHelper context) {
        // 常人新鲜身体读条 60 tick；中途松手不补不耗。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            var player = fixture.player;
            player.setGameMode(GameType.SURVIVAL);
            var axe = new ItemStack(Items.IRON_AXE);
            axe.setDamageValue(START_DAMAGE);
            player.setItemInHand(InteractionHand.MAIN_HAND, axe);
            player.setItemInHand(InteractionHand.OFF_HAND, new ItemStack(HumanWhetstone.WHETSTONE));
            player.getOffhandItem().use(player.level(), player, InteractionHand.OFF_HAND);
            context.assertTrue(player.isUsingItem(), "斧没有开始磨");
            int ticks = player.getUseItem().getUseDuration(player);
            context.assertTrue(ticks == FRESH_USE_TICKS, "新鲜身体读条 " + ticks + " tick，应为 " + FRESH_USE_TICKS);
            player.releaseUsingItem();
            context.assertTrue(player.getMainHandItem().getDamageValue() == START_DAMAGE, "松手后补了耐久");
            context.assertTrue(player.getOffhandItem().getCount() == 1, "松手后耗了磨石");
            context.assertTrue(HumanWhetstone.sharpened(player.getMainHandItem()) == 0, "松手后记了次数");
        }
        context.succeed();
    }

    private static void grind(GameTestHelper context, net.minecraft.server.level.ServerPlayer player) {
        // 右键开始读条，再走物品的读满入口。
        var result = player.getOffhandItem().use(player.level(), player, InteractionHand.OFF_HAND);
        context.assertTrue(result.consumesAction() && player.isUsingItem(), "没有开始磨");
        var stone = player.getUseItem();
        var rest = stone.finishUsingItem(player.level(), player);
        player.setItemInHand(InteractionHand.OFF_HAND, rest);
        player.stopUsingItem();
    }
}
