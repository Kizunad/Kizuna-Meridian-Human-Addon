package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.core.QiInventory;
import dev.kizuna.meridian.human.protocol.pb.EnvironmentHostMessages.DrawResult;
import dev.kizuna.meridian.human.protocol.pb.EnvironmentHostMessages.ForgetDrawResult;
import dev.kizuna.meridian.human.protocol.pb.EnvironmentHostMessages.RegionDraw;
import dev.kizuna.meridian.human.protocol.pb.EnvironmentHostMessages.RegionQuery;
import dev.kizuna.meridian.human.protocol.pb.EnvironmentHostMessages.RegionRelease;
import dev.kizuna.meridian.human.server.HumanErrors;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import java.nio.file.Files;
import java.nio.file.Path;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 取走（RegionDraw keep = true）的整体回归：只扣区域、不进默认账户、不放回；交回靠 RegionRelease。
 * 守恒口径：区域 + 默认账户 + 放回队列 + 店外持有之和不变。各用例用各自的区域，互不共用速率曲线。
 */
public final class HumanRegionTakeGameTest {
    private static final long WINDOW_MILLIS = 30_000;
    private static final int TAKE_BLOCK = 12_000;
    private static final int RELEASE_BLOCK = 16_000;
    private static final int GREEDY_BLOCK = 20_000;
    private static final int RELOAD_BLOCK = 24_000;
    private static final int LATE_BLOCK = 28_000;
    private static final long PAST_RETENTION_MILLIS = 3 * WINDOW_MILLIS;
    private static final double SMALL_TAKE_QI = 0.1;
    private static final double GREEDY_TAKE_QI = 1_000_000;
    private static final double RELATIVE_TOLERANCE = 1e-6;
    private static final double ABSOLUTE_TOLERANCE = 1e-9;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void takeLeavesTheRegionAndIsNotReturnedNextWindow(GameTestHelper context) {
        // 取走 0.1 元：区域少 0.1，默认账户和放回队列都不动；到窗尾续窗后区域仍少这 0.1。
        ServerLevel world = context.getLevel();
        var state = new HumanWorldState();
        double before = stockQi(state, world, TAKE_BLOCK, 0);
        DrawResult result = state.draw(take("gametest:take-small", world, SMALL_TAKE_QI, TAKE_BLOCK), world, 1_000);
        double taken = qi(result);
        context.assertTrue(close(taken, SMALL_TAKE_QI), "没取走想要的量：" + taken);
        context.assertTrue(!result.getDuplicate(), "首次取走被当成重复");

        CompoundTag saved = state.save(new CompoundTag());
        context.assertTrue(defaultReleased(saved).entries().isEmpty(), "取走的元进了默认账户");
        context.assertTrue(saved.getListOrEmpty("pending_credits").isEmpty(), "取走的元排进了放回队列");
        context.assertTrue(close(stockQi(state, world, TAKE_BLOCK, 1_000), before - taken), "区域没有按取走的量减少");

        state.renewEnvironment(WINDOW_MILLIS);
        state.renewEnvironment(2 * WINDOW_MILLIS);
        context.assertTrue(close(stockQi(state, world, TAKE_BLOCK, 2 * WINDOW_MILLIS), before - taken),
                "取走的元在后面的窗口被放回了区域");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void takeThenReleaseBalancesTheLedger(GameTestHelper context) {
        // 持有方取走、以后原数交回：区域 + 默认账户 + 店外持有之和每一步都不变，交回入账后区域回到原数。
        ServerLevel world = context.getLevel();
        var state = new HumanWorldState();
        double ledger = stockQi(state, world, RELEASE_BLOCK, 0);
        DrawResult result = state.draw(take("gametest:take-release", world, SMALL_TAKE_QI, RELEASE_BLOCK), world, 1_000);
        QiInventory held = BodyProtobuf.fromInventory(result.getDrawnQi());
        context.assertTrue(close(total(state, world, RELEASE_BLOCK, 1_000) + held.totalQi(), ledger), "取走后总账不守恒");

        var release = RegionRelease.newBuilder()
                .setReleaseId("gametest:take-release-back")
                .setPosition(position(world, RELEASE_BLOCK))
                .setReleasedQi(BodyProtobuf.toInventory(held))
                .build();
        state.release(release, world, 2_000);
        // 交回在下个窗口入账；受理后这笔已在店内的放回队列里，不再算店外持有。
        context.assertTrue(close(total(state, world, RELEASE_BLOCK, 2_000), ledger), "交回排队时总账不守恒");
        state.renewEnvironment(WINDOW_MILLIS);
        context.assertTrue(close(total(state, world, RELEASE_BLOCK, WINDOW_MILLIS), ledger), "交回入账后总账不守恒");
        context.assertTrue(close(stockQi(state, world, RELEASE_BLOCK, WINDOW_MILLIS), ledger), "交回入账后区域没回到原数");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void greedyTakeIsCappedByRateAndStockAndNeverOverdraws(GameTestHelper context) {
        // 想取走的比区域有的还多：只拿到这一秒的速率，区域不会被取成负数；同一秒再取拿到零。
        // 超过余额的整笔扣款在 Framework 一层拒绝（InMemoryBodyStoreTest），这里看宿主按「最多给多少」截下来。
        ServerLevel world = context.getLevel();
        var state = new HumanWorldState();
        double before = stockQi(state, world, GREEDY_BLOCK, 0);
        double spare = state.query(world, GREEDY_BLOCK, GREEDY_BLOCK, 1_000).getSpareAbsorptionPerSecond();
        double first = qi(state.draw(take("gametest:take-greedy-1", world, GREEDY_TAKE_QI, GREEDY_BLOCK), world, 1_000));
        double sameSecond = qi(state.draw(take("gametest:take-greedy-2", world, GREEDY_TAKE_QI, GREEDY_BLOCK), world, 1_000));
        context.assertTrue(first < GREEDY_TAKE_QI && first <= before, "取走超过了区域库存：" + first + " / " + before);
        context.assertTrue(close(first, spare), "取走没有封顶在这一秒的剩余速率：" + first + " / " + spare);
        context.assertTrue(sameSecond == 0, "同一秒速率占满后又取走了：" + sameSecond);
        double after = stockQi(state, world, GREEDY_BLOCK, 1_000);
        context.assertTrue(after >= 0 && close(after, before - first), "区域减少的量和取走的不一样：" + before + " → " + after);
        context.assertTrue(defaultReleased(state.save(new CompoundTag())).entries().isEmpty(), "贪心取走的元进了默认账户");
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void takeDeduplicatesAcrossReloadAndKeepFlagIsPartOfTheRequest(GameTestHelper context) throws Exception {
        // 持有方断线后用原 ID 重发：拿到首次结果、不再扣区域；写盘重载后同样，而且确认已写盘。
        ServerLevel world = context.getLevel();
        var state = new HumanWorldState();
        state.query(world, RELOAD_BLOCK, RELOAD_BLOCK, 0);
        RegionDraw request = take("gametest:take-reload", world, SMALL_TAKE_QI, RELOAD_BLOCK);
        DrawResult first = state.draw(request, world, 1_000);
        double afterFirst = stockQi(state, world, RELOAD_BLOCK, 1_000);
        DrawResult again = state.draw(request, world, 1_500);
        context.assertTrue(again.getDuplicate() && again.getDrawnQi().equals(first.getDrawnQi()), "重发没有拿到首次结果");
        context.assertTrue(close(stockQi(state, world, RELOAD_BLOCK, 1_500), afterFirst), "重发又扣了区域");

        Path file = Files.createTempDirectory(Path.of("."), "region-take-").resolve("human.dat");
        state.flushHandoffs(file);
        state.awaitSaves();
        HumanWorldState reloaded = HumanWorldState.load(file);
        DrawResult afterReload = reloaded.draw(request, world, 2_000);
        context.assertTrue(afterReload.getDuplicate() && afterReload.getPersisted(), "重载后没有去重或没确认写盘");
        context.assertTrue(afterReload.getDrawnQi().equals(first.getDrawnQi()), "重载后重发的结果变了");
        context.assertTrue(close(stockQi(reloaded, world, RELOAD_BLOCK, 2_000), afterFirst), "重载后重发又扣了区域");
        CompoundTag saved = reloaded.save(new CompoundTag());
        context.assertTrue(defaultReleased(saved).entries().isEmpty() && saved.getListOrEmpty("pending_credits").isEmpty(),
                "重载后取走的元出现在默认账户或放回队列里");

        // 同一个 ID 把取走改成取用，是另一笔请求，必须拒绝，不能悄悄换成会放回的取用。
        FailureCode code = null;
        try {
            reloaded.draw(request.toBuilder().setKeep(false).build(), world, 2_500);
        } catch (HumanErrors.HostRejected rejected) {
            code = rejected.code();
        }
        context.assertTrue(code == FailureCode.REQUEST_ID_CONFLICT, "同 ID 改了 keep 没有被拒绝：" + code);
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void lateResendOfATakeIsStillADuplicateUntilTheHolderForgetsIt(GameTestHelper context) throws Exception {
        // 持有方隔了 60 秒以上（区块卸载再加载、读回旧存档）才用原 ID 重发：取走的记录还在，区域只扣一次。
        // 同时发一笔普通取用作对照，它照旧两个窗口后清理。持有方 forget_draw 后记录才删，写盘前同 ID 不能再取。
        ServerLevel world = context.getLevel();
        var state = new HumanWorldState();
        double before = stockQi(state, world, LATE_BLOCK, 0);
        RegionDraw request = take("gametest:take-late", world, SMALL_TAKE_QI, LATE_BLOCK);
        RegionDraw plain = request.toBuilder().setDrawId("gametest:draw-late").setKeep(false).build();
        DrawResult first = state.draw(request, world, 1_000);
        state.draw(plain, world, 2_000);
        double taken = qi(first);

        for (long millis = WINDOW_MILLIS; millis <= PAST_RETENTION_MILLIS; millis += WINDOW_MILLIS) {
            state.renewEnvironment(millis);
        }
        DrawResult late = state.draw(request, world, PAST_RETENTION_MILLIS);
        context.assertTrue(late.getDuplicate() && late.getDrawnQi().equals(first.getDrawnQi()), "过了 60 秒重发不再算重复");
        context.assertTrue(close(stockQi(state, world, LATE_BLOCK, PAST_RETENTION_MILLIS), before - taken),
                "过了 60 秒重发又扣了区域");
        context.assertTrue(!state.draw(plain, world, PAST_RETENTION_MILLIS + 500).getDuplicate(), "普通取用的记录没有按时清理");

        // 区块卸载再加载、服务端重启：写盘读回以后，再推过两个窗口重发，同样只扣一次。
        Path file = Files.createTempDirectory(Path.of("."), "region-take-late-").resolve("human.dat");
        state.flushHandoffs(file);
        state.awaitSaves();
        HumanWorldState reloaded = HumanWorldState.load(file);
        long later = 2 * PAST_RETENTION_MILLIS;
        for (long millis = PAST_RETENTION_MILLIS + WINDOW_MILLIS; millis <= later; millis += WINDOW_MILLIS) {
            reloaded.renewEnvironment(millis);
        }
        double stockAfterReload = stockQi(reloaded, world, LATE_BLOCK, later);
        DrawResult afterReload = reloaded.draw(request, world, later);
        context.assertTrue(afterReload.getDuplicate() && afterReload.getPersisted()
                && afterReload.getDrawnQi().equals(first.getDrawnQi()), "读回以后过了 60 秒重发不再算重复");
        context.assertTrue(close(stockQi(reloaded, world, LATE_BLOCK, later), stockAfterReload), "读回以后重发又扣了区域");

        // 持有方确认：遗忘写盘前同 ID 的取走被拒绝；写盘后确认遗忘，重复遗忘也确认。
        ForgetDrawResult forgotten = reloaded.forgetDraw(request.getDrawId());
        context.assertTrue(!forgotten.getPersisted(), "遗忘还没写盘就确认了");
        FailureCode code = null;
        try {
            reloaded.draw(request, world, later + 500);
        } catch (HumanErrors.HostRejected rejected) {
            code = rejected.code();
        }
        context.assertTrue(code == FailureCode.REQUEST_ID_CONFLICT, "遗忘没写盘时同 ID 又能取走：" + code);
        reloaded.flushHandoffs(file);
        reloaded.awaitSaves();
        context.assertTrue(reloaded.forgetDraw(request.getDrawId()).getPersisted(), "遗忘写盘后没有确认");
        context.assertTrue(reloaded.forgetDraw(request.getDrawId()).getPersisted(), "重复遗忘没有确认");
        context.assertTrue(!HumanWorldState.load(file).draw(request, world, later + 1_000).getDuplicate(),
                "遗忘写盘后存档里还有取走记录");

        // 对普通取用发遗忘是错用，拒绝。
        RegionDraw plainAgain = plain.toBuilder().setDrawId("gametest:draw-late-again").build();
        reloaded.draw(plainAgain, world, later + 600);
        code = null;
        try {
            reloaded.forgetDraw(plainAgain.getDrawId());
        } catch (HumanErrors.HostRejected rejected) {
            code = rejected.code();
        }
        context.assertTrue(code == FailureCode.INVALID_REQUEST, "对普通取用发遗忘没有被拒绝：" + code);
        context.succeed();
    }

    private static RegionDraw take(String id, ServerLevel world, double amountQi, int block) {
        // 取走就是带 keep 的取用请求。
        return RegionDraw.newBuilder().setDrawId(id).setPosition(position(world, block)).setAmount(amountQi)
                .setKeep(true).build();
    }

    private static RegionQuery position(ServerLevel world, int block) {
        // 区域按方块坐标定位，x、z 取同一个值。
        return RegionQuery.newBuilder().setDimensionId(world.dimension().identifier().toString())
                .setBlockX(block).setBlockZ(block).build();
    }

    private static double stockQi(HumanWorldState state, ServerLevel world, int block, long millis) {
        // 区域当前库存的总元数。
        return BodyProtobuf.fromInventory(state.query(world, block, block, millis).getInventory()).totalQi();
    }

    private static double total(HumanWorldState state, ServerLevel world, int block, long millis) {
        // 店内总账：区域 + 默认账户 + 还没入账的交回。
        CompoundTag saved = state.save(new CompoundTag());
        double pending = 0;
        var credits = saved.getListOrEmpty("pending_credits");
        for (int index = 0; index < credits.size(); index++) {
            pending += pendingQi(credits.getCompoundOrEmpty(index));
        }
        return stockQi(state, world, block, millis) + defaultReleased(saved).totalQi() + pending;
    }

    private static double pendingQi(CompoundTag credit) {
        // 放回队列每一项存的是 QiInventory 字节。
        try {
            return BodyProtobuf.fromInventory(BodyMessages.QiInventory.parseFrom(
                    credit.getByteArray("qi").orElseThrow())).totalQi();
        } catch (com.google.protobuf.InvalidProtocolBufferException invalid) {
            throw new IllegalStateException(invalid);
        }
    }

    private static double qi(DrawResult result) {
        // 只看实际取走的总元数。
        return BodyProtobuf.fromInventory(result.getDrawnQi()).totalQi();
    }

    private static QiInventory defaultReleased(CompoundTag saved) {
        // 默认释放账户只存在世界级字段里。
        try {
            return BodyProtobuf.fromInventory(BodyMessages.QiInventory.parseFrom(
                    saved.getByteArray("released_qi").orElseThrow()));
        } catch (com.google.protobuf.InvalidProtocolBufferException invalid) {
            throw new IllegalStateException(invalid);
        }
    }

    private static boolean close(double actual, double expected) {
        // 按比例分摊和速率余量会带来极小的相对误差。
        return Math.abs(actual - expected) <= Math.max(ABSOLUTE_TOLERANCE, Math.abs(expected) * RELATIVE_TOLERANCE);
    }
}
