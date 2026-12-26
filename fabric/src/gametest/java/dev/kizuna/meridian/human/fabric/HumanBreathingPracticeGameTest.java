package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.server.BreathingModifiers;
import dev.kizuna.meridian.protocol.pb.BreathingMessages.BreathAction;
import dev.kizuna.meridian.protocol.pb.BreathingMessages.BreathControl;
import dev.kizuna.meridian.protocol.pb.GatheringMessages.GatheringRequest;
import dev.kizuna.meridian.protocol.pb.GatheringMessages.GatheringResponse;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.DebugQi;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.DebugQiMode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.world.TechniqueAfflictions;
import dev.kizuna.meridian.technique.fabric.world.TechniqueBreathingStatuses;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import dev.kizuna.meridian.technique.server.TechniqueBreathingPractice;
import dev.kizuna.meridian.technique.server.TechniqueService;
import dev.kizuna.meridian.technique.server.TechniqueState;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.resources.Identifier;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.level.Level;

import java.util.Set;
import java.util.List;
import java.util.UUID;

/** 用正式登录、功法服务和原版状态回调核对运功的两个方向。 */
public final class HumanBreathingPracticeGameTest {
    private static final String ID = "meridian_human_test:practice";
    private static final String ENVIRONMENT = "meridian_human_test:breathing_practice";
    private static final int AFTER_WARMUP = 5;
    private static final int CONTROL_MILLIS = 200;
    private static final long OFFLINE_MILLIS = 60_000;
    private static final long HOLD_INTERVAL = 1000;
    private static final long MILLIS_PER_SECOND = 1000;
    private static final int PRACTICE_TRANSFER_WAIT_TICKS = 20;
    private static final double EPSILON = 1e-9;
    private static final double FULL_STRENGTH = 1;
    /** 岔气排到下一刻才动身体，多等一刻再查。 */
    private static final int WINDED_WAIT_TICKS = 2;

    @GameTest(environment = ENVIRONMENT, maxTicks = HumanGameTestTicks.DEFAULT_TIMEOUT)
    public void guardBreathingAndInjuryShareTheSameBodyClock(GameTestHelper context) {
        // 先走真实学习、起式与举架，再用独立的身体时钟一次越过成架边界。
        var fixture = new HumanTechniqueTestPlayer(context);
        start(context, fixture);
        context.runAfterDelay(AFTER_WARMUP, () -> {
            try (fixture) {
                var guard = HumanGuardTestCatalog.start(fixture.player);
                context.assertTrue(guard.getFailure() == TechniqueFailure.TECHNIQUE_FAILURE_UNSPECIFIED,
                        "举架失败");
                var body = new HumanPlayerBody(fixture.body().snapshot(), List.of(),
                        dev.kizuna.meridian.core.QiInventory.empty());
                var progress = body.progress().toBuilder()
                        .setQiNotesRead(true /* read */)
                        .setGatheringScrollRead(true /* read */)
                        .build();
                body.writeProgress(progress);
                checkSharedClock(context, body);
                context.succeed();
            }
        });
    }

