package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthSource;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.MuscleStat;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganStat;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages.PartState;
import dev.kizuna.meridian.protocol.pb.BodyMessages.TimeCursor;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.SetAddonProgress;
import org.junit.Test;

import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.Assert.*;

/** 练法的身体规则（越累越少、伤处不长）和按时长记份的日常练法（当天递减、封顶、跨日重数）。 */
public final class HumanMethodBodyTest {
    private static final HumanGrowthRules RULES = HumanGrowthRules.defaults();
    private static final String LIFT = "meridian_basic_techniques:stone_lock_lift";
    private static final String SAND_PALM = "meridian_basic_techniques:sand_palm";
    private static final String BUCKET = "meridian_basic_techniques:water_bucket_hold";
    private static final String FROG = "meridian_basic_techniques:frog_jump";
    private static final String HEART_DRILL = "meridian_basic_techniques:high_knee_breath";
    private static final double TOLERANCE = 1e-6;

    @Test
    public void tiredArmsGrowLessThanFreshOnes() {
        // 起式时两臂和胸全累：每块臂肌、胸大肌只记两成；不累时记满（臂六块 + 胸大肌两块）。量疲劳用的是起式快照，不是收势时的身体。
        BodySnapshot body = adult(0);
        var fresh = HumanTraining.methodLoads(body, LIFT, RULES);
        assertEquals(8, fresh.size());
        assertTrue(fresh.stream().allMatch(load -> load.target().getMuscle().getStat() == MuscleStat.MUSCLE_STRENGTH
                && Math.abs(load.load() - 62500) < TOLERANCE));
        var exhausted = new HumanTraining.Readiness(fresh.stream().collect(Collectors.toMap(
                load -> load.target().getMuscle().getTissueId(), load -> 1.0)), Map.of());
        assertTrue(HumanTraining.methodLoads(body, LIFT, RULES, exhausted).stream()
                .allMatch(load -> Math.abs(load.load() - 62500 * 0.2) < TOLERANCE));
    }

    @Test
    public void bucketHoldBuildsArmEnduranceAndFrogJumpLegBurst() {
        // 平举水桶记两臂六块肌肉的耐力，蛙跳记两腿六块肌肉的爆发，各记满一份。
        BodySnapshot body = adult(0);
        var bucket = HumanTraining.methodLoads(body, BUCKET, RULES);
        assertEquals(6, bucket.size());
        assertTrue(bucket.stream().allMatch(load -> load.target().getMuscle().getStat() == MuscleStat.MUSCLE_ENDURANCE
                && Math.abs(load.load() - 62500) < TOLERANCE));
        var frog = HumanTraining.methodLoads(body, FROG, RULES);
        assertEquals(6, frog.size());
        assertTrue(frog.stream().allMatch(load -> load.target().getMuscle().getStat() == MuscleStat.MUSCLE_BURST
                && Math.abs(load.load() - 62500) < TOLERANCE));
    }

    @Test
    public void highKneeBreathGrowsHeartRecoveryAndATouchOfEndurance() {
        // 急踏调息只练心：恢复记 20000，耐力记 5000；起式时心累一半，两项都按 1 − 0.8 × 0.5 = 0.6 打折。
        BodySnapshot body = adult(0);
        var fresh = HumanTraining.methodLoads(body, HEART_DRILL, RULES);
        assertEquals(Map.of(OrganStat.ORGAN_RECOVERY, 20000.0, OrganStat.ORGAN_ENDURANCE, 5000.0), fresh.stream()
                .filter(load -> load.target().getOrgan().getOrganId().equals("heart"))
                .collect(Collectors.toMap(load -> load.target().getOrgan().getStat(), HumanGrowth.Load::load)));
        assertEquals(2, fresh.size());
        var halfTired = new HumanTraining.Readiness(Map.of(), Map.of("heart", 0.5));
        assertTrue(HumanTraining.methodLoads(body, HEART_DRILL, RULES, halfTired).stream()
                .allMatch(load -> load.target().getOrgan().getStat() == OrganStat.ORGAN_RECOVERY
                        ? Math.abs(load.load() - 12000) < TOLERANCE : Math.abs(load.load() - 3000) < TOLERANCE));
    }

