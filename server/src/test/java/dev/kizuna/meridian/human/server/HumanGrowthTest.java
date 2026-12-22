package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.OrganCapabilities;
import dev.kizuna.meridian.core.TissueCapabilities;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthSource;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthTarget;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.MuscleGrowth;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.MuscleStat;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganGrowth;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganStat;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.HealthProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.BodyMessages.TimeCursor;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageContext;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageResolution;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.SetAddonProgress;
import org.junit.Test;

import static org.junit.Assert.*;

/** 永久成长账：上限截断、懒巩固、肌肉与器官倍率、部位上限增量和部位硬度。 */
public final class HumanGrowthTest {
    private static final String BICEPS = "left_biceps_brachii";
    private static final String SOURCE_ID = "test:pill";
    private static final double TOLERANCE = 1e-9;
    private static final HumanGrowthRules RULES = HumanGrowthRules.defaults();

    @Test
    public void legacyBodyReadsAsEmptyLedger() {
        // 0.1.1 的身体没有成长键：空账、硬度 0、不需要同步上限。
        BodySnapshot body = adult(0);
        assertEquals(0, HumanGrowth.read(body).getEntriesCount());
        assertEquals(0, HumanGrowth.hardness(body, "chest"), 0);
        assertTrue(HumanGrowth.partLimits(body).isEmpty());
        assertTrue(HumanGrowth.settle(body, RULES).isEmpty());
    }

    @Test
    public void settleCopiesHardnessConversionForThePanel() {
        // 旧账没有硬度换算副本：结算一次就按配置补上，补上后同一时刻再结算没有变化。
        var load = HumanGrowth.addLoad(adult(0), strength(), GrowthSource.GROWTH_SOURCE_TRAINING, "test:drill",
                1, RULES);
        var legacy = HumanGrowth.read(apply(adult(0), load)).toBuilder().clearHardnessDisplay().build();
        BodySnapshot body = apply(adult(0), HumanGrowth.command(legacy));
        var settled = HumanGrowth.read(apply(body, HumanGrowth.settle(body, RULES).orElseThrow()));
        assertEquals(RULES.hardness().fractionPerPoint(), settled.getHardnessDisplay().getFractionPerPoint(), 0);
        assertEquals(RULES.hardness().maxFraction(), settled.getHardnessDisplay().getMaxFraction(), 0);
        assertTrue(HumanGrowth.settle(apply(body, HumanGrowth.command(settled)), RULES).isEmpty());
    }

    @Test
    public void grantIsCappedPerSourceAndInTotal() {
        // 默认「各来源各自一份 + 总上限」：丹最多占自己那一份，食物再给只剩总余量，药份额 0 一点不给。
        // 食物份额放回 0.6，两份加起来才超得过总上限。
        var rules = HumanGrowthRules.parse(defaultsText().replace("food = 0.2", "food = 0.6"));
        var kind = HumanGrowthRules.Kind.MUSCLE_STRENGTH;
        double cap = rules.target(kind).cap();
        double pillCap = rules.sourceCap(kind, GrowthSource.GROWTH_SOURCE_PILL);
        assertEquals(HumanGrowthRules.CapMode.PER_SOURCE, rules.capMode());
        assertTrue(pillCap < cap && pillCap > cap - rules.sourceCap(kind, GrowthSource.GROWTH_SOURCE_FOOD));
        BodySnapshot body = adult(0);
        var first = HumanGrowth.grant(body, strength(), GrowthSource.GROWTH_SOURCE_PILL, SOURCE_ID, cap, rules);
        assertEquals(pillCap, first.granted(), TOLERANCE);
        body = apply(body, first.command());
        var second = HumanGrowth.grant(body, strength(), GrowthSource.GROWTH_SOURCE_FOOD, "test:food", cap, rules);
        assertEquals(cap - pillCap, second.granted(), TOLERANCE);
        body = apply(body, second.command());
        var third = HumanGrowth.grant(body, strength(), GrowthSource.GROWTH_SOURCE_PILL, "test:other_pill", cap,
                rules);
        assertEquals(0, third.granted(), TOLERANCE);
        var ledger = HumanGrowth.read(body);
        assertEquals(2, ledger.getEntriesCount());
        assertEquals(cap, HumanGrowth.total(ledger, strength()), TOLERANCE);
        assertEquals(pillCap, HumanGrowth.fromSource(ledger, strength(), SOURCE_ID), TOLERANCE);
        assertEquals(0, HumanGrowth.grant(adult(0), strength(), GrowthSource.GROWTH_SOURCE_BREW, "test:brew", cap,
                rules).granted(), TOLERANCE);
    }

