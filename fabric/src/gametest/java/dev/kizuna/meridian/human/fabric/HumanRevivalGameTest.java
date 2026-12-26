package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.fabric.MeridianChannels;
import dev.kizuna.meridian.fabric.ProtobufChannel;
import dev.kizuna.meridian.human.server.HumanBirth;
import dev.kizuna.meridian.human.server.HumanRevival;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.DebugQi;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.DebugQiMode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.protocol.pb.PresentationMessages.BodyViewRequest;
import dev.kizuna.meridian.protocol.pb.PresentationMessages.BodyViewUpdate;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastEntry;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastOutcome;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastPhase;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastRequest;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueReference;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.game.ServerboundClientCommandPacket;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.level.Level;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

/** 真实玩家死亡、重生、健康投影和腿力恢复共用原来的权威身体。 */
public final class HumanRevivalGameTest {
    private static final long MILLIS_PER_TICK = 50;
    private static final int RECOVERY_TICKS = 80;
    private static final int TEST_TICK_LIMIT = 160;
    private static final float LETHAL_DAMAGE = 1000000;
    private static final float HEAL_AMOUNT = 1000;
    private static final double MINIMUM_HP_RATIO = 0.1;
    private static final double TOLERANCE = 0.00001;
    private static final double TEST_QI = 0.2;
    private static final long GAME_DAY_MILLIS = 24_000 * MILLIS_PER_TICK;
    /** 主世界约七十三分钟老一岁，两个小时早该过完最后一年。 */
    private static final long PAST_LAST_YEAR_MILLIS = 2 * 60 * 60 * 1000;

