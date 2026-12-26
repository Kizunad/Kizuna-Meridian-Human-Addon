package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.MeridianOpening;
import dev.kizuna.meridian.core.OpeningTask;
import dev.kizuna.meridian.core.QiInventory;
import dev.kizuna.meridian.environment.EnvironmentAbsorption;
import dev.kizuna.meridian.environment.EnvironmentConfigLoader;
import dev.kizuna.meridian.environment.EnvironmentQiRules;
import dev.kizuna.meridian.human.protocol.pb.EnvironmentHostMessages.RegionView;
import dev.kizuna.meridian.human.server.HumanContent;
import dev.kizuna.meridian.human.server.HumanOpening;
import dev.kizuna.meridian.human.server.HumanOpeningViews;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.BreathingMessages.BreathAction;
import dev.kizuna.meridian.protocol.pb.BreathingMessages.BreathControl;
import dev.kizuna.meridian.protocol.pb.BreathingMessages.BreathingView;
import dev.kizuna.meridian.protocol.pb.EnvironmentMessages.EnvironmentSpace;
import dev.kizuna.meridian.protocol.pb.EnvironmentMessages.EnvironmentSpaceKind;
import dev.kizuna.meridian.protocol.pb.GatheringMessages.GatheringRequest;
import dev.kizuna.meridian.protocol.pb.GatheringMessages.GatheringResponse;
import dev.kizuna.meridian.protocol.pb.GatheringMessages.InspectGathering;
import dev.kizuna.meridian.protocol.pb.OpeningMessages.MeridianOpeningRequest;
import dev.kizuna.meridian.protocol.pb.OpeningMessages.StartMeridianOpening;
import dev.kizuna.meridian.protocol.pb.OperationUiMessages.MeridianOperationView;
import dev.kizuna.meridian.server.InMemoryBodyStore;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.permissions.LevelBasedPermissionSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 真元全满时开脉：吸得到灵气就算持续摄入，身体有没有空位都一样；没有灵气、没在吐纳的照旧开不成。
 * 前三条用正式宿主身体、所在世界真实区域的浓度，按模拟时间逐 tick 推进；最后一条走联网玩家和服务器时钟。
 */