    private static void checkSharedClock(GameTestHelper context, HumanPlayerBody body) {
        // 长区间只扣一次持守与运功费用。
        // 同一时刻的吐纳、受伤重放不得再推进任一游标。
        var before = body.snapshot();
        long start = before.settledAt().elapsedMillis();
        long end = TechniqueState.read(before).getActiveCast().getWarmupEndMillis() + HOLD_INTERVAL;
        var practice = TechniqueBreathingPractice.active(before).orElseThrow();
        body.connectGathering(start, response -> { });
        var control = BreathControl.newBuilder()
                .setAction(BreathAction.BEGIN_BREATHING)
                .setAutomatic(true /* automatic */)
                .setSequence(1)
                .build();
        var request = GatheringRequest.newBuilder()
                .setProtocolVersion(1)
                .setRequestId("clock")
                .setBodyId(before.id().value())
                .setBreath(control)
                .build();
        context.assertTrue(body.gather(start, request).getView().getBreathing().getActive(), "吐纳未开始");
        body.advanceGathering(end);
        body.settle(end);
        var paid = body.snapshot();
        context.assertTrue(TechniqueBreathingPractice.active(paid).orElseThrow().getPaidMillis() == end,
                "运功游标错");
        var held = TechniqueState.read(paid).getActiveCast().getSustained();
        context.assertTrue(held.hasStaminaPaidMillis() && held.getStaminaPaidMillis() == end, "持守游标错");
        double fee = practice.getDefinition().getQiPerSecond() * (end - practice.getPaidMillis()) / MILLIS_PER_SECOND;
        context.assertTrue(Math.abs(before.totalQi() - paid.totalQi() - fee) < EPSILON, "运功重复扣费");
        var injury = injury(body);
        context.assertTrue(body.applyHealth(end, injury).hasCommandCommitted(), "受伤未结算");
        body.settle(end);
        var once = body.snapshot();
        context.assertTrue(body.applyHealth(end, injury).hasCommandCommitted(), "同刻伤势不能重放");
        context.assertTrue(once.equals(body.snapshot()) && once.settledAt().elapsedMillis() == end,
                "同刻改变了身体");
    }

    private static RequestEnvelope injury(HumanPlayerBody body) {
        // 伤害入口持有刚读出的身体版本，按同一事件身份重试。
        var target = HealthTarget.newBuilder().setPartId("head").build();
        var hit = DamageBody.newBuilder()
                .setSourceId("sample:clock")
                .setDamageType("minecraft:arrow")
                .setKind(DamageKind.PIERCING)
                .setDamageHp(1)
                .setHit(target)
                .build();
        var before = body.snapshot();
        var command = BodyCommand.newBuilder()
                .setBodyId(before.id().value())
                .setExpectedRevision(before.revision())
                .setDamageBody(hit)
                .build();
        return RequestEnvelope.newBuilder()
                .setProtocolVersion(1)
                .setRequestId("practice-clock-injury")
                .setBodyCommand(command)
                .build();
    }

    @GameTest(environment = ENVIRONMENT, maxTicks = HumanGameTestTicks.DEFAULT_TIMEOUT)
    public void loginClearsASavedIconWithoutPractice(GameTestHelper context) {
        // 模拟原版先还原了无限图标，身体文件里却没有对应运功。
        var effect = BuiltInRegistries.MOB_EFFECT.get(Identifier.parse(ID)).orElseThrow();
        try (var fixture = new HumanTechniqueTestPlayer(context, UUID.randomUUID(), (server, level, profile, info) -> {
            var player = new ServerPlayer(server, level, profile, info);
            var restored = new MobEffectInstance(effect, MobEffectInstance.INFINITE_DURATION);
            player.getActiveEffectsMap().put(effect, restored);
            context.assertTrue(player.hasEffect(effect), "登录前未带旧图标");
            return player;
        })) {
            assertEnded(context, fixture);
            context.succeed();
        }
    }

    @GameTest(environment = ENVIRONMENT, maxTicks = HumanGameTestTicks.DEFAULT_TIMEOUT)
    public void savedPracticeCannotChargeOfflineAndDisconnectEndsTheOnlineOriginal(GameTestHelper context) {
        // 同一有效存档分成正常断线和异常恢复两条路径，两者都必须收掉运功。
        var fixture = new HumanTechniqueTestPlayer(context);
        start(context, fixture);
        context.runAfterDelay(AFTER_WARMUP, () -> {
            var original = fixture.body();
            try (fixture) {
                original.settle(HumanTechniqueHost.nowMillis());
                context.assertTrue(TechniqueBreathingPractice.active(original.snapshot()).isPresent(),
                        "未存下运功");
                var saved = fixture.state().save(new CompoundTag());
                var restored = HumanWorldState.read(saved).find(fixture.player.getUUID());
                var before = restored.snapshot();
                restored.resume(before.settledAt().elapsedMillis() + OFFLINE_MILLIS);
                var after = restored.snapshot();
                context.assertTrue(Math.abs(before.totalQi() - after.totalQi()) <= EPSILON, "离线期间扣了元");
                context.assertTrue(TechniqueBreathingPractice.active(after).isEmpty(), "重登后仍在运功");
                context.assertTrue(BreathingModifiers.NORMAL.equals(BreathingModifiers.read(after)),
                        "重登后残留因子");
            }
            context.assertTrue(TechniqueBreathingPractice.active(original.snapshot()).isEmpty(),
                    "断线后仍在运功");
            context.succeed();
        });
    }

