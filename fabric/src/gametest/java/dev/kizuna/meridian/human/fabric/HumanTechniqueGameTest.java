package dev.kizuna.meridian.human.fabric;

import com.google.protobuf.Any;
import com.google.protobuf.StringValue;
import dev.kizuna.meridian.fabric.MeridianChannels;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.ActivityMessages.BodyActivity;
import dev.kizuna.meridian.protocol.pb.BodyMessages.QiInventory;
import dev.kizuna.meridian.protocol.pb.BreathingMessages.*;
import dev.kizuna.meridian.protocol.pb.GatheringMessages.GatheringRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthMessages.ConfirmBodyDeath;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastOutcome;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastPhase;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastRequest;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HorizontalDirection;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Impulse;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ImpulseDirection;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LastCast;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.PresentationAction;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.PresentationIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueHostRequest;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueHostResponse;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueProgress;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueReference;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.server.TechniqueHostEntrypoint;
import dev.kizuna.meridian.technique.server.TechniqueProtocol;
import dev.kizuna.meridian.technique.server.TechniqueState;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.protocol.Packet;
import net.minecraft.network.protocol.common.ClientboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.protocol.game.ClientGamePacketListener;
import net.minecraft.server.level.ServerEntity;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.phys.Vec3;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

/** 真实玩家宿主的协议、施放、世界效果、归位及断线整体回归。 */
public final class HumanTechniqueGameTest {
    private static final long MILLIS_PER_TICK = 50;
    private static final long RELEASE_WINDOW_MILLIS = 30_000;
    private static final int FINISH_TICKS = 10;
    private static final double EPSILON = 1e-7;
    private static final double EXPECTED_SPEED_PER_TICK = 0.5;
    private static final double DIAGONAL_COMPONENT = Math.sqrt(0.5);
    private static final Vec3 TEST_AREA_STAND = new Vec3(1.5, 1, 1.5);
    private static final Vec3 TARGET_OFFSET = new Vec3(0, 1, 1);
    private static final String OPEN_MERIDIAN = "left_large_intestine_meridian";

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void legacyBodyLoadsMigratesAndCastsWithHandAndFootBindings(GameTestHelper context) {
        // 启动前准备的真实旧文件由正式宿主加载；登录、命令学习和施放不替换任何服务。
        try (var fixture = new HumanTechniqueTestPlayer(context, HumanLegacyBodyTestBootstrap.PLAYER_ID)) {
            var body = fixture.body();
            context.assertTrue(HumanModuleTagMigration.missingTags(body.snapshot()).getModulesCount() == 0,
                    "旧身体仍然缺少人体标签");
            context.assertTrue(body.snapshot().revision() > HumanLegacyBodyTestBootstrap.legacyBody.revision(),
                    "加载旧身体未经过标签补齐命令");
            var persisted = HumanWorldState.read(fixture.state().save(new CompoundTag()));
            context.assertTrue(persisted.find(fixture.player.getUUID()).snapshot().equals(body.snapshot()),
                    "标签迁移未持久保存或重载重复增加版本");
            context.assertTrue(body.completeOpening(now(fixture), OPEN_MERIDIAN)
                    == FailureCode.FAILURE_CODE_UNSPECIFIED, "迁移后开脉失败");
            learn(context, fixture);
            var outcome = cast(fixture, "legacy_tags");
            context.assertTrue(outcome.getPhase() == CastPhase.WARMUP, "迁移后手足经绑定施放失败：" + outcome);
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void claimsOnlyOnlinePlayersAndSettlesClock(GameTestHelper context) {
        // 真实入口只认领完成登录的在线玩家，其他实体和离线 UUID 均明确未认领。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            var player = fixture.player;
            var inspected = exchange(inspect(player.getUUID()));
            context.assertTrue(inspected.hasBody(), "在线玩家没有被认领");
            context.assertTrue(inspected.getBody().getId().equals(player.getStringUUID()), "身体身份错误");
            var body = BodyProtobuf.fromMessage(inspected.getBody());
            context.assertTrue(body.settledAt().elapsedMillis() == now(fixture), "inspect 没有结清到主世界时钟");
            context.assertTrue(exchange(inspect(UUID.randomUUID())).getUnbound(), "离线 UUID 被认领");
            var villager = context.spawn(EntityTypes.VILLAGER, 0, 1, 0);
            context.assertTrue(exchange(inspect(villager.getUUID())).getUnbound(), "非玩家实体被认领");
            var denied = CompletableFuture.supplyAsync(() -> exchange(inspect(player.getUUID()))).join();
            context.assertTrue(denied.getFailure().getCode() == FailureCode.ACCESS_DENIED, "跨线程调用未拒绝");
            fixture.close();
            context.assertTrue(exchange(inspect(player.getUUID())).getUnbound(), "断线玩家仍被认领");
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void activityPreservesRevisionFailureAndDurableReplay(GameTestHelper context) {
        // 同一活动走 Framework 的持久回执，过期版本与不同内容不能覆盖权威状态。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            exchange(inspect(fixture.player.getUUID()));
            var activity = BodyActivity.newBuilder()
                    .putProgress("human_test:probe", Any.pack(StringValue.of("first")))
                    .build();
            var request = base(fixture.player.getUUID(), "human_test_activity")
                    .setExpectedRevision(fixture.body().snapshot().revision())
                    .setActivity(activity)
                    .build();
            var stale = request.toBuilder().setRequestId("human_test_stale").setExpectedRevision(0).build();
            context.assertTrue(exchange(stale).getFailure().getCode() == FailureCode.REVISION_CONFLICT,
                    "expected_revision 冲突未保留原码");
            var accepted = exchange(request);
            context.assertTrue(accepted.hasActivity(), "正式活动未提交：" + accepted);
            context.assertTrue(exchange(request).equals(accepted), "活动重放产生新提交");
            var restored = HumanWorldState.read(fixture.state().save(new CompoundTag()));
            var replay = restored.find(fixture.player.getUUID()).applyTechnique(now(fixture), request);
            context.assertTrue(replay.getCommandCommitted().getRevision() == accepted.getActivity().getRevision(),
                    "存档恢复丢失功法调用身份下的活动回执");
            var changed = activity.toBuilder()
                    .putProgress("human_test:probe", Any.pack(StringValue.of("changed")))
                    .build();
            context.assertTrue(exchange(request.toBuilder().setActivity(changed).build()).getFailure().getCode()
                    == FailureCode.REQUEST_ID_CONFLICT, "不同内容复用 ID 没有冲突");
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void impulseConvertsSpeedSynchronizesAndDeduplicates(GameTestHelper context) {
        // 服务端速度、同步标记、实际本人和观察者速度包必须沿原版跟踪器一致生效。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            var request = impulse(fixture.player.getUUID(), "human_test_impulse", ImpulseDirection.INPUT);
            context.assertTrue(exchange(request).getEffectAccepted(), "冲量未受理");
            assertVelocity(context, fixture, new Vec3(EXPECTED_SPEED_PER_TICK, 0, 0));
            context.assertTrue(fixture.player.hurtMarked, "未标记客户端同步");
            var observers = new ObserverSynchronizer(fixture.player);
            var tracker = new ServerEntity(context.getLevel(), fixture.player, 1,
                    false /* alwaysUpdateVelocity */, observers);
            tracker.sendChanges();
            context.assertTrue(observers.packets.stream().anyMatch(HumanTechniqueGameTest::hasExpectedPacketVelocity),
                    "旁观者未收到速度包");
            context.assertTrue(fixture.connection.packets().stream()
                    .anyMatch(HumanTechniqueGameTest::hasExpectedPacketVelocity), "玩家本人未收到正确速度包");
            context.assertTrue(!fixture.player.hurtMarked, "跟踪器未消费同步标记");
            fixture.player.setDeltaMovement(Vec3.ZERO);
            context.assertTrue(exchange(request).getEffectAccepted(), "同效果重放未确认");
            assertVelocity(context, fixture, Vec3.ZERO);
            var changed = impulse(fixture.player.getUUID(), request.getRequestId(), ImpulseDirection.UP);
            context.assertTrue(exchange(changed).getFailure().getCode() == FailureCode.REQUEST_ID_CONFLICT,
                    "效果 ID 内容冲突未拒绝");
            verifyDirections(context, fixture);
            var effect = unknownVisual();
            context.assertTrue(exchange(base(fixture.player.getUUID(), "human_test_visual")
                    .setEffect(effect).build()).getEffectAccepted(), "未知表现不应失败");
        }
        context.succeed();
    }

    private static EffectIntent unknownVisual() {
        // 未识别的表现仍是合法意图，宿主应接受而不调用动画系统。
        var visual = PresentationIntent.newBuilder()
                .setId("human_test:unknown_visual")
                .setAction(PresentationAction.PLAY_ONCE)
                .build();
        return EffectIntent.newBuilder().setCastId("visual").setPresentation(visual).build();
    }

    private static boolean hasExpectedPacketVelocity(Packet<?> packet) {
        // 对真实速度包校验三个分量，不能只凭包类型判定同步正确；26.2 的量化移到了编码器，包内保存原速度。
        return packet instanceof ClientboundSetEntityMotionPacket velocity
                && velocity.movement().equals(new Vec3(EXPECTED_SPEED_PER_TICK, 0, 0));
    }

    /** 代替区块跟踪表的观察者通道；本人通道与原版跟踪表一样转交玩家自己的连接。 */
    private static final class ObserverSynchronizer implements ServerEntity.Synchronizer {
        private final ServerPlayer self;
        private final List<Packet<?>> packets = new ArrayList<>();

        ObserverSynchronizer(ServerPlayer self) {
            // 只记录发给旁观者的包，本人包仍走正式连接。
            this.self = self;
        }

        @Override
        public void sendToTrackingPlayers(Packet<? super ClientGamePacketListener> packet) {
            // 记为旁观者收到的包。
            packets.add(packet);
        }

        @Override
        public void sendToTrackingPlayersAndSelf(Packet<? super ClientGamePacketListener> packet) {
            // 与原版跟踪表相同，先发旁观者再发本人连接。
            sendToTrackingPlayers(packet);
            self.connection.send(packet);
        }

        @Override
        public void sendToTrackingPlayersFiltered(Packet<? super ClientGamePacketListener> packet,
                                                  Predicate<ServerPlayer> predicate) {
            // 测试里没有真实旁观者，过滤发送同样只记录。
            packets.add(packet);
        }
    }

    private static void verifyDirections(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 朝向、垂直、极大输入及同世界目标都采用归一化方向，正交分量不会互相覆盖。
        fixture.player.setYRot(0);
        exchange(impulse(fixture.player.getUUID(), "human_test_forward", ImpulseDirection.FORWARD));
        assertVelocity(context, fixture, new Vec3(0, 0, EXPECTED_SPEED_PER_TICK));
        exchange(impulse(fixture.player.getUUID(), "human_test_up", ImpulseDirection.UP));
        assertVelocity(context, fixture, new Vec3(0, EXPECTED_SPEED_PER_TICK, EXPECTED_SPEED_PER_TICK));
        var request = impulse(fixture.player.getUUID(), "human_test_large_input", ImpulseDirection.INPUT);
        var diagonal = HorizontalDirection.newBuilder().setX(Double.MAX_VALUE).setZ(Double.MAX_VALUE).build();
        var diagonalEffect = request.getEffect().toBuilder().setDirection(diagonal).build();
        exchange(request.toBuilder().setEffect(diagonalEffect).build());
        double component = EXPECTED_SPEED_PER_TICK * DIAGONAL_COMPONENT;
        assertVelocity(context, fixture, new Vec3(component, EXPECTED_SPEED_PER_TICK, component));
        var target = context.spawn(EntityTypes.VILLAGER, 0, 1, 0);
        Vec3 position = context.absoluteVec(TEST_AREA_STAND);
        fixture.player.snapTo(position.x, position.y, position.z, fixture.player.getYRot(), fixture.player.getXRot());
        target.setPos(position.add(TARGET_OFFSET));
        var toward = impulse(fixture.player.getUUID(), "human_test_target", ImpulseDirection.TOWARD_TARGET);
        var towardEffect = toward.getEffect().toBuilder().setTargetId(target.getStringUUID()).build();
        context.assertTrue(exchange(toward.toBuilder().setEffect(towardEffect).build()).getEffectAccepted(),
                "同世界目标未定位");
        assertVelocity(context, fixture, new Vec3(0, EXPECTED_SPEED_PER_TICK, EXPECTED_SPEED_PER_TICK));
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void commandLearnCastFinishAndReleasedQiReturnsOnce(GameTestHelper context) throws Exception {
        // 管理命令、真实服务 tick、身体投影和默认释放账户贯穿一次完整施放。
        var fixture = prepared(context);
        var body = fixture.body();
        double before = body.snapshot().totalQi();
        double releasedBefore = released(fixture.state().save(new CompoundTag()));
        var outcome = cast(fixture, "complete");
        context.assertTrue(outcome.getFailure() == TechniqueFailure.TECHNIQUE_FAILURE_UNSPECIFIED,
                "起手失败：" + outcome);
        double paid = before - body.snapshot().totalQi();
        context.assertTrue(Math.abs(paid - HumanTechniqueTestCatalog.COST_QI) < EPSILON, "起手费用不符");
        var saved = fixture.state().save(new CompoundTag());
        context.assertTrue(Math.abs(released(saved) - releasedBefore - paid) < EPSILON, "释放未进入默认账户");
        verifyReleasedReturn(context, fixture, saved);
        fixture.connection.packets().clear();
        context.runAfterDelay(FINISH_TICKS, () -> {
            try (fixture) {
                var progress = TechniqueState.read(body.snapshot());
                context.assertTrue(!progress.hasActiveCast(), "真实 tick 未完成收势");
                context.assertTrue(body.snapshot().actions().isEmpty(), "收势后遗留动作");
                context.assertTrue(progress.getKnownCount() == 1 && progress.getCooldownsCount() == 1,
                        "收势丢失学会记录或冷却");
                context.assertTrue(fixture.connection.packets().stream().anyMatch(HumanTechniqueGameTest::isBodyView),
                        "成功后未按原规则推送身体视图");
                context.succeed();
            }
        });
    }

    private static void verifyReleasedReturn(GameTestHelper context, HumanTechniqueTestPlayer fixture,
                                             CompoundTag saved) {
        // 独立恢复同一快照后推进供给窗，不能让在线世界的时钟倒退或提前归位。
        var restored = HumanWorldState.read(saved);
        var player = fixture.player;
        var position = player.blockPosition();
        var original = restored.query(player.level(), position.getX(), position.getZ(), now(fixture));
        double released = pendingForSource(saved, original.getSourceId());
        double originalQi = BodyProtobuf.fromInventory(original.getInventory()).totalQi();
        long boundary = now(fixture) + RELEASE_WINDOW_MILLIS;
        restored.renewEnvironment(boundary);
        double regionQi = BodyProtobuf.fromInventory(restored.query(player.level(),
                position.getX(), position.getZ(), boundary).getInventory()).totalQi();
        context.assertTrue(Math.abs(regionQi - originalQi - released) < EPSILON, "施放释放归位不守恒");
        var reloaded = HumanWorldState.read(restored.save(new CompoundTag()));
        CompoundTag returned = reloaded.save(new CompoundTag());
        // 共享账户还可能包含其他区域的待归位项，只核对目标区域已扣转并持久删除队列。
        context.assertTrue(pendingForSource(returned, original.getSourceId()) == 0, "目标区域归位队列未清除");
        context.assertTrue(released(returned) <= released(saved) - released + EPSILON, "归位未扣默认账户");
        long nextBoundary = boundary + RELEASE_WINDOW_MILLIS;
        reloaded.renewEnvironment(nextBoundary);
        double afterReload = BodyProtobuf.fromInventory(reloaded.query(player.level(),
                position.getX(), position.getZ(), nextBoundary).getInventory()).totalQi();
        context.assertTrue(Math.abs(afterReload - regionQi) < EPSILON, "重载重复归位");
    }

    private static double pendingForSource(CompoundTag saved, String sourceId) {
        // 并行 GameTest 共享世界；只比较目标区域的待归位项，避免混入其他玩家的区域。
        double total = 0;
        var pending = saved.getListOrEmpty("pending_credits");
        for (int index = 0; index < pending.size(); index++) {
            var entry = pending.getCompoundOrEmpty(index);
            boolean source = entry.getStringOr("source_id", "").equals(sourceId);
            if (source && entry.getStringOr("kind", "").equals("default")) {
                total += inventoryQi(entry.getByteArray("qi").orElseThrow());
            }
        }
        return total;
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void disconnectCancelsBeforeUnbindWithoutRefund(GameTestHelper context) {
        // 真实断线事件必须在身体访问撤销前清除施放，保留冷却和已经扣除的费用。
        try (var fixture = prepared(context)) {
            context.assertTrue(cast(fixture, "disconnect").getPhase() == CastPhase.WARMUP, "没有开始施放");
            var body = fixture.body();
            double paidBalance = body.snapshot().totalQi();
            var paid = TechniqueState.read(body.snapshot());
            fixture.close();
            var progress = TechniqueState.read(body.snapshot());
            context.assertTrue(!progress.hasActiveCast() && body.snapshot().actions().isEmpty(), "断线未取消");
            context.assertTrue(Math.abs(body.snapshot().totalQi() - paidBalance) < EPSILON, "断线错误退费");
            assertStoppedProgress(context, body, paid);
            var restored = HumanWorldState.read(fixture.state().save(new CompoundTag()));
            context.assertTrue(!TechniqueState.read(restored.find(fixture.player.getUUID()).snapshot())
                    .hasActiveCast(), "保存重载恢复了已取消施放");
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void abandonedSavedCastCancelsBeforeReclaimWithoutEffects(GameTestHelper context) {
        // 异常退出没有断线回调；重新认领前必须清理保存中的施放且不能补发冲量。
        try (var fixture = prepared(context)) {
            context.assertTrue(cast(fixture, "abandoned").getPhase() == CastPhase.WARMUP, "没有开始施放");
            var body = fixture.body();
            double balance = body.snapshot().totalQi();
            var saved = fixture.state().save(new CompoundTag());
            var restored = HumanWorldState.read(saved).find(fixture.player.getUUID());
            context.assertTrue(TechniqueState.read(restored.snapshot()).hasActiveCast(), "存档未保存当前施放");
            var paid = TechniqueState.read(restored.snapshot());
            TechniqueFabric.service().recoverOnLoad(fixture.player.getUUID(),
                    HumanTechniqueHost.recovery(fixture.player, restored));
            context.assertTrue(!TechniqueState.read(restored.snapshot()).hasActiveCast(),
                    "真实读档身体未清除残留施放");
            context.assertTrue(restored.snapshot().actions().isEmpty(), "读档恢复遗留动作");
            HumanTechniqueHost.disconnect(fixture.player.getUUID());
            context.assertTrue(exchange(inspect(fixture.player.getUUID())).getUnbound(), "恢复前仍被认领");
            fixture.player.setDeltaMovement(Vec3.ZERO);
            HumanTechniqueHost.reconnect(fixture.player);
            context.assertTrue(exchange(inspect(fixture.player.getUUID())).hasBody(), "恢复后未重新认领");
            var progress = TechniqueState.read(body.snapshot());
            context.assertTrue(!progress.hasActiveCast() && body.snapshot().actions().isEmpty(), "残留施放未取消");
            assertStoppedProgress(context, body, paid);
            context.assertTrue(Math.abs(body.snapshot().totalQi() - balance) < EPSILON, "恢复取消错误退费");
            assertVelocity(context, fixture, Vec3.ZERO);
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void nativeDeathCancelsBeforeBodyDeath(GameTestHelper context) {
        // 原版死亡前先取消存活身体的施放，随后死亡确认不会留下 active_cast。
        try (var fixture = prepared(context)) {
            context.assertTrue(cast(fixture, "native_death").getPhase() == CastPhase.WARMUP, "没有开始施放");
            var paid = TechniqueState.read(fixture.body().snapshot());
            fixture.player.die(fixture.player.damageSources().genericKill());
            context.assertTrue(!TechniqueState.read(fixture.body().snapshot()).hasActiveCast(), "原版死亡遗留施放");
            context.assertTrue(fixture.body().snapshot().actions().isEmpty(), "死亡遗留动作占用");
            assertStoppedProgress(context, fixture.body(), paid);
            context.assertTrue(TechniqueFabric.service().cancelOnUnload(fixture.player.getUUID()).isEmpty(),
                    "死亡后仍保留会话");
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void healthDeathClearsCastWithoutRewritingDamageRevision(GameTestHelper context) {
        // 健康命令先按原版本致死，再用可信进度清理；不能为了取消而改写伤害版本。
        try (var fixture = prepared(context)) {
            context.assertTrue(cast(fixture, "health_death").getPhase() == CastPhase.WARMUP, "没有开始施放");
            var paid = TechniqueState.read(fixture.body().snapshot());
            RequestEnvelope death = death(fixture.body());
            var request = HealthHostRequest.newBuilder()
                    .setProtocolVersion(MeridianProtocol.VERSION)
                    .setRequestId(death.getRequestId())
                    .setSubjectId(fixture.player.getStringUUID())
                    .setEffect(death)
                    .build();
            byte[] payload = HealthHostProtobuf.encodeRequest(request);
            var host = new HumanHealthHost();
            var response = HealthHostProtobuf.decodeResponse(host.exchange(payload));
            context.assertTrue(response.hasBody() && response.hasHealth(), "致死健康命令失败：" + response);
            context.assertTrue(fixture.body().snapshot().vitality().dead(), "健康命令未确认死亡");
            assertStoppedProgress(context, fixture.body(), paid);
            var recovered = fixture.body().snapshot();
            var replay = HealthHostProtobuf.decodeResponse(host.exchange(payload));
            context.assertTrue(replay.hasBody() && replay.getHealth().equals(response.getHealth()),
                    "致死请求重试丢失固定回执");
            context.assertTrue(recovered.equals(fixture.body().snapshot()), "致死重试重复清理或扣费");
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void deadSavedResidualLoadsAndReconnectsWithoutPausing(GameTestHelper context) {
        // 保存真实的死体残留，读档和在线重新认领均使用服务统一入口，不把 BODY_DEAD 当恢复失败。
        try (var fixture = prepared(context)) {
            context.assertTrue(cast(fixture, "dead_saved").getPhase() == CastPhase.WARMUP, "没有开始施放");
            var body = fixture.body();
            var paid = TechniqueState.read(body.snapshot());
            context.assertTrue(body.applyHealth(now(fixture), death(body)).hasCommandCommitted(), "未生成死亡旧档");
            context.assertTrue(TechniqueState.read(body.snapshot()).hasActiveCast(), "没有形成残留施放");
            var restoredState = HumanWorldState.read(fixture.state().save(new CompoundTag()));
            var restored = restoredState.join(fixture.player, now(fixture));
            TechniqueFabric.service().recoverOnLoad(fixture.player.getUUID(),
                    HumanTechniqueHost.recovery(fixture.player, restored));
            assertStoppedProgress(context, restored, paid);
            var reloaded = HumanWorldState.read(restoredState.save(new CompoundTag()));
            context.assertTrue(!TechniqueState.read(reloaded.find(fixture.player.getUUID()).snapshot())
                    .hasActiveCast(), "恢复结果没有保存");
            HumanTechniqueHost.disconnect(fixture.player.getUUID());
            HumanTechniqueHost.reconnect(fixture.player);
            context.assertTrue(exchange(inspect(fixture.player.getUUID())).hasBody(), "死体恢复后身体被暂停");
            assertStoppedProgress(context, body, paid);
            context.assertTrue(fixture.player.connection.isAcceptingMessages(), "残留施放导致断线");
            context.assertTrue(cast(fixture, "after_death").getFailure() != TechniqueFailure.ALREADY_CASTING,
                    "死亡后施放仍被旧 active_cast 卡住");
        }
        context.succeed();
    }

    private static RequestEnvelope death(HumanPlayerBody body) {
        // 通过正式死亡命令生成 Framework 清动作但保留进度的状态。
        var effect = ConfirmBodyDeath.newBuilder().setSourceId("human_test:death").build();
        var command = BodyCommand.newBuilder()
                .setBodyId(body.snapshot().id().value())
                .setExpectedRevision(body.snapshot().revision())
                .setConfirmBodyDeath(effect)
                .build();
        return RequestEnvelope.newBuilder()
                .setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId("human_test_death_" + UUID.randomUUID())
                .setBodyCommand(command)
                .build();
    }

    private static void assertStoppedProgress(GameTestHelper context, HumanPlayerBody body, TechniqueProgress paid) {
        // 取消或死亡恢复保留知识和曲线，按实际终止时刻计算冷却并记录取消历史。
        var snapshot = body.snapshot();
        var active = paid.getActiveCast();
        var request = active.getRequest();
        var history = LastCast.newBuilder()
                .setTechnique(request.getTechnique())
                .setCastId(request.getCastId())
                .setActiveEndMillis(active.getActiveEndMillis())
                .setRecoveryEndMillis(active.getRecoveryEndMillis())
                .setEnding(CastPhase.CANCELLED);
        if (active.hasPractice()) {
            // 没有战果的施放原样留下起手锁定的练招记录，迟到的闪避据此对照。
            history.setPractice(active.getPractice());
        }
        long cooldownStart = Math.min(snapshot.settledAt().elapsedMillis(), active.getRecoveryEndMillis());
        long cooldownEnd = cooldownStart + HumanTechniqueTestCatalog.COOLDOWN_MILLIS;
        var expected = paid.toBuilder()
                .clearActiveCast()
                .setLastCast(history)
                .putCooldowns(request.getTechnique().getId(), cooldownEnd)
                .build();
        context.assertTrue(TechniqueState.read(snapshot).equals(expected), "取消进度或冷却事实不一致");
        context.assertTrue(snapshot.actions().isEmpty(), "清理后仍有动作占用");
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void breathingAndCastShareTissueUntilTheirOwnStop(GameTestHelper context) {
        // Framework 按实例保留组织占用；功法收势只能停止自己的实例。
        var fixture = prepared(context);
        var body = fixture.body();
        body.writeProgress(body.progress().toBuilder()
                .setQiNotesRead(true)
                .setGatheringScrollRead(true)
                .build());
        context.assertTrue(!breath(fixture, 1, BreathAction.BEGIN_BREATHING).hasFailure(), "吐纳未开始");
        context.assertTrue(!breath(fixture, 2, BreathAction.INHALE).hasFailure(), "吸气未开始");
        var breathingIds = body.snapshot().actions().stream().map(action -> action.instanceId()).toList();
        context.assertTrue(!breathingIds.isEmpty(), "吐纳未建立真实组织占用");
        context.assertTrue(cast(fixture, "shared_tissue").getPhase() == CastPhase.WARMUP, "共享组织施放被拒绝");
        context.assertTrue(body.snapshot().actions().size() > breathingIds.size(), "功法未建立自己的占用");
        context.runAfterDelay(FINISH_TICKS, () -> {
            try (fixture) {
                context.assertTrue(!TechniqueState.read(body.snapshot()).hasActiveCast(), "功法未完成");
                var retained = body.snapshot().actions().stream().map(action -> action.instanceId()).toList();
                context.assertTrue(retained.containsAll(breathingIds), "收势释放了吐纳的占用");
                context.succeed();
            }
        });
    }

    private static dev.kizuna.meridian.protocol.pb.GatheringMessages.GatheringResponse breath(
            HumanTechniqueTestPlayer fixture, long sequence, BreathAction action) {
        // 输入按正式吐纳会话递增，瞄准只决定气流方向而不指定结果。
        var control = BreathControl.newBuilder().setAction(action).setSequence(sequence).build();
        var request = GatheringRequest.newBuilder()
                .setProtocolVersion(1)
                .setRequestId("human_test_breath_" + sequence)
                .setBodyId(fixture.player.getStringUUID())
                .setBreath(control)
                .build();
        return fixture.body().gather(now(fixture), request);
    }

    private static HumanTechniqueTestPlayer prepared(GameTestHelper context) {
        // 只通过可信开脉入口与正式学习命令准备，费用从出生实际库存扣除。
        var fixture = new HumanTechniqueTestPlayer(context);
        context.assertTrue(fixture.body().completeOpening(now(fixture), OPEN_MERIDIAN)
                == FailureCode.FAILURE_CODE_UNSPECIFIED, "可信开脉失败");
        learn(context, fixture);
        return fixture;
    }

    private static void learn(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 旧身体与新身体都通过同一公开命令写入可信学习记录。
        var server = fixture.player.level().getServer();
        int learned = HumanTestCommands.run(server.createCommandSourceStack(),
                "meridian technique learn " + fixture.player.getStringUUID() + " "
                        + HumanTechniqueTestCatalog.TECHNIQUE_ID);
        var known = TechniqueFabric.service().known(fixture.player.getUUID());
        long learnedCount = known.stream()
                .filter(entry -> entry.technique().getId().equals(HumanTechniqueTestCatalog.TECHNIQUE_ID))
                .count();
        context.assertTrue(learned == 1 && learnedCount == 1,
                "学会命令未写入可信知识");
    }

    private static CastOutcome cast(HumanTechniqueTestPlayer fixture, String castId) {
        // 施放请求只引用目录版本和输入，不携带费用与效果数值。
        return TechniqueFabric.service().cast(fixture.player.getUUID(), castRequest(fixture, castId));
    }

    private static CastRequest castRequest(HumanTechniqueTestPlayer fixture, String castId) {
        // 所有玩家夹具都使用同一正式施放请求，迁移不改变绑定规则。
        var reference = TechniqueReference.newBuilder()
                .setId(HumanTechniqueTestCatalog.TECHNIQUE_ID)
                .setVersion(1)
                .build();
        var direction = HorizontalDirection.newBuilder().setX(1).build();
        return CastRequest.newBuilder()
                .setBodyId(fixture.player.getStringUUID())
                .setTechnique(reference)
                .setCastId(castId)
                .setDirection(direction)
                .build();
    }

    private static TechniqueHostRequest impulse(UUID playerId, String requestId, ImpulseDirection direction) {
        // 固定测试剂量为每秒十米，所有分支共享同一有单位的效果构造。
        var speed = HumanTechniqueTestCatalog.quantity(HumanTechniqueTestCatalog.SPEED_METERS_PER_SECOND,
                Unit.METERS_PER_SECOND);
        var impulse = Impulse.newBuilder().setDirection(direction).setSpeed(speed).build();
        var input = HorizontalDirection.newBuilder().setX(1).build();
        var effect = EffectIntent.newBuilder()
                .setCastId("impulse")
                .setDirection(input)
                .setImpulse(impulse)
                .build();
        return base(playerId, requestId).setEffect(effect).build();
    }

    private static TechniqueHostRequest inspect(UUID playerId) {
        // 探测也经过正式 Protobuf 编解码与 entrypoint。
        return base(playerId, "human_test_inspect").setInspect(true).build();
    }

    private static TechniqueHostRequest.Builder base(UUID playerId, String requestId) {
        // 身份只来自测试玩家实体，宿主仍须独立检查在线列表。
        return TechniqueHostRequest.newBuilder().setEntityUuid(playerId.toString()).setRequestId(requestId);
    }

    private static TechniqueHostResponse exchange(TechniqueHostRequest request) {
        // 从加载器取得正式宿主入口，不用测试宿主覆盖生产接线。
        var host = FabricLoader.getInstance().getEntrypoints(TechniqueHostEntrypoint.ENTRYPOINT_ID,
                TechniqueHostEntrypoint.class).stream().filter(HumanTechniqueHost.class::isInstance)
                .findFirst().orElseThrow();
        return TechniqueProtocol.decodeHostResponse(host.exchange(TechniqueProtocol.encodeHost(request)));
    }

    private static void assertVelocity(GameTestHelper context, HumanTechniqueTestPlayer fixture, Vec3 expected) {
        // 比较真实实体速度，允许方向归一化产生的浮点舍入。
        context.assertTrue(fixture.player.getDeltaMovement().distanceTo(expected) < EPSILON,
                "速度换算错误：" + fixture.player.getDeltaMovement() + "，期望 " + expected);
    }

    private static long now(HumanTechniqueTestPlayer fixture) {
        // 与 Human 的主世界累计 tick 时钟完全相同。
        return fixture.player.level().getServer().overworld().getGameTime() * MILLIS_PER_TICK;
    }

    private static double released(CompoundTag saved) {
        // 读取实际 Store 的序列化默认账户，不用独立测试余额替代。
        return inventoryQi(saved.getByteArray("released_qi").orElseThrow());
    }

    private static double inventoryQi(byte[] payload) {
        // 库存只由 Framework 生成消息解析，损坏数据必须使回归失败。
        try {
            return BodyProtobuf.fromInventory(QiInventory.parseFrom(payload)).totalQi();
        } catch (com.google.protobuf.InvalidProtocolBufferException invalid) {
            throw new IllegalStateException(invalid);
        }
    }

    private static boolean isBodyView(Packet<?> packet) {
        // 身体视图沿既有通道推送，功法宿主无需增设第二个状态频道。
        return packet instanceof ClientboundCustomPayloadPacket custom
                && custom.payload().type().equals(MeridianChannels.BODY_VIEW.type());
    }
}