    @Test
    public void readinessReadsFatigueAgainstCapacity() {
        // 量出来的是疲劳占上限的比例；皮、骨这类没有疲劳上限的组织不记。
        BodySnapshot body = adult(0);
        var tissue = body.getStructure().getTissuesList().stream()
                .filter(item -> item.getTagsList().contains("human:arm_muscle")).findFirst().orElseThrow();
        var states = body.toBuilder();
        for (int index = 0; index < states.getTissueStatesCount(); index++) {
            if (states.getTissueStates(index).getId().equals(tissue.getId())) {
                states.setTissueStates(index, states.getTissueStates(index).toBuilder()
                        .setFatigue(tissue.getFatigueCapacity() / 2));
            }
        }
        var readiness = HumanTraining.readiness(states.build());
        assertEquals(0.5, readiness.tissueFatigue().get(tissue.getId()), TOLERANCE);
        assertTrue(body.getStructure().getTissuesList().stream().filter(item -> item.getFatigueCapacity() <= 0)
                .noneMatch(item -> readiness.tissueFatigue().containsKey(item.getId())));
    }

    @Test
    public void injuredHandDoesNotHardenUnderCutoff() {
        // 一刀切：左手血量 70%（低于 75%）这一项记 0，右手照记。
        BodySnapshot body = setPartHp(adult(0), "left_hand", 0.7);
        var parts = HumanTraining.methodLoads(body, SAND_PALM, RULES).stream()
                .map(load -> load.target().getPartHardness()).collect(Collectors.toSet());
        assertEquals(java.util.Set.of("right_hand"), parts);
    }

    @Test
    public void scaledModeGrowsInjuredPartsPartially() {
        // 渐变：满血全记，门槛 75% 处为 0，87.5% 血记一半。
        var scaled = HumanGrowthRules.parse(withoutMethodBody() + """
                [method_body]
                fatigue_weight = 0.8
                injury_mode = "scaled"
                injured_below = 0.75
                """);
        BodySnapshot body = setPartHp(adult(0), "left_hand", 0.875);
        Map<String, Double> loads = HumanTraining.methodLoads(body, SAND_PALM, scaled).stream()
                .collect(Collectors.toMap(load -> load.target().getPartHardness(), HumanGrowth.Load::load));
        assertEquals(250000 * 0.5, loads.get("left_hand"), TOLERANCE);
        assertEquals(250000, loads.get("right_hand"), TOLERANCE);
        assertEquals(0, scaled.methodBody().health(0.75), 0);
        assertEquals(1, scaled.methodBody().health(1), 0);
    }

    @Test
    public void methodBodyConfigDefaultsAndRejectsBadValues() {
        // 不写这一节用默认值；模式只认两种，比例在 0~1，多写别的键拒绝。
        assertEquals(HumanGrowthRules.MethodBody.DEFAULTS, HumanGrowthRules.parse(withoutMethodBody()).methodBody());
        for (String bad : new String[] {
                "fatigue_weight = 0.8\ninjury_mode = \"soft\"\ninjured_below = 0.75\n",
                "fatigue_weight = 1.5\ninjury_mode = \"cutoff\"\ninjured_below = 0.75\n",
                "fatigue_weight = 0.8\ninjured_below = 0.75\n",
                "fatigue_weight = 0.8\ninjury_mode = \"cutoff\"\ninjured_below = 0.75\nextra = 1\n"}) {
            assertThrows(bad, IllegalArgumentException.class,
                    () -> HumanGrowthRules.parse(withoutMethodBody() + "[method_body]\n" + bad));
        }
    }

