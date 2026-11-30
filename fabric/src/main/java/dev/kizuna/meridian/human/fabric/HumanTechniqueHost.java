package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.human.server.HumanErrors;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestFailure;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HeldItems;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueActivityCommit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueHostFacts;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueHostRequest;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueHostResponse;
import dev.kizuna.meridian.technique.server.TechniqueBodyStamp;
import dev.kizuna.meridian.technique.server.TechniqueHostEntrypoint;
import dev.kizuna.meridian.technique.server.TechniqueHost;
import dev.kizuna.meridian.technique.server.TechniqueErrors;
import dev.kizuna.meridian.technique.server.TechniqueProtocol;
import net.minecraft.server.MinecraftServer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashSet;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Predicate;

/** 玩家功法宿主；身体与释放仍由 Human 的唯一世界 Store 管理。 */
public final class HumanTechniqueHost implements TechniqueHostEntrypoint {
    private static final long MILLIS_PER_TICK = 50;
    private static final Logger LOG = LoggerFactory.getLogger(HumanTechniqueHost.class);
    private static Binding binding;
    private static final HumanTechniqueEffects effects = new HumanTechniqueEffects();
    private static final Set<UUID> ready = new HashSet<>();
    private static final Set<UUID> impulseMovement = new HashSet<>();
    /** 进程内 inspect 用的固定请求：只表示「查询」，玩家由参数给出，请求号不经协议回显。 */
    private static final TechniqueHostRequest LOCAL_INSPECT = TechniqueHostRequest.newBuilder()
            .setRequestId("human_local_inspect")
            .setInspect(true)
            .build();

    public static boolean isCasting(UUID playerId) {
        // 原版攻击入口只查询实体效果锁，不创建或修改身体。
        return effects.isCasting(playerId);
    }

    public static boolean blocksSprint(UUID playerId) {
        // 服务端实体入口读取同一份 Movement 锁。
        return effects.blocksSprint(playerId);
    }

    static boolean hasCast(UUID playerId, String castId) {
        // 伤后表现不能通过过期身份重新启动旧动作。
        return effects.hasCast(playerId, castId);
    }

    public static void beforeUnload(ServerPlayer player) {
        // 撤销旧实体访问前完成取消，直接恢复适配器负责遗留 STOP/UNLOCK。
        Binding current = binding;
        UUID playerId = player.getUUID();
        if (current == null || !ready.contains(playerId)) {
            return;
        }
        var service = TechniqueFabric.service();
        HumanWorldState state = current.state();
        service.cancelOnUnload(playerId);
        HumanPlayerBody body = state.find(playerId);
        if (body != null) {
            // 暂停身体只清遗留施放，不能借断线清理推进被冻结的资源。
            if (!current.failed().test(playerId)) {
                body.settle(nowMillis(current));
            }
            service.recoverOnLoad(playerId, recovery(player, body));
            state.setDirty();
            current.changed().accept(playerId);
        }
        effects.forget(playerId);
        impulseMovement.remove(playerId);
    }

    public static boolean blocksUse(Player player, InteractionHand hand, BlockPos target) {
        // 目标来自服务端交互事件，空气使用与实体交互不能借方块白名单放行。
        return HumanStaggerLock.isLocked(player.getUUID()) || effects.blocksUse(player, hand, target);
    }

    static void markImpulseMovement(UUID playerId) {
        // 下一次位置采样忽略由功法冲量造成的位移，费用已经在功法动作中结算。
        impulseMovement.add(playerId);
    }

    static boolean consumeImpulseMovement(UUID playerId) {
        // 每个冲量只消费一次采样标记，避免正常行走被长期屏蔽。
        return impulseMovement.remove(playerId);
    }

    static void bind(MinecraftServer server, HumanWorldState state, Predicate<UUID> failed,
                     Consumer<UUID> changed) {
        // 每个服务器绑定自己的世界与通知入口，不跨服务器保留实体效果回执。
        binding = new Binding(server, state, failed, changed);
        effects.clear();
        ready.clear();
        impulseMovement.clear();
    }

    static void unbind() {
        // 停服取消完成后释放世界引用，加载阶段的探测明确返回未认领。
        binding = null;
        effects.clear();
        ready.clear();
        impulseMovement.clear();
    }

    static HumanWorldState state() {
        // 世界状态不再挂在原版存档数据里，同包读取只能经过当前绑定。
        return binding.state();
    }