    @GameTest(environment = ENVIRONMENT, maxTicks = HumanGameTestTicks.DEFAULT_TIMEOUT)
    public void windedEndsPracticeCutsGatheringAndSlowsRecovery(GameTestHelper context) {
        // 运着功、连着吐纳时挂上岔气：下一刻收功、断开吐纳，身体上挂着压回复的倍率；挂上的当场不动身体。
        var fixture = new HumanTechniqueTestPlayer(context);
        start(context, fixture);
        context.runAfterDelay(AFTER_WARMUP, () -> {
            var body = fixture.body();
            body.connectGathering(HumanTechniqueHost.nowMillis(), response -> { });
            TechniqueAfflictions.apply(fixture.player,
                    TargetStatus.newBuilder().setStatusId(HumanDazeWinding.WINDED).build(), FULL_STRENGTH);
            context.assertTrue(TechniqueBreathingPractice.active(body.snapshot()).isPresent()
                    && body.gatheringConnected(), "挂上的当场就动了身体，会嵌进伤害结算");
            context.runAfterDelay(WINDED_WAIT_TICKS, () -> {
                try (fixture) {
                    assertEnded(context, fixture);
                    context.assertFalse(body.gatheringConnected(), "岔气没断开吐纳");
                    var slowed = body.techniqueMessage().getModifiersList().stream()
                            .filter(modifier -> modifier.getId().startsWith(HumanDazeWinding.CALLER)).toList();
                    context.assertTrue(slowed.stream().anyMatch(modifier -> modifier.hasTissueId()
                            && modifier.getRecoveryPeak() < 1), "肌肉耐力回复没压慢：" + slowed);
                    context.assertTrue(slowed.stream().anyMatch(modifier -> modifier.hasOrganId()
                            && modifier.getIntakePeak() < 1), "呼吸器官摄入没压慢：" + slowed);
                    context.succeed();
                }
            });
        });
    }

    @GameTest(environment = ENVIRONMENT, maxTicks = HumanGameTestTicks.DEFAULT_TIMEOUT)
    public void breathingOpensAgainAfterWindedEnds(GameTestHelper context) {
        // 岔气期间吐纳开不了；岔气一过不用睡觉、不用重登就能再开，但被打断的自动吐纳不自己接。
        var fixture = new HumanTechniqueTestPlayer(context);
        HumanBodyViewTrafficGameTest.unlock(fixture);
        context.assertTrue(beginBreathing(fixture, 1).hasView() && fixture.body().breathingActive(), "吐纳没开起来");
        wind(fixture);
        context.runAfterDelay(WINDED_WAIT_TICKS, () -> {
            var refused = beginBreathing(fixture, 2);
            context.assertTrue(refused.getFailure().getCode() == FailureCode.GATHERING_BUSY,
                    "岔气还没过就能开吐纳：" + refused);
            fixture.player.removeAllEffects();
            context.runAfterDelay(WINDED_WAIT_TICKS, () -> {
                try (fixture) {
                    context.assertFalse(fixture.body().breathingActive(), "岔气打断的自动吐纳自己开了");
                    var reopened = beginBreathing(fixture, 3);
                    context.assertTrue(reopened.hasView() && fixture.body().breathingActive(),
                            "岔气过了吐纳还是开不起来：" + reopened);
                }
                context.succeed();
            });
        });
    }

