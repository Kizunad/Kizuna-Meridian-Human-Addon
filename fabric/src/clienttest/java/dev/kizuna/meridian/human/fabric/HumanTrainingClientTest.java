package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.HealthMessages.FatigueRelief;
import dev.kizuna.meridian.protocol.pb.HealthMessages.RestoreFatigue;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastPhase;
import dev.kizuna.playeranimation.client.PlayerAnimationClient;
import dev.kizuna.playeranimation.client.PlayerPlayback;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * 练身卷两门的实拍：真起式举石锁、铁砂掌，录起势和两遍循环，再打断起手录收势，核 PA 先播保持动作、停下后接放 {@code _exit}。
 *
 * <p>功法在 Basic 的练身卷里，要带 Basic 的树一起跑（kz client … guard --with wt-basic…）。每刻侧面、正面各截一张，
 * 每五刻截一张第一人称；拼片时按文件名排序。录制时世界刻冻住、每帧走一刻，一帧正好一刻（20 帧每秒即原速）。只在 {@code -Dmeridian.human.testTraining=true} 时由
 * {@link HumanGuardClientTest} 转进来。</p>
 */
final class HumanTrainingClientTest {
    private static final Path REPORT = Path.of("../training-client-results.txt");
    private static final String LIFT = "meridian_basic_techniques:stone_lock_lift";
    private static final String PALM = "meridian_basic_techniques:sand_palm";
    private static final int STAND_Y = 65;
    private static final int SETTLE_TICKS = 40;
    private static final int EQUIP_TICKS = 10;
    private static final int FIRST_PERSON_EVERY = 5;
    private static final int EXIT_TICKS = 30;
    /** 健康入口一笔卸疲劳最多带这么多个目标。 */
    private static final int MAX_FATIGUE_DOSES = 32;
    /** 收势要在打断后这么多刻内出现在客户端。 */
    private static final int EXIT_DEADLINE_TICKS = 6;
    /** 停下后逐刻把 PA 在播剪辑写进结果文件，这么多刻。 */
    private static final int TRACE_TICKS = 16;
    /** 砂盆在玩家正前方这一格；玩家贴着砂盆的碰撞箱站，盆心离人约 0.74 格（碰撞箱从 1 像素起，人半宽 0.3）。 */
    private static final BlockPos BASIN = new BlockPos(0, STAND_Y, 1);
    private static final double BASIN_STAND_Z = 1 + 1.0 / 16 - 0.3 - 0.001;
    /** 侧面架子离人这么远；侧面用第三人称背后镜头，镜头再往东退约 4 格，实际约 4.8 格外看人。 */
    private static final double CAMERA_EAST = 0.8;
    private static final float CAMERA_YAW = 90;
    private static final float CAMERA_PITCH = 12;

    /**
     * 一门练法的拍法：功法 ID、PA 保持动作、录几刻保持（起势加两遍循环多一点）、站哪、正面镜头往下看多少、要不要摆砂盆。
     */
    private record Drill(String tag, String technique, String hold, int holdTicks, int exitLength, double standZ,
                         boolean basin) {
        String exit() {
            return hold + "_exit";
        }
    }

    private static final List<Drill> DRILLS = List.of(
            new Drill("lift", LIFT, "stone_lock_lift", 10 + 2 * 48 + 8, 10, 0.5, false /* basin */),
            new Drill("palm", PALM, "sand_palm_strike", 10 + 2 * 36 + 8, 12, BASIN_STAND_Z, true /* basin */));

    /** 一个机位：文件名里的标记、原版镜头模式、是不是借侧面隐身架子的眼睛看。 */
    private record View(String tag, CameraType type, boolean side) { }

    // 侧面用架子的第三人称背后镜头（架子隐身，画面里只有人和器械）；原版此时不画本地玩家，靠测试 mixin 的 SideCamera 开关补画。
    private static final View SIDE = new View("sd", CameraType.THIRD_PERSON_BACK, true /* side */);
    private static final View FRONT = new View("fr", CameraType.THIRD_PERSON_FRONT, false /* side */);
    private static final View FIRST = new View("fp", CameraType.FIRST_PERSON, false /* side */);

    private HumanTrainingClientTest() {
        // 只有静态入口。
    }