    @Test
    public void sharedCapModeLetsOneSourceFillEverything() {
        // 「全部共用」档：丹一次就能占满总上限，之后食物一点也给不了。
        var shared = HumanGrowthRules.parse(defaultsText().replace("mode = \"per_source\"", "mode = \"shared\""));
        assertEquals(HumanGrowthRules.CapMode.SHARED, shared.capMode());
        double cap = shared.target(HumanGrowthRules.Kind.MUSCLE_STRENGTH).cap();
        BodySnapshot body = adult(0);
        var first = HumanGrowth.grant(body, strength(), GrowthSource.GROWTH_SOURCE_PILL, SOURCE_ID, cap, shared);
        assertEquals(cap, first.granted(), TOLERANCE);
        body = apply(body, first.command());
        assertEquals(0, HumanGrowth.grant(body, strength(), GrowthSource.GROWTH_SOURCE_FOOD, "test:food", cap,
                shared).granted(), TOLERANCE);
    }

    @Test
    public void loadStopsAtTheSourceShare() {
        // 份额 0.6 的来源巩固时按自己那一份收紧：负荷再多也长不过自己那一份。
        var halfTraining = HumanGrowthRules.parse(defaultsText().replace("training = 1.0", "training = 0.6"));
        var kind = HumanGrowthRules.Kind.MUSCLE_STRENGTH;
        var rule = halfTraining.target(kind);
        BodySnapshot body = apply(adult(0), HumanGrowth.addLoad(adult(0), strength(),
                GrowthSource.GROWTH_SOURCE_TRAINING, "test:drill", rule.loadPerGrowth() * 100, halfTraining));
        BodySnapshot later = atMillis(body, Math.round(rule.consolidationHalfLifeSeconds() * 1000 * 40));
        var settled = HumanGrowth.read(apply(later, HumanGrowth.settle(later, halfTraining).orElseThrow()));
        double own = halfTraining.sourceCap(kind, GrowthSource.GROWTH_SOURCE_TRAINING);
        assertEquals(rule.cap() * 0.6, own, TOLERANCE);
        assertTrue(HumanGrowth.total(settled, strength()) <= own + TOLERANCE);
        assertTrue(HumanGrowth.total(settled, strength()) > own * 0.99);
    }

    @Test
    public void strengthGrowthReachesFrameworkCapacity() {
        // 力量成长 0.2：可用力量是原来的 1.2 倍，爆发和耐力不变。
        BodySnapshot body = adult(0);
        var id = new Anatomy.TissueId(BICEPS);
        var before = TissueCapabilities.available(BodyProtobuf.fromMessage(body), id);
        body = apply(body, HumanGrowth.grant(body, strength(), GrowthSource.GROWTH_SOURCE_TRAINING,
                "test:drill", 0.2, RULES).command());
        var after = TissueCapabilities.available(BodyProtobuf.fromMessage(body), id);
        assertEquals(before.strengthNewtons() * 1.2, after.strengthNewtons(), 1e-6);
        assertEquals(before.burstWatts(), after.burstWatts(), 1e-6);
        assertEquals(before.enduranceJoules(), after.enduranceJoules(), 1e-6);
    }