    @GameTest(environment = ENVIRONMENT, maxTicks = HumanGameTestTicks.DEFAULT_TIMEOUT)
    public void windedEndingInBedWaitsForGettingUp(GameTestHelper context) {
        // 躺着时岔气过了，修炼场景仍关着；起床才接回，这时能照常开吐纳。
        var fixture = new HumanTechniqueTestPlayer(context);
        HumanBodyViewTrafficGameTest.unlock(fixture);
        fixture.player.startSleeping(fixture.player.blockPosition());
        wind(fixture);
        context.runAfterDelay(WINDED_WAIT_TICKS, () -> {
            fixture.player.removeAllEffects();
            context.runAfterDelay(WINDED_WAIT_TICKS, () -> {
                context.assertFalse(fixture.body().gatheringConnected(), "还躺着就接回了修炼场景");
                fixture.player.stopSleepInBed(false /* wakeImmediately */, true /* updateLevelForSleepingPlayers */);
                context.runAfterDelay(WINDED_WAIT_TICKS, () -> {
                    try (fixture) {
                        var opened = beginBreathing(fixture, 1);
                        context.assertTrue(opened.hasView() && fixture.body().breathingActive(),
                                "起床后吐纳开不起来：" + opened);
                    }
                    context.succeed();
                });
            });
        });
    }

    private static void wind(HumanTechniqueTestPlayer fixture) {
        // 挂岔气的正式入口；测试玩家不走原版状态计时，过了由用例自己撤。
        TechniqueAfflictions.apply(fixture.player,
                TargetStatus.newBuilder().setStatusId(HumanDazeWinding.WINDED).build(), FULL_STRENGTH);
    }

    private static GatheringResponse beginBreathing(HumanTechniqueTestPlayer fixture, int sequence) {
        // 和吐纳窗口勾着自动点「开始」一样。
        var control = BreathControl.newBuilder().setAction(BreathAction.BEGIN_BREATHING)
                .setAutomatic(true /* automatic */).setSequence(sequence);
        return fixture.body().gather(HumanTechniqueHost.nowMillis(), GatheringRequest.newBuilder()
                .setProtocolVersion(1).setRequestId(UUID.randomUUID().toString())
                .setBodyId(fixture.player.getStringUUID()).setBreath(control).build());
    }

    @GameTest(environment = ENVIRONMENT, maxTicks = HumanGameTestTicks.DEFAULT_TIMEOUT)
    public void travelEndsPractice(GameTestHelper context) {
        // 在线运功一段时间后走原版传送入口，检查旧维度费用只结算一次。
        var fixture = new HumanTechniqueTestPlayer(context);
        start(context, fixture);
        context.runAfterDelay(AFTER_WARMUP, () -> {
            var body = fixture.body();
            body.settle(HumanTechniqueHost.nowMillis());
            var practiceBefore = TechniqueBreathingPractice.active(body.snapshot()).orElseThrow();
            double qiBeforeOnlineInterval = body.snapshot().totalQi();
            context.runAfterDelay(PRACTICE_TRANSFER_WAIT_TICKS, () -> {
                try (fixture) {
                    long transferMillis = HumanTechniqueHost.nowMillis();
                    body.settle(transferMillis);
                    var beforeTransfer = body.snapshot();
                    var practiceAtTransfer = TechniqueBreathingPractice.active(beforeTransfer).orElseThrow();
                    long paidMillis = practiceAtTransfer.getPaidMillis() - practiceBefore.getPaidMillis();
                    double expectedFee = practiceAtTransfer.getDefinition().getQiPerSecond()
                            * paidMillis / MILLIS_PER_SECOND;
                    double actualFee = qiBeforeOnlineInterval - beforeTransfer.totalQi();
                    context.assertTrue(paidMillis > 0, "跨维前运功没有结算在线时间");
                    context.assertTrue(Math.abs(actualFee - expectedFee) < EPSILON,
                            "跨维前运功费用未按时间只结算一次");

                    var player = fixture.player;
                    var destination = player.level().getServer().getLevel(Level.NETHER);
                    player.teleportTo(destination, player.getX(), player.getY(), player.getZ(), Set.of(),
                            player.getYRot(), player.getXRot(), true /* resetCamera */);
                    assertEnded(context, fixture);
                    double afterTravelQi = body.snapshot().totalQi();
                    context.assertTrue(Math.abs(afterTravelQi - beforeTransfer.totalQi()) < EPSILON,
                            "跨维收式重复扣元");
                    body.settle(HumanTechniqueHost.nowMillis());
                    context.assertTrue(Math.abs(body.snapshot().totalQi() - afterTravelQi) < EPSILON,
                            "跨维收式后同一时刻重复扣元");
                    context.succeed();
                }
            });
        });
    }

