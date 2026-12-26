package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

/** 穿戴兵器按类别给空手招式加伤、破甲、磨损；测试数据把几样原版物品当成拳套、指套、爪和铁靴。 */
public final class HumanWornArmsGameTest {
    private static final double FIST_BASE = 1.5;
    private static final double FIST_MULTIPLIER = 1.2;
    private static final double BOTH_ARMS = 1.2;
    private static final double GAUNTLET = 2.5;
    private static final double FINGER = 2;
    private static final double CLAW = 2.6;
    private static final double TOE_BOOTS = 2.4;
    private static final int GAUNTLET_COST = 2;
    private static final int TOE_BOOTS_COST = 3;
    private static final double TARGET_ARMOR = 20;
    private static final double FINGER_ARMOR = 0.5;
    private static final int ATTACK_READY_TICKS = 10;
    private static final int JOIN_INVULNERABILITY_TICKS = 60;
    private static final float FACING_ATTACKER_YAW = 180;
    private static final String CHEST = "chest";
    /** 护甲只剩四分之一的那一拳至少要比完整护甲多伤这么多倍。 */
    private static final double PIERCED_GAIN = 1.05;
    private static final Map<UUID, List<HumanWornArms.Piece>> WORN = new ConcurrentHashMap<>();

    static {
        HumanWornArms.registerReader(entity -> WORN.getOrDefault(entity.getUUID(), List.of()));
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void eachFormOnlyFeedsItsOwnTechniquesBeforeTheMultiplier(GameTestHelper context) {
        // 拳套只加拳、指套只加指、爪只加爪，肘膝擒拿都不加；加在书级基础上，再乘本击倍率和双手倍数；同类取最强不叠。
        double bare = FIST_BASE * FIST_MULTIPLIER;
        Item[] all = {Items.IRON_NUGGET, Items.GOLD_NUGGET, Items.PRISMARINE_SHARD, Items.BONE};
        dose(context, HumanFistGameTest.punch("rear"), bare);
        dose(context, HumanFistGameTest.punch("rear"), (FIST_BASE + GAUNTLET) * FIST_MULTIPLIER, all);
        dose(context, HumanFistGameTest.punch("both"), (FIST_BASE + GAUNTLET) * FIST_MULTIPLIER * BOTH_ARMS, all);
        dose(context, typed("form_finger"), (FIST_BASE + FINGER) * FIST_MULTIPLIER, all);
        dose(context, typed("form_claw"), (FIST_BASE + CLAW) * FIST_MULTIPLIER, all);
        dose(context, typed("form_none"), bare, all);
        dose(context, typed("form_claw"), bare, Items.GOLD_NUGGET);
        dose(context, HumanCombatFixture.legStrike(UUID.randomUUID().toString()), HumanCombatFixture.LEG_BASE_DAMAGE,
                all);
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void toeBootsReplaceBootArmorAndWearOnce(GameTestHelper context) {
        // 有数据的靴子：腿法只加它写的伤害，不再加靴子护甲那一项；末击按它自己的磨损磨一次。拳不受靴子影响。
        try (var fixture = new HumanCombatFixture(context)) {
            var boots = new ItemStack(Items.COPPER_BOOTS);
            fixture.human.player.setItemSlot(EquipmentSlot.FEET, boots);
            context.assertTrue(HumanTechniqueFacts.armor(boots) > 0, "这双靴子要有护甲，用例才有意义");
            var kicked = fixture.target(0, HumanCombatFixture.TARGET_DISTANCE);
            fixture.submit(HumanCombatFixture.legStrike(UUID.randomUUID().toString()));
            near(context, kicked.doses.getFirst(), HumanCombatFixture.LEG_BASE_DAMAGE + TOE_BOOTS, "铁靴腿法剂量");
            int worn = fixture.human.player.getItemBySlot(EquipmentSlot.FEET).getDamageValue();
            context.assertTrue(worn == TOE_BOOTS_COST, "铁靴应按自己的磨损磨一次，实际 " + worn);
            kicked.discard();
            var punched = fixture.target(0, HumanCombatFixture.TARGET_DISTANCE);
            fixture.submit(HumanFistGameTest.punch("rear"));
            near(context, punched.doses.getFirst(), FIST_BASE * FIST_MULTIPLIER, "穿铁靴出拳");
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void piercingOnlyLastsForTheHitAndGauntletsWearOnTheLastStrike(GameTestHelper context) {
        // 没绑身体的目标：指套这一下护甲按 0.5 算，打完复原；末击磨一次，不是末击不磨。
        try (var fixture = new HumanCombatFixture(context)) {
            var spent = wear(fixture, Items.PRISMARINE_SHARD, Items.GOLD_NUGGET);
            var target = fixture.target(0, HumanCombatFixture.TARGET_DISTANCE);
            target.getAttribute(Attributes.ARMOR).setBaseValue(TARGET_ARMOR);
            fixture.submit(typed("form_finger"));
            context.assertTrue(target.armors.equals(List.of(TARGET_ARMOR * FINGER_ARMOR)),
                    "指套这一下的护甲不对：" + target.armors);
            near(context, target.getAttributeValue(Attributes.ARMOR), TARGET_ARMOR, "打完以后的护甲");
            context.assertTrue(spent.equals(List.of(1)), "指套末击应磨一次：" + spent);
            fixture.submit(lastStrike(HumanFistGameTest.punch("rear"), false /* last */));
            context.assertTrue(spent.equals(List.of(1)), "不是末击也磨了：" + spent);
            fixture.submit(lastStrike(HumanFistGameTest.punch("rear"), true /* last */));
            context.assertTrue(spent.equals(List.of(1, GAUNTLET_COST)), "拳套末击磨损不对：" + spent);
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void plainEmptyHandAttackUsesTheStrongestHandPiece(GameTestHelper context) {
        // 普通左键空手：拳套、指套、爪里取最强的一件加上去，打中磨一次；手里拿着东西时不加也不磨。
        try (var fixture = new HumanCombatFixture(context)) {
            double bare = plain(fixture, ItemStack.EMPTY);
            double sword = plain(fixture, new ItemStack(Items.IRON_SWORD));
            var spent = wear(fixture, Items.GOLD_NUGGET, Items.PRISMARINE_SHARD);
            near(context, plain(fixture, ItemStack.EMPTY), bare + GAUNTLET, "戴拳套的普通左键");
            context.assertTrue(spent.equals(List.of(GAUNTLET_COST)), "普通左键打中应磨一次：" + spent);
            near(context, plain(fixture, new ItemStack(Items.IRON_SWORD)), sword, "拿剑时戴拳套");
            context.assertTrue(spent.size() == 1, "拿剑也磨了拳套：" + spent);
            var immune = ready(fixture, ItemStack.EMPTY);
            immune.setInvulnerable(true /* invulnerable */);
            fixture.human.player.attack(immune);
            context.assertTrue(spent.size() == 1, "没伤到人也磨了拳套：" + spent);
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void bodiedTargetsLoseMoreWhenTheirPartArmorIsPierced(GameTestHelper context) {
        // 绑了身体的目标按部位护甲结算：同一拳打穿甲的胸，戴破甲的那件伤得更多；摘掉以后回到原来的伤。
        var attacker = new HumanCombatFixture(context);
        var defender = new HumanTechniqueTestPlayer(context);
        var server = context.getLevel().getServer();
        boolean originalPvp = server.getGameRules().get(GameRules.PVP);
        server.getGameRules().set(GameRules.PVP, true /* pvp */, server);
        Vec3 pos = attacker.human.player.position().add(0, 0, HumanCombatFixture.TARGET_DISTANCE);
        defender.player.snapTo(pos.x, pos.y, pos.z, FACING_ATTACKER_YAW, 0);
        defender.player.setGameMode(GameType.SURVIVAL);
        defender.player.setItemSlot(EquipmentSlot.CHEST, new ItemStack(Items.DIAMOND_CHESTPLATE));
        context.runAfterDelay(JOIN_INVULNERABILITY_TICKS + 1, () -> {
            try (attacker; defender) {
                double before = chestLoss(attacker, defender);
                wear(attacker, Items.FLINT);
                double pierced = chestLoss(attacker, defender);
                WORN.remove(attacker.human.player.getUUID());
                double after = chestLoss(attacker, defender);
                context.assertTrue(before > 0 && pierced > Math.max(before, after) * PIERCED_GAIN,
                        "破甲没有让胸口伤得更多：" + before + " / " + pierced + " / " + after);
                context.succeed();
            } finally {
                WORN.remove(attacker.human.player.getUUID());
                server.getGameRules().set(GameRules.PVP, originalPvp, server);
            }
        });
    }

    private static double chestLoss(HumanCombatFixture attacker, HumanTechniqueTestPlayer defender) {
        double before = chest(defender);
        EffectIntent punch = HumanFistGameTest.punch("rear");
        var limb = punch.getLimbStrike();
        attacker.submit(punch.toBuilder().setLimbStrike(limb.toBuilder()
                .setStrike(limb.getStrike().toBuilder().setFixedPartId(CHEST))).build());
        return before - chest(defender);
    }

    private static double chest(HumanTechniqueTestPlayer defender) {
        return defender.body().snapshot().partStates().stream().filter(part -> part.id().value().equals(CHEST))
                .findFirst().orElseThrow().hp();
    }

    private static void dose(GameTestHelper context, EffectIntent effect, double expected, Item... worn) {
        // 每一拳用新夹具，免得无敌帧和上一拳的疲劳混进来。
        try (var fixture = new HumanCombatFixture(context)) {
            wear(fixture, worn);
            var target = fixture.target(0, HumanCombatFixture.TARGET_DISTANCE);
            fixture.submit(effect);
            context.assertTrue(target.doses.size() == 1, "应当正好打中一次：" + target.doses);
            near(context, target.doses.getFirst(), expected, effect.getEffectId() + " 穿着 " + Arrays.toString(worn));
            WORN.remove(fixture.human.player.getUUID());
        }
    }

    private static double plain(HumanCombatFixture fixture, ItemStack held) {
        var target = ready(fixture, held);
        fixture.human.player.attack(target);
        double dose = target.doses.getFirst();
        target.discard();
        return dose;
    }

    private static HumanCombatFixture.Target ready(HumanCombatFixture fixture, ItemStack held) {
        // 蓄满攻击冷却再打，剂量里才没有原版的冷却折扣；站在地上，不触发暴击。
        var player = fixture.human.player;
        player.setItemInHand(InteractionHand.MAIN_HAND, held);
        for (int tick = 0; tick < ATTACK_READY_TICKS * 2; tick++) {
            player.doTick();
        }
        player.setOnGround(true /* onGround */);
        return fixture.target(0, HumanCombatFixture.TARGET_DISTANCE);
    }

    private static List<Integer> wear(HumanCombatFixture fixture, Item... items) {
        // 返回的表按顺序记下每次磨了多少。
        List<Integer> spent = new ArrayList<>();
        WORN.put(fixture.human.player.getUUID(), Arrays.stream(items)
                .map(item -> new HumanWornArms.Piece(new ItemStack(item), spent::add)).toList());
        return spent;
    }

    private static EffectIntent typed(String damageType) {
        // 换成带类别标签的伤害类型，别的和后手拳一样。
        EffectIntent punch = HumanFistGameTest.punch("rear");
        var limb = punch.getLimbStrike();
        return lastStrike(punch.toBuilder().setLimbStrike(limb.toBuilder().setStrike(limb.getStrike().toBuilder()
                .setDamageTypeId("meridian_human_test:" + damageType))).build(), true /* last */);
    }

    private static EffectIntent lastStrike(EffectIntent punch, boolean last) {
        var limb = punch.getLimbStrike();
        return punch.toBuilder().setLimbStrike(limb.toBuilder()
                .setStrike(limb.getStrike().toBuilder().setLastStrike(last))).build();
    }

    private static void near(GameTestHelper context, double actual, double expected, String label) {
        // 剂量经过一次单精度，只允许舍入误差。
        context.assertTrue(Math.abs(actual - expected) < HumanCombatFixture.EPSILON,
                label + "：预期 " + expected + "，实际 " + actual);
    }
}