    static void reconnect(ServerPlayer player) {
        // 恢复残留施放后才对外认领；没有可靠效果游标时不补发离线效果。
        Binding current = binding;
        UUID entity = player.getUUID();
        HumanPlayerBody body = current.state().find(entity);
        var service = TechniqueFabric.service();
        service.recoverOnLoad(entity, recovery(player, body));
        body.bindGuardRelease(snapshot -> service.pendingGuardRelease(entity, snapshot));
        body.settle(nowMillis(current));
        ready.add(entity);
    }

    static void beforeDeath(ServerPlayer player) {
        // 外部死亡先尝试正常取消；身体已经致死时改由可信恢复入口清理进度。
        TechniqueFabric.service().cancelOnUnload(player.getUUID());
        Binding current = binding;
        HumanPlayerBody body = current.state().find(player.getUUID());
        if (body != null) {
            body.settle(nowMillis(current));
            TechniqueFabric.service().recoverOnLoad(player.getUUID(), recovery(player, body));
            current.state().setDirty();
            current.changed().accept(player.getUUID());
        }
    }

    static void recoverIfDead(ServerPlayer player) {
        // Framework 死亡已清空动作，附属施放进度需要通过可信入口单独结束。
        Binding current = binding;
        HumanPlayerBody body = current.state().find(player.getUUID());
        if (body != null && body.snapshot().vitality().dead()) {
            body.settle(nowMillis(current));
            TechniqueFabric.service().recoverOnLoad(player.getUUID(), recovery(player, body));
        }
    }

    static HumanTechniqueRecovery recovery(ServerPlayer player, HumanPlayerBody body) {
        // 恢复持有实体上下文，认领前也可执行 STOP/UNLOCK，不经字节入口重路由。
        return new HumanTechniqueRecovery(player, body, effects);
    }

    static HumanPlayerBody effectBody(UUID playerId) {
        // 周期效果与宿主请求同样只认领已就绪、未暂停的在线玩家身体。
        Binding current = binding;
        if (current == null || !ready.contains(playerId) || current.failed().test(playerId)) {
            return null;
        }
        return current.state().find(playerId);
    }

    static long nowMillis() {
        // 周期效果处理器与宿主请求共用同一主世界时钟。
        return nowMillis(binding);
    }

    static void bodyChanged(UUID playerId) {
        // 效果处理器改动身体后与宿主请求一样保存并推送投影。
        Binding current = binding;
        current.state().setDirty();
        current.changed().accept(playerId);
    }

    private static long nowMillis(Binding current) {
        // 所有功法路径共用 Human 主世界累计 tick 时钟。
        return Math.multiplyExact(current.server().overworld().getGameTime(), MILLIS_PER_TICK);
    }

    static void disconnect(UUID playerId) {
        // 功法库取消回调执行完毕后才撤销认领并释放连接内效果回执。
        ready.remove(playerId);
        impulseMovement.remove(playerId);
        effects.forget(playerId);
    }

    @Override
    public byte[] exchange(byte[] payload) {
        // 共用功法库的有界协议校验，实体归属只从服务端在线列表读取。
        TechniqueHostRequest request = TechniqueProtocol.decodeHost(payload);
        var response = TechniqueHostResponse.newBuilder()
                .setRequestId(request.getRequestId());
        respond(UUID.fromString(request.getEntityUuid()), request, response);
        return encode(response);
    }

    @Override
    public Optional<TechniqueProtocol.HostReply> inspect(UUID entityUuid) {
        // 进程内 inspect 与字节 inspect 走同一段认领和结清，身体直接给按版本缓存的快照。
        var response = TechniqueHostResponse.newBuilder().setRequestId(LOCAL_INSPECT.getRequestId());
        Optional<BodySnapshot> body = respond(entityUuid, LOCAL_INSPECT, response);
        return Optional.of(new TechniqueProtocol.HostReply(response.build(), body));
    }

    private Optional<BodySnapshot> respond(UUID playerId, TechniqueHostRequest request,
                                           TechniqueHostResponse.Builder response) {
        // 回执写进 response；inspect 成功时返回同一版本的身体快照，其余结果为空。
        Binding current = binding;
        if (current == null) {
            return unbound(response);
        }
        if (!current.server().isSameThread()) {
            return failure(response, FailureCode.ACCESS_DENIED);
        }
        ServerPlayer player = current.server().getPlayerList().getPlayer(playerId);
        if (player == null) {
            return unbound(response);
        }
        if (current.failed().test(playerId)) {
            return failure(response, FailureCode.BODY_PAUSED);
        }
        if (current.state() == null) {
            return failure(response, FailureCode.INTERNAL_ERROR);
        }
        if (!ready.contains(playerId)) {
            return unbound(response);
        }
        HumanPlayerBody body = current.state().find(playerId);
        if (body == null) {
            return unbound(response);
        }
        return execute(current, player, body, request, response);
    }