    @Test
    public void lungIntakeGrowthReachesFrameworkIntake() {
        // 肺摄入成长 0.25：吐纳摄入速率乘 1.25。
        BodySnapshot body = adult(0);
        var lung = new Anatomy.OrganId("left_lung");
        double before = OrganCapabilities.intakePerSecond(BodyProtobuf.fromMessage(body), lung);
        var target = GrowthTarget.newBuilder().setOrgan(OrganGrowth.newBuilder()
                .setOrganId("left_lung").setStat(OrganStat.ORGAN_INTAKE)).build();
        body = apply(body, HumanGrowth.grant(body, target, GrowthSource.GROWTH_SOURCE_PILL, SOURCE_ID, 0.25, RULES)
                .command());
        assertEquals(before * 1.25, OrganCapabilities.intakePerSecond(BodyProtobuf.fromMessage(body), lung), 1e-9);
    }

    @Test
    public void loadConsolidatesOverBodyTimeAndSlowsNearCap() {
        // 负荷当场不长；过一个巩固半衰期，一半负荷巩固，按「剩余空间/上限」换算成成长。
        var rule = RULES.target(HumanGrowthRules.Kind.MUSCLE_STRENGTH);
        double load = rule.loadPerGrowth() * 0.1;
        BodySnapshot body = apply(adult(0), HumanGrowth.addLoad(adult(0), strength(),
                GrowthSource.GROWTH_SOURCE_TRAINING, "test:drill", load, RULES));
        assertEquals(0, HumanGrowth.total(HumanGrowth.read(body), strength()), 0);
        assertTrue(HumanGrowth.settle(body, RULES).isEmpty());
        long halfLife = Math.round(rule.consolidationHalfLifeSeconds() * 1000);
        BodySnapshot later = atMillis(body, halfLife);
        var settled = HumanGrowth.read(apply(later, HumanGrowth.settle(later, RULES).orElseThrow()));
        assertEquals(0.05, HumanGrowth.total(settled, strength()), 1e-9);
        assertEquals(load / 2, settled.getEntries(0).getPendingLoad(), 1e-3);
    }

    @Test
    public void partHpGrowthWritesOnlyTheDifference() {
        // 胸 +5：上限 = 原上限 + 5；再同步一次没有差额；别的效果先抬过的上限保留。
        BodySnapshot body = adult(0);
        double base = maxHp(body, "chest");
        var target = GrowthTarget.newBuilder().setPartHp("chest").build();
        body = apply(body, HumanGrowth.grant(body, target, GrowthSource.GROWTH_SOURCE_PILL, SOURCE_ID, 5, RULES)
                .command());
        var sync = HumanGrowth.partLimits(body).orElseThrow();
        assertEquals(1, sync.limits().getLimitsCount());
        assertEquals(base + 5, sync.limits().getLimits(0).getMaxHp(), TOLERANCE);
        body = setMaxHp(apply(body, sync.progress()), "chest", base + 5 + 3);
        assertTrue(HumanGrowth.partLimits(body).isEmpty());
        body = apply(body, HumanGrowth.grant(body, target, GrowthSource.GROWTH_SOURCE_PILL, SOURCE_ID, 1, RULES)
                .command());
        assertEquals(base + 6 + 3, HumanGrowth.partLimits(body).orElseThrow().limits().getLimits(0).getMaxHp(),
                TOLERANCE);
    }

    @Test
    public void hardnessReducesPartAndProtectedLayersOnly() {
        // 胸硬度 10 点，钝击系数 1：减 min(0.5, 10 × 0.02) = 20%；皮与骨同减，肌肉和器官不减。
        BodySnapshot plain = adult(0);
        var target = GrowthTarget.newBuilder().setPartHardness("chest").build();
        BodySnapshot hard = apply(plain, HumanGrowth.grant(plain, target, GrowthSource.GROWTH_SOURCE_TRAINING,
                "test:drill", 10, RULES).command());
        double fraction = RULES.hardness().fraction(10, DamageKind.BLUNT);
        assertEquals(0.2, fraction, TOLERANCE);
        var before = resolve(plain, "chest", 10, DamageKind.BLUNT);
        var after = resolve(hard, "chest", 10, DamageKind.BLUNT);
        assertEquals(before.getLossesCount(), after.getLossesCount());
        for (int index = 0; index < before.getLossesCount(); index++) {
            var target0 = before.getLosses(index).getTarget();
            double expected = before.getLosses(index).getHp();
            String layer = layer(plain, target0);
            if (layer.equals("part") || RULES.hardness().layers().contains(layer)) {
                expected *= 1 - fraction;
            }
            assertEquals(target0.toString(), expected, after.getLosses(index).getHp(), 1e-9);
        }
        // 热伤系数 0：有硬度也不减。
        assertEquals(resolve(plain, "chest", 10, DamageKind.HEAT), resolve(hard, "chest", 10, DamageKind.HEAT));
    }

