package dev.kizuna.meridian.human.fabric;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthSource;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthTarget;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganGrowth;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganStat;
import dev.kizuna.meridian.human.server.HumanGrowth;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import java.util.UUID;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;

/**
 * 永久成长经正式玩家宿主走一遍：练完一次练法记进成长账；
 * 每分钟的同步把部位血量和肾容量按差额写进构型，肾容量走 Framework 新的可信健康命令。
 */
public final class HumanGrowthGameTest {
    private static final long MILLIS_PER_TICK = 50;
    private static final String HORSE_STANCE = "meridian_peddler:horse_stance";
    private static final String KIDNEY = "left_kidney";
    private static final String THIGH = "left_thigh";

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void finishedMethodLoadsTheLedger(GameTestHelper context) {
        // 随包练法表里的蹲马步：腿六肌力量 + 四段腿部血量，共 10 条待巩固；不是练法的功法不提交。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            HumanPlayerBody body = fixture.body();
            long now = now(fixture.player);
            context.assertFalse(body.recordMethod(now, "meridian_peddler:snap_kick", body.methodReadiness()),
                    "不是练法的功法也记了账");
            context.assertTrue(body.recordMethod(now, HORSE_STANCE, body.methodReadiness()), "练完蹲马步没有记账");
            var ledger = HumanGrowth.read(BodyProtobuf.toMessage(body.snapshot()));
            context.assertTrue(ledger.getEntriesCount() == 10, "蹲马步该记 10 条，实际 " + ledger.getEntriesCount());
            context.assertTrue(ledger.getEntriesList().stream().allMatch(entry -> entry.getPendingLoad() > 0
                    && entry.getSourceId().equals(HORSE_STANCE)
                    && entry.getSource() == GrowthSource.GROWTH_SOURCE_TRAINING), "练法记的账不对：" + ledger);
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void growthSyncWritesPartLimitAndKidneyCapacity(GameTestHelper context) {
        // 丹给左大腿血量 +1 点、左肾容量 +20%：同步后构型里两样都按差额变了，再同步一次不再提交。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            HumanPlayerBody body = fixture.body();
            long now = now(fixture.player);
            body.settle(now);
            double maxHp = body.snapshot().structure().parts().stream()
                    .filter(part -> part.id().value().equals(THIGH)).findFirst().orElseThrow().maxHp();
            double capacity = capacity(body);
            grant(body, GrowthTarget.newBuilder().setPartHp(THIGH).build(), 1);
            grant(body, GrowthTarget.newBuilder().setOrgan(OrganGrowth.newBuilder().setOrganId(KIDNEY)
                    .setStat(OrganStat.ORGAN_CAPACITY)).build(), 0.2);
            body.syncGrowth(now);
            double grownHp = body.snapshot().structure().parts().stream()
                    .filter(part -> part.id().value().equals(THIGH)).findFirst().orElseThrow().maxHp();
            context.assertTrue(Math.abs(grownHp - (maxHp + 1)) < 1e-9, "大腿上限没 +1：" + maxHp + " → " + grownHp);
            context.assertTrue(Math.abs(capacity(body) - capacity * 1.2) < 1e-9,
                    "左肾容量没到 1.2 倍：" + capacity + " → " + capacity(body));
            long revision = body.snapshot().revision();
            body.syncGrowth(now);
            context.assertTrue(body.snapshot().revision() == revision, "没有差额还在提交");
        }
        context.succeed();
    }

    private static void grant(HumanPlayerBody body, GrowthTarget target, double amount) {
        // 照丹药的做法：算出新账，作为可信附属进度提交。
        var grant = HumanGrowth.grant(BodyProtobuf.toMessage(body.snapshot()), target,
                GrowthSource.GROWTH_SOURCE_PILL, "meridian_human_test:pill", amount);
        body.submitRecovery(UUID.randomUUID().toString(), BodyCommand.newBuilder()
                .setBodyId(body.snapshot().id().value()).setExpectedRevision(body.snapshot().revision())
                .setSetAddonProgress(grant.command()).build());
    }

    private static double capacity(HumanPlayerBody body) {
        return body.snapshot().structure().organs().stream()
                .filter(organ -> organ.id().equals(new Anatomy.OrganId(KIDNEY))).findFirst().orElseThrow()
                .volumeCapacity();
    }

    private static long now(ServerPlayer player) {
        return Math.multiplyExact(player.level().getServer().overworld().getGameTime(), MILLIS_PER_TICK);
    }
}