public final class HumanFullOpeningGameTest {
    private static final String TARGET = "left_lung_meridian";
    private static final String SOURCE = "gametest:full-opening";
    private static final String OVERWORLD = "minecraft:overworld";
    /** 离测试场远的区域，别的用例不在这里取气。 */
    private static final int REGION_BLOCK = 12_000;
    private static final double FREE_DENSITY = 0.01;
    private static final double TOLERANCE = 1e-7;
    private static final long MILLIS_PER_TICK = 50;
    private static final long SOURCE_MILLIS = 600_000;
    /** 第一条脉维持 15 秒，留出吸到头几口气和中途歇气的余量。 */
    private static final long LIMIT_MILLIS = 90_000;
    private static final long HINT_MILLIS = 1_000;
    private static final int LIVE_TIMEOUT = 2_000;
    private static final int LIVE_SETUP_TICKS = 5;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void fullBodyOpensWhileAutomaticBreathing(GameTestHelper context) {
        // 经脉和双肺都装满再启动；自动吐纳照常吸呼，能进维持并开成，每一刻总账不变。
        var scene = new Scene(context, Air.REGION);
        scene.beginBreathing(true /* automatic */);
        scene.open();
        boolean contactedWhileFull = false;
        boolean held = false;
        while (scene.task().active() && scene.now < LIMIT_MILLIS) {
            double lungs = scene.lungQi();
            int samples = scene.task().intakeSamples().size();
            scene.step();
            boolean lungsFull = lungs >= Scene.LUNG_QI * Scene.LUNGS - TOLERANCE && scene.lungQi() == lungs;
            contactedWhileFull |= lungsFull && scene.task().intakeSamples().size() > samples;
            held |= scene.task().status() == OpeningTask.Status.HOLDING;
            scene.assertConserved();
        }
        context.assertTrue(contactedWhileFull, "双肺全满时吸到的灵气没有记成持续摄入");
        context.assertTrue(held, "全满时一直没进维持阶段");
        context.assertTrue(scene.task().status() == OpeningTask.Status.COMPLETED,
                "全满吐纳没有开成：" + scene.task().status() + "，已维持 " + scene.task().heldMillis());
        context.assertTrue(opened(scene.body.snapshot()), "任务完成但目标经脉没有开通");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void fullBodyWithoutAmbientQiNeverHolds(GameTestHelper context) {
        // 同样全满、同样吐纳，周围没有灵气就没有摄入；操作卡写明差的是吸入。
        var scene = new Scene(context, Air.EMPTY);
        scene.beginBreathing(true /* automatic */);
        scene.open();
        scene.neverHolds(HINT_MILLIS);
        context.assertTrue(scene.breathing.getAirLiters() > 0, "没有灵气的地方吐纳没有照常吸呼");
        String hint = scene.card().getHint();
        context.assertTrue(hint.contains("吸入 0.000 灵气") && hint.contains("差 0.050"), "操作卡没写明差多少：" + hint);
        context.assertTrue(!hint.contains("储量"), "储量已够，操作卡却写着储量不足：" + hint);
        scene.neverHolds(LIMIT_MILLIS);
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void fullBodyWithoutBreathingNeverHolds(GameTestHelper context) {
        // 有灵气但没在吐纳：肺里的存货和经脉间搬运都不算摄入。
        var scene = new Scene(context, Air.REGION);
        scene.open();
        scene.neverHolds(LIMIT_MILLIS);
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void fullBodyAcceptsManualAndAutomaticBreathing(GameTestHelper context) {
        // 没开脉时全满也能开始吐纳、照常吸呼；真元收不进、环境不少，也不留下别的账。
        for (boolean automatic : new boolean[] {false, true}) {
            var scene = new Scene(context, Air.REGION);
            scene.beginBreathing(automatic);
            double bodyQi = scene.body.snapshot().totalQi();
            double lowest = Double.MAX_VALUE;
            double highest = 0;
            for (int step = 0; step < Scene.BREATH_TICKS * 2; step++) {
                scene.step();
                boolean resting = automatic && scene.breathing.getAutomatic();
                context.assertTrue(scene.breathing.getActive() || resting, "全满时吐纳自己停了：" + scene.breathing.getStatus());
                lowest = Math.min(lowest, scene.breathing.getAirLiters());
                highest = Math.max(highest, scene.breathing.getAirLiters());
                scene.assertConserved();
            }
            context.assertTrue(highest > lowest, "全满时没有吸呼");
            context.assertTrue(Math.abs(scene.body.snapshot().totalQi() - bodyQi) < TOLERANCE, "全满时身体真元变了");
        }
        context.succeed();
    }

    @GameTest(maxTicks = LIVE_TIMEOUT)
    public void onlinePlayerOpensWithFullMeridians(GameTestHelper context) {
        // 联网玩家走正式命令和服务器 tick：补满内腔和外壁、开自动吐纳、启动开脉，直到开成。
        var fixture = new HumanTechniqueTestPlayer(context);
        try {
            command(fixture, "meridian progression unlock");
            command(fixture, "meridian qi fill");
            command(fixture, "meridian qi set @s 20 all wall 0.01");
            context.runAfterDelay(LIVE_SETUP_TICKS, () -> {
                long now = fixture.player.level().getServer().overworld().getGameTime() * MILLIS_PER_TICK;
                var begun = fixture.body().gather(now, breath(fixture.body(), 1, BreathAction.BEGIN_BREATHING, true));
                context.assertTrue(begun.hasView() && begun.getView().getBreathing().getActive(),
                        "全满时开始吐纳被拒：" + begun.getFailure());
                command(fixture, "meridian opening start " + TARGET);
                context.assertTrue(fixture.body().snapshot().openingTask() != null, "全满时启动开脉被拒");
            });
            context.onEachTick(() -> {
                var task = fixture.body() == null ? null : fixture.body().snapshot().openingTask();
                if (task != null && task.status() == OpeningTask.Status.COMPLETED) {
                    fixture.close();
                    context.succeed();
                }
            });
        } catch (Throwable failure) {
            fixture.close();
            throw failure;
        }
    }

    private static void command(HumanTechniqueTestPlayer fixture, String command) {
        var source = fixture.player.createCommandSourceStack().withPermission(LevelBasedPermissionSet.OWNER);
        fixture.player.level().getServer().getCommands().performPrefixedCommand(source, command);
    }

    private static GatheringRequest breath(HumanPlayerBody body, long sequence, BreathAction action, boolean automatic) {
        // 和吐纳窗口发的一样，只有方向、瞄准和序号。
        var control = BreathControl.newBuilder().setSequence(sequence).setAction(action).setAutomatic(automatic)
                .setAimX(.5).setAimY(.4).setAimZ(.5).build();
        return GatheringRequest.newBuilder().setProtocolVersion(1).setRequestId("breath-" + sequence)
                .setBodyId(body.snapshot().id().value()).setBreath(control).build();
    }

    private static boolean opened(BodySnapshot body) {
        return body.meridianStates().stream().anyMatch(state -> state.id().value().equals(TARGET)
                && state.opening().stage() == MeridianOpening.Stage.OPENED);
    }

    private enum Air { REGION, EMPTY }

    /** 一具全满的身体和只归它用的一片灵气，时间由用例逐 tick 推进。 */
    private static final class Scene {
        static final double LUNG_QI = 2;
        static final int LUNGS = 2;
        /** 吸满 5 升再呼尽各 4 秒。 */
        static final int BREATH_TICKS = 160;
        private final GameTestHelper context;
        private final InMemoryBodyStore store;
        private final HumanPlayerBody body;
        private final double initialTotal;
        private BreathingView breathing = BreathingView.getDefaultInstance();
        private boolean manual;
        private long sequence;
        private long now;

        Scene(GameTestHelper context, Air air) {
            this.context = context;
            var born = HumanPlayerBody.born(UUID.randomUUID(), UUID.randomUUID().toString(), 0);
            BodySnapshot full = full(born.snapshot());
            var origin = BodyProtobuf.toTime(full.settledAt());
            store = new InMemoryBodyStore(List.of(full), List.of(), QiInventory.empty());
            // 浓度和体积取自测试世界的真实区域；没有灵气的那一份只把库存清空。
            RegionView region = new HumanWorldState().query(context.getLevel(), REGION_BLOCK, REGION_BLOCK, 0);
            var inventory = air == Air.REGION ? BodyProtobuf.fromInventory(region.getInventory()) : QiInventory.empty();
            var space = EnvironmentSpace.newBuilder().setProtocolVersion(1).setSourceId(SOURCE)
                    .setKind(EnvironmentSpaceKind.REGION_BACKGROUND).setVolumeBlocks(region.getVolumeBlocks()).build();
            store.registerEnvironmentSource(EnvironmentAbsorption.initialize(space, inventory, origin,
                    origin.toBuilder().setElapsedMillis(SOURCE_MILLIS).build(),
                    new EnvironmentQiRules(EnvironmentConfigLoader.defaults())));
            body = new HumanPlayerBody(full, store, Set.of());
            body.writeProgress(body.progress().toBuilder().setQiNotesRead(true /* value */)
                    .setGatheringScrollRead(true /* value */).setMiddleJiaoScrollRead(true /* value */)
                    .setInnerVisionScrollRead(true /* value */).build());
            body.selectEnvironment(SOURCE, OVERWORLD, 0);
            body.connectGathering(0, response -> { /* 推送不参与结算。 */ });
            initialTotal = total();
        }

        private static BodySnapshot full(BodySnapshot source) {
            // 每条经脉的内腔和外壁都装满，双肺缓存也装满；外壁有空位时脾会把内腔真元沉进去，那就不算满。
            var message = BodyProtobuf.toMessage(source).toBuilder();
            for (var state : message.getMeridianStatesBuilderList()) {
                var definition = source.structure().meridians().stream()
                        .filter(meridian -> meridian.id().value().equals(state.getId())).findFirst().orElseThrow();
                state.setLumenQi(qi(definition.lumenVolume() * FREE_DENSITY));
                state.setWallQi(qi(definition.wallVolume() * FREE_DENSITY));
            }
            for (var organ : message.getOrganStatesBuilderList()) {
                if (organ.getId().endsWith("_lung")) {
                    organ.setBuffer(qi(LUNG_QI));
                }
            }
            return BodyProtobuf.fromMessage(message.build());
        }

        private static BodyMessages.QiInventory qi(double amount) {
            return BodyMessages.QiInventory.newBuilder().addEntries(BodyMessages.Qi.newBuilder()
                    .setAttribute("meridian:none").setDensity(FREE_DENSITY).setAmount(amount)).build();
        }

        void beginBreathing(boolean automatic) {
            manual = !automatic;
            send(BreathAction.BEGIN_BREATHING, automatic);
            context.assertTrue(breathing.getActive(), "全满时开始吐纳没有生效");
        }

        private void send(BreathAction action, boolean automatic) {
            GatheringResponse response = body.gather(now, breath(body, ++sequence, action, automatic));
            context.assertTrue(response.hasView(), "全满时吐纳被拒：" + response.getFailure());
            breathing = response.getView().getBreathing();
        }

        void open() {
            var start = StartMeridianOpening.newBuilder().setRuleId(HumanOpening.ruleId(TARGET))
                    .setRuleVersion(HumanOpening.RULE_VERSION).build();
            var request = MeridianOpeningRequest.newBuilder().setProtocolVersion(1).setRequestId("full-opening")
                    .setBodyId(body.snapshot().id().value()).setExpectedRevision(body.snapshot().revision())
                    .setStart(start).build();
            var response = body.open(now, request);
            context.assertTrue(!response.hasFailure(), "全满时启动开脉被拒：" + response.getFailure());
            context.assertTrue(task().status() == OpeningTask.Status.PREPARING, "还没吸到气就进了维持");
        }

        void step() {
            // 和宿主每 tick 的次序一样：先推进吐纳，再结清身体。
            now += MILLIS_PER_TICK;
            body.advanceGathering(now);
            body.observe(now, HumanPlayerBody.Motion.IDLE);
            if (manual) {
                boolean inhales = now / MILLIS_PER_TICK % BREATH_TICKS < BREATH_TICKS / 2;
                send(inhales ? BreathAction.INHALE : BreathAction.EXHALE, false /* automatic */);
            } else if (sequence > 0) {
                breathing = body.gather(now, GatheringRequest.newBuilder().setProtocolVersion(1)
                        .setRequestId("inspect-" + now).setBodyId(body.snapshot().id().value())
                        .setInspect(InspectGathering.getDefaultInstance()).build()).getView().getBreathing();
            }
        }

        void neverHolds(long untilMillis) {
            // 准备阶段不扣凝聚消耗，一直等到时限或耐力用尽，都不能开始计时。
            while (now < untilMillis && task().active()) {
                step();
                context.assertTrue(task().status() != OpeningTask.Status.HOLDING && task().heldMillis() == 0,
                        "没有真实摄入却开始计时");
                context.assertTrue(task().intakeSamples().isEmpty(), "没有真实摄入却留下了证据");
                assertConserved();
            }
            context.assertTrue(!opened(body.snapshot()), "没有真实摄入却开成了");
        }

        OpeningTask task() {
            return body.snapshot().openingTask();
        }

        double lungQi() {
            return body.snapshot().organStates().stream().filter(organ -> organ.id().value().endsWith("_lung"))
                    .mapToDouble(organ -> organ.buffer().totalQi()).sum();
        }

        MeridianOperationView card() {
            var rule = HumanContent.bundle().getOpeningRulesList().stream()
                    .filter(value -> value.getTargetMeridianId().equals(TARGET)).findFirst().orElseThrow();
            return HumanOpeningViews.update(BodyProtobuf.toMessage(body.snapshot()), List.of(rule)).getOperations(0);
        }

        private double total() {
            // 身体、所在区域、默认释放账三处合计。
            var source = store.environmentSource(SOURCE).orElseThrow();
            return body.snapshot().totalQi() + BodyProtobuf.fromInventory(source.getInventory()).totalQi()
                    + store.environmentQi().totalQi();
        }

        void assertConserved() {
            double drift = total() - initialTotal;
            context.assertTrue(Math.abs(drift) < TOLERANCE * Math.max(1, initialTotal * FREE_DENSITY),
                    "身体和环境的真元总账变了 " + drift);
        }
    }
}