    @Override
    public Optional<TechniqueBodyStamp> bodyStamp(UUID entityUuid) {
        // 只在 inspect 会原样答出身体时给读数：认领条件与 exchange 相同，暂停的身体不给。
        Binding current = binding;
        if (current == null || !current.server().isSameThread() || current.state() == null) {
            return Optional.empty();
        }
        if (current.server().getPlayerList().getPlayer(entityUuid) == null || current.failed().test(entityUuid)
                || !ready.contains(entityUuid)) {
            return Optional.empty();
        }
        HumanPlayerBody body = current.state().find(entityUuid);
        if (body == null) {
            return Optional.empty();
        }
        return body.bodyStamp(nowMillis(current));
    }

    private Optional<BodySnapshot> execute(Binding current, ServerPlayer player, HumanPlayerBody body,
                                           TechniqueHostRequest request, TechniqueHostResponse.Builder response) {
        // 所有分支在服务端主线程串行执行，时间结算的变化也必须保存并投影；身体版本没变就不必重推视图。
        long nowMillis = nowMillis(current);
        long revision = body.snapshot().revision();
        try {
            if (request.hasActivity()) {
                activity(body, nowMillis, request, response);
                return Optional.empty();
            }
            if (request.hasInspect()) {
                body.settle(nowMillis);
                recoverIfDead(player);
                BodySnapshot inspected = body.techniqueBody();
                HeldItems heldItems = HumanTechniqueHeldItems.inspect(player);
                TechniqueHostFacts facts = HumanTechniqueFacts.inspect(player);
                TechniqueProtocol.validateInspectFacts(heldItems, facts);
                response.setBody(body.techniqueMessage());
                response.setHeldItems(heldItems);
                response.setInspectFacts(facts);
                return Optional.of(inspected);
            }
            if (!request.hasEffect()) {
                throw HumanErrors.invalid(HumanErrors.INVALID_TECHNIQUE_OPERATION);
            }
            effects.submit(player, new TechniqueHost.EffectSubmission(request.getRequestId(), request.getEffect()));
            response.setEffectAccepted(true /* effectAccepted */);
            return Optional.empty();
        } catch (HumanErrors.HostRejected rejected) {
            return failure(response, rejected.code());
        } catch (TechniqueErrors.HostRejected rejected) {
            return failure(response, rejected.failure());
        } catch (RuntimeException failure) {
            LOG.error(HumanErrors.TECHNIQUE_HOST_FAILED, failure);
            return failure(response, FailureCode.INTERNAL_ERROR);
        } finally {
            current.state().setDirty();
            if (body.snapshot().revision() != revision) {
                current.changed().accept(player.getUUID());
            }
        }
    }

    private static void activity(HumanPlayerBody body, long nowMillis, TechniqueHostRequest request,
                                 TechniqueHostResponse.Builder response) {
        // 只将 Framework 的实际提交版本和原活动一起返回，业务失败保持原始失败码。
        var result = body.applyTechnique(nowMillis, request);
        if (result.hasFailure()) {
            failure(response, result.getFailure().getCode());
            return;
        }
        TechniqueActivityCommit commit = TechniqueActivityCommit.newBuilder()
                .setRevision(result.getCommandCommitted().getRevision())
                .setActivity(request.getActivity())
                .build();
        response.setActivity(commit);
    }

    private static Optional<BodySnapshot> failure(TechniqueHostResponse.Builder response, FailureCode code) {
        // 保留 Framework 原始失败码，不把版本冲突或业务拒绝改写成宿主故障。
        RequestFailure failure = RequestFailure.newBuilder().setCode(code).build();
        response.setFailure(failure);
        return Optional.empty();
    }

    private static Optional<BodySnapshot> unbound(TechniqueHostResponse.Builder response) {
        // 不认领：功法库据此作废路由或继续探测别的宿主。
        response.setUnbound(true /* unbound */);
        return Optional.empty();
    }

    private static byte[] encode(TechniqueHostResponse.Builder response) {
        // 所有响应共用库的结果类型与结构校验。
        return TechniqueProtocol.encodeHostResponse(response.build());
    }

    private record Binding(MinecraftServer server, HumanWorldState state, Predicate<UUID> failed,
                           Consumer<UUID> changed) { }
}
