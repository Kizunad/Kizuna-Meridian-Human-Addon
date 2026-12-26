package dev.kizuna.meridian.human.fabric;

import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import dev.kizuna.meridian.fabric.MeridianChannels;
import dev.kizuna.meridian.fabric.MeridianCommands;
import dev.kizuna.meridian.fabric.ProtobufChannel;
import dev.kizuna.meridian.technique.fabric.world.TechniqueBreathingStatuses;
import dev.kizuna.meridian.human.protocol.pb.EnvironmentHostMessages.EnvironmentHostRequest;
import dev.kizuna.meridian.human.protocol.pb.EnvironmentHostMessages.EnvironmentHostResponse;
import dev.kizuna.meridian.human.server.HumanContent;
import dev.kizuna.meridian.human.server.HumanDamage;
import dev.kizuna.meridian.human.server.HumanGrowthRules;
import dev.kizuna.meridian.human.server.HumanBreathingRules;
import dev.kizuna.meridian.human.server.HumanCultivationRules;
import dev.kizuna.meridian.human.server.HumanDamageRules;
import dev.kizuna.meridian.human.server.HumanAgingRules;
import dev.kizuna.meridian.human.server.HumanDazeRules;
import dev.kizuna.meridian.human.server.HumanSleepRules;
import dev.kizuna.meridian.human.server.HumanDrillRules;
import dev.kizuna.meridian.human.server.HumanWhetstoneRules;
import dev.kizuna.meridian.human.server.HumanTrainingRules;
import dev.kizuna.meridian.human.server.HumanErrors;
import dev.kizuna.meridian.human.server.HumanRevival;
import dev.kizuna.meridian.human.protocol.HumanProgressionProtocol;
import dev.kizuna.meridian.human.protocol.ProgressionStore;
import dev.kizuna.meridian.progression.pb.ProgressionMessages.PlayerProgress;
import dev.kizuna.meridian.protocol.GatheringProtobuf;
import dev.kizuna.meridian.protocol.HealthHostProtobuf;
import dev.kizuna.meridian.protocol.ActivityHostProtobuf;
import dev.kizuna.meridian.core.DefinitionId;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.OpeningProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodyStructure;
import dev.kizuna.meridian.protocol.pb.GatheringMessages.GatheringRequest;
import dev.kizuna.meridian.protocol.pb.GatheringMessages.GatheringResponse;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostRequest;
import dev.kizuna.meridian.server.BodyHealthHost;
import dev.kizuna.meridian.protocol.pb.HealthHostMessages.HealthHostResponse;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.DebugQi;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.FailureCode;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestFailure;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.ResponseEnvelope;
import dev.kizuna.meridian.protocol.pb.OpeningMessages.MeridianOpeningRequest;
import dev.kizuna.meridian.protocol.pb.PresentationMessages.BodyViewRequest;
import dev.kizuna.meridian.protocol.pb.PresentationMessages.BodyViewUpdate;
import dev.kizuna.meridian.protocol.pb.PresentationMessages.MeridianOpeningOptions;
import net.fabricmc.fabric.api.event.player.AttackEntityCallback;
import net.fabricmc.fabric.api.event.player.AttackBlockCallback;
import net.fabricmc.fabric.api.event.player.UseItemCallback;
import net.fabricmc.fabric.api.event.player.UseBlockCallback;
import net.fabricmc.fabric.api.event.player.UseEntityCallback;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayConnectionEvents;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.SharedConstants;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.Commands;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.Identifier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;

/** Fabric 宿主绑定；集成服务器与专服走相同的服务端权威路径。 */
public final class HumanFabric implements ModInitializer {
    private static final Logger LOG = LoggerFactory.getLogger("meridian_human_host");
    private static final Identifier TECHNIQUE_CLEANUP =
            Identifier.fromNamespaceAndPath("meridian_human", "technique_cleanup");
    private static final Identifier DISCONNECT_CLEANUP =
            Identifier.fromNamespaceAndPath("meridian_human", "disconnect_cleanup");
    /**
     * Fabric 在默认阶段的 AFTER_RESPAWN 里才把 copyOnDeath 附件（复活提示的上一句等）搬到新实体上；
     * 开发环境模组初始化顺序是打乱的，同在默认阶段时谁先跑不定。复活处理排在它之后，读到的才是搬过来的。
     */
    private static final Identifier AFTER_ATTACHMENT_COPY =
            Identifier.fromNamespaceAndPath("meridian_human", "after_attachment_copy");
    /** 每名玩家最多每 5 tick 推一次身体视图（每秒 4 次）。 */
    private static final int BODY_VIEW_INTERVAL_TICKS = 5;
    private final Map<UUID, Integer> gatheringPackets = new HashMap<>();
    private final Map<UUID, HumanMovementObserver> observers = new HashMap<>();
    private final HumanSleep sleep = new HumanSleep(this::resetGathering);
    private final Map<UUID, Long> sentRevisions = new HashMap<>();
    private final Map<UUID, Integer> bodyViewTicks = new HashMap<>();
    private final Map<UUID, OpeningRules> openingRules = new HashMap<>();
    /** 这条连接上客户端手里的构型；一样时视图省掉构型，客户端沿用手里那份。 */
    private final Map<UUID, BodyStructure> sentStructures = new HashMap<>();
    private final HumanGatheringReceipts receipts = new HumanGatheringReceipts();
    private final Set<UUID> watching = new HashSet<>();
    private final Set<UUID> failed = new HashSet<>();
    private final Set<UUID> introspecting = new HashSet<>();
    private final HumanPlayerAnimation animations = new HumanPlayerAnimation();
    private HumanWorldState state;
    private volatile MinecraftServer activeServer;
    private HumanProgressionHost progressionHost;