    @GameTest(maxTicks = TEST_TICK_LIMIT)
    public void deathRespawnRestoresHealthSpendsLifespanAndRecoversLegWork(GameTestHelper context) {
        // 学习先于死亡，重生必须保留目录进度和开脉，立刻起手只因疲劳被拒。
        var fixture = new HumanTechniqueTestPlayer(context);
        try {
            prepare(context, fixture);
            double beforeSpent = fixture.body().snapshot().vitality().spentLifespanSeconds();
            ServerPlayer revived = killAndRespawn(context, fixture);
            revived.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_AXE));
            verifyRevival(context, fixture, revived, beforeSpent);
            supplyQi(context, fixture);
            var exhausted = cast(revived);
            context.assertTrue(exhausted.getFailure() == TechniqueFailure.MODULE_UNAVAILABLE,
                    "全身疲劳没有拒绝腿力功法：" + exhausted);
            context.runAfterDelay(1, () -> verifyHealth(context, fixture, revived));
        } catch (Throwable failure) {
            fixture.close();
            throw failure;
        }
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void livingEntityReplacementAndDimensionTravelDoNotSpendLifespan(GameTestHelper context) {
        // 存活换实体与跨维度事件均使用正式 Fabric 回调，不应扣费或清掉真元。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            var before = fixture.body().snapshot();
            ServerPlayerEvents.AFTER_RESPAWN.invoker().afterRespawn(
                    fixture.player, fixture.player, true /* alive */);
            var destination = fixture.player.level().getServer().getLevel(Level.NETHER);
            fixture.player.teleportTo(destination, fixture.player.getX(), fixture.player.getY(),
                    fixture.player.getZ(), Set.of(), fixture.player.getYRot(), fixture.player.getXRot(),
                    true /* resetCamera */);
            context.assertTrue(fixture.player.level() == destination, "玩家没有实际换维度");
            var after = fixture.body().snapshot();
            context.assertTrue(before.vitality().spentLifespanSeconds() == after.vitality().spentLifespanSeconds(),
                    "存活换维度扣了寿元");
            context.assertTrue(before.totalQi() == after.totalQi(), "存活换维度清掉真元");
            context.assertTrue(!after.vitality().dead(), "存活换维度改变生死状态");
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void lastYearIsKeptThroughThreeDeathsADayAndAReload(GameTestHelper context) {
        // 开局十八岁、寿限八十：先真死真复活扣到只剩一年，再开「留住最后一年」连死三次。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            fixture.player.setGameMode(GameType.SURVIVAL);
            HumanPlayerBody body = fixture.body();
            body.keepLastYear(false);
            int years = (int) (HumanBirth.LIFESPAN_YEARS - HumanBirth.INITIAL_AGE_YEARS) - 1;
            for (int death = 0; death < years; death++) {
                hurtToDeath(context, fixture, fixture.player);
                body.revive(now(fixture.player));
            }
            double lastYear = body.snapshot().vitality().remainingSeconds();
            context.assertTrue(lastYear > 0 && lastYear <= HumanBirth.SECONDS_PER_YEAR,
                    "没有扣到只剩一年：" + lastYear);

            body.keepLastYear(true);
            ServerPlayer player = fixture.player;
            for (int death = 0; death < 3; death++) {
                player = killAndRespawn(context, fixture, player);
                context.assertTrue(!body.snapshot().vitality().dead(), "最后一年里复活后仍是死态");
            }
            List<String> overlays = fixture.connection.packets().stream()
                    .filter(ClientboundSystemChatPacket.class::isInstance)
                    .map(ClientboundSystemChatPacket.class::cast)
                    .filter(ClientboundSystemChatPacket::overlay)
                    .map(packet -> packet.content().toString())
                    .filter(text -> text.contains(HumanHints.REVIVAL_LITTLE_LEFT))
                    .toList();
            context.assertTrue(overlays.size() == 3, "没扣满一年时提示没有如实说：" + overlays);
            double kept = body.snapshot().vitality().remainingSeconds();
            context.assertTrue(Math.abs(kept - lastYear) < 1, "最后一年里复活还在扣寿元：" + (lastYear - kept));

            // 管理员的复活指令走同一个健康入口、报的是整年费用，也不能扣掉最后一年。
            hurtToDeath(context, fixture, player);
            var commanded = body.applyHealth(now(player), RequestEnvelope.newBuilder()
                    .setProtocolVersion(MeridianProtocol.VERSION)
                    .setRequestId(UUID.randomUUID().toString())
                    .setBodyCommand(BodyCommand.newBuilder()
                            .setBodyId(body.snapshot().id().value())
                            .setExpectedRevision(body.snapshot().revision())
                            .setReviveBody(HumanRevival.request("debug_test:revival")))
                    .build());
            context.assertTrue(commanded.hasCommandCommitted(), "复活指令未提交：" + commanded);
            kept = body.snapshot().vitality().remainingSeconds();
            context.assertTrue(Math.abs(kept - lastYear) < 1, "复活指令扣掉了最后一年：" + (lastYear - kept));

            // 存档重进：同一份存档各读一次，一具开着、一具关着。往后推一天，再推到早该寿尽的时候。
            var saved = fixture.state().save(new CompoundTag());
            HumanPlayerBody reloaded = HumanWorldState.read(saved).find(player.getUUID());
            HumanPlayerBody unguarded = HumanWorldState.read(saved).find(player.getUUID());
            reloaded.keepLastYear(true);
            unguarded.keepLastYear(false);
            long now = now(player);
            reloaded.resume(now);
            unguarded.resume(now);
            reloaded.settle(now + GAME_DAY_MILLIS);
            context.assertTrue(!reloaded.snapshot().vitality().dead(), "重进后过了一天，人死了");
            reloaded.settle(now + PAST_LAST_YEAR_MILLIS);
            unguarded.settle(now + PAST_LAST_YEAR_MILLIS);
            context.assertTrue(!reloaded.snapshot().vitality().dead(), "重进后没有停在最后一年");
            context.assertTrue(Math.abs(reloaded.snapshot().vitality().remainingSeconds() - kept) < 1,
                    "停在最后一年时年岁还在走");
            context.assertTrue(unguarded.snapshot().vitality().dead(), "关着时不该停住年岁，对照没有寿尽");
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void longIdleStopsAtTheLastYearInsteadOfSkippingPastIt(GameTestHelper context) {
        // 挂机的身体可能很久才结算一次，一大段时间也要停在最后一年，不能一步跨到寿尽。
        long start = now(context.getLevel().getServer().overworld().getGameTime());
        var body = HumanPlayerBody.born(UUID.randomUUID(), UUID.randomUUID().toString(), start);
        body.keepLastYear(true);
        double seconds = HumanBirth.LIFESPAN_YEARS * HumanBirth.SECONDS_PER_YEAR / HumanPlayerBody.AGING_RATE;
        body.settle(start + (long) (seconds * 1000));
        var vitality = body.snapshot().vitality();
        context.assertTrue(!vitality.dead(), "一大段时间直接跨过了最后一年");
        context.assertTrue(Math.abs(vitality.remainingSeconds() - HumanBirth.SECONDS_PER_YEAR)
                < HumanPlayerBody.AGING_RATE, "没有停在最后一年：" + vitality.remainingSeconds());
        context.succeed();
    }

    private static void prepare(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 真实功法的测试目录只降低资源门槛，腿槽、做功和效果仍来自发布目录。
        fixture.player.setGameMode(GameType.SURVIVAL);
        long now = now(fixture.player);
        context.assertTrue(fixture.body().completeOpening(now, "left_large_intestine_meridian")
                == FailureCode.FAILURE_CODE_UNSPECIFIED, "测试开脉失败");
        for (String volume : List.of("upper", "middle", "lower")) {
            TechniqueFabric.service().learn(fixture.player.getUUID(), HumanCombatTestCatalog.NAMESPACE + ":" + volume);
        }
    }

    static ServerPlayer killAndRespawn(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 夹具登录时的那个实体第一次死。
        return killAndRespawn(context, fixture, fixture.player);
    }

    static ServerPlayer killAndRespawn(GameTestHelper context, HumanTechniqueTestPlayer fixture,
                                       ServerPlayer player) {
        // 先让身体死，再走原版死亡和客户端重生指令。重生过的玩家传当前实体。
        hurtToDeath(context, fixture, player);
        player.hurtServer(player.level(), player.damageSources().genericKill(), LETHAL_DAMAGE);
        context.assertTrue(fixture.body().snapshot().vitality().dead(), "玩家死亡没有记录到身体");
        context.assertTrue(!player.isAlive(), "原版玩家未死亡");
        // 26.2 死亡后要等客户端重生流程才重新计加载期，直接调玩家管理器会让新玩家一直无敌。
        player.connection.handleClientCommand(
                new ServerboundClientCommandPacket(ServerboundClientCommandPacket.Action.PERFORM_RESPAWN));
        var revived = player.level().getServer().getPlayerList().getPlayer(player.getUUID());
        revived.setNoGravity(true /* noGravity */);
        return revived;
    }

    private static void hurtToDeath(GameTestHelper context, HumanTechniqueTestPlayer fixture, ServerPlayer player) {
        // 可信躯干大伤害通过人体蔓延耗尽所有部位。
        // 重生后的身体每 tick 都在恢复，先结算到现在再读版本，伤害命令才不会撞版本。
        fixture.body().settle(now(player));
        var hit = HealthTarget.newBuilder().setPartId("chest").build();
        var damage = DamageBody.newBuilder()
                .setSourceId("human_test:revival")
                .setDamageType("human_test:revival")
                .setKind(DamageKind.CUSTOM)
                .setHit(hit)
                .setDamageHp(LETHAL_DAMAGE)
                .build();
        var command = BodyCommand.newBuilder()
                .setBodyId(fixture.player.getStringUUID())
                .setExpectedRevision(fixture.body().snapshot().revision())
                .setDamageBody(damage)
                .build();
        var request = RequestEnvelope.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(UUID.randomUUID().toString())
                .setBodyCommand(command)
                .build();
        var result = fixture.body().applyHealth(now(player), request);
        context.assertTrue(result.hasCommandCommitted(), "致死伤害未提交：" + result);
        context.assertTrue(fixture.body().snapshot().vitality().dead(), "致死伤害后身体仍活着");
    }

    private static void verifyRevival(GameTestHelper context, HumanTechniqueTestPlayer fixture,
                                      ServerPlayer revived, double beforeSpent) {
        // 权威身体、网络展示和动作栏各自读取真实输出，避免用红心代替寿元账验证。
        var body = fixture.body().snapshot();
        context.assertTrue(!body.vitality().dead(), "重生后身体仍为死态");
        context.assertTrue(body.vitality().spentLifespanSeconds() == beforeSpent + HumanBirth.SECONDS_PER_YEAR,
                "重生没有且仅扣一年寿元");
        for (var part : body.partStates()) {
            double maximum = body.structure().parts().stream().filter(item -> item.id().equals(part.id()))
                    .findFirst().orElseThrow().maxHp();
            context.assertTrue(Math.abs(part.hp() - maximum * MINIMUM_HP_RATIO) < TOLERANCE,
                    "部位没有恢复到 10%：" + part.id());
        }
        var view = requestView(fixture, revived);
        context.assertTrue(!view.hasFailure(), "UI 身体订阅被拒：" + view);
        long hints = fixture.connection.packets().stream()
                .filter(ClientboundSystemChatPacket.class::isInstance)
                .map(ClientboundSystemChatPacket.class::cast)
                .filter(packet -> packet.overlay() && packet.content().getString().equals(HumanRevival.message()))
                .count();
        context.assertTrue(hints == 1, "重生动作栏提示没有且仅发送一次");
    }

    private static void supplyQi(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 死亡本来会清算真元；只补功法气费，使接下来的失败单独验证腿力不足。
        var qi = DebugQi.newBuilder()
                .setMode(DebugQiMode.INJECT_FOR_DIFFUSION)
                .setMeridianId("left_large_intestine_meridian")
                .setAmount(TEST_QI)
                .build();
        context.assertTrue(fixture.body().debugQi(now(fixture.player), qi)
                == FailureCode.FAILURE_CODE_UNSPECIFIED, "补测试气费失败");
    }

    private static void verifyHealth(GameTestHelper context, HumanTechniqueTestPlayer fixture,
                                     ServerPlayer revived) {
        // 重生血条由 Healing 同步；恢复 HP 后仍须等待原有疲劳曲线释放腿力。
        try {
            verifyBodyProjection(context, fixture);
            // 内存连接没有网络轮询，显式执行正式网络处理器通常调用的玩家 tick。
            revived.doTick();
            context.assertTrue(Math.abs(revived.getHealth() / revived.getMaxHealth() - MINIMUM_HP_RATIO)
                    < TOLERANCE, "重生红心没有同步为约 10%：" + revived.getHealth());
            revived.heal(HEAL_AMOUNT);
            float healed = revived.getHealth();
            context.assertTrue(healed > revived.getMaxHealth() * MINIMUM_HP_RATIO, "重生后不能治疗");
            context.runAfterDelay(RECOVERY_TICKS, () -> verifyRecovered(context, fixture, revived));
        } catch (Throwable failure) {
            fixture.close();
            throw failure;
        }
    }

    private static void verifyRecovered(GameTestHelper context, HumanTechniqueTestPlayer fixture,
                                        ServerPlayer revived) {
        // 等原版重生无敌期和肌肉疲劳一起自然推进，再验证普通伤害与腿力施放。
        try (fixture) {
            float beforeDamage = revived.getHealth();
            revived.invulnerableTime = 0;
            context.assertTrue(revived.hurtServer(revived.level(), revived.damageSources().generic(), 1), "重生后不能受伤");
            context.assertTrue(revived.getHealth() < beforeDamage, "重生伤害没有同步红心");
            var outcome = cast(revived);
            context.assertTrue(outcome.getPhase() == CastPhase.WARMUP,
                    "自然恢复后腿力功法仍被拒：" + outcome);
            context.succeed();
        }
    }

    private static void verifyBodyProjection(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 订阅回执只确认授权，下一次服务端 tick 才沿同一通道推送完整身体。
        double expected = fixture.body().snapshot().vitality().spentLifespanSeconds();
        boolean synchronizedLifespan = fixture.connection.packets().stream()
                .filter(ClientboundCustomPayloadPacket.class::isInstance)
                .map(ClientboundCustomPayloadPacket.class::cast)
                .filter(packet -> packet.payload().type().equals(MeridianChannels.BODY_VIEW.type()))
                .map(HumanRevivalGameTest::decodeView)
                .filter(BodyViewUpdate::hasBody)
                .anyMatch(update -> update.getBody().getVitality().getSpentLifespanSeconds() == expected);
        context.assertTrue(synchronizedLifespan, "UI 协议没有返回已扣寿元");
    }

    private static CastOutcome cast(ServerPlayer player) {
        // 两次使用独立施放 ID，首次拒绝不应留下施放或冷却占用。
        var technique = TechniqueReference.newBuilder()
                .setId(HumanCombatTestCatalog.NAMESPACE + ":ram")
                .setVersion(1)
                .build();
        var request = CastRequest.newBuilder()
                .setBodyId(player.getStringUUID())
                .setTechnique(technique)
                .setCastId(UUID.randomUUID().toString())
                .setEntry(CastEntry.AUTO)
                .build();
        return TechniqueFabric.service().cast(player.getUUID(), request);
    }

    private static BodyViewUpdate requestView(HumanTechniqueTestPlayer fixture, ServerPlayer player) {
        // 普通身体界面无需内观解锁，仍经正式网络入口返回权威快照。
        var request = BodyViewRequest.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(UUID.randomUUID().toString())
                .setBodyId(player.getStringUUID())
                .build();
        var payload = MeridianChannels.BODY_VIEW_REQUEST.payload(request.toByteArray());
        player.connection.handleCustomPayload(new ServerboundCustomPayloadPacket(payload));
        return fixture.connection.packets().stream()
                .filter(ClientboundCustomPayloadPacket.class::isInstance)
                .map(ClientboundCustomPayloadPacket.class::cast)
                .filter(packet -> packet.payload().type().equals(MeridianChannels.BODY_VIEW.type()))
                .map(HumanRevivalGameTest::decodeView)
                .filter(update -> update.getRequestId().equals(request.getRequestId()))
                .findFirst().orElseThrow();
    }

    private static BodyViewUpdate decodeView(ClientboundCustomPayloadPacket packet) {
        // 载荷只持有字节数组，重复解码不改变原包，同一连接的其他断言仍可读取其余同步结果。
        try {
            return BodyViewUpdate.parseFrom(((ProtobufChannel.Payload) packet.payload()).bytes());
        } catch (IOException failure) {
            throw new IllegalStateException(failure);
        }
    }

    private static long now(ServerPlayer player) {
        // 与 Human 生产调度使用相同的服务端世界时钟。
        return now(player.level().getServer().overworld().getGameTime());
    }

    private static long now(long gameTime) {
        return gameTime * MILLIS_PER_TICK;
    }
}