    @Test
    public void zeroHardnessKeepsDamageIdentical() {
        // 账里有别的成长但没有硬度时，伤害结果与旧身体逐位相同。
        BodySnapshot plain = adult(0);
        BodySnapshot grown = apply(plain, HumanGrowth.grant(plain, strength(), GrowthSource.GROWTH_SOURCE_PILL,
                SOURCE_ID, 0.1, RULES).command());
        for (DamageKind kind : new DamageKind[] {DamageKind.BLUNT, DamageKind.CUTTING, DamageKind.PIERCING}) {
            assertEquals(resolve(plain, "left_thigh", 7, kind), resolve(grown, "left_thigh", 7, kind));
        }
    }

    @Test
    public void invalidRequestsAndRulesAreRejected() {
        // 构型里没有的对象、缺来源、非正数量、坏配置都拒绝。
        BodySnapshot body = adult(0);
        var missing = GrowthTarget.newBuilder().setPartHp("tail").build();
        assertThrows(IllegalArgumentException.class, () -> HumanGrowth.grant(body, missing,
                GrowthSource.GROWTH_SOURCE_PILL, SOURCE_ID, 1, RULES));
        assertThrows(IllegalArgumentException.class, () -> HumanGrowth.grant(body, strength(),
                GrowthSource.GROWTH_SOURCE_UNSPECIFIED, SOURCE_ID, 1, RULES));
        assertThrows(IllegalArgumentException.class, () -> HumanGrowth.grant(body, strength(),
                GrowthSource.GROWTH_SOURCE_PILL, "nocolon", 1, RULES));
        assertThrows(IllegalArgumentException.class, () -> HumanGrowth.grant(body, strength(),
                GrowthSource.GROWTH_SOURCE_PILL, SOURCE_ID, -1, RULES));
        assertThrows(IllegalArgumentException.class, () -> HumanGrowthRules.parse("[targets]\n"));
        assertThrows(IllegalArgumentException.class, () -> HumanGrowthRules.parse(
                defaultsText().replace("keep_fraction = 1.0", "keep_fraction = 2.0")));
    }

    @Test
    public void deathKeepsEverythingByDefault() {
        // 默认保留比例 1：死亡不改账。
        BodySnapshot body = adult(0);
        body = apply(body, HumanGrowth.grant(body, strength(), GrowthSource.GROWTH_SOURCE_PILL, SOURCE_ID, 0.1,
                RULES).command());
        assertTrue(HumanGrowth.onDeath(body, RULES).isEmpty());
        var halved = HumanGrowthRules.parse(defaultsText().replace("keep_fraction = 1.0", "keep_fraction = 0.5"));
        var after = apply(body, HumanGrowth.onDeath(body, halved).orElseThrow());
        assertEquals(0.05, HumanGrowth.total(HumanGrowth.read(after), strength()), TOLERANCE);
    }