    /** 建平地世界，两门各拍一遍，结果写进运行目录上一层的结果文件。 */
    static void run(ClientGameTestContext context) {
        var lines = new ArrayList<String>();
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            prepare(context, world);
            for (Drill drill : DRILLS) {
                lines.add(shoot(context, world.getServer(), drill));
            }
            context.runOnClient(client -> client.setCameraEntity(client.player));
            report(lines, null);
        } catch (RuntimeException | Error failure) {
            report(lines, failure.toString());
            throw failure;
        }
    }

    private static void prepare(ClientGameTestContext context, TestSingleplayerContext world) {
        // 石板平地、正午、晴天，玩家生存模式无敌，学会两门；聊天隐藏，画面里只有人和器械。
        world.getConnection().waitForChunksRender();
        TestServerContext server = world.getServer();
        server.runCommand("fill -8 64 -6 8 90 8 air");
        server.runCommand("fill -8 64 -6 8 64 8 smooth_stone");
        server.runCommand("time set noon");
        server.runCommand("weather clear");
        server.runOnServer(host -> {
            ServerPlayer player = player(host);
            player.setGameMode(GameType.SURVIVAL);
            player.setInvulnerable(true /* invulnerable */);
            DRILLS.forEach(drill -> TechniqueFabric.service().learn(player.getUUID(), drill.technique()));
        });
        context.runOnClient(client -> client.options.chatVisibility().set(ChatVisiblity.HIDDEN));
        context.waitTicks(SETTLE_TICKS);
    }

    private static String shoot(ClientGameTestContext context, TestServerContext server, Drill drill) {
        // 摆场景、起式，录保持段；打断起手后录收势。保持段里客户端要一直在播保持动作，打断后几刻内要播到收势。
        server.runOnServer(host -> stage(host, drill));
        server.runOnServer(HumanTrainingClientTest::rest);
        context.getInput().lookAt(0, 0);
        int camera = server.computeOnServer(host -> spawnCamera(host, drill));
        context.waitFor(client -> client.level.getEntity(camera) != null);
        context.waitTicks(EQUIP_TICKS);
        freeze(context, server, true /* frozen */);
        try {
            return record(context, server, drill, camera);
        } finally {
            freeze(context, server, false /* frozen */);
            server.runOnServer(host -> clear(host, camera));
        }
    }

    private static String record(ClientGameTestContext context, TestServerContext server, Drill drill, int camera) {
        // 世界冻着起式，之后每帧截完再让世界走一刻：截图本身要等几刻读回画面，不冻的话一帧跨四五刻，收势只剩一两帧。
        var cast = server.computeOnServer(host -> HumanGuardTestCatalog.start(player(host), drill.technique()));
        check(cast.getPhase() == CastPhase.WARMUP, drill.tag() + " 起式失败：" + cast);
        String castId = cast.getCastId();
        int frame = 0;
        int holdSeen = 0;
        for (int tick = 0; tick < drill.holdTicks(); tick++, frame++) {
            shots(context, drill, camera, frame);
            if (playing(context, drill.hold())) {
                holdSeen++;
            }
            step(context, server);
        }
        check(holdSeen > drill.holdTicks() / 2, drill.tag() + " 保持动作没在播：" + holdSeen + "/" + drill.holdTicks());
        boolean interrupted = server.computeOnServer(host ->
                TechniqueFabric.service().interruptWarmup(player(host).getUUID(), castId));
        check(interrupted, drill.tag() + " 打断起手没成");
        int exitAt = -1;
        int exitTicks = 0;
        var trace = new StringBuilder();
        for (int tick = 0; tick < EXIT_TICKS; tick++, frame++) {
            shots(context, drill, camera, frame);
            if (playing(context, drill.exit())) {
                exitTicks++;
                if (exitAt < 0) {
                    exitAt = tick;
                }
            }
            if (tick < TRACE_TICKS) {
                trace.append("\n  ").append(tick).append(": ").append(context.computeOnClient(HumanTrainingClientTest::active));
            }
            step(context, server);
        }
        check(exitAt >= 0 && exitAt <= EXIT_DEADLINE_TICKS, drill.tag() + " 停下后没接放收势：" + exitAt);
        check(exitTicks >= drill.exitLength() - 2, drill.tag() + " 收势没播完：" + exitTicks + "/" + drill.exitLength());
        return drill.tag() + " hold=" + holdSeen + "/" + drill.holdTicks() + " exitAt=" + exitAt
                + " exitTicks=" + exitTicks + " frames=" + frame + trace;
    }

    private static void freeze(ClientGameTestContext context, TestServerContext server, boolean frozen) {
        // 冻住或放开世界刻，等客户端也同步到这个状态；身体时钟、施放进度、PA 都按世界刻走，冻着时一起停。
        server.runCommand(frozen ? "tick freeze" : "tick unfreeze");
        context.waitFor(client -> client.level.tickRateManager().isFrozen() == frozen);
    }

    private static void step(ClientGameTestContext context, TestServerContext server) {
        // 冻着的世界往前走一刻，等客户端的世界刻也到了再截下一帧。
        long target = context.computeOnClient(client -> client.level.getGameTime()) + 1;
        server.runCommand("tick step 1");
        context.waitFor(client -> client.level.getGameTime() >= target
                && !client.level.tickRateManager().isSteppingForward());
    }

    private static void stage(MinecraftServer host, Drill drill) {
        // 举石锁：主手拿石锁站在原点；铁砂掌：主手空着，砂盆摆在正前方一格，人贴着砂盆站。都面朝 +Z。
        ServerPlayer player = player(host);
        player.teleportTo(0.5, STAND_Y, drill.standZ());
        player.setYRot(0);
        player.setXRot(0);
        ItemStack held = drill.basin() ? ItemStack.EMPTY : new ItemStack(HumanTrainingProps.STONE_LOCK_ITEM);
        player.setItemInHand(InteractionHand.MAIN_HAND, held);
        if (drill.basin()) {
            host.overworld().setBlockAndUpdate(BASIN, HumanTrainingProps.SAND_BASIN.defaultBlockState());
        }
    }

    private static void rest(MinecraftServer host) {
        // 每门从歇足的身子起：上一门练过的肌肉还带着疲劳，起式预检会拒。照睡满一觉的做法，走健康事务把所有组织、器官的疲劳卸光。
        ServerPlayer player = player(host);
        HumanPlayerBody body = HumanTechniqueHost.effectBody(player.getUUID());
        check(body != null, "玩家身体还没就绪");
        long millis = HumanTechniqueHost.nowMillis();
        body.settle(millis);
        var snapshot = BodyProtobuf.toMessage(body.snapshot());
        var doses = new ArrayList<FatigueRelief>();
        snapshot.getTissueStatesList().stream().filter(state -> state.getFatigue() > 0).forEach(state ->
                doses.add(FatigueRelief.newBuilder().setTissueId(state.getId()).setAmount(state.getFatigue()).build()));
        snapshot.getOrganStatesList().stream().filter(state -> state.getFatigueJoules() > 0).forEach(state ->
                doses.add(FatigueRelief.newBuilder().setOrganId(state.getId()).setAmount(state.getFatigueJoules()).build()));
        // 健康入口每笔最多收 32 个目标，分批提交，每批按当时的版本号。
        for (int from = 0; from < doses.size(); from += MAX_FATIGUE_DOSES) {
            var batch = RestoreFatigue.newBuilder().setSourceId(HumanSleep.SOURCE_ID)
                    .addAllDoses(doses.subList(from, Math.min(doses.size(), from + MAX_FATIGUE_DOSES)));
            var request = RequestEnvelope.newBuilder()
                    .setProtocolVersion(MeridianProtocol.VERSION)
                    .setRequestId(UUID.randomUUID().toString())
                    .setBodyCommand(BodyCommand.newBuilder().setRestoreFatigue(batch)
                            .setBodyId(body.snapshot().id().value())
                            .setExpectedRevision(body.snapshot().revision()))
                    .build();
            var response = body.applyHealth(millis, request);
            check(!response.hasFailure(), "卸疲劳被拒：" + response.getFailure());
        }
        HumanTechniqueHost.bodyChanged(player.getUUID());
    }

    private static int spawnCamera(MinecraftServer host, Drill drill) {
        // 隐身、不落地的盔甲架当侧面机位，在人和器械连线的正东，朝西略往下看。
        ServerPlayer player = player(host);
        double middleZ = drill.basin() ? (player.getZ() + BASIN.getZ() + 0.5) / 2 : player.getZ();
        var camera = new ArmorStand(EntityTypes.ARMOR_STAND, player.level());
        camera.snapTo(player.getX() + CAMERA_EAST, STAND_Y, middleZ, CAMERA_YAW, CAMERA_PITCH);
        camera.setYHeadRot(CAMERA_YAW);
        camera.setYBodyRot(CAMERA_YAW);
        camera.setInvisible(true /* invisible */);
        camera.setNoGravity(true /* noGravity */);
        player.level().addFreshEntity(camera);
        return camera.getId();
    }

    private static void clear(MinecraftServer host, int camera) {
        // 收掉机位和砂盆，下一门从干净场地起。
        var entity = host.overworld().getEntity(camera);
        if (entity != null) {
            entity.discard();
        }
        host.overworld().removeBlock(BASIN, false /* moving */);
    }

    private static void shots(ClientGameTestContext context, Drill drill, int camera, int frame) {
        // 这一刻侧面、正面各一张（不画界面），每五刻再补一张第一人称（画手和手里的石锁；PA 这两段不管第一人称，是原版拿法）。
        shot(context, SIDE, camera, false /* hud */, drill.tag() + "-" + SIDE.tag(), frame);
        shot(context, FRONT, camera, false /* hud */, drill.tag() + "-" + FRONT.tag(), frame);
        if (frame % FIRST_PERSON_EVERY == 0) {
            shot(context, FIRST, camera, true /* hud */, drill.tag() + "-" + FIRST.tag(),
                    frame / FIRST_PERSON_EVERY);
        }
        context.runOnClient(client -> {
            SideCamera.active = false;
            client.setCameraEntity(client.player);
        });
    }

    private static void shot(ClientGameTestContext context, View view, int camera, boolean hud,
                             String prefix, int frame) {
        // 换机位和界面显隐后截一张；侧面机位打开补画本地玩家的开关。俯仰一直是平视：改俯仰会发给服务端，侧面、正面里的人会跟着点头。
        context.runOnClient(client -> {
            client.options.setCameraType(view.type());
            if (view.side()) {
                aim(client.level.getEntity(camera));
            }
            SideCamera.active = view.side();
            client.setCameraEntity(view.side() ? client.level.getEntity(camera) : client.player);
            if (client.gui.hud.isHidden() == hud) {
                client.gui.hud.toggle();
            }
        });
        context.takeScreenshot(TestScreenshotOptions.of(String.format("training-%s-%04d", prefix, frame))
                .disableCounterPrefix());
    }

    private static void aim(Entity camera) {
        // 客户端的盔甲架不一定带上服务端摆的朝向，借它眼睛看之前在客户端再摆一次：朝西、略往下，当前刻与上一刻都摆，免得插值转头。
        camera.setYRot(CAMERA_YAW);
        camera.setXRot(CAMERA_PITCH);
        camera.yRotO = CAMERA_YAW;
        camera.xRotO = CAMERA_PITCH;
        camera.setYHeadRot(CAMERA_YAW);
    }

    private static boolean playing(ClientGameTestContext context, String clip) {
        // 读 PA 在客户端的真实播放实例：既验证收到了包，也验证资源进了播放。
        return context.computeOnClient(client -> playing(client, clip));
    }

    private static boolean playing(Minecraft client, String clip) {
        var playback = PlayerAnimationClient.PLAYBACK.player(client.player.getUUID());
        return playback != null && playback.hasActive(clip, PlayerPlayback.now(0));
    }

    private static String active(Minecraft client) {
        // 诊断收势只露一刻：列出本地玩家此刻在 PA 里有权重的全部剪辑（ID、剪辑秒、权重）和客户端世界刻。
        var playback = PlayerAnimationClient.PLAYBACK.player(client.player.getUUID());
        var line = new StringBuilder("t=" + client.level.getGameTime());
        if (playback != null) {
            playback.active(PlayerPlayback.now(0)).forEach(clip -> line.append(String.format(" %s@%.2f×%.2f",
                    clip.entry().id(), clip.time(), clip.weight())));
        }
        return line.toString();
    }

    private static ServerPlayer player(MinecraftServer host) {
        return host.getPlayerList().getPlayers().getFirst();
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }

    private static void report(List<String> lines, String failure) {
        // 首行给人看过没过，后面每门一行：保持段播到几刻、收势第几刻出现、录了几帧。
        var text = new StringBuilder("success=" + (failure == null) + "\nfailure=" + failure + "\n");
        lines.forEach(line -> text.append(line).append('\n'));
        try {
            Files.writeString(REPORT, text);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
