package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.config.TomlFile;
import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.AnatomyState;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.TissueCapabilities;
import dev.kizuna.meridian.human.server.HumanBirth;
import dev.kizuna.meridian.human.server.HumanTrainingRules;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.ExertTissue;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.ExertTissues;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.ResponseEnvelope;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.UUID;
import java.util.function.UnaryOperator;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 年少训练走真实人体宿主：做功经 applyExertion 与健康宿主入口、跑步经 observe、读档经世界存档。
 * 倍率与年少上限一律从当前训练配置读取。
 */
public final class HumanYouthTrainingGameTest {
    private static final String ARM = "left_biceps_brachii";
    private static final String UNTRAINED_LEG = "left_flexor_digitorum_brevis";
    private static final String[] TRAINED_LEGS = {"left_gluteus_maximus", "left_rectus_femoris", "left_gastrocnemius"};
    private static final double EXHAUSTED_FRACTION = 0.9;
    private static final double WORK_WATTS = 1;
    private static final double WORK_SECONDS = 1;
    private static final long SPRINT_MILLIS = 70_000;
    private static final long CONSOLIDATION_MILLIS = 600_000;
    private static final double LOWER_MAXIMUM = 0.3;
    private static final double GROWN = 0.45;
    private static final double RATIO_TOLERANCE = 1e-9;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void youngExhaustedTrainsFastestAndRatiosFollowConfig(GameTestHelper context) {
        // 四具身体只差年龄和疲劳：年少力竭 / 年长力竭 = 年少倍率，年长力竭 / 年长轻练 = 力竭倍率。
        var training = HumanTrainingRules.configured().training();
        double young = HumanBirth.INITIAL_AGE_YEARS * HumanBirth.SECONDS_PER_YEAR;
        double old = training.getYouthAgeLimitSeconds() + HumanBirth.SECONDS_PER_YEAR;
        double youngExhausted = armLoad(context, young, EXHAUSTED_FRACTION);
        double youngFresh = armLoad(context, young, 0);
        double oldExhausted = armLoad(context, old, EXHAUSTED_FRACTION);
        double oldFresh = armLoad(context, old, 0);
        double work = WORK_WATTS * WORK_SECONDS;
        assertRatio(context, oldFresh / work, 1, "年长轻练不应有加成");
        assertRatio(context, youngFresh / oldFresh, training.getYouthLoadMultiplier(), "年少轻练只该有年少倍率");
        assertRatio(context, oldExhausted / oldFresh, training.getExhaustionLoadMultiplier(),
                "年长练到力竭只该有力竭倍率");
        assertRatio(context, youngExhausted / oldExhausted, training.getYouthLoadMultiplier(),
                "年少力竭比年长力竭快的倍数不对");
        context.assertTrue(youngExhausted > oldExhausted && youngExhausted > youngFresh, "年少力竭不是最快");

        // 成长速度与负荷成正比：空闲巩固同样时长后，成长比值与负荷比值一致。
        double youngGrowth = consolidatedGrowth(context, young, EXHAUSTED_FRACTION);
        double oldGrowth = consolidatedGrowth(context, old, EXHAUSTED_FRACTION);
        context.assertTrue(youngGrowth > oldGrowth && oldGrowth > 0, "巩固后年少成长不快于年长");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void sprintingAndMeleeRecordTrainingLoad(GameTestHelper context) {
        // 跑到接近力竭：声明训练的腿部肌肉记上负荷，趾短屈肌只加疲劳。
        var body = load(UUID.randomUUID(), UnaryOperator.identity()).body();
        body.observe(0, HumanPlayerBody.Motion.SPRINT);
        body.observe(SPRINT_MILLIS, HumanPlayerBody.Motion.SPRINT);
        body.observe(SPRINT_MILLIS, HumanPlayerBody.Motion.IDLE);
        BodySnapshot run = body.snapshot();
        double capacity = definition(run, TRAINED_LEGS[0]).fatigueCapacity();
        double ratio = HumanTrainingRules.configured().training().getExhaustionFatigueRatio();
        for (String leg : TRAINED_LEGS) {
            context.assertTrue(state(run, leg).pendingTrainingLoad() > 0, "跑步没给 " + leg + " 记训练负荷");
        }
        context.assertTrue(state(run, TRAINED_LEGS[0]).fatigue() >= ratio * capacity, "跑步没有跑到接近力竭");
        context.assertTrue(state(run, UNTRAINED_LEG).pendingTrainingLoad() == 0, "没声明训练的肌肉记了负荷");
        context.assertTrue(state(run, UNTRAINED_LEG).fatigue() > 0, "跑步没给趾短屈肌加疲劳");

        // 原版近战的肌肉做功经在线玩家的正式健康宿主转来，带训练标记的被记上负荷。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            var subject = fixture.player.getStringUUID();
            BodySnapshot before = fixture.body().snapshot();
            RequestEnvelope exertion = exertion(before, ARM);
            var request = HealthHostRequest.newBuilder()
                    .setProtocolVersion(1)
                    .setRequestId(exertion.getRequestId())
                    .setSubjectId(subject)
                    .setExertion(exertion)
                    .build();
            var response = HealthHostProtobuf.decodeResponse(new HumanHealthHost().exchange(
                    HealthHostProtobuf.encodeRequest(request)));
            context.assertTrue(response.hasBody(), "健康宿主拒绝了训练做功：" + response);
            BodySnapshot after = BodyProtobuf.fromMessage(response.getBody());
            context.assertTrue(state(after, ARM).pendingTrainingLoad() > state(before, ARM).pendingTrainingLoad(),
                    "近战做功没记训练负荷");
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void growthRaisesEnduranceAndBurstWithinCapsAndSurvivesReload(GameTestHelper context) {
        // 练满时耐力、爆发各到自己的上限，力量不变；成长随世界存档保存，重进还在。
        var training = HumanTrainingRules.configured().training();
        UUID id = UUID.randomUUID();
        Loaded loaded = load(id, snapshot -> withArm(snapshot, state -> state.setTrainingGrowth(
                training.getMaximumGrowth())));
        BodySnapshot grown = loaded.body().snapshot();
        Anatomy.TissueDefinition arm = definition(grown, ARM);
        var capacity = TissueCapabilities.available(grown, arm.id());
        var base = arm.capacity();
        assertRatio(context, capacity.enduranceJoules() / base.enduranceJoules(), 1 + training.getMaximumGrowth(),
                "耐力没到成长上限");
        assertRatio(context, capacity.burstWatts() / base.burstWatts(), 1 + training.getBurstMaximumGrowth(),
                "爆发没到成长上限");
        assertRatio(context, capacity.strengthNewtons() / base.strengthNewtons(), 1, "力量不该随训练变化");
        CompoundTag saved = loaded.state().save(new CompoundTag());
        BodySnapshot reloaded = HumanWorldState.read(saved).find(id).snapshot();
        assertRatio(context, state(reloaded, ARM).trainingGrowth(), training.getMaximumGrowth(), "重进后成长丢了");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void readingSaveMigratesTrainingAndFollowsConfigChanges(GameTestHelper context) throws IOException {
        // 没有训练定义的老身体第一次读档补上；按旧配置练出的存档改配置重进，参数跟着变，成长截到新上限。
        var configured = HumanTrainingRules.configured().training();
        var legacy = load(UUID.randomUUID(), HumanYouthTrainingGameTest::withoutTraining).body().snapshot();
        context.assertTrue(BodyProtobuf.fromTraining(configured).equals(definition(legacy, ARM).training()),
                "老身体读档没补上训练定义");

        UUID id = UUID.randomUUID();
        CompoundTag grown = saved(id, snapshot -> withArm(snapshot, state -> state.setTrainingGrowth(GROWN)));
        Path lowered = Files.createTempFile("meridian-human-training", ".toml");
        Path original = FabricLoader.getInstance().getConfigDir().resolve(HumanTrainingRules.FILE_NAME);
        try {
            String text = TomlFile.resource(HumanTrainingRules.class, "/" + HumanTrainingRules.FILE_NAME)
                    .replaceFirst("(?m)^maximum_growth = .*$", "maximum_growth = " + LOWER_MAXIMUM);
            Files.writeString(lowered, text);
            HumanTrainingRules.configure(lowered);
            BodySnapshot capped = read(grown, id).body().snapshot();
            assertRatio(context, definition(capped, ARM).training().maximumGrowth(), LOWER_MAXIMUM,
                    "改配置重进后上限没跟着变");
            assertRatio(context, state(capped, ARM).trainingGrowth(), LOWER_MAXIMUM, "成长没截到新上限");
        } finally {
            HumanTrainingRules.configure(original);
            Files.deleteIfExists(lowered);
        }
        context.succeed();
    }

    private static double armLoad(GameTestHelper context, double ageSeconds, double fatigueFraction) {
        // 先结算到当前时刻再取版本，做一次 1 J 的训练做功，读手臂新增的待巩固负荷；宿主拒绝时带原因失败。
        HumanPlayerBody body = load(UUID.randomUUID(), snapshot -> aged(withArmFatigue(snapshot, fatigueFraction),
                ageSeconds)).body();
        body.settle(0);
        BodySnapshot before = body.snapshot();
        assertCommitted(context, body.applyExertion(0, exertion(before, ARM)));
        return state(body.snapshot(), ARM).pendingTrainingLoad() - state(before, ARM).pendingTrainingLoad();
    }

    private static double consolidatedGrowth(GameTestHelper context, double ageSeconds, double fatigueFraction) {
        // 同样一笔做功后空闲巩固同样时长，读成长。
        HumanPlayerBody body = load(UUID.randomUUID(), snapshot -> aged(withArmFatigue(snapshot, fatigueFraction),
                ageSeconds)).body();
        body.settle(0);
        assertCommitted(context, body.applyExertion(0, exertion(body.snapshot(), ARM)));
        body.settle(CONSOLIDATION_MILLIS);
        return state(body.snapshot(), ARM).trainingGrowth();
    }

    private static void assertCommitted(GameTestHelper context, ResponseEnvelope response) {
        context.assertTrue(response.hasCommandCommitted(), "人体宿主拒绝了训练做功：" + response.getFailure());
    }

    private record Loaded(HumanWorldState state, HumanPlayerBody body) {}

    private static Loaded load(UUID id, UnaryOperator<BodyMessages.BodySnapshot> edit) {
        // 新生身体写进世界存档、按需改写后再读档。
        return read(saved(id, edit), id);
    }

    private static CompoundTag saved(UUID id, UnaryOperator<BodyMessages.BodySnapshot> edit) {
        // 新生身体写进世界存档，再按需改写其中这具身体的快照。
        var born = new HumanWorldState();
        born.join(id, 0);
        CompoundTag saved = born.save(new CompoundTag());
        var players = saved.getListOrEmpty("players");
        for (int index = 0; index < players.size(); index++) {
            var entry = players.getCompoundOrEmpty(index);
            var body = BodyProtobuf.toMessage(BodyProtobuf.decodeSnapshot(entry.getByteArray("body").orElseThrow()));
            if (body.getId().equals(id.toString())) {
                var edited = BodyProtobuf.fromMessage(edit.apply(body));
                entry.putByteArray("body", BodyProtobuf.encodeSnapshot(edited));
            }
        }
        return saved;
    }

    private static Loaded read(CompoundTag saved, UUID id) {
        // 读档走正式构造与迁移，返回可直接驱动的身体。
        HumanWorldState state = HumanWorldState.read(saved);
        HumanPlayerBody body = state.find(id);
        body.resume(0);
        return new Loaded(state, body);
    }

    private static BodyMessages.BodySnapshot aged(BodyMessages.BodySnapshot body, double ageSeconds) {
        var vitality = body.getVitality().toBuilder()
                .setAgeSeconds(ageSeconds)
                .build();
        return body.toBuilder().setVitality(vitality).build();
    }

    private static BodyMessages.BodySnapshot withArmFatigue(BodyMessages.BodySnapshot body, double fraction) {
        double capacity = body.getStructure().getTissuesList().stream()
                .filter(tissue -> tissue.getId().equals(ARM))
                .findFirst().orElseThrow().getFatigueCapacity();
        return withArm(body, state -> state.setFatigue(capacity * fraction));
    }

    private static BodyMessages.BodySnapshot withArm(BodyMessages.BodySnapshot body,
                                                     UnaryOperator<BodyMessages.TissueState.Builder> edit) {
        var builder = body.toBuilder();
        for (var state : builder.getTissueStatesBuilderList()) {
            if (state.getId().equals(ARM)) {
                edit.apply(state);
            }
        }
        return builder.build();
    }

    private static BodyMessages.BodySnapshot withoutTraining(BodyMessages.BodySnapshot body) {
        // 训练字段出现以前的存档：组织没有训练定义，成长和负荷为零。
        var builder = body.toBuilder();
        builder.getStructureBuilder().getTissuesBuilderList()
                .forEach(BodyMessages.TissueDefinition.Builder::clearTraining);
        builder.getTissueStatesBuilderList().forEach(state -> state.setTrainingGrowth(0).setPendingTrainingLoad(0));
        return builder.build();
    }

    private static RequestEnvelope exertion(BodySnapshot body, String tissueId) {
        // 带训练标记的单组织做功，版本取自刚读的快照。
        var load = ExertTissue.newBuilder()
                .setTissueId(tissueId)
                .setForceNewtons(0)
                .setPowerWatts(WORK_WATTS)
                .setDurationSeconds(WORK_SECONDS)
                .build();
        var loads = ExertTissues.newBuilder()
                .addLoads(load)
                .setTraining(true)
                .build();
        var command = BodyCommand.newBuilder()
                .setBodyId(body.id().value())
                .setExpectedRevision(body.revision())
                .setExertTissues(loads)
                .build();
        return RequestEnvelope.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(UUID.randomUUID().toString())
                .setBodyCommand(command)
                .build();
    }

    private static Anatomy.TissueDefinition definition(BodySnapshot body, String id) {
        return body.structure().tissues().stream()
                .filter(tissue -> tissue.id().value().equals(id))
                .findFirst().orElseThrow();
    }

    private static AnatomyState.Tissue state(BodySnapshot body, String id) {
        return body.tissueStates().stream()
                .filter(tissue -> tissue.id().value().equals(id))
                .findFirst().orElseThrow();
    }

    private static void assertRatio(GameTestHelper context, double actual, double expected, String message) {
        context.assertTrue(Math.abs(actual - expected) <= RATIO_TOLERANCE * Math.max(1, Math.abs(expected)),
                message + "：期望 " + expected + "，实际 " + actual);
    }
}