    @Test
    public void divingSharesDecayWithinADayStopAtCapAndResetNextDay() {
        // 闭气潜水：同一天第 n 份乘 0.7^n，记满 20 份后不再记；第二天从头记满一份。
        BodySnapshot body = adult(0);
        String dive = "meridian_human:dive";
        var loads = HumanTraining.methodLoads(body, dive, RULES);
        assertEquals(java.util.Set.of("left_kidney", "right_kidney"), loads.stream()
                .map(load -> load.target().getOrgan().getOrganId()).collect(Collectors.toSet()));
        double expected = 0;
        for (int share = 0; share < 20; share++) {
            body = apply(body, HumanGrowth.addTimedShare(body, loads, dive, 7, RULES).orElseThrow());
            expected += 3000 * Math.pow(0.7, share);
            assertEquals(expected, pending(body, "left_kidney"), TOLERANCE);
        }
        assertTrue(HumanGrowth.addTimedShare(body, loads, dive, 7, RULES).isEmpty());
        assertEquals(20, HumanGrowth.read(body).getDailySharesOrThrow(dive).getCount());
        body = apply(body, HumanGrowth.addTimedShare(body, loads, dive, 8, RULES).orElseThrow());
        assertEquals(expected + 3000, pending(body, "left_kidney"), TOLERANCE);
        assertEquals(1, HumanGrowth.read(body).getDailySharesOrThrow(dive).getCount());
    }

    @Test
    public void breathingHasNoDailyCapAndUnknownMethodsRecordNothing() {
        // 吐纳不递减不封顶；没配节奏的练法、或这一份全被伤处打成 0 时什么也不记，也不占当天份数。
        BodySnapshot body = adult(0);
        String breathing = "meridian_human:breathing";
        var loads = HumanTraining.methodLoads(body, breathing, RULES);
        for (int share = 0; share < 30; share++) {
            body = apply(body, HumanGrowth.addTimedShare(body, loads, breathing, 1, RULES).orElseThrow());
        }
        assertEquals(30 * 2000, pending(body, "left_lung"), TOLERANCE);
        assertTrue(HumanGrowth.addTimedShare(body, loads, "test:unknown", 1, RULES).isEmpty());
        assertTrue(HumanGrowth.addTimedShare(body, java.util.List.of(), "meridian_human:poison", 1, RULES).isEmpty());
        assertFalse(HumanGrowth.read(body).containsDailyShares("meridian_human:poison"));
    }

    @Test
    public void variedDietCountsEachFoodOnceADayUpToFiveKinds() {
        // 同一样当天只记一次；第六样不再记；第二天同一样又能记。不在食物表里的东西只算杂食。
        BodySnapshot body = adult(0);
        body = apply(body, HumanMeals.eat(body, "minecraft:bread", 3, RULES).orElseThrow());
        assertEquals(2000, pending(body, "spleen"), TOLERANCE);
        assertTrue(HumanMeals.eat(body, "minecraft:bread", 3, RULES).isEmpty());
        for (String food : new String[] {"apple", "carrot", "melon_slice", "cookie"}) {
            body = apply(body, HumanMeals.eat(body, "minecraft:" + food, 3, RULES).orElseThrow());
        }
        assertEquals(5 * 2000, pending(body, "spleen"), TOLERANCE);
        assertTrue(HumanMeals.eat(body, "minecraft:beetroot", 3, RULES).isEmpty());
        body = apply(body, HumanMeals.eat(body, "minecraft:bread", 4, RULES).orElseThrow());
        assertEquals(6 * 2000, pending(body, "spleen"), TOLERANCE);
    }

    @Test
    public void nourishingFoodLoadsItsPartUnderTheFoodSourceThreeTimesADay() {
        // 熟猪排：胸口血量当天最多记三份，来源是食物；第四份连杂食也记过了，整条不提交。胸口伤着时不长，也不占份数。
        String pork = "minecraft:cooked_porkchop";
        BodySnapshot body = adult(0);
        for (int serving = 0; serving < 3; serving++) {
            body = apply(body, HumanMeals.eat(body, pork, 3, RULES).orElseThrow());
        }
        assertTrue(HumanMeals.eat(body, pork, 3, RULES).isEmpty());
        var chest = HumanGrowth.read(body).getEntriesList().stream().filter(entry -> entry.getTarget().hasPartHp())
                .toList();
        assertEquals(1, chest.size());
        assertEquals("chest", chest.getFirst().getTarget().getPartHp());
        assertEquals(GrowthSource.GROWTH_SOURCE_FOOD, chest.getFirst().getSource());
        assertEquals(3 * 25000, chest.getFirst().getPendingLoad(), TOLERANCE);
        BodySnapshot hurt = setPartHp(adult(0), "chest", 0.5);
        hurt = apply(hurt, HumanMeals.eat(hurt, pork, 3, RULES).orElseThrow());
        assertFalse(HumanGrowth.read(hurt).containsDailyShares(pork));
    }