    @GameTest(environment = ENVIRONMENT, maxTicks = HumanGameTestTicks.DEFAULT_TIMEOUT)
    public void deathEndsPractice(GameTestHelper context) {
        // 原版确认死亡后清除运功，不等复活或下次呼吸。
        var fixture = new HumanTechniqueTestPlayer(context);
        start(context, fixture);
        context.runAfterDelay(AFTER_WARMUP, () -> {
            try (fixture) {
                var player = fixture.player;
                context.assertTrue(TechniqueBreathingPractice.active(fixture.body().snapshot()).isPresent(),
                        "未起式");
                player.die(player.damageSources().genericKill());
                assertEnded(context, fixture);
                context.succeed();
            }
        });
    }

    @GameTest(environment = ENVIRONMENT, maxTicks = HumanGameTestTicks.DEFAULT_TIMEOUT)
    public void learnedWarmupReleasesForegroundAndClearingTheEffectEndsPractice(GameTestHelper context) {
        // 同一次登录先验未学拒绝，再让原版清掉已经由身体挂上的无限效果。
        var fixture = new HumanTechniqueTestPlayer(context);
        try {
            var player = fixture.player;
            var effect = BuiltInRegistries.MOB_EFFECT.get(Identifier.parse(ID)).orElseThrow();
            context.assertFalse(player.addEffect(new MobEffectInstance(effect)), "外部授效绕过了起式");
            var unknown = HumanGuardTestCatalog.start(player, ID);
            context.assertTrue(unknown.getFailure() == TechniqueFailure.NOT_KNOWN, "未学起式没有被拒");
            start(context, fixture);
            context.runAfterDelay(AFTER_WARMUP, () -> {
                try (fixture) {
                    var body = fixture.body();
                    var instance = player.getEffect(effect);
                    context.assertTrue(instance != null && instance.isInfiniteDuration() && instance.showIcon(),
                            "起式结束没有无限可见图标");
                    context.assertFalse(TechniqueState.read(body.snapshot()).hasActiveCast(), "起式仍占前台");
                    var active = TechniqueBreathingPractice.active(body.snapshot()).orElseThrow();
                    TechniqueBreathingStatuses.end(player, ID, "earlier-cast");
                    context.assertTrue(player.hasEffect(effect), "迟到的收势关掉了新运功");
                    var guard = HumanGuardTestCatalog.start(player);
                    context.assertTrue(guard.getFailure() == TechniqueFailure.TECHNIQUE_FAILURE_UNSPECIFIED,
                            "运功阻止了其他式起手");
                    context.assertTrue(player.removeAllEffects(), "原版未清除图标");
                    assertEnded(context, fixture);
                    TechniqueBreathingStatuses.end(player, ID, active.getCastId());
                    assertEnded(context, fixture);
                    context.succeed();
                }
            });
        } catch (Throwable failure) {
            fixture.close();
            throw failure;
        }
    }

    @GameTest(environment = ENVIRONMENT, maxTicks = HumanGameTestTicks.DEFAULT_TIMEOUT)
    public void hardControlEndsMaintainedBreathingImmediately(GameTestHelper context) {
        // 硬控与普通受击区分；即使前台已空，也要同步收掉后台的功法。
        var fixture = new HumanTechniqueTestPlayer(context);
        try {
            start(context, fixture);
            context.runAfterDelay(AFTER_WARMUP, () -> {
                try (fixture) {
                    var service = TechniqueFabric.service();
                    var uuid = fixture.player.getUUID();
                    var body = fixture.body();
                    context.assertTrue(TechniqueBreathingPractice.active(body.snapshot()).isPresent(),
                            "未进入运功");
                    var stagger = new TechniqueService.Stagger(CONTROL_MILLIS, 0, TechniqueService.StaggerKind.HOLD);
                    service.stagger(uuid, stagger);
                    assertEnded(context, fixture);
                    context.assertTrue(exhaustedNotices(fixture).isEmpty(), "被打断收功也说成了真元耗尽");
                    context.succeed();
                }
            });
        } catch (Throwable failure) {
            fixture.close();
            throw failure;
        }
    }