    @Test
    public void trainingMirrorsOnlyConfiguredTags() {
        // 随包权重表为空：马步式的训练做功不另记；配了腿肌力量 0.5 后，每焦耳记 0.5 J 力量负荷到那块肌肉。
        BodySnapshot body = adult(0);
        String thigh = body.getStructure().getTissuesList().stream()
                .filter(tissue -> tissue.getTagsList().contains("human:leg_muscle")).findFirst().orElseThrow().getId();
        var activity = dev.kizuna.meridian.protocol.pb.ActivityMessages.BodyActivity.newBuilder()
                .addEfforts(dev.kizuna.meridian.protocol.pb.ActivityMessages.ActivityEffort.newBuilder()
                        .setTissueId(thigh).setWatts(150).setSeconds(30).setTraining(true))
                .addEfforts(dev.kizuna.meridian.protocol.pb.ActivityMessages.ActivityEffort.newBuilder()
                        .setTissueId(thigh).setWatts(100).setSeconds(1))
                .build();
        assertTrue(HumanTraining.loads(body, activity, RULES).isEmpty());
        var legs = HumanGrowthRules.parse(defaultsText() + "\n[training.\"human:leg_muscle\"]\nstrength = 0.5\n");
        var loads = HumanTraining.loads(body, activity, legs);
        assertEquals(1, loads.size());
        assertEquals(MuscleStat.MUSCLE_STRENGTH, loads.get(0).target().getMuscle().getStat());
        assertEquals(thigh, loads.get(0).target().getMuscle().getTissueId());
        assertEquals(150 * 30 * 0.5, loads.get(0).load(), TOLERANCE);
        var command = HumanGrowth.addLoads(body, loads, GrowthSource.GROWTH_SOURCE_TRAINING,
                HumanTraining.SOURCE_ID, legs).orElseThrow();
        assertEquals(150 * 30 * 0.5, HumanGrowth.read(apply(body, command)).getEntries(0).getPendingLoad(), TOLERANCE);
        assertThrows(IllegalArgumentException.class, () -> HumanGrowthRules.parse(
                defaultsText() + "\n[training.\"human:leg_muscle\"]\nspeed = 1\n"));
    }

    @Test
    public void organEnduranceGrowthStretchesFrameworkWorkBudget() {
        // 心耐力成长 0.25：剩余可做的总功乘 1.25，功率上限和定义耐力不变。
        BodySnapshot body = adult(0);
        var heart = new Anatomy.OrganId("heart");
        var before = OrganCapabilities.workBudget(BodyProtobuf.fromMessage(body), heart);
        var target = GrowthTarget.newBuilder().setOrgan(OrganGrowth.newBuilder()
                .setOrganId("heart").setStat(OrganStat.ORGAN_ENDURANCE)).build();
        body = apply(body, HumanGrowth.grant(body, target, GrowthSource.GROWTH_SOURCE_PILL, SOURCE_ID, 0.25, RULES)
                .command());
        var after = OrganCapabilities.workBudget(BodyProtobuf.fromMessage(body), heart);
        assertEquals(before.workJoules() * 1.25, after.workJoules(), 1e-9);
        assertEquals(before.powerWatts(), after.powerWatts(), 1e-9);
    }

    @Test
    public void kidneyCapacityGrowthWritesOnlyTheDifference() {
        // 左肾容量成长 0.2：构型容量变成原来的 1.2 倍；写过一次后没有差额；成长清零时退回原容量。
        BodySnapshot body = adult(0);
        double base = organCapacity(body, "left_kidney");
        assertTrue(HumanGrowth.organCapacities(body).isEmpty());
        var target = GrowthTarget.newBuilder().setOrgan(OrganGrowth.newBuilder()
                .setOrganId("left_kidney").setStat(OrganStat.ORGAN_CAPACITY)).build();
        body = apply(body, HumanGrowth.grant(body, target, GrowthSource.GROWTH_SOURCE_PILL, SOURCE_ID, 0.2, RULES)
                .command());
        var sync = HumanGrowth.organCapacities(body).orElseThrow();
        assertEquals(1, sync.capacities().getCapacitiesCount());
        assertEquals(base * 1.2, sync.capacities().getCapacities(0).getVolumeCapacity(), 1e-9);
        body = apply(setCapacity(body, "left_kidney", sync.capacities().getCapacities(0).getVolumeCapacity()),
                sync.progress());
        assertTrue(HumanGrowth.organCapacities(body).isEmpty());
        var cleared = HumanGrowth.read(body).toBuilder().clearEntries().build();
        body = body.toBuilder().putAddonProgress(HumanGrowth.KEY, com.google.protobuf.Any.pack(cleared)).build();
        assertEquals(base, HumanGrowth.organCapacities(body).orElseThrow().capacities().getCapacities(0)
                .getVolumeCapacity(), 1e-9);
    }

