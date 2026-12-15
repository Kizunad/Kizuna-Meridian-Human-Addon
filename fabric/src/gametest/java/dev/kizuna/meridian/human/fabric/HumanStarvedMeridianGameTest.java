package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.protocol.pb.MeridianMessages.DebugQi;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.DebugQiMode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastEntry;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastOutcome;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastPhase;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastRequest;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ModuleKind;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueReference;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 0.1.2 选经修正：真炁境开了小肠经、小肠经还空着时，照抄「劈」费用的探针式改选付得起的六条手经照常起手；
 * 全都付不起才拒绝并点名最缺的一条；余量相同按经脉 ID 选。只观察起手绑定与扣费，不验证出招。
 */
public final class HumanStarvedMeridianGameTest {
    private static final long MILLIS_PER_TICK = 50;
    private static final String VOLUME_ID = HumanFistTestCatalog.NAMESPACE + ":probe";
    private static final String PROBE_ID = HumanFistTestCatalog.NAMESPACE + ":cleave_probe";
    private static final double FED_QI = 5;
    private static final double SHORT_QI = 1;
    private static final List<String> FED = List.of("lung", "large_intestine", "heart");
    private static final String STARVED = "small_intestine";
    private static final List<String> FED_SIX = List.of("left_heart_meridian", "left_large_intestine_meridian",
            "left_lung_meridian", "right_heart_meridian", "right_large_intestine_meridian", "right_lung_meridian");
    private static final List<String> FIRST_SIX_BY_ID = List.of("left_heart_meridian",
            "left_large_intestine_meridian", "left_lung_meridian", "left_small_intestine_meridian",
            "right_heart_meridian", "right_large_intestine_meridian");

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void emptySmallIntestineIsSkippedForCleaveCost(GameTestHelper context) {
        // 小肠经按 ID 本会排进前六条；修正后改选灌满的六条，起手照常，绑定里不含小肠经。
        CastOutcome outcome = castProbe(context, true, FED, FED_QI);
        log("开空小肠经", outcome);
        context.assertTrue(outcome.getPhase() == CastPhase.WARMUP, "开了空小肠经就起不了手：" + outcome);
        context.assertTrue(meridians(outcome).equals(FED_SIX), "没有改选灌满的六条：" + meridians(outcome));
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void withoutSmallIntestineCleaveCostIsPaid(GameTestHelper context) {
        // 对照：只开肺、大肠、心三对手经并同样灌满，绑定正是这六条，起手照常。
        CastOutcome outcome = castProbe(context, false, FED, FED_QI);
        log("不开小肠经", outcome);
        context.assertTrue(outcome.getPhase() == CastPhase.WARMUP, "对照组没能起手：" + outcome);
        context.assertTrue(meridians(outcome).equals(FED_SIX), "对照组绑定不是这六条：" + meridians(outcome));
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void allLinesShortStillRefuses(GameTestHelper context) {
        // 八条只给肺经各 1 元（仍不够 8/6），其余空着：全都付不起，拒绝点名最缺的空经而不是肺经。
        CastOutcome outcome = castProbe(context, true, List.of("lung"), SHORT_QI);
        log("全都不够", outcome);
        context.assertTrue(outcome.getPhase() != CastPhase.WARMUP, "全都付不起仍然起手：" + outcome);
        context.assertTrue(outcome.getFailure() == TechniqueFailure.INSUFFICIENT_QI, "拒绝原因不是真元不足：" + outcome);
        context.assertTrue(!outcome.getReason().contains("肺经"), "拒绝点名了余量最多的肺经：" + outcome.getReason());
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void equalBalancesBindByMeridianId(GameTestHelper context) {
        // 八条都灌同样多、都付得起：按经脉 ID 取前六条，与修正前的选法一致。
        var all = new ArrayList<>(FED);
        all.add(STARVED);
        CastOutcome outcome = castProbe(context, true, all, FED_QI);
        log("余量相同", outcome);
        context.assertTrue(outcome.getPhase() == CastPhase.WARMUP, "余量相同没能起手：" + outcome);
        context.assertTrue(meridians(outcome).equals(FIRST_SIX_BY_ID), "余量相同没按 ID 选：" + meridians(outcome));
        context.succeed();
    }

    private static void log(String label, CastOutcome outcome) {
        // 日志留实测结果，便于对照修正前后。
        System.out.println("[starved-probe] " + label + "：phase=" + outcome.getPhase() + " failure="
                + outcome.getFailure() + " reason=" + outcome.getReason() + " meridians=" + meridians(outcome));
    }

    private static List<String> meridians(CastOutcome outcome) {
        // 取经脉槽绑定的经脉，按 ID 排好便于比对。
        return outcome.getBinding().getSlotsList().stream()
                .filter(slot -> slot.getModule() == ModuleKind.MERIDIAN)
                .flatMap(slot -> slot.getModuleIdsList().stream())
                .sorted().toList();
    }

    private static CastOutcome castProbe(GameTestHelper context, boolean openSmallIntestine, List<String> fed,
                                         double amount) {
        // 升到真炁、开手经、只给指定的手经灌气，学会探针卷后站地起手。
        var fixture = new HumanCombatFixture(context, ServerPlayer::new);
        HumanPlayerBody body = fixture.human.body();
        long now = fixture.human.player.level().getServer().overworld().getGameTime() * MILLIS_PER_TICK;
        body.ascend(now);
        var opened = new ArrayList<>(FED);
        if (openSmallIntestine) {
            opened.add(STARVED);
        }
        for (String side : List.of("left", "right")) {
            for (String kind : opened) {
                String id = side + "_" + kind + "_meridian";
                context.assertTrue(body.completeOpening(now, id) == FailureCode.FAILURE_CODE_UNSPECIFIED, "开脉失败：" + id);
            }
            for (String kind : fed) {
                String id = side + "_" + kind + "_meridian";
                var fill = DebugQi.newBuilder().setMode(DebugQiMode.FILL_LUMENS).setMeridianId(id).setAmount(amount).build();
                context.assertTrue(body.debugQi(now, fill) == FailureCode.FAILURE_CODE_UNSPECIFIED, "灌气失败：" + id);
            }
        }
        TechniqueFabric.service().learn(fixture.human.player.getUUID(), VOLUME_ID);
        fixture.human.player.setOnGround(true /* onGround */);
        var request = CastRequest.newBuilder()
                .setBodyId(fixture.human.player.getStringUUID())
                .setTechnique(TechniqueReference.newBuilder().setId(PROBE_ID).setVersion(1))
                .setCastId(UUID.randomUUID().toString())
                .setEntry(CastEntry.AUTO)
                .build();
        return TechniqueFabric.service().cast(fixture.human.player.getUUID(), request);
    }
}