    @GameTest(environment = ENVIRONMENT, maxTicks = HumanGameTestTicks.DEFAULT_TIMEOUT)
    public void runningOutOfQiEndsPracticeAndSaysWhy(GameTestHelper context) {
        // 运着功把真元抽干：身体在维持结算里自己收功，动作栏说一句是哪门功、为什么停（走查 D9）。
        var fixture = new HumanTechniqueTestPlayer(context);
        try {
            start(context, fixture);
            context.runAfterDelay(AFTER_WARMUP, () -> {
                var body = fixture.body();
                context.assertTrue(TechniqueBreathingPractice.active(body.snapshot()).isPresent(), "未进入运功");
                context.assertTrue(exhaustedNotices(fixture).isEmpty(), "还没耗尽就提示了");
                var drain = DebugQi.newBuilder().setMode(DebugQiMode.SET_INVENTORY).setAmount(0).setDensity(.01).build();
                context.assertTrue(body.debugQi(HumanTechniqueHost.nowMillis(), drain)
                        == FailureCode.FAILURE_CODE_UNSPECIFIED, "抽不干真元");
                context.runAfterDelay(2, () -> {
                    try (fixture) {
                        assertEnded(context, fixture);
                        var notices = exhaustedNotices(fixture);
                        context.assertTrue(notices.size() == 1, "真元耗尽收功的提示不是一条：" + notices.size());
                        var name = notices.getFirst().getArgs()[0];
                        context.assertTrue(name instanceof Component component
                                        && component.getString().startsWith("《") && component.getString().endsWith("》"),
                                "提示里没有带书名号的功法名：" + name);
                        context.succeed();
                    }
                });
            });
        } catch (Throwable failure) {
            fixture.close();
            throw failure;
        }
    }

    private static List<TranslatableContents> exhaustedNotices(HumanTechniqueTestPlayer fixture) {
        // 只数动作栏里的这一句。
        return fixture.connection.packets().stream()
                .filter(packet -> packet instanceof ClientboundSystemChatPacket chat && chat.overlay())
                .map(packet -> ((ClientboundSystemChatPacket) packet).content().getContents())
                .filter(contents -> contents instanceof TranslatableContents translated
                        && translated.getKey().equals(HumanBreathingPractice.EXHAUSTED))
                .map(contents -> (TranslatableContents) contents)
                .toList();
    }

    private static void start(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 新生未开脉的正常身体只经公开学习与起式入口。
        var player = fixture.player;
        TechniqueFabric.service().learn(player.getUUID(), ID);
        var started = HumanGuardTestCatalog.start(player, ID);
        context.assertTrue(started.getFailure() == TechniqueFailure.TECHNIQUE_FAILURE_UNSPECIFIED,
                "未开脉人体起式被拒：" + started);
        context.assertTrue(TechniqueBreathingPractice.active(fixture.body().snapshot()).isEmpty(),
                "起手尚未结束已受益");
    }

    private static void assertEnded(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 在同一次游戏回调内读取身体和原版效果，不等下一 tick。
        var body = fixture.body().snapshot();
        var effect = BuiltInRegistries.MOB_EFFECT.get(Identifier.parse(ID)).orElseThrow();
        context.assertTrue(TechniqueBreathingPractice.active(body).isEmpty(), "收功后仍会计费");
        context.assertTrue(BreathingModifiers.NORMAL.equals(BreathingModifiers.read(body)),
                "收功后仍有呼吸收益");
        context.assertFalse(fixture.player.hasEffect(effect), "收功后残留图标");
    }
}