    @Test
    public void horseStanceMethodLoadsLegsAndThighParts() {
        // 随包推荐练法：练完一次蹲马步，腿六肌各记力量负荷，两条大腿、小腿各记血量负荷；别的功法什么也不记。
        BodySnapshot body = adult(0);
        var loads = HumanTraining.methodLoads(body, "meridian_peddler:horse_stance", RULES);
        long legMuscles = body.getStructure().getTissuesList().stream()
                .filter(tissue -> tissue.getTagsList().contains("human:leg_muscle")).count();
        assertEquals(6, legMuscles);
        assertEquals(legMuscles, loads.stream().filter(load -> load.target().hasMuscle()
                && load.target().getMuscle().getStat() == MuscleStat.MUSCLE_STRENGTH).count());
        assertEquals(java.util.Set.of("left_thigh", "right_thigh", "left_lower_leg", "right_lower_leg"),
                loads.stream().filter(load -> load.target().hasPartHp()).map(load -> load.target().getPartHp())
                        .collect(java.util.stream.Collectors.toSet()));
        assertEquals(10, loads.size());
        assertTrue(HumanTraining.methodLoads(body, "meridian_peddler:snap_kick", RULES).isEmpty());
        var command = HumanGrowth.addLoads(body, loads, GrowthSource.GROWTH_SOURCE_TRAINING,
                "meridian_peddler:horse_stance", RULES).orElseThrow();
        var ledger = HumanGrowth.read(apply(body, command));
        assertEquals(10, ledger.getEntriesCount());
        assertTrue(ledger.getEntriesList().stream().allMatch(entry -> entry.getPendingLoad() > 0
                && entry.getSourceId().equals("meridian_peddler:horse_stance")));
    }

    @Test
    public void dummyDrillMethodLoadsArmBurstAndHandHardness() {
        // 打木桩：臂六肌爆发，前臂和手的硬度。巩固后硬度真的进了伤害结算用的点数。
        BodySnapshot body = adult(0);
        var loads = HumanTraining.methodLoads(body, "meridian_villager:dummy_drill", RULES);
        assertEquals(6, loads.stream().filter(load -> load.target().hasMuscle()
                && load.target().getMuscle().getStat() == MuscleStat.MUSCLE_BURST).count());
        assertEquals(4, loads.stream().filter(load -> load.target().hasPartHardness()).count());
        body = apply(body, HumanGrowth.addLoads(body, loads, GrowthSource.GROWTH_SOURCE_TRAINING,
                "meridian_villager:dummy_drill", RULES).orElseThrow());
        assertEquals(0, HumanGrowth.hardness(body, "left_hand"), 0);
        body = atMillis(body, 3_600_000);
        body = apply(body, HumanGrowth.settle(body, RULES).orElseThrow());
        assertTrue(HumanGrowth.hardness(body, "left_hand") > 0);
        assertEquals(0, HumanGrowth.hardness(body, "chest"), 0);
    }

    @Test
    public void methodTableRejectsMismatchedSelectors() {
        // 肌肉项要 tissue_tag，部位项要 parts，器官项要 organs；写错类别、写错选择器或负荷不为正都拒绝。
        String base = defaultsText() + "\n[methods.\"test:drill\"]\n";
        var organ = HumanGrowthRules.parse(base + "organ_intake = { organs = [\"left_lung\"], load = 1.0 }\n");
        assertEquals(OrganStat.ORGAN_INTAKE, HumanTraining.methodLoads(adult(0), "test:drill", organ).get(0)
                .target().getOrgan().getStat());
        for (String bad : new String[] {
                "muscle_strength = { parts = [\"chest\"], load = 1.0 }",
                "part_hp = { tissue_tag = \"human:leg_muscle\", load = 1.0 }",
                "part_hp = { parts = [\"chest\"], load = 0.0 }",
                "flying = { parts = [\"chest\"], load = 1.0 }",
                "organ_intake = { organs = [], load = 1.0 }"}) {
            assertThrows(bad, IllegalArgumentException.class, () -> HumanGrowthRules.parse(base + bad + "\n"));
        }
    }