    @Test
    public void everyShippedFoodReachesThisBodyAndDigestionReadsTheSpleen() {
        // 随包的五样食物在正式人体上都选得到对象；脾长成的比例原样读出来；[meals] 写错就拒绝。
        BodySnapshot body = adult(0);
        for (String food : new String[] {"beef", "rabbit", "mutton", "porkchop", "salmon"}) {
            assertFalse(food, HumanTraining.methodLoads(body, "minecraft:cooked_" + food, RULES).isEmpty());
        }
        assertEquals(0, HumanMeals.digestion(body), 0);
        var spleen = HumanTraining.methodLoads(body, HumanMeals.VARIED_DIET, RULES).getFirst().target();
        body = apply(body, HumanGrowth.grant(body, spleen, GrowthSource.GROWTH_SOURCE_TRAINING,
                HumanMeals.VARIED_DIET, 0.25, RULES).command());
        assertEquals(0.25, HumanMeals.digestion(body), TOLERANCE);
        String text = dev.kizuna.meridian.config.TomlFile.resource(HumanGrowthRules.class,
                "/" + HumanGrowthRules.FILE_NAME);
        for (String bad : new String[] {"daily_kinds = -1", "daily_kinds = 1.5", "daily_kind = 5"}) {
            assertThrows(bad, IllegalArgumentException.class,
                    () -> HumanGrowthRules.parse(text.replace("daily_kinds = 5", bad)));
        }
    }

    private static double pending(BodySnapshot body, String organ) {
        return HumanGrowth.read(body).getEntriesList().stream()
                .filter(entry -> entry.getTarget().hasOrgan() && entry.getTarget().getOrgan().getOrganId().equals(organ))
                .mapToDouble(entry -> entry.getPendingLoad()).sum();
    }

    private static String withoutMethodBody() {
        String text = dev.kizuna.meridian.config.TomlFile.resource(HumanGrowthRules.class,
                "/" + HumanGrowthRules.FILE_NAME);
        int start = text.indexOf("[method_body]");
        int end = text.indexOf("\n[", start + 1);
        return text.substring(0, start) + (end < 0 ? "" : text.substring(end + 1)) + "\n";
    }

    private static BodySnapshot setPartHp(BodySnapshot body, String part, double fraction) {
        // 把某个部位的血量设成上限的几成。
        double max = body.getStructure().getPartsList().stream().filter(item -> item.getId().equals(part))
                .findFirst().orElseThrow().getMaxHp();
        var builder = body.toBuilder();
        boolean found = false;
        for (int index = 0; index < builder.getPartStatesCount(); index++) {
            if (builder.getPartStates(index).getId().equals(part)) {
                builder.setPartStates(index, builder.getPartStates(index).toBuilder().setHp(max * fraction));
                found = true;
            }
        }
        if (!found) {
            builder.addPartStates(PartState.newBuilder().setId(part).setHp(max * fraction));
        }
        return builder.build();
    }

    private static BodySnapshot adult(long millis) {
        // 正式人体出生模板，时钟从给定时刻开始。
        var template = HumanContent.bundle().getTemplates(0);
        TimeCursor time = TimeCursor.newBuilder().setDomain("test:world").setEpoch("method-body")
                .setElapsedMillis(millis).build();
        return BodyProtobuf.toMessage(BodyProtobuf.decodeSnapshot(HumanBirth.candidate(template, "method-body", time)));
    }

    private static BodySnapshot apply(BodySnapshot body, SetAddonProgress command) {
        return body.toBuilder().putAddonProgress(command.getId(), command.getProgress()).build();
    }
}
