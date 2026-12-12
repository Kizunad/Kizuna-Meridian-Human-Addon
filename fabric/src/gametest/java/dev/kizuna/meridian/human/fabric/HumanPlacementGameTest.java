package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.protocol.CapabilityProtobuf;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.world.TechniquePlacementScope;
import dev.kizuna.meridian.technique.fabric.world.TechniqueStatusBenefits;
import dev.kizuna.meridian.technique.fabric.world.TechniqueStatusParticles;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Placement;
import dev.kizuna.meridian.technique.server.TechniqueService;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleType;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.gamerules.GameRules;
import net.minecraft.world.phys.Vec3;

import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.function.Function;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 落点：同一式平视、低头、抬头落在不同的部位组（伤害附属 anatomies 里人形的四组），后果随部位走；
 * 兵器击和拳都一样；目标倒地时抬头那一下落到躯干。用《破门斩·破门》的落点（臂｜低→躯干 仰→头）。
 */
public final class HumanPlacementGameTest {
    private static final int JOIN_INVULNERABILITY_TICKS = 60;
    private static final float FACING_ATTACKER_YAW = 180;
    private static final double LOW_DEGREES = 30;
    private static final double HIGH_DEGREES = -25;
    private static final long DOWN_MILLIS = 5_000;
    private static final double DOWN_MOVEMENT = 0.2;
    private static final long WINDED_CHECK_MILLIS = 4_000;
    private static final double WINDED_CHECK_MULTIPLIER = 0.5;
    private static final Placement CLEAVE = Placement.newBuilder()
            .setMain("arms").setLow("torso").setHigh("head").build();
    /** 瞄各组时能落到的部位，和伤害附属随包配置的 aims、anatomies 一致；颈只有瞄头颈才落。 */
    private static final Map<String, List<String>> GROUPS = Map.of(
            "head", List.of("head"),
            "torso", List.of("chest", "abdomen", "pelvis"),
            "arms", List.of("left_upper_arm", "left_forearm", "left_hand",
                    "right_upper_arm", "right_forearm", "right_hand"),
            "legs", List.of("left_thigh", "left_lower_leg", "left_foot",
                    "right_thigh", "right_lower_leg", "right_foot"));

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void weaponCleaveLandsOnArmsTorsoOrHeadByPitch(GameTestHelper context) {
        // 斧子破门：平视落臂、低头落躯干、抬头落头，每一下只伤那一组。
        duel(context, (attacker, defender) -> {
            attacker.hold(Items.IRON_AXE, Items.AIR);
            Function<String, EffectIntent> cleave = castId -> placed(HumanCombatFixture.strike("cleave", 0, castId));
            expectGroup(context, attacker, defender, 0, cleave.apply("level"), "arms");
            expectGroup(context, attacker, defender, LOW_DEGREES, cleave.apply("low"), "torso");
            expectGroup(context, attacker, defender, HIGH_DEGREES, cleave.apply("high"), "head");
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void fistPlacementFollowsPitchAndADownedTargetTakesItOnTheTorso(GameTestHelper context) {
        // 拳走普通受伤入口也认落点；对方倒地时抬头那一拳打不到头，落在躯干。
        duel(context, (attacker, defender) -> {
            expectGroup(context, attacker, defender, 0, placedPunch(), "arms");
            expectGroup(context, attacker, defender, LOW_DEGREES, placedPunch(), "torso");
            TechniqueFabric.service().stagger(defender.player.getUUID(), new TechniqueService.Stagger(
                    DOWN_MILLIS, DOWN_MOVEMENT, TechniqueService.StaggerKind.DOWN));
            expectGroup(context, attacker, defender, HIGH_DEGREES, placedPunch(), "torso");
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void cleaveToTheHeadDazesAndToTheTorsoWinds(GameTestHelper context) {
        // 斧子落在臂上什么都不挂；抬头一拳落头挂眩晕，低头一斧落躯干挂岔气（斧子劈头会直接打倒、一拳打胸不到半成，都不挂）。
        duel(context, (attacker, defender) -> {
            attacker.hold(Items.IRON_AXE, Items.AIR);
            Function<String, EffectIntent> cleave = castId -> placed(HumanCombatFixture.strike("cleave", 0, castId));
            var player = defender.player;
            expectGroup(context, attacker, defender, 0, cleave.apply("arms"), "arms");
            context.assertTrue(!player.hasEffect(effect(HumanDazeWinding.DAZED))
                    && !player.hasEffect(effect(HumanDazeWinding.WINDED)), "落在臂上也挂了眩晕或岔气");
            BodySnapshot before = defender.body().snapshot();
            defender.connection.packets().clear();
            expectGroup(context, attacker, defender, HIGH_DEGREES, placedPunch(), "head");
            context.assertTrue(player.hasEffect(effect(HumanDazeWinding.DAZED)), "落在头上没挂眩晕；头部 HP "
                    + partHp(before, "head") + " → " + partHp(defender.body().snapshot(), "head")
                    + "，倒下 " + player.isDeadOrDying());
            context.assertTrue(sawParticles(defender, TechniqueStatusParticles.DAZE_STARS), "挂了眩晕却没出金星");
            BodySnapshot beforeTorso = defender.body().snapshot();
            expectGroup(context, attacker, defender, LOW_DEGREES, cleave.apply("low"), "torso");
            context.assertTrue(player.hasEffect(effect(HumanDazeWinding.WINDED)), "落在躯干没挂岔气；各部位掉血 "
                    + partLosses(beforeTorso, defender.body().snapshot())
                    + "，倒下 " + player.isDeadOrDying());
            context.assertTrue(sawParticles(defender, TechniqueStatusParticles.WINDED_BREATH), "挂了岔气却没出散气");
            windedModifiersPassFramework(defender);
        });
    }

    private static boolean sawParticles(HumanTechniqueTestPlayer viewer, ParticleType<?> type) {
        // 看真正发到客户端的包：状态挂上了但粒子没发，玩家眼里就是什么都没发生。
        return viewer.connection.packets().stream().anyMatch(packet ->
                packet instanceof ClientboundLevelParticlesPacket particles
                        && particles.getParticle().getType() == type);
    }

    private static void windedModifiersPassFramework(HumanTechniqueTestPlayer defender) {
        // 岔气压回复是排到下一刻挂的，这里直接把同一批修正过一遍框架校验：器官修正不许带组织维度。
        long durationMillis = WINDED_CHECK_MILLIS;
        for (var modifier : HumanDazeWinding.modifiers(defender.body().techniqueMessage(), 0, durationMillis,
                WINDED_CHECK_MULTIPLIER)) {
            CapabilityProtobuf.fromModifier(modifier);
        }
    }

    private static double partHp(BodySnapshot body, String part) {
        // 失败时报这个部位挨打前后的 HP，看是份额不够门槛还是人倒了。
        return groupHp(body, List.of(part));
    }

    private static Holder<MobEffect> effect(String id) {
        return TechniqueStatusBenefits.get(id).effect();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void placementOnlyAppliesToTheSameTargetAndSource(GameTestHelper context) {
        // 落点只套在这一下：换个来源对象（附伤、反伤）或换个目标都问不到组，出了这一下也问不到。
        duel(context, (attacker, defender) -> {
            var source = defender.player.damageSources().playerAttack(attacker.human.player);
            var other = defender.player.damageSources().playerAttack(attacker.human.player);
            boolean seen = TechniquePlacementScope.land(attacker.human.player, defender.player, source, CLEAVE,
                    () -> TechniquePlacementScope.aimedGroup(defender.player, source).isPresent()
                            && TechniquePlacementScope.aimedGroup(defender.player, other).isEmpty()
                            && TechniquePlacementScope.aimedGroup(attacker.human.player, source).isEmpty());
            context.assertTrue(seen, "落点漏给了别的来源或别的目标，或者这一下里问不到");
            context.assertTrue(TechniquePlacementScope.aimedGroup(defender.player, source).isEmpty(),
                    "这一下结束以后落点还在");
        });
    }

    private static void expectGroup(GameTestHelper context, HumanCombatFixture attacker,
                                    HumanTechniqueTestPlayer defender, double pitchBelowLine, EffectIntent hit,
                                    String group) {
        // 把视线摆到比看向对方躯干中心低（或高）这么多度，打一下：掉得最多的部位在这一组，这一组也掉得最多。
        // 一下打空了某个部位时，多出来的伤按伤害附属的规矩摊到全身，别的组掉一点不算落错。
        aim(attacker, defender, pitchBelowLine);
        defender.player.invulnerableTime = 0;
        BodySnapshot before = defender.body().snapshot();
        attacker.submit(hit);
        BodySnapshot after = defender.body().snapshot();
        var losses = new TreeMap<String, Double>();
        for (var entry : GROUPS.entrySet()) {
            losses.put(entry.getKey(), groupHp(before, entry.getValue()) - groupHp(after, entry.getValue()));
        }
        Map<String, Double> parts = partLosses(before, after);
        String report = "俯仰差 " + pitchBelowLine + " 度应落在 " + group + "；各组掉血 " + losses + "；各部位 " + parts;
        String struck = parts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey)
                .orElse("");
        context.assertTrue(GROUPS.get(group).contains(struck), report);
        for (var entry : losses.entrySet()) {
            if (!entry.getKey().equals(group)) {
                context.assertTrue(entry.getValue() < losses.get(group), report);
            }
        }
    }

    private static Map<String, Double> partLosses(BodySnapshot before, BodySnapshot after) {
        // 失败时列出每个掉了血的部位，看是选错了组还是有额外的伤落到别处。
        var losses = new TreeMap<String, Double>();
        for (var part : before.partStates()) {
            double now = after.partStates().stream().filter(other -> other.id().equals(part.id()))
                    .mapToDouble(other -> other.hp()).findFirst().orElse(part.hp());
            if (part.hp() - now > HumanCombatFixture.EPSILON) {
                losses.put(part.id().value(), part.hp() - now);
            }
        }
        return losses;
    }

    private static void aim(HumanCombatFixture attacker, HumanTechniqueTestPlayer defender, double pitchBelowLine) {
        // 先平视量出那条线的俯仰，再在它上面加偏移。
        var player = attacker.human.player;
        player.setXRot(0);
        double line = -TechniquePlacementScope.pitchBelowLine(player, defender.player);
        player.setXRot((float) (line + pitchBelowLine));
    }

    private static EffectIntent placed(EffectIntent strike) {
        // 给这一击写上破门的落点。
        var weapon = strike.getWeaponStrike();
        return strike.toBuilder().setWeaponStrike(weapon.toBuilder()
                .setStrike(weapon.getStrike().toBuilder().setPlacement(CLEAVE))).build();
    }

    private static EffectIntent placedPunch() {
        // 测试拳的后手拳，写上同一个落点。
        EffectIntent punch = HumanFistGameTest.punch("rear");
        var limb = punch.getLimbStrike();
        return punch.toBuilder().setLimbStrike(limb.toBuilder()
                .setStrike(limb.getStrike().toBuilder().setPlacement(CLEAVE))).build();
    }

    private static double groupHp(BodySnapshot body, List<String> parts) {
        // 这一组部位当前 HP 之和；身体上没有的部位不算。
        return body.partStates().stream().filter(part -> parts.contains(part.id().value()))
                .mapToDouble(part -> part.hp()).sum();
    }

    /** 两个玩家面对面站好、打开 PVP，过了入场无敌再跑检查；结束时恢复规则、收回两个玩家。 */
    private static void duel(GameTestHelper context, Check check) {
        var attacker = new HumanCombatFixture(context);
        var defender = new HumanTechniqueTestPlayer(context);
        var server = context.getLevel().getServer();
        boolean originalPvp = server.getGameRules().get(GameRules.PVP);
        server.getGameRules().set(GameRules.PVP, true /* pvp */, server);
        Vec3 pos = attacker.human.player.position().add(0, 0, HumanCombatFixture.TARGET_DISTANCE);
        defender.player.snapTo(pos.x, pos.y, pos.z, FACING_ATTACKER_YAW, 0);
        defender.player.setYHeadRot(FACING_ATTACKER_YAW);
        defender.player.setGameMode(GameType.SURVIVAL);
        context.runAfterDelay(JOIN_INVULNERABILITY_TICKS + 1, () -> {
            try (attacker; defender) {
                check.run(attacker, defender);
                context.succeed();
            } finally {
                server.getGameRules().set(GameRules.PVP, originalPvp, server);
            }
        });
    }

    /** 两个玩家摆好以后要做的检查。 */
    private interface Check {
        void run(HumanCombatFixture attacker, HumanTechniqueTestPlayer defender);
    }
}