    private static String defaultsText() {
        return dev.kizuna.meridian.config.TomlFile.resource(HumanGrowthRules.class, "/" + HumanGrowthRules.FILE_NAME);
    }

    private static GrowthTarget strength() {
        return GrowthTarget.newBuilder().setMuscle(MuscleGrowth.newBuilder()
                .setTissueId(BICEPS).setStat(MuscleStat.MUSCLE_STRENGTH)).build();
    }

    private static BodySnapshot adult(long millis) {
        // 正式人体出生模板，时钟从给定时刻开始。
        var template = HumanContent.bundle().getTemplates(0);
        TimeCursor time = TimeCursor.newBuilder().setDomain("test:world").setEpoch("growth")
                .setElapsedMillis(millis).build();
        return BodyProtobuf.toMessage(BodyProtobuf.decodeSnapshot(HumanBirth.candidate(template, "growth", time)));
    }

    private static BodySnapshot atMillis(BodySnapshot body, long millis) {
        return body.toBuilder().setSettledAt(body.getSettledAt().toBuilder().setElapsedMillis(millis)).build();
    }

    private static BodySnapshot apply(BodySnapshot body, SetAddonProgress command) {
        // 测试里直接落进度；正式宿主走 SetAddonProgress 命令。
        return body.toBuilder().putAddonProgress(command.getId(), command.getProgress()).build();
    }

    private static double organCapacity(BodySnapshot body, String organ) {
        return body.getStructure().getOrgansList().stream().filter(item -> item.getId().equals(organ))
                .findFirst().orElseThrow().getVolumeCapacity();
    }

    private static BodySnapshot setCapacity(BodySnapshot body, String organ, double capacity) {
        var structure = body.getStructure().toBuilder();
        for (int index = 0; index < structure.getOrgansCount(); index++) {
            if (structure.getOrgans(index).getId().equals(organ)) {
                structure.setOrgans(index, structure.getOrgans(index).toBuilder().setVolumeCapacity(capacity));
            }
        }
        return body.toBuilder().setStructure(structure).build();
    }

    private static double maxHp(BodySnapshot body, String part) {
        return body.getStructure().getPartsList().stream().filter(item -> item.getId().equals(part))
                .findFirst().orElseThrow().getMaxHp();
    }

    private static BodySnapshot setMaxHp(BodySnapshot body, String part, double maxHp) {
        var structure = body.getStructure().toBuilder();
        for (int index = 0; index < structure.getPartsCount(); index++) {
            if (structure.getParts(index).getId().equals(part)) {
                structure.setParts(index, structure.getParts(index).toBuilder().setMaxHp(maxHp));
            }
        }
        return body.toBuilder().setStructure(structure).build();
    }

    private static String layer(BodySnapshot body, HealthTarget target) {
        // 把命中目标归到 部位/皮/肌/骨/器官 五层之一。
        if (target.hasPartId()) {
            return "part";
        }
        if (target.hasOrganId()) {
            return "organ";
        }
        String kind = body.getStructure().getTissuesList().stream()
                .filter(tissue -> tissue.getId().equals(target.getTissueId())).findFirst().orElseThrow().getKind();
        return switch (kind) {
            case "human:skin" -> "skin";
            case "human:muscle" -> "muscle";
            case "human:bone" -> "bone";
            default -> throw new AssertionError(kind);
        };
    }

    private static DamageResolution resolve(BodySnapshot body, String part, double hp, DamageKind kind) {
        HealthTarget hit = HealthTarget.newBuilder().setPartId(part).build();
        DamageBody damage = DamageBody.newBuilder().setSourceId("test:hit").setDamageType("test:direct")
                .setKind(kind).setHit(hit).setDamageHp(hp).build();
        DamageContext context = DamageContext.newBuilder().setBody(body).setDamage(damage).build();
        return HealthProtobuf.decodeResolution(new HumanDamage().resolve(HealthProtobuf.encodeContext(context)));
    }
}