    @Override
    public void onInitialize() {
        progressionHost = HumanProgressionHostAccess.require();
        // 等各附属登记完模板，再于世界加载前固定玩家与类人共用的规则。
        Path damageConfig = FabricLoader.getInstance().getConfigDir().resolve(HumanDamageRules.FILE_NAME);
        ServerLifecycleEvents.SERVER_STARTING.register(server -> HumanDamage.configure(damageConfig));
        // 伤害规则定好以后再预热，赶在头一个玩家进服之前。
        ServerLifecycleEvents.SERVER_STARTING.register(server -> HumanWarmup.start());
        HumanAgingRules.configure(FabricLoader.getInstance().getConfigDir()
                .resolve(HumanAgingRules.FILE_NAME));
        HumanRevival.configure(FabricLoader.getInstance().getConfigDir().resolve(HumanRevival.FILE_NAME));
        HumanSleepRules.configure(FabricLoader.getInstance().getConfigDir().resolve(HumanSleepRules.FILE_NAME));
        HumanGrowthRules.configure(FabricLoader.getInstance().getConfigDir().resolve(HumanGrowthRules.FILE_NAME));
        HumanDazeRules.configure(FabricLoader.getInstance().getConfigDir().resolve(HumanDazeRules.FILE_NAME));
        HumanWhetstoneRules.configure(FabricLoader.getInstance().getConfigDir()
                .resolve(HumanWhetstoneRules.FILE_NAME));
        HumanWhetstone.initialize();
        HumanDrillRules.configure(FabricLoader.getInstance().getConfigDir().resolve(HumanDrillRules.FILE_NAME));
        HumanTrainingRules.configure(FabricLoader.getInstance().getConfigDir()
                .resolve(HumanTrainingRules.FILE_NAME));
        // 吐纳配方随人体内容包一次建成，份额要在任何身体宿主载入内容之前读好。
        HumanBreathingRules.configure(FabricLoader.getInstance().getConfigDir()
                .resolve(HumanBreathingRules.FILE_NAME));
        // 周天每圈按配置的增益提纯，要在任何身体宿主运转周天之前读好。
        HumanCultivationRules.configure(FabricLoader.getInstance().getConfigDir()
                .resolve(HumanCultivationRules.FILE_NAME));
        // 宿主生命周期独立于客户端窗口，关掉 UI 后玩家移动仍正常记入同一身体。
        HumanTechniqueEffects.initialize();
        HumanGuard.initialize();
        HumanInjuryParts.initialize();
        HumanDazeWinding.initialize();
        HumanFooting.initialize();
        HumanWornArms.initialize();
        HumanPracticeFacts.initialize();
        HumanControl.initialize();
        CultivationStateTrigger.register();
        HumanStaggerLock.initialize();
        HumanStaggerAnimation.initialize();
        HumanTempo.initialize();
        HumanOrganRefineHost.initialize();
        HumanTrainingHost.initialize();
        HumanTimedMethods.initialize();
        HumanTrainingProps.initialize();
        HumanTrainingDrills.initialize(() -> activeServer);
        HumanBreathingPractice.initialize(() -> activeServer);
        BasicBreathingGrant.CHANGED.register(this::refreshBasicBreathing);
        AttackEntityCallback.EVENT.register((player, world, hand, entity, hit) -> {
            if (HumanTechniqueHost.isCasting(player.getUUID()) || HumanStaggerLock.isLocked(player.getUUID())
                    || HumanControl.blocksAction(player.getUUID())) {
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
        AttackBlockCallback.EVENT.register((player, world, hand, pos, side) -> {
            if (HumanTechniqueHost.isCasting(player.getUUID()) || HumanStaggerLock.isLocked(player.getUUID())
                    || HumanControl.controlled(player.getUUID())) {
                return InteractionResult.FAIL;
            }
            return InteractionResult.PASS;
        });
        // 右键与左键在同处拦：用物品、放方块或与方块交互、与实体交互；目录声明放行右键的式（如服药）不拦。
        UseItemCallback.EVENT.register((player, world, hand) ->
                useWhileCasting(world, player, hand, null));
        UseBlockCallback.EVENT.register((player, world, hand, hit) ->
                useWhileCasting(world, player, hand, hit.getBlockPos()));
        UseEntityCallback.EVENT.register((player, world, hand, entity, hit) ->
                useWhileCasting(world, player, hand, null));
        HumanHealthHost.bind(new BodyHealthHost() {
            @Override
            public byte[] exchange(byte[] payload) {
                // 字节入口：解码校验后走同一个对象入口，回包整份校验再编码。
                return HealthHostProtobuf.encodeResponse(health(HealthHostProtobuf.decodeRequest(payload)));
            }

            @Override
            public HealthHostResponse handle(HealthHostRequest request) {
                // 对象入口：请求照字节入口校验；回去的身体是本宿主刚转出的不可变消息，不再整份校验和编码。
                HealthHostProtobuf.checkRequest(request);
                return health(request);
            }

            @Override
            public java.util.Optional<dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot> committed(
                    String subjectId) {
                return healthCommitted(subjectId);
            }

            @Override
            public java.util.Optional<dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot> inspect(
                    String subjectId) {
                return healthInspect(subjectId);
            }
        });
        HumanActivityHost.bind(this::activity);
        HumanDebugHost.bind(this::debugQi);
        HumanEnvironmentHost.bind(this::environment);
        ServerLifecycleEvents.SERVER_STARTING.register(server ->
                progressionHost.installStore(server, new ProgressionStore() {
                    @Override
                    public PlayerProgress read(UUID playerId) {
                        // 适配器属于这次服务器实例；身体必须由登录流程先加载。
                        return requireBody(playerId).progressProjection();
                    }

                    @Override
                    public void write(UUID playerId, PlayerProgress progress) {
                        // 同 tick 内先停主动修炼，再提交身体进度；无独立的玩家解锁旁账。
                        HumanPlayerBody body = requireBody(playerId);
                        body.settle(millis(server));
                        body.writeProgress(progress);
                        state.setDirty();
                        ServerPlayer player = server.getPlayerList().getPlayer(playerId);
                        if (player != null) {
                            if (!progress.getQiNotesRead() || !progress.getInnerVisionScrollRead()) {
                                introspecting.remove(playerId);
                            }
                            if (!body.gatheringConnected() || !progress.getQiNotesRead()
                                    && !body.hasBasicBreathingGrant()) {
                                animations.stop(player);
                                receipts.forget(playerId);
                                body.connectGathering(millis(server),
                                        response -> sendGathering(player, response));
                            }
                            refreshBodyView(playerId);
                            progressionHost.publishProgress(player);
                        }
                    }
                }));
        ServerLifecycleEvents.SERVER_STARTED.register(server -> {
            activeServer = server;
            // 加载失败时保持 null，不能新建身体把损坏存档覆盖掉。
            Path file = stateFile(server);
            if (Files.exists(file)) {
                state = loadState(file);
            } else {
                state = new HumanWorldState();
            }
            if (state != null) {
                state.bind(server);
            }
            HumanTechniqueHost.bind(server, state, failed::contains, sentRevisions::remove);
        });
        ServerLifecycleEvents.AFTER_SAVE.register((server, flush, force) -> {
            // 跟随原版世界保存（含停服）；/save-off 后只在强制保存时写入，与原版主世界存档数据一致。
            // 停服和 save-all flush 等写完再返回；普通自动保存交给写盘线程，主线程只截快照。
            if (state == null || (!force && server.overworld().noSave())) {
                return;
            }
            if (flush) {
                state.save(stateFile(server).toFile());
            } else {
                state.saveInBackground(stateFile(server).toFile());
            }
        });
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> HumanTechniqueHost.unbind());
        // 复活提示记上一句的玩家附件要在读档前登记。
        HumanRevivalLines.LAST.identifier();
        ServerPlayConnectionEvents.JOIN.register((handler, sender, server) -> join(handler.player, server));
        // 功法库在默认阶段取消当前施放，Human 随后才结束自己的动作并撤销认领。
        ServerPlayConnectionEvents.DISCONNECT.addPhaseOrdering(Event.DEFAULT_PHASE, DISCONNECT_CLEANUP);
        ServerPlayConnectionEvents.DISCONNECT.register(DISCONNECT_CLEANUP, (handler, server) -> {
            HumanTechniqueHost.beforeUnload(handler.player);
            HumanTimedMethods.forget(handler.player.getUUID());
            leave(handler.player, server);
        });
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register(
                (player, origin, destination) -> changeDimension(player));
        ServerPlayerEvents.AFTER_RESPAWN.addPhaseOrdering(Event.DEFAULT_PHASE, AFTER_ATTACHMENT_COPY);
        ServerPlayerEvents.AFTER_RESPAWN.register(AFTER_ATTACHMENT_COPY, (oldPlayer, newPlayer, alive) -> {
            // 末地返回等存活换实体不触发复活，也不支出寿元。
            if (!alive) {
                revive(newPlayer);
            }
            resetGathering(newPlayer);
        });
        ServerLivingEntityEvents.ALLOW_DEATH.register((entity, source, amount) -> {
            // 原版外部死亡先结束施放，允许后续死亡确认保留已经清理的功法进度。
            if (entity instanceof ServerPlayer player && state != null
                    && !failed.contains(player.getUUID())) {
                HumanBreathingPractice.end(player);
                HumanTechniqueHost.beforeDeath(player);
            }
            return true;
        });
        ServerTickEvents.START_SERVER_TICK.register(server -> {
            // 收回写盘结果，环境交接仍按原有 tick 屏障确认。
            if (state != null) {
                state.beginTick();
            }
        });
        ServerTickEvents.END_SERVER_TICK.register(this::tick);
        ServerPlayNetworking.registerGlobalReceiver(MeridianChannels.BODY_VIEW_REQUEST.type(), (packet, context) -> {
            // 只有授权连接可订阅内部操作视图，拒绝结果仍沿同一 Protobuf 通道返回。
            ServerPlayer player = context.player();
            if (!acceptsInput(MeridianChannels.BODY_VIEW_REQUEST, packet, player)) {
                return;
            }
            try {
                BodyViewRequest request = BodyViewRequest.parseFrom(packet.bytes());
                if (request.getProtocolVersion() != 1 || request.getRequestId().isBlank()) {
                    return;
                }
                HumanPlayerBody body = requireBody(player.getUUID());
                boolean allowed = request.getBodyId().equals(body.snapshot().id().value());
                if (request.getIntrospection()) {
                    allowed = body.canIntrospect(request.getBodyId());
                }
                var update = BodyViewUpdate.newBuilder().setProtocolVersion(1).setRequestId(request.getRequestId());
                if (!allowed) {
                    update.setFailure(RequestFailure.newBuilder().setCode(FailureCode.ACCESS_DENIED));
                } else {
                    if (request.getIntrospection()) {
                        introspecting.add(player.getUUID());
                    } else {
                        introspecting.remove(player.getUUID());
                    }
                    update.setIntrospection(request.getIntrospection());
                }
                // 拒绝时客户端会撤掉手里的开脉规则，批准时要换视图：两种都整份重发。
                refreshBodyView(player.getUUID());
                sendBodyView(player, update.build());
            } catch (com.google.protobuf.InvalidProtocolBufferException invalid) {
                // 无效输入只拒绝本包，不损坏玩家的自然身体运行。
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(MeridianChannels.OPENING_REQUEST.type(), (packet, context) -> {
            // 与吐纳共享连接限流；收包回调已在服务端线程执行。
            ServerPlayer player = context.player();
            if (!acceptsInput(MeridianChannels.OPENING_REQUEST, packet, player)) {
                return;
            }
            MeridianOpeningRequest request;
            try {
                request = OpeningProtobuf.decodeRequest(packet.bytes());
            } catch (IllegalArgumentException invalid) {
                return;
            }
            try {
                HumanPlayerBody body = state.find(player.getUUID());
                if (body == null) {
                    return;
                }
                var response = body.open(millis(context.server()), request);
                state.setDirty();
                // 这一 tick 末就推当前视图，不等 5 tick 限频：成功时操作卡换了状态，版本冲突时 UI 等新版本重试。
                bodyViewTicks.remove(player.getUUID());
                requireChannel(player, MeridianChannels.OPENING_RESPONSE);
                ServerPlayNetworking.send(player, MeridianChannels.OPENING_RESPONSE.payload(response.toByteArray()));
            } catch (RuntimeException failure) {
                fail(player, failure);
            }
        });
        ServerPlayNetworking.registerGlobalReceiver(MeridianChannels.GATHERING_REQUEST.type(), (packet, context) -> {
            // 身体归属、限流和结算都在服务端线程执行。
            ServerPlayer player = context.player();
            if (!acceptsInput(MeridianChannels.GATHERING_REQUEST, packet, player)) {
                return;
            }
            GatheringRequest request;
            try {
                request = GatheringProtobuf.decodeRequest(packet.bytes());
            } catch (IllegalArgumentException invalid) {
                // 非法网络输入只拒绝该包，不暂停玩家的合法行走与恢复。
                return;
            }
            try {
                HumanPlayerBody body = state.find(player.getUUID());
                if (body == null) {
                    return;
                }
                sendGathering(player, body.gather(millis(context.server()), request));
                state.setDirty();
            } catch (RuntimeException failure) {
                fail(player, failure);
            }
        });
        // 先取消施放并解锁，保留认领供默认阶段清理组织效果，服务关闭后再结清人体。
        ServerLifecycleEvents.SERVER_STOPPING.addPhaseOrdering(TECHNIQUE_CLEANUP, Event.DEFAULT_PHASE);
        ServerLifecycleEvents.SERVER_STOPPING.register(TECHNIQUE_CLEANUP,
                server -> cleanOnlinePlayers(server, HumanTechniqueHost::beforeUnload));
        ServerLifecycleEvents.SERVER_STOPPING.addPhaseOrdering(Event.DEFAULT_PHASE, DISCONNECT_CLEANUP);
        ServerLifecycleEvents.SERVER_STOPPING.register(DISCONNECT_CLEANUP,
                server -> cleanOnlinePlayers(server, player -> leave(player, server)));
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> {
            // 写盘线程上还没写完的交给它写完，再丢掉这次服务器的世界状态。
            if (state != null) {
                state.awaitSaves();
            }
            observers.clear();
            sentRevisions.clear();
            bodyViewTicks.clear();
            openingRules.clear();
            sentStructures.clear();
            receipts.clear();
            watching.clear();
            introspecting.clear();
            failed.clear();
            gatheringPackets.clear();
            animations.clear();
            state = null;
            activeServer = null;
        });
        registerCommands();
        ServerPlayNetworking.registerGlobalReceiver(HumanChannels.CULTIVATION.type(), (packet, context) -> {
            // 包只含控制边沿，限制体积和每秒输入次数；身份与时间取真实连接。
            ServerPlayer player = context.player();
            if (!acceptsInput(HumanChannels.CULTIVATION, packet, player)) {
                return;
            }
            try {
                var input = dev.kizuna.meridian.human.pb.CultivationMessages.CultivationInput.parseFrom(packet.bytes());
                HumanPlayerBody body = state.find(player.getUUID());
                if (body != null) {
                    if (body.cultivate(millis(context.server()), input) == FailureCode.ACCESS_DENIED) {
                        player.sendOverlayMessage(Component.literal(HumanErrors.MIDDLE_JIAO_LOCKED));
                    }
                    state.setDirty();
                }
            } catch (com.google.protobuf.InvalidProtocolBufferException invalid) {
                // 无效消息不能创建任何活动。
            } catch (RuntimeException failure) {
                fail(player, failure);
            }
        });
        HumanCultivationCommands.register(
                player -> state == null || failed.contains(player.getUUID()) ? null : state.find(player.getUUID()),
                player -> state.setDirty());
        HumanQiCommands.register(
                player -> state == null || failed.contains(player.getUUID()) ? null : state.find(player.getUUID()),
                player -> {
                    // 命令提交和身体推送沿用唯一世界存档，下一 tick 的版本推送会刷新全部页面。
                    state.setDirty();
                    state.find(player.getUUID()).publishGathering();
                });
    }

    private static InteractionResult useWhileCasting(
            Level world, Player player, InteractionHand hand, BlockPos target) {
        // 只在服务端拦。单人游戏的客户端线程读得到同一份施放表，在客户端把主手拦成 FAIL 后原版不再试副手；
        // 多人客户端本来就读不到这张表，两边因此一致。
        if (world.isClientSide()) {
            return InteractionResult.PASS;
        }
        // FAIL 让原版不再处理这次右键；放方块被拦时原版随后补发方块更新，客户端预测的方块会被纠正。
        if (HumanControl.controlled(player.getUUID()) || HumanTechniqueHost.blocksUse(player, hand, target)) {
            return InteractionResult.FAIL;
        }
        return InteractionResult.PASS;
    }

    private void join(ServerPlayer player, MinecraftServer server) {
        // 玩家身份来自服务端连接，客户端请求只能操作该连接绑定的身体。
        try {
            if (state == null) {
                throw HumanErrors.invalid(HumanErrors.INVALID_SAVED_BODY);
            }
            HumanPlayerBody body = state.join(player, millis(server));
            body.updateBasicBreathingGrant(BasicBreathingGrant.ABSENT);
            TechniqueBreathingStatuses.clear(player);
            HumanTechniqueHost.reconnect(player);
            state.selectEnvironment(player, millis(server));
            sentStructures.remove(player.getUUID());
            receipts.forget(player.getUUID());
            body.connectGathering(millis(server), response -> sendGathering(player, response));
            observers.put(player.getUUID(), new HumanMovementObserver());
            refreshBodyView(player.getUUID());
            failed.remove(player.getUUID());
            progressionHost.publishProgress(player);
            HumanHints.welcome(player);
        } catch (RuntimeException failure) {
            fail(player, failure);
        }
    }

    private void refreshBasicBreathing(ServerPlayer player, BasicBreathingGrant grant) {
        // 出身在身体就绪后通知。撤掉最后一种授权时结束当前气流并清掉延后的回执。
        var id = player.getUUID();
        if (!observers.containsKey(id) || failed.contains(id)) {
            return;
        }
        var body = requireBody(id);
        if (body.hasBasicBreathingGrant() == (grant == BasicBreathingGrant.PRESENT)) {
            return;
        }
        body.updateBasicBreathingGrant(grant);
        var reading = body.progress();
        if (grant == BasicBreathingGrant.ABSENT && !(reading.getQiNotesRead() && reading.getGatheringScrollRead())) {
            animations.stop(player);
            receipts.forget(id);
            body.forgetBreathing();
            body.connectGathering(millis(player.level().getServer()), response -> sendGathering(player, response));
            state.setDirty();
        }
        progressionHost.publishProgress(player);
        body.publishGathering();
    }

    private byte[] environment(byte[] payload) {
        // 先验证有界协议输入，再触碰当前服务器及唯一环境状态。
        var response = EnvironmentHostResponse.newBuilder().setProtocolVersion(1);
        if (payload == null || payload.length == 0 || payload.length > MeridianProtocol.MAX_PAYLOAD_BYTES) {
            return environmentFailure(response, FailureCode.INVALID_REQUEST);
        }
        EnvironmentHostRequest request;
        try {
            request = EnvironmentHostRequest.parseFrom(payload);
        } catch (com.google.protobuf.InvalidProtocolBufferException invalid) {
            return environmentFailure(response, FailureCode.INVALID_REQUEST);
        }
        response.setRequestId(request.getRequestId());
        if (request.getProtocolVersion() != 1) {
            return environmentFailure(response, FailureCode.UNSUPPORTED_VERSION);
        }
        if (request.getRequestId().isBlank()
                || request.getOperationCase() == EnvironmentHostRequest.OperationCase.OPERATION_NOT_SET
                || (request.hasClock() && !request.getClock())) {
            return environmentFailure(response, FailureCode.INVALID_REQUEST);
        }
        MinecraftServer server = activeServer;
        if (server == null) {
            return response.setUnbound(true).build().toByteArray();
        }
        if (!server.isSameThread()) {
            return environmentFailure(response, FailureCode.ACCESS_DENIED);
        }
        if (state == null) {
            return environmentFailure(response, FailureCode.INTERNAL_ERROR);
        }
        return environmentResult(request, server, response);
    }

    private byte[] environmentResult(EnvironmentHostRequest request, MinecraftServer server,
                                     EnvironmentHostResponse.Builder response) {
        // 协议拒绝与磁盘失败分别保留原失败码和内部错误，失败时不产生持久化确认。
        try {
            return executeEnvironment(request, server, response);
        } catch (HumanErrors.HostRejected rejected) {
            return environmentFailure(response, rejected.code());
        } catch (dev.kizuna.meridian.error.MeridianErrors.IntakeRejected rejected) {
            return environmentFailure(response, rejected.code());
        } catch (dev.kizuna.meridian.error.MeridianErrors.GatheringRejected rejected) {
            return environmentFailure(response, rejected.code());
        } catch (IllegalArgumentException invalid) {
            return environmentFailure(response, FailureCode.INVALID_REQUEST);
        } catch (RuntimeException failure) {
            LOG.error(HumanErrors.ENVIRONMENT_HOST_FAILED, failure);
            return environmentFailure(response, FailureCode.INTERNAL_ERROR);
        }
    }

    private byte[] executeEnvironment(EnvironmentHostRequest request, MinecraftServer server,
                                      EnvironmentHostResponse.Builder response) {
        // 请求只受理和查询状态，写盘统一在 tick 末完成，避免逐笔阻塞主线程。
        long now = millis(server);
        if (request.hasClock()) {
            return response.setNow(state.time(now)).build().toByteArray();
        }
        if (request.hasForgetRelease()) {
            return response.setForgotten(state.forgetRelease(request.getForgetRelease())).build().toByteArray();
        }
        if (request.hasForgetDraw()) {
            return response.setForgottenDraw(state.forgetDraw(request.getForgetDraw())).build().toByteArray();
        }
        if (request.hasDraw()) {
            // 装置取用和释放一样先确认维度真实存在，再交给世界状态去重和扣账。
            var draw = request.getDraw();
            var world = environmentWorld(server, draw.getPosition().getDimensionId());
            return response.setDrawn(state.draw(draw, world, now)).build().toByteArray();
        }
        boolean queryingRegion = request.hasQuery();
        var query = request.getQuery();
        String dimension;
        if (queryingRegion) {
            dimension = query.getDimensionId();
        } else {
            dimension = request.getRelease().getPosition().getDimensionId();
        }
        var world = environmentWorld(server, dimension);
        if (queryingRegion) {
            var region = state.query(world, query.getBlockX(), query.getBlockZ(), now);
            if (region != null) {
                response.setRegion(region);
            }
            return response.build().toByteArray();
        }
        var released = state.release(request.getRelease(), world, now);
        return response.setReleased(released).build().toByteArray();
    }

    private static byte[] environmentFailure(EnvironmentHostResponse.Builder response, FailureCode code) {
        // 统一返回框架真实失败码，调用方无需解析异常文案。
        var failure = RequestFailure.newBuilder().setCode(code).build();
        return response.setFailure(failure).build().toByteArray();
    }

    private static net.minecraft.server.level.ServerLevel environmentWorld(MinecraftServer server, String dimension) {
        // 非法或不存在的维度必须明确拒绝，不能当作没有区域接收释放。
        Identifier id = Identifier.tryParse(dimension);
        if (id == null || !id.toString().equals(dimension)) {
            throw HumanErrors.hostRejected(FailureCode.INVALID_REQUEST);
        }
        var world = server.getLevel(ResourceKey.create(Registries.DIMENSION, id));
        if (world == null) {
            throw HumanErrors.hostRejected(FailureCode.ENVIRONMENT_UNAVAILABLE);
        }
        return world;
    }

    private byte[] activity(String callerId, byte[] payload) {
        // 活动与健康查询共用路由、暂停判断和主线程约束，不创建替代身体。
        DefinitionId source = new DefinitionId(callerId);
        var request = ActivityHostProtobuf.decodeRequest(payload);
        var response = HealthHostResponse.newBuilder()
                .setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId(request.getRequestId());
        java.util.Optional<dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot> inspected;
        try {
            inspected = healthInspect(request.getSubjectId());
        } catch (BodyHealthHost.Rejected rejected) {
            return healthFailure(response, rejected.code());
        }
        if (inspected.isEmpty()) {
            return HealthHostProtobuf.encodeResponse(response.setUnbound(true /* unbound */).build());
        }
        if (!request.getActivity().getBodyCommand().getBodyId().equals(inspected.get().getId())) {
            return healthFailure(response, FailureCode.ACCESS_DENIED);
        }
        UUID subjectId = UUID.fromString(request.getSubjectId());
        HumanPlayerBody body = state.find(subjectId);
        ServerPlayer player = activeServer.getPlayerList().getPlayer(subjectId);
        try {
            var result = body.applyAddonActivity(millis(activeServer), source.value(), request.getActivity());
            if (result.hasFailure()) {
                return healthFailure(response, result.getFailure().getCode());
            }
            HumanTechniqueHost.recoverIfDead(player);
            return HealthHostProtobuf.encodeResponse(response.setBody(body.techniqueMessage()).build());
        } finally {
            state.setDirty();
        }
    }

    private record HealthSubject(ServerPlayer player, HumanPlayerBody body) {
    }

    private HealthSubject healthSubject(String subjectId) {
        // 此进程内接口只供可信附属使用；实际玩家仍须在线并由当前宿主唯一管理。null 是未绑定，拒绝抛带码异常。
        if (activeServer == null) {
            return null;
        }
        if (!activeServer.isSameThread()) {
            throw new BodyHealthHost.Rejected(FailureCode.ACCESS_DENIED);
        }
        UUID playerId;
        try {
            playerId = UUID.fromString(subjectId);
        } catch (IllegalArgumentException invalid) {
            return null;
        }
        ServerPlayer player = activeServer.getPlayerList().getPlayer(playerId);
        if (player == null) {
            return null;
        }
        if (failed.contains(playerId)) {
            throw new BodyHealthHost.Rejected(FailureCode.BODY_PAUSED);
        }
        if (state == null) {
            throw new BodyHealthHost.Rejected(FailureCode.INTERNAL_ERROR);
        }
        HumanPlayerBody body = state.find(playerId);
        if (body == null) {
            return null;
        }
        return new HealthSubject(player, body);
    }

    private java.util.Optional<dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot> healthCommitted(
            String subjectId) {
        // 已提交的身体：不结清、不标脏；版本没变时给同一份消息。
        HealthSubject subject = healthSubject(subjectId);
        if (subject == null) {
            return java.util.Optional.empty();
        }
        return java.util.Optional.of(subject.body().techniqueMessage());
    }

    private java.util.Optional<dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot> healthInspect(
            String subjectId) {
        // 结清到当前世界时钟再给身体；消息按版本缓存，不每次整份重转。
        HealthSubject subject = healthSubject(subjectId);
        if (subject == null) {
            return java.util.Optional.empty();
        }
        HumanPlayerBody body = subject.body();
        try {
            body.settle(millis(activeServer));
            HumanTechniqueHost.recoverIfDead(subject.player());
            return java.util.Optional.of(body.techniqueMessage());
        } catch (RuntimeException failure) {
            fail(subject.player(), failure);
            throw new BodyHealthHost.Rejected(FailureCode.INTERNAL_ERROR);
        } finally {
            // 时间结算也可能产生持久化变化。
            state.setDirty();
        }
    }

    private HealthHostResponse health(HealthHostRequest request) {
        // 已校验的请求：查询走 healthInspect；做功和健康效果在这里。
        var response = HealthHostResponse.newBuilder()
                .setProtocolVersion(1)
                .setRequestId(request.getRequestId());
        HealthSubject subject;
        try {
            if (request.hasInspect()) {
                return healthInspect(request.getSubjectId())
                        .map(body -> response.setBody(body).build())
                        .orElseGet(() -> response.setUnbound(true /* unbound */).build());
            }
            subject = healthSubject(request.getSubjectId());
        } catch (BodyHealthHost.Rejected rejected) {
            return failed(response, rejected.code());
        }
        if (subject == null) {
            return response.setUnbound(true /* unbound */).build();
        }
        return applyHealthOperation(request, response, subject.body(), subject.player());
    }

    private HealthHostResponse applyHealthOperation(HealthHostRequest request, HealthHostResponse.Builder response,
                                                    HumanPlayerBody body, ServerPlayer player) {
        // 已绑定身份只能操作其实际身体；不能利用可信入口读取或伤害另一名玩家。
        RequestEnvelope operation;
        if (request.hasExertion()) {
            operation = request.getExertion();
        } else {
            operation = request.getEffect();
        }
        if (!operation.getBodyCommand().getBodyId().equals(body.snapshot().id().value())) {
            return failed(response, FailureCode.ACCESS_DENIED);
        }
        try {
            long nowMillis = millis(activeServer);
            var result = submitHealthOperation(request, response, body, player, nowMillis);
            if (result.hasFailure()) {
                return failed(response, result.getFailure().getCode());
            }
            HumanTechniqueHost.recoverIfDead(player);
            return response.setBody(body.techniqueMessage()).build();
        } catch (RuntimeException failure) {
            fail(player, failure);
            return failed(response, FailureCode.INTERNAL_ERROR);
        } finally {
            // 时间结算也可能产生持久化变化；业务拒绝不能丢掉已经推进的权威游标。
            state.setDirty();
        }
    }

    private ResponseEnvelope submitHealthOperation(
            HealthHostRequest request, HealthHostResponse.Builder response, HumanPlayerBody body,
            ServerPlayer player, long nowMillis) {
        // 普通做功不生成健康效果回执；健康效果成功后才发布固定回执与死亡动画状态。
        if (request.hasExertion()) {
            return body.applyExertion(nowMillis, request.getExertion());
        }
        var result = body.applyHealth(nowMillis, request.getEffect());
        if (!result.hasFailure()) {
            response.setHealth(body.healthReceipt(request.getRequestId()));
            if (body.snapshot().vitality().dead()) {
                animations.stop(player);
            }
        }
        return result;
    }

    private FailureCode debugQi(ServerPlayer player, DebugQi request) {
        // 调试附属已检查权限；提交、存档标记与身体推送沿用 OP 真元命令的同一路径。
        if (!player.level().getServer().isSameThread()) {
            return FailureCode.ACCESS_DENIED;
        }
        if (state == null || failed.contains(player.getUUID())) {
            return FailureCode.BODY_NOT_FOUND;
        }
        HumanPlayerBody body = state.find(player.getUUID());
        if (body == null) {
            return FailureCode.BODY_NOT_FOUND;
        }
        FailureCode failure = body.debugQi(millis(player.level().getServer()), request);
        state.setDirty();
        body.publishGathering();
        return failure;
    }

    private HumanPlayerBody requireBody(UUID playerId) {
        // 必装宿主未完成加载是接线错误，不能临时创建另一个身体掩盖问题。
        HumanPlayerBody body = state == null ? null : state.find(playerId);
        if (body == null || failed.contains(playerId)) {
            throw HumanErrors.invalid(HumanErrors.BODY_MISSING);
        }
        return body;
    }

    private static byte[] healthFailure(HealthHostResponse.Builder response, FailureCode code) {
        return HealthHostProtobuf.encodeResponse(failed(response, code));
    }

    private static HealthHostResponse failed(HealthHostResponse.Builder response, FailureCode code) {
        // 保留公共失败码，调用方可区分未绑定与已认领后被拒绝。
        RequestFailure failure = RequestFailure.newBuilder()
                .setCode(code)
                .build();
        return response.setFailure(failure).build();
    }

    private static void cleanOnlinePlayers(MinecraftServer server, Consumer<ServerPlayer> cleanup) {
        // 单个身体的清理失败要留下身份和堆栈，其余玩家和世界仍须完成停服保存。
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            try {
                cleanup.accept(player);
            } catch (RuntimeException failure) {
                LOG.error(HumanErrors.STOP_CLEANUP_FAILED + ": " + player.getUUID(), failure);
            }
        }
    }

    private void leave(ServerPlayer player, MinecraftServer server) {
        // 功法库已完成取消和组织效果清理，晚到的断线回调可以安全重复释放。
        UUID playerId = player.getUUID();
        HumanBreathingPractice.end(player);
        HumanTechniqueHost.disconnect(playerId);
        if (state != null && observers.containsKey(playerId) && !failed.contains(playerId)) {
            try {
                HumanPlayerBody body = state.find(playerId);
                if (body != null) {
                    long now = millis(server);
                    if (!sleep.inBed(playerId)) {
                        // 清醒着下线照旧结束自动吐纳；躺着下线的留着，再进来起床后接上。
                        body.forgetBreathing();
                    }
                    body.disconnectGathering(now);
                    body.observe(now, HumanPlayerBody.Motion.IDLE);
                    body.settle(now);
                    state.setDirty();
                }
            } catch (RuntimeException failure) {
                fail(player, failure);
            }
        }
        observers.remove(playerId);
        sleep.forget(playerId);
        HumanWhetstone.forget(playerId);
        refreshBodyView(playerId);
        sentStructures.remove(playerId);
        receipts.forget(playerId);
        watching.remove(playerId);
        introspecting.remove(playerId);
        gatheringPackets.remove(playerId);
        animations.stop(player);
    }

    private void revive(ServerPlayer player) {
        // 同 UUID 继续使用原身体，复活失败仍走统一宿主错误处理。
        try {
            HumanPlayerBody body = requireBody(player.getUUID());
            body.forgetBreathing();
            if (!body.snapshot().vitality().dead()) {
                return;
            }
            HumanTechniqueHost.recoverIfDead(player);
            double spent = body.revive(millis(player.level().getServer()));
            state.setDirty();
            player.sendOverlayMessage(HumanRevival.paidInFull(spent)
                    ? Component.literal(HumanRevival.message()) : Component.translatable(HumanHints.REVIVAL_LITTLE_LEFT));
            // 聊天栏一句虚弱的身体感觉：现在挨一下就会死，先躲、先养（用户 12-04 定，死线不改）。
            HumanRevivalLines.say(player);
            HumanHints.revived(player);
        } catch (RuntimeException failure) {
            fail(player, failure);
        }
    }

    private void resetGathering(ServerPlayer player) {
        // 换维度和重生时结束旧场景；新会话必须由玩家重新开始，不能沿用旧动画或吸气输入。
        animations.stop(player);
        HumanPlayerBody body = state == null ? null : state.find(player.getUUID());
        if (body == null || failed.contains(player.getUUID())) {
            return;
        }
        try {
            long nowMillis = millis(player.level().getServer());
            HumanBreathingPractice.end(player);
            state.bindReleaseSink(player);
            receipts.forget(player.getUUID());
            body.connectGathering(nowMillis, response -> sendGathering(player, response));
            body.observe(nowMillis, HumanPlayerBody.Motion.IDLE);
            observers.put(player.getUUID(), new HumanMovementObserver());
            state.selectEnvironment(player, nowMillis);
            body.publishGathering();
            // 内观订阅跟着客户端的经脉窗、操作窗走，这里不动；每份视图推送时都重查内观权限。
            // 重生时连接还指着旧实体，下面的进度同步到不了客户端，丢掉订阅客户端也不会重订。
            refreshBodyView(player.getUUID());
            progressionHost.publishProgress(player);
            state.setDirty();
        } catch (RuntimeException failure) {
            fail(player, failure);
        }
    }

    private boolean rejoinGathering(ServerPlayer player, HumanPlayerBody body, long millis) {
        // 岔气断开的修炼场景等岔气过了接回来，不接的话再开吐纳会一直回忙。只接空场景，打断的吐纳由玩家自己再开。
        // 躺着的由起床接，死了的由重生接。
        if (body.gatheringConnected() || sleep.inBed(player.getUUID()) || body.snapshot().vitality().dead()
                || HumanDazeWinding.active(player)) {
            return false;
        }
        receipts.forget(player.getUUID());
        body.connectGathering(millis, response -> sendGathering(player, response));
        body.publishGathering();
        return true;
    }

    private void changeDimension(ServerPlayer player) {
        // 交接回调位于目标世界，先以身体当前保存的源维度倍率结算到交接时刻。
        if (state != null && !failed.contains(player.getUUID())) {
            state.selectEnvironment(player, millis(player.level().getServer()));
            HumanPlayerBody body = state.find(player.getUUID());
            if (body != null && !sleep.inBed(player.getUUID())) {
                // 清醒着换维度照旧结束自动吐纳；从床上被带走的，起身后照样接上。
                body.forgetBreathing();
            }
        }
        resetGathering(player);
    }

    private static final int GROWTH_SYNC_TICKS = 1200;

    private void tick(MinecraftServer server) {
        // 每 tick 只采样位置并检查边界；身体纯计算在动作切换、每秒负载或已有事件时执行。
        if (state == null) {
            return;
        }
        long millis = millis(server);
        if (server.getTickCount() % 20 == 0) {
            gatheringPackets.clear();
        }
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            UUID id = player.getUUID();
            HumanMovementObserver observer = observers.get(id);
            if (observer == null || failed.contains(id)) {
                continue;
            }
            try {
                HumanPlayerBody body = state.find(id);
                HumanTechniquePresentation.refreshGuard(player);
                // 先用旧区域完成刚过去的呼吸区间，再切换位置与结算运动，避免新位置追溯摄入。
                boolean breathingChanged = body.advanceGathering(millis);
                state.selectEnvironment(player, millis);
                if (HumanTechniqueHost.consumeImpulseMovement(id)) {
                    observer.ignoreNextMovement();
                }
                HumanPlayerBody.Motion motion = observer.sample(player);
                boolean changed = body.observe(millis, motion, observer.moved());
                changed |= sleep.tick(player, body, millis, server.getTickCount());
                changed |= rejoinGathering(player, body, millis);
                HumanTempo.update(player, body.snapshot(), millis);
                HumanTechniqueHost.recoverIfDead(player);
                if (changed || breathingChanged) {
                    animations.synchronize(player, body.motion(), body.breathingActive(), body.breathingAutomatic());
                }
                if (changed && !breathingChanged) {
                    body.publishGathering();
                }
                if (changed || breathingChanged) {
                    state.setDirty();
                }
                // UI 为必装接线，按身体版本推送、每 5 tick 最多一次；缺少接收通道不能静默跳过。
                requireChannel(player, MeridianChannels.BODY_VIEW);
                if (sentRevisions.getOrDefault(id, -1L) != body.snapshot().revision()
                        && bodyViewDue(id, server.getTickCount())) {
                    var projection = dev.kizuna.meridian.human.server.HumanCultivation.bodyView(body.snapshot());
                    publishBodyView(player, projection);
                }
                // 永久成长每分钟懒结算一次（巩固、部位上限同步）；没有成长账的身体直接跳过。
                if (server.getTickCount() % GROWTH_SYNC_TICKS == 0) {
                    body.syncGrowth(millis);
                }
                // 修炼进度每秒按身体现状判断一次。
                if (server.getTickCount() % SharedConstants.TICKS_PER_SECOND == 0) {
                    CultivationStateTrigger.TRIGGER.trigger(player, body.snapshot());
                }
                receipts.due(id, server.getTickCount()).ifPresent(receipt -> sendReceipt(player, receipt));
                if (watching.contains(id) && (changed || server.getTickCount() % 20 == 0)) {
                    player.sendOverlayMessage(Component.literal(HumanNumbers.summary(body)));
                }
            } catch (RuntimeException failure) {
                fail(player, failure);
            }
        }
        state.renewEnvironment(millis);
        state.flushHandoffs(stateFile(server));
    }

    private void sendGathering(ServerPlayer player, GatheringResponse response) {
        // 动画读取服务端确认的吐纳状态，独立于 UI 接收器；客户端播放回执不改变身体。
        if (response.hasView() && response.getView().hasBreathing()) {
            HumanPlayerBody body = state.find(player.getUUID());
            animations.synchronize(player, body.motion(), response.getView().getBreathing().getActive(),
                    response.getView().getBreathing().getAutomatic());
        }
        // 关闭连接无需发送；回执不带身体，连续推送限频，见 HumanGatheringReceipts。
        if (player.connection.isAcceptingMessages()) {
            int tick = player.level().getServer().getTickCount();
            receipts.offer(player.getUUID(), response, tick).ifPresent(receipt -> sendReceipt(player, receipt));
        }
    }

    private void sendReceipt(ServerPlayer player, GatheringResponse receipt) {
        // 延后发送的回执也按此刻的权限过滤，基础吐纳只需要呼吸视图。
        requireChannel(player, MeridianChannels.GATHERING_RESPONSE);
        var body = state.find(player.getUUID());
        var visible = body.visibleGathering(receipt);
        ServerPlayNetworking.send(player, MeridianChannels.GATHERING_RESPONSE.payload(visible.toByteArray()));
    }

    private void publishBodyView(ServerPlayer player, dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot body) {
        // 身体和操作目录按同一版本一起发布，持续吐纳时也能立即使用当前开脉条件。
        // 开脉规则是固定内容：客户端手里的规则和这次视图要的一样时不再重发。
        UUID id = player.getUUID();
        boolean internalView = internalView(player);
        var update = BodyViewUpdate.newBuilder()
                .setProtocolVersion(1)
                .setBody(body)
                .setPresentationResource("meridian_human:meridian/adult.pb")
                .setIntrospection(internalView);
        // 构型很少变，客户端手里那份一样就不再带。
        BodyStructure structure = body.getStructure();
        if (structure.equals(sentStructures.get(id))) {
            update.getBodyBuilder().clearStructure();
            update.setStructureOmitted(true);
        }
        OpeningRules wanted = OpeningRules.CLEARED;
        if (internalView) {
            var rules = HumanContent.bundle().getOpeningRulesList();
            update.addOperations(dev.kizuna.meridian.human.server.HumanOpeningViews.update(body, rules));
            wanted = OpeningRules.ALL;
        }
        boolean rulesChanged = openingRules.get(id) != wanted;
        if (rulesChanged) {
            update.setOpening(openingOptions(wanted));
        }
        sendBodyView(player, update.build());
        if (rulesChanged) {
            openingRules.put(id, wanted);
        }
        sentStructures.put(id, structure);
        sentRevisions.put(id, body.getRevision());
        bodyViewTicks.put(id, player.level().getServer().getTickCount());
    }

    private static MeridianOpeningOptions openingOptions(OpeningRules rules) {
        // 内观视图带全部开脉规则；外部视图发空表，撤掉客户端手里的规则。
        if (rules == OpeningRules.CLEARED) {
            return MeridianOpeningOptions.getDefaultInstance();
        }
        return MeridianOpeningOptions.newBuilder()
                .addAllRules(HumanContent.bundle().getOpeningRulesList())
                .build();
    }

    private boolean internalView(ServerPlayer player) {
        // 订阅了内观、进度也允许内观的玩家才拿内部视图。
        return introspecting.contains(player.getUUID()) && progressionHost.canInspect(player);
    }

    private boolean bodyViewDue(UUID playerId, int tick) {
        // 距上次推送满 5 tick 才再推；刚登录、订阅或进度变化后的第一份不等。
        Integer last = bodyViewTicks.get(playerId);
        return last == null || tick - last >= BODY_VIEW_INTERVAL_TICKS;
    }

    private void refreshBodyView(UUID playerId) {
        // 登录、订阅、进度变化、换维度和断线后忘掉客户端手里的视图：下一份不等限频、开脉规则重新带上。
        sentRevisions.remove(playerId);
        bodyViewTicks.remove(playerId);
        openingRules.remove(playerId);
    }

    /** 客户端手里的开脉规则：内观视图是全部规则，外部视图是空表。 */
    private enum OpeningRules {
        CLEARED,
        ALL
    }

    private void sendBodyView(ServerPlayer player, BodyViewUpdate update) {
        // 订阅回执和身体投影共享固定响应通道，身份由当前连接决定。
        requireChannel(player, MeridianChannels.BODY_VIEW);
        ServerPlayNetworking.send(player, MeridianChannels.BODY_VIEW.payload(update.toByteArray()));
    }

    private void requireChannel(ServerPlayer player, ProtobufChannel channel) {
        // 握手完成后的响应始终使用固定接收人，不以客户端 body ID 选择连接。
        if (!ServerPlayNetworking.canSend(player, channel.type())) {
            throw new IllegalStateException(HumanErrors.UI_CHANNEL_MISSING + ": " + channel.type().id());
        }
    }

    private boolean acceptsInput(ProtobufChannel channel, ProtobufChannel.Payload packet, ServerPlayer player) {
        // 空包、超长包、已关闭连接与暂停的身体直接丢弃；四条请求通道共用每秒 40 次的连接限流。
        if (!channel.accepts(packet) || !player.connection.isAcceptingMessages() || state == null
                || failed.contains(player.getUUID())) {
            return false;
        }
        return gatheringPackets.merge(player.getUUID(), 1, Integer::sum) <= 40;
    }

    private void registerCommands() {
        // body status/tissue、opening 与 watch body 挂在 Framework 的 /meridian 注册点；玩家查看自己的身体为权限 0，
        // 查看他人另要权限 2。没有设置疲劳或自报动作的普通玩家命令。
        MeridianCommands.register(MeridianCommands.Branch.BODY, "status", MeridianCommands.PLAYER, (node, context) ->
                MeridianCommands.optionalEntity(node, (parent, target) -> {
                    parent.executes(command -> status(command.getSource(), target.resolve(command)));
                    HumanBodyStatus.attachDetail(parent, target);
                }));
        MeridianCommands.register(MeridianCommands.Branch.BODY, "tissue", MeridianCommands.PLAYER, (node, context) -> {
            // 组织 ID 在前、可选目标在后（对照表 #5）；补全用执行者实际身体的组织，改造后自动反映新构型。
            var tissue = Commands.argument("id", StringArgumentType.word()).suggests((command, builder) -> {
                HumanPlayerBody body = state == null || command.getSource().getPlayer() == null ? null
                        : state.find(command.getSource().getPlayer().getUUID());
                if (body != null) {
                    for (var definition : body.snapshot().structure().tissues()) {
                        if (definition.id().value().startsWith(builder.getRemaining())) {
                            builder.suggest(definition.id().value());
                        }
                    }
                }
                return builder.buildFuture();
            });
            MeridianCommands.optionalEntity(tissue, (parent, target) -> parent.executes(command -> inspect(
                    command.getSource(), target.resolve(command), StringArgumentType.getString(command, "id"))));
            node.then(tissue);
        });

        // 开脉：/meridian opening 本身显示状态，start/pause 只作用于执行者本人。
        MeridianCommands.registerBranchCommand(MeridianCommands.Branch.OPENING, MeridianCommands.PLAYER,
                command -> opening(command.getSource(), "status", null));
        MeridianCommands.register(MeridianCommands.Branch.OPENING, "pause", MeridianCommands.PLAYER, (node, context) ->
                node.executes(command -> opening(command.getSource(), "pause", null)));
        MeridianCommands.register(MeridianCommands.Branch.OPENING, "start", MeridianCommands.PLAYER, (node, context) ->
                node.then(Commands.argument("meridian", StringArgumentType.word())
                        .suggests((command, builder) -> {
                            // 补全来自当前身体，经脉替换后不会继续显示不存在的目标。
                            HumanPlayerBody body = state == null || command.getSource().getPlayer() == null ? null
                                    : state.find(command.getSource().getPlayer().getUUID());
                            if (body != null) {
                                for (var meridian : body.snapshot().structure().meridians()) {
                                    if (meridian.id().value().startsWith(builder.getRemaining())) {
                                        builder.suggest(meridian.id().value());
                                    }
                                }
                            }
                            return builder.buildFuture();
                        }).executes(command -> opening(command.getSource(), "start",
                                StringArgumentType.getString(command, "meridian")))));

        // 下肢余力实时观察登记为 watch 的 body 频道，开关与可选目标由注册点生成。
        MeridianCommands.registerWatchChannel("body", MeridianCommands.PLAYER, this::watch);
    }

    private int status(CommandSourceStack source, Entity target) throws CommandSyntaxException {
        // 玩家目标显示人体摘要；其他实体交给登记的身体视图（类人生物由 Threatening 提供）。
        if (target instanceof ServerPlayer player) {
            return inspect(source, player, null);
        }
        if (HumanBodyStatus.showOther(source, target)) {
            return 1;
        }
        source.sendFailure(Component.translatable(HumanLang.STATUS_NO_BODY, target.getDisplayName()));
        return 0;
    }

    private int inspect(CommandSourceStack source, Entity target, String tissueId) {
        // 人体数值只属于玩家；查看时把尚未结算的最后一个区间结清，使显示值对应本次服务端模拟时间。
        if (!(target instanceof ServerPlayer player)) {
            source.sendFailure(Component.translatable(HumanLang.TARGET_NOT_PLAYER, target.getDisplayName()));
            return 0;
        }
        HumanPlayerBody body = state == null ? null : state.find(player.getUUID());
        if (body == null || failed.contains(player.getUUID())) {
            source.sendSystemMessage(Component.literal(HumanErrors.BODY_MISSING));
            return 0;
        }
        try {
            body.settle(millis(player.level().getServer()));
            state.setDirty();
            source.sendSystemMessage(Component.literal(tissueId == null ? HumanNumbers.summary(body)
                    : HumanNumbers.tissue(body.snapshot(), tissueId)));
            if (tissueId == null) {
                // 总览末尾附加目标玩家行走负荷提供者的说明；查看单个组织时不附加。
                HumanMovementLoads.status(player)
                        .ifPresent(line -> source.sendSystemMessage(Component.literal(line)));
            }
            return 1;
        } catch (IllegalArgumentException failure) {
            source.sendSystemMessage(Component.literal(failure.getMessage()));
            return 0;
        }
    }

    private int opening(CommandSourceStack source, String operation, String meridianId) throws CommandSyntaxException {
        // 玩家入口只选择规则和目标，所有资源与条件都由 Framework 权威检查。
        ServerPlayer player = source.getPlayerOrException();
        HumanPlayerBody body = state == null ? null : state.find(player.getUUID());
        if (body == null || failed.contains(player.getUUID())) {
            player.sendSystemMessage(Component.literal(HumanErrors.BODY_MISSING));
            return 0;
        }
        try {
            long now = millis(player.level().getServer());
            FailureCode failure = FailureCode.FAILURE_CODE_UNSPECIFIED;
            if (operation.equals("start")) {
                failure = body.startOpening(now, meridianId);
            } else if (operation.equals("pause")) {
                failure = body.pauseOpening(now);
            } else {
                body.settle(now);
            }
            state.setDirty();
            if (failure != FailureCode.FAILURE_CODE_UNSPECIFIED) {
                player.sendSystemMessage(Component.literal(HumanErrors.openingRejected(failure)));
                return 0;
            }
            player.sendSystemMessage(Component.literal(HumanOpeningNumbers.summary(body.snapshot())));
            return 1;
        } catch (RuntimeException failure) {
            fail(player, failure);
            return 0;
        }
    }

    private int watch(CommandSourceStack source, Collection<? extends Entity> targets,
                      MeridianCommands.WatchSwitch watchSwitch) {
        // 实时观察仅选择输出，不触发额外做功或建立另一份玩家状态；只有玩家有动作栏，非玩家目标跳过。
        int changed = 0;
        for (Entity target : targets) {
            if (!(target instanceof ServerPlayer player)) {
                continue;
            }
            if (watchSwitch == MeridianCommands.WatchSwitch.ON) {
                watching.add(player.getUUID());
            } else {
                watching.remove(player.getUUID());
                player.sendOverlayMessage(Component.empty());
            }
            changed++;
        }

        // 一个玩家都没有选中时报告第一个目标，避免静默成功。
        if (changed == 0) {
            source.sendFailure(Component.translatable(HumanLang.TARGET_NOT_PLAYER,
                    targets.iterator().next().getDisplayName()));
            return 0;
        }
        source.sendSystemMessage(Component.translatable(watchSwitch == MeridianCommands.WatchSwitch.ON
                ? HumanLang.WATCH_BODY_ON : HumanLang.WATCH_BODY_OFF));
        return changed;
    }

    private void fail(ServerPlayer player, RuntimeException failure) {
        // 单个身体失败后保留现场并暂停，避免逐 tick 重复扣费、刷屏或自动重置存档。
        animations.stop(player);
        if (failed.add(player.getUUID())) {
            LOG.error(HumanErrors.HOST_FAILED + ": " + player.getUUID(), failure);
            player.sendSystemMessage(Component.literal(HumanErrors.HOST_RECOVERY));
        }
    }

    static Path stateFile(MinecraftServer server) {
        // 身体世界存档沿用原来的位置，世界保存与 tick 末交接写同一个文件。
        return server.getWorldPath(LevelResource.ROOT).resolve("data/meridian_human.dat");
    }

    private static HumanWorldState loadState(Path file) {
        // 读取或校验失败时记录原因并返回 null，身体全部暂停，等待人工处理存档。
        try {
            return HumanWorldState.load(file);
        } catch (IOException | RuntimeException invalid) {
            LOG.error(HumanErrors.INVALID_SAVED_BODY, invalid);
            return null;
        }
    }

    private static long millis(MinecraftServer server) {
        // 主世界累计时间不受昼夜 /time set 影响；服务器暂停时模拟时间同步停止。
        return Math.multiplyExact(server.overworld().getGameTime(), 50);
    }
}
