package dev.kizuna.meridian.human.fabric;

import com.google.protobuf.InvalidProtocolBufferException;
import dev.kizuna.meridian.fabric.MeridianChannels;
import dev.kizuna.meridian.human.protocol.pb.ControlMessages.ControlCommand;
import dev.kizuna.meridian.human.protocol.pb.ControlMessages.ControlReply;
import dev.kizuna.meridian.human.protocol.pb.ControlMessages.ControlSession;
import dev.kizuna.meridian.human.server.PlayerControlHost;
import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.DamageKind;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueHostRequest;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueHostResponse;
import dev.kizuna.meridian.technique.server.TechniqueProtocol;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.fabric.impl.networking.RegistrationPayload;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.protocol.game.ClientboundSystemChatPacket;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundPlayerLoadedPacket;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import java.lang.reflect.Field;
import java.util.List;
import java.util.UUID;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

/** 损毁下肢只拒绝运动动作，宿主真正暂停时可以重连恢复同一身体。 */
public final class HumanMovementRecoveryGameTest {
    private static final String LOWER_LEG = "left_lower_leg";
    private static final double LOWER_LEG_HP = 18;
    private static final long MILLIS_PER_TICK = 50;
    private static final long PAUSE_OBSERVATION_TICKS = 3;
    private static final long LOGIN_SETTLE_TICKS = 2;
    private static final long CONTROL_TICKS = 100;
    private static final long CATCH_UP_TICKS = 3;
    private static final double SELF_STEP_BLOCKS = 3;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void destroyedLegRejectsWalkingAndSprintingWithoutPausingBody(GameTestHelper context) {
        // 生存玩家部位归零后直接走试玩失败的 observe 路径，健康与功法宿主仍须可用。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            fixture.player.setGameMode(GameType.SURVIVAL);
            var hit = HealthTarget.newBuilder().setPartId(LOWER_LEG).build();
            damage(context, fixture, hit, LOWER_LEG_HP);
            verifyRejectedMovement(context, fixture);
            context.assertTrue(inspect(fixture).hasBody(), "黑腿错误暂停了健康宿主");
            context.assertTrue(technique(fixture).hasBody(), "黑腿错误暂停了功法宿主");
            context.assertTrue(partHp(fixture) == 0, "移动不能恢复黑腿 HP");
        }
        context.succeed();
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void destroyedLegTissueAlsoRejectsOnlyMovement(GameTestHelper context) {
        // 组织账户可独立损毁；部位仍有血时也不能建立需要该组织的运动占用。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            var tissue = fixture.body().snapshot().structure().tissues().stream()
                    .filter(item -> item.partId().value().equals(LOWER_LEG))
                    .filter(item -> item.id().value().contains("gastrocnemius"))
                    .findFirst().orElseThrow();
            var hit = HealthTarget.newBuilder().setTissueId(tissue.id().value()).build();
            damage(context, fixture, hit, tissue.maxHp());
            verifyRejectedMovement(context, fixture);
            context.assertTrue(partHp(fixture) == LOWER_LEG_HP, "组织伤害意外扣了部位 HP");
            context.assertTrue(inspect(fixture).hasBody(), "组织损毁错误暂停身体");
        }
        context.succeed();
    }

    private static void verifyRejectedMovement(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 同一时刻切换动作不会扣费，被拒动作也不能留下占用。
        var body = fixture.body();
        long now = fixture.player.level().getServer().overworld().getGameTime() * MILLIS_PER_TICK;
        var before = body.snapshot().tissueStates();
        body.observe(now, HumanPlayerBody.Motion.WALK);
        body.observe(now, HumanPlayerBody.Motion.SPRINT);
        body.observe(now, HumanPlayerBody.Motion.IDLE);
        context.assertTrue(body.snapshot().actions().isEmpty(), "被拒运动仍建立占用");
        context.assertTrue(body.snapshot().tissueStates().equals(before), "被拒运动仍扣组织疲劳");
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void missingRequiredChannelPausesOnceAndReconnectPreservesBody(GameTestHelper context) {
        // 缺少必装 UI 接线是真实宿主故障，模拟客户端撤销通道触发正式 tick 的暂停路径。
        var fixture = new HumanTechniqueTestPlayer(context);
        context.runAfterDelay(LOGIN_SETTLE_TICKS, () -> {
            // 登录附属先完成首 tick 恢复，再注入运行中通道撤销，避免故障落入登录恢复阶段。
            var hit = HealthTarget.newBuilder().setPartId(LOWER_LEG).build();
            damage(context, fixture, hit, 1);
            var unregister = new RegistrationPayload(RegistrationPayload.UNREGISTER,
                    List.of(MeridianChannels.BODY_VIEW.type().id()));
            fixture.player.connection.handleCustomPayload(new ServerboundCustomPayloadPacket(unregister));
            context.runAfterDelay(PAUSE_OBSERVATION_TICKS, () -> verifyPausedAndReconnect(context, fixture));
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void pausedPlayerCannotBeTakenUnderControl(GameTestHelper context) {
        // 身体已被宿主暂停的玩家：魅惑发来的接管要拒绝，否则之后每 tick 去读这具身体，出错就打断服务器 tick。
        var fixture = new HumanTechniqueTestPlayer(context);
        context.runAfterDelay(LOGIN_SETTLE_TICKS, () -> {
            var unregister = new RegistrationPayload(RegistrationPayload.UNREGISTER,
                    List.of(MeridianChannels.BODY_VIEW.type().id()));
            fixture.player.connection.handleCustomPayload(new ServerboundCustomPayloadPacket(unregister));
            context.runAfterDelay(PAUSE_OBSERVATION_TICKS, () -> {
                try (fixture) {
                    context.assertTrue(inspect(fixture).getFailure().getCode() == FailureCode.BODY_PAUSED,
                            "撤掉必装通道后身体没有被暂停");
                    long tick = context.getLevel().getServer().overworld().getGameTime();
                    var session = ControlSession.newBuilder()
                            .setSessionId(UUID.randomUUID().toString())
                            .setPlayerUuid(fixture.player.getStringUUID())
                            .setCasterUuid(UUID.randomUUID().toString())
                            .setStartedTick(tick)
                            .setEndsTick(tick + CONTROL_TICKS)
                            .build();
                    var host = new HumanControl();
                    boolean accepted = control(host, ControlCommand.Action.START, session);
                    if (accepted) {
                        // 旧行为会收下；当 tick 就结束会话，免得下一 tick 打断整个测试服务器。
                        control(host, ControlCommand.Action.END, session);
                    }
                    context.assertTrue(!accepted, "身体暂停的玩家仍被魅惑接管");
                }
                context.succeed();
            });
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void bodySavedAheadOfWorldClockStillJoins(GameTestHelper context) {
        // 崩服后世界时间回到上次自动保存，身体存档却停在崩服那一刻；重登不能因此把身体暂停。
        aheadOfWorldClock(context, (second, ahead) -> {
            var response = inspect(second);
            context.assertTrue(response.hasBody(), "身体存档晚于世界时间，重登被暂停：" + response.getFailure().getCode());
            context.assertTrue(response.getBody().getSettledAt().getElapsedMillis() == ahead,
                    "世界时间追上之前身体时钟不该倒退或往前跳");
            second.close();
            context.succeed();
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void bodyAheadOfWorldClockAdvancesOnceWorldCatchesUp(GameTestHelper context) {
        // 世界时间追上身体存档时刻以后，身体照常随世界时钟推进。
        aheadOfWorldClock(context, (second, ahead) -> context.runAfterDelay(CATCH_UP_TICKS, () -> {
            try (second) {
                var response = inspect(second);
                context.assertTrue(response.hasBody(), "身体被暂停：" + response.getFailure().getCode());
                long settled = response.getBody().getSettledAt().getElapsedMillis();
                long world = context.getLevel().getServer().overworld().getGameTime() * MILLIS_PER_TICK;
                context.assertTrue(settled > ahead && settled == world,
                        "世界时间追上后身体没有照常推进：身体 " + settled + "，世界 " + world + "，存档 " + ahead);
            }
            context.succeed();
        }));
    }

    /** 下线后把身体时钟拨到世界时间之后一个 tick（崩服时身体存档比世界时间新），同一 UUID 重登。 */
    private static void aheadOfWorldClock(GameTestHelper context,
                                          java.util.function.BiConsumer<HumanTechniqueTestPlayer, Long> then) {
        var first = new HumanTechniqueTestPlayer(context);
        UUID id = first.player.getUUID();
        context.runAfterDelay(LOGIN_SETTLE_TICKS, () -> {
            first.close();
            long world = context.getLevel().getServer().overworld().getGameTime() * MILLIS_PER_TICK;
            long ahead = world + MILLIS_PER_TICK;
            HumanTechniqueHost.state().find(id).settle(ahead);
            then.accept(new HumanTechniqueTestPlayer(context, id), ahead);
        });
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void controlledPlayerCannotWalkOnItsOwn(GameTestHelper context) {
        // 原版移动由客户端报位置；受控期间改过的客户端不照意图走，服务端要拉回，不能任它挪出几格。
        var fixture = new HumanTechniqueTestPlayer(context);
        context.runAfterDelay(LOGIN_SETTLE_TICKS, () -> {
            try (fixture) {
                acceptPendingTeleport(fixture);
                long tick = context.getLevel().getServer().overworld().getGameTime();
                var session = ControlSession.newBuilder()
                        .setSessionId(UUID.randomUUID().toString())
                        .setPlayerUuid(fixture.player.getStringUUID())
                        .setCasterUuid(UUID.randomUUID().toString())
                        .setStartedTick(tick)
                        .setEndsTick(tick + CONTROL_TICKS)
                        .build();
                var host = new HumanControl();
                context.assertTrue(control(host, ControlCommand.Action.START, session), "正常玩家没有被接管");
                Vec3 before = fixture.player.position();
                fixture.player.connection.handleMovePlayer(new ServerboundMovePlayerPacket.Pos(
                        before.x + SELF_STEP_BLOCKS, before.y, before.z, false /* onGround */,
                        false /* horizontalCollision */));
                double moved = fixture.player.position().distanceTo(before);
                control(host, ControlCommand.Action.END, session);
                context.assertTrue(moved < SELF_STEP_BLOCKS / 2, "受控玩家自己走了 " + moved + " 格");
            }
            context.succeed();
        });
    }

    private static void acceptPendingTeleport(HumanTechniqueTestPlayer fixture) {
        // 登录时服务端发过一次定位，客户端确认之前原版不收位置包；替测试客户端回一次确认。
        // 客户端报「已载入」之前原版同样不收位置包，一并替它报，免得没修时也因包被丢而误判通过。
        fixture.player.connection.handleAcceptPlayerLoad(new ServerboundPlayerLoadedPacket());
        try {
            Field pending = ServerGamePacketListenerImpl.class.getDeclaredField("awaitingTeleport");
            pending.setAccessible(true);
            int id = pending.getInt(fixture.player.connection);
            fixture.player.connection.handleAcceptTeleportPacket(new ServerboundAcceptTeleportationPacket(id));
        } catch (ReflectiveOperationException failure) {
            throw new IllegalStateException("读不到原版待确认定位", failure);
        }
    }

    private static boolean control(HumanControl host, ControlCommand.Action action, ControlSession session) {
        // 走可信控制入口的字节协议，和 Humanoid 魅惑控制器一样。
        var command = ControlCommand.newBuilder().setAction(action).setSession(session).setReason("test").build();
        try {
            return ControlReply.parseFrom(host.exchange(PlayerControlHost.CALLER, command.toByteArray()))
                    .getAccepted();
        } catch (InvalidProtocolBufferException invalid) {
            throw new IllegalStateException(invalid);
        }
    }

    private static void verifyPausedAndReconnect(GameTestHelper context, HumanTechniqueTestPlayer fixture) {
        // 暂停保持已认领身份，提示只有一次；同一 UUID 重登沿用已有损伤和资源。
        UUID id = fixture.player.getUUID();
        double damagedHp = partHp(fixture);
        double qi = fixture.body().snapshot().totalQi();
        try (fixture) {
            context.assertTrue(inspect(fixture).getFailure().getCode() == FailureCode.BODY_PAUSED,
                    "健康宿主没有明确返回暂停");
            context.assertTrue(technique(fixture).getFailure().getCode() == FailureCode.BODY_PAUSED,
                    "功法宿主没有明确返回暂停");
            long hints = fixture.connection.packets().stream()
                    .filter(ClientboundSystemChatPacket.class::isInstance)
                    .map(ClientboundSystemChatPacket.class::cast)
                    .filter(packet -> packet.content().getString().contains("退出世界后重新加入"))
                    .count();
            context.assertTrue(hints == 1, "恢复提示未发送或每 tick 重复发送");
        }
        try (var restored = new HumanTechniqueTestPlayer(context, id)) {
            context.assertTrue(inspect(restored).hasBody(), "重新登录未恢复健康宿主");
            context.assertTrue(technique(restored).hasBody(), "重新登录未恢复功法宿主");
            context.assertTrue(partHp(restored) == damagedHp, "恢复重置了既有损伤");
            context.assertTrue(restored.body().snapshot().totalQi() == qi, "恢复重置了真元");
        }
        context.succeed();
    }

    private static double partHp(HumanTechniqueTestPlayer fixture) {
        // 只读取权威部位账户，原版红心是投影而非身体恢复证据。
        return fixture.body().snapshot().partStates().stream()
                .filter(part -> part.id().value().equals(LOWER_LEG))
                .findFirst().orElseThrow().hp();
    }

    private static void damage(GameTestHelper context, HumanTechniqueTestPlayer fixture, HealthTarget hit, double hp) {
        // 可信健康协议提交精确损伤，CUSTOM 避免附加局部组织分配干扰最小复现。
        var body = inspect(fixture).getBody();
        var damage = DamageBody.newBuilder()
                .setSourceId("human_test:movement")
                .setDamageType("human_test:movement")
                .setKind(DamageKind.CUSTOM)
                .setHit(hit)
                .setDamageHp(hp)
                .build();
        var command = BodyCommand.newBuilder()
                .setBodyId(body.getId())
                .setExpectedRevision(body.getRevision())
                .setDamageBody(damage)
                .build();
        String id = UUID.randomUUID().toString();
        var effect = RequestEnvelope.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(id)
                .setBodyCommand(command)
                .build();
        var request = request(fixture, id).setEffect(effect).build();
        var response = exchange(request);
        context.assertTrue(response.hasBody(), "最小损伤提交失败：" + response);
    }

    private static HealthHostResponse inspect(HumanTechniqueTestPlayer fixture) {
        // 与治疗附属相同的公开宿主查询，不绕过暂停状态。
        return exchange(request(fixture, UUID.randomUUID().toString()).setInspect(true /* inspect */).build());
    }

    private static HealthHostRequest.Builder request(HumanTechniqueTestPlayer fixture, String id) {
        // 每次请求绑定当前在线实体身份与独立请求 ID。
        return HealthHostRequest.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(id)
                .setSubjectId(fixture.player.getStringUUID());
    }

    private static HealthHostResponse exchange(HealthHostRequest request) {
        // 正式 Protobuf 编解码和健康宿主共同验证请求契约。
        return HealthHostProtobuf.decodeResponse(new HumanHealthHost().exchange(
                HealthHostProtobuf.encodeRequest(request)));
    }

    private static TechniqueHostResponse technique(HumanTechniqueTestPlayer fixture) {
        // 独立功法宿主必须与健康宿主对同一玩家返回一致的暂停状态。
        var request = TechniqueHostRequest.newBuilder()
                .setRequestId(UUID.randomUUID().toString())
                .setEntityUuid(fixture.player.getStringUUID())
                .setInspect(true /* inspect */)
                .build();
        return TechniqueProtocol.decodeHostResponse(new HumanTechniqueHost().exchange(
                TechniqueProtocol.encodeHost(request)));
    }
}
