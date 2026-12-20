package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.human.fabric.client.DrillCameraFaults;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.HealthMessages.FatigueRelief;
import dev.kizuna.meridian.protocol.pb.HealthMessages.RestoreFatigue;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastPhase;
import dev.kizuna.meridian.technique.server.TechniqueState;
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
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.level.block.Blocks;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

/**
 * 练身卷六门的实拍：真起式举石锁、铁砂掌、平举水桶、蛙跳、踏阶、急踏调息，录起势和两遍循环
 * （急踏调息一圈 10 秒，只录一遍），再打断起手录收势，核 PA 先播保持动作、停下后接放 {@code _exit}。
 *
 * <p>功法在 Basic 的练身卷里，要带 Basic 的树一起跑（kz client … guard --with wt-basic…）。每刻侧面、正面各截一张，
 * 第一人称每刻开着界面、关掉界面各一张；拼片时按文件名排序。
 * 录制时世界刻冻住、每帧走一刻，一帧正好一刻（20 帧每秒即原速）。只在 {@code -Dmeridian.human.testTraining=true} 时由
 * {@link HumanGuardClientTest} 转进来。</p>
 */
final class HumanTrainingClientTest {
    private static final Path REPORT = Path.of("../training-client-results.txt");
    private static final String LIFT = "meridian_basic_techniques:stone_lock_lift";
    private static final String PALM = "meridian_basic_techniques:sand_palm";
    private static final String BUCKET = "meridian_basic_techniques:water_bucket_hold";
    private static final String FROG = "meridian_basic_techniques:frog_jump";
    private static final String STEP_UP = "meridian_basic_techniques:step_up";
    private static final String KNEES = "meridian_basic_techniques:high_knee_breath";
    private static final int STAND_Y = 65;
    private static final int SETTLE_TICKS = 40;
    private static final int EQUIP_TICKS = 10;
    private static final int EXIT_TICKS = 30;
    /** 健康入口一笔卸疲劳最多带这么多个目标。 */
    private static final int MAX_FATIGUE_DOSES = 32;
    /** 收势要在打断后这么多刻内出现在客户端。 */
    private static final int EXIT_DEADLINE_TICKS = 6;
    private static final long MILLIS_PER_TICK = 50;
    /** 等一门练法冷却好最多这么多刻；踏阶现在冷却 43 秒，即 860 刻。 */
    private static final int COOLDOWN_DEADLINE_TICKS = 1200;
    /** 停下后逐刻把 PA 在播剪辑写进结果文件，这么多刻。 */
    private static final int TRACE_TICKS = 16;
    /** 砂盆在玩家正前方这一格；玩家贴着砂盆的碰撞箱站，盆心离人约 0.74 格（碰撞箱从 1 像素起，人半宽 0.3）。 */
    private static final BlockPos BASIN = new BlockPos(0, STAND_Y, 1);
    private static final double BASIN_STAND_Z = 1 + 1.0 / 16 - 0.3 - 0.001;
    /** 踏阶的半格台阶也摆在砂盆那一格；人离台阶前沿 0.4 格，和 PA step_up 的落脚点对上。 */
    private static final double STEP_STAND_Z = 0.6;
    /** 侧面、正面镜头都略往下看，俯角和竖向视场角（度）。 */
    private static final float CAMERA_PITCH = 8;
    private static final float CAMERA_FOV = 30;

    /** 侧面、正面镜头的取景：对着人身上多高的一点（格）、离它多远。 */
    private enum Framing {
        /** 画面高约 2.6 格，站着的人占七成，站上半格台阶头也不出画。 */
        CLOSE(1.15, 4.8),
        /** 画面高约 2.9 格，站着的人占六成多，留出蛙跳腾空的高度。 */
        LEAP(1.25, 5.4);

        private final double aimHeight;
        private final double distance;

        /** 记下这种取景的对准高度和距离。 */
        Framing(double aimHeight, double distance) {
            this.aimHeight = aimHeight;
            this.distance = distance;
        }
    }

    /** 一门练法要的器械：主手拿什么、要不要在面前摆砂盆或台阶。 */
    private enum Prop {
        STONE_LOCK,
        SAND_BASIN,
        WATER_BUCKET,
        STEP,
        NONE;

        /** 这种器械开拍前塞进主手的东西；砂盆、台阶和徒手都空着手。 */
        ItemStack held() {
            return switch (this) {
                case STONE_LOCK -> new ItemStack(HumanTrainingProps.STONE_LOCK_ITEM);
                case WATER_BUCKET -> new ItemStack(Items.WATER_BUCKET);
                case SAND_BASIN, STEP, NONE -> ItemStack.EMPTY;
            };
        }
    }

    /**
     * 一门练法的拍法：功法 ID、PA 保持动作、录几刻保持（起势加两遍循环多一点）、收势几刻、站哪、带什么器械。
     */
    private record Drill(String tag, String technique, String hold, int holdTicks, int exitLength, double standZ,
                         Prop prop) {
        /** 会腾空的蛙跳退远一点拍，其余都用近景。 */
        Framing framing() {
            return technique.equals(FROG) ? Framing.LEAP : Framing.CLOSE;
        }

        String exit() {
            return hold + "_exit";
        }
    }

    private static final List<Drill> DRILLS = List.of(
            new Drill("lift", LIFT, "stone_lock_lift", 10 + 2 * 48 + 8, 10, 0.5, Prop.STONE_LOCK),
            new Drill("palm", PALM, "sand_palm_strike", 10 + 2 * 36 + 8, 12, BASIN_STAND_Z, Prop.SAND_BASIN),
            new Drill("bucket", BUCKET, "water_bucket_hold", 12 + 2 * 40 + 8, 12, 0.5, Prop.WATER_BUCKET),
            new Drill("frog", FROG, "frog_jump", 10 + 2 * 60 + 8, 10, 0.5, Prop.NONE),
            new Drill("step", STEP_UP, "step_up", 6 + 2 * 40 + 8, 6, STEP_STAND_Z, Prop.STEP),
            new Drill("knees", KNEES, "high_knee_breath", 8 + 200 + 8, 8, 0.5, Prop.NONE));

    /** 一个第三人称机位：文件名里的标记、镜头朝向（偏航，度）。人面朝 +Z，朝西是侧面，朝北是正面。 */
    private record View(String tag, float yaw) { }

    private static final View SIDE = new View("sd", 90);
    private static final View FRONT = new View("fr", 180);
    private static final String FIRST_PERSON = "fp";
    /** 关掉界面再拍的第一人称，用来和上面那张比手脚被状态图标挡了多少。 */
    private static final String FIRST_PERSON_BARE = "fn";

    private HumanTrainingClientTest() {
        // 只有静态入口。
    }

    /** 建平地世界，点到的几门各拍一遍，结果写进运行目录上一层的结果文件。 */
    static void run(ClientGameTestContext context) {
        var lines = new ArrayList<String>();
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            prepare(context, world);
            for (Drill drill : chosen()) {
                lines.add(shoot(context, world.getServer(), drill));
                if (drill.prop() == Prop.STEP) {
                    lines.add(faults(context, world.getServer(), drill));
                }
            }
            report(lines, null);
        } catch (RuntimeException | Error failure) {
            report(lines, failure.toString());
            throw failure;
        }
    }

    private static List<Drill> chosen() {
        // 属性里按逗号点名要拍的几门，没写就全拍；点了不认识的名字直接失败，免得空跑一趟。
        String names = System.getProperty("meridian.human.trainingDrills", "");
        if (names.isEmpty()) {
            return DRILLS;
        }
        return Arrays.stream(names.split(",")).map(name -> DRILLS.stream()
                .filter(drill -> drill.tag().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("没有这门练法：" + name))).toList();
    }

    private static void prepare(ClientGameTestContext context, TestSingleplayerContext world) {
        // 石板平地、正午、晴天，玩家生存模式无敌，学会六门；聊天隐藏，画面里只有人和器械。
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
        context.waitTicks(EQUIP_TICKS);
        freeze(context, server, true /* frozen */);
        try {
            return record(context, server, drill);
        } finally {
            freeze(context, server, false /* frozen */);
            server.runOnServer(HumanTrainingClientTest::clear);
        }
    }

    /** 练着踏阶时让起伏的两个入口各出一次错：按正式包行为不崩、镜头回到眼位；撤掉故障后起伏还在。 */
    private static String faults(ClientGameTestContext context, TestServerContext server, Drill drill) {
        awaitCooldown(context, server, drill);
        server.runOnServer(host -> stage(host, drill));
        server.runOnServer(HumanTrainingClientTest::rest);
        context.getInput().lookAt(0, 0);
        context.waitTicks(EQUIP_TICKS);
        freeze(context, server, true /* frozen */);
        try {
            var cast = server.computeOnServer(host -> HumanGuardTestCatalog.start(player(host), drill.technique()));
            check(cast.getPhase() == CastPhase.WARMUP, "故障段起式失败：" + cast);
            context.runOnClient(client -> client.options.setCameraType(CameraType.FIRST_PERSON));
            String result = DrillCameraFaults.run(context, () -> step(context, server));
            server.runOnServer(host ->
                    TechniqueFabric.service().interruptWarmup(player(host).getUUID(), cast.getCastId()));
            return result;
        } finally {
            freeze(context, server, false /* frozen */);
            server.runOnServer(HumanTrainingClientTest::clear);
        }
    }

    private static void awaitCooldown(ClientGameTestContext context, TestServerContext server, Drill drill) {
        // 同一门刚拍完还在冷却，按服务端记下的结束时刻等，目录改了冷却时长这里不用跟着改。
        long readyMillis = server.computeOnServer(host -> {
            var body = HumanTechniqueHost.effectBody(player(host).getUUID());
            check(body != null, "玩家身体还没就绪");
            return TechniqueState.read(body.snapshot()).getCooldownsOrDefault(drill.technique(), 0);
        });
        long readyTick = Math.ceilDiv(readyMillis, MILLIS_PER_TICK);
        context.waitFor(client -> client.level.getGameTime() > readyTick, COOLDOWN_DEADLINE_TICKS);
    }

    private static String record(ClientGameTestContext context, TestServerContext server, Drill drill) {
        // 世界冻着起式，之后每帧截完再让世界走一刻：截图本身要等几刻读回画面，不冻的话一帧跨四五刻，收势只剩一两帧。
        var cast = server.computeOnServer(host -> HumanGuardTestCatalog.start(player(host), drill.technique()));
        check(cast.getPhase() == CastPhase.WARMUP, drill.tag() + " 起式失败：" + cast);
        String castId = cast.getCastId();
        int frame = 0;
        int holdSeen = 0;
        for (int tick = 0; tick < drill.holdTicks(); tick++, frame++) {
            shots(context, drill, frame);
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
            shots(context, drill, frame);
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
        // 举石锁拿石锁、平举水桶拿水桶、蛙跳和急踏调息空手，都站在原点；铁砂掌、踏阶空手，砂盆或台阶摆在正前方一格。都面朝 +Z。
        ServerPlayer player = player(host);
        player.teleportTo(0.5, STAND_Y, drill.standZ());
        player.setYRot(0);
        player.setXRot(0);
        player.setItemInHand(InteractionHand.MAIN_HAND, drill.prop().held());
        if (drill.prop() == Prop.SAND_BASIN) {
            host.overworld().setBlockAndUpdate(BASIN, HumanTrainingProps.SAND_BASIN.defaultBlockState());
        }
        if (drill.prop() == Prop.STEP) {
            host.overworld().setBlockAndUpdate(BASIN, Blocks.STONE_BRICK_SLAB.defaultBlockState());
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

    private static FixedCamera.Pose pose(Drill drill, View view) {
        // 从人和器械连线的中点沿视线往后退，侧面、正面一样远，两边拼在一起人一样大。
        double middleZ = drill.prop() == Prop.SAND_BASIN || drill.prop() == Prop.STEP
                ? (drill.standZ() + BASIN.getZ() + 0.5) / 2 : drill.standZ();
        var framing = drill.framing();
        var aim = new Vec3(0.5, STAND_Y + framing.aimHeight, middleZ);
        var back = Vec3.directionFromRotation(CAMERA_PITCH, view.yaw()).scale(-framing.distance);
        return new FixedCamera.Pose(aim.add(back), view.yaw(), CAMERA_PITCH, CAMERA_FOV);
    }

    private static void clear(MinecraftServer host) {
        // 收掉砂盆、台阶，下一门从干净场地起。
        host.overworld().removeBlock(BASIN, false /* moving */);
    }

    private static void shots(ClientGameTestContext context, Drill drill, int frame) {
        // 这一刻侧面、正面各一张（不画界面），再补两张第一人称：一张画界面，一张不画。
        for (View view : List.of(SIDE, FRONT)) {
            context.runOnClient(client -> {
                FixedCamera.pose = pose(drill, view);
                client.options.setCameraType(CameraType.THIRD_PERSON_BACK);
                if (!client.gui.hud.isHidden()) {
                    client.gui.hud.toggle();
                }
            });
            shot(context, drill, view.tag(), frame);
        }
        context.runOnClient(client -> {
            FixedCamera.pose = null;
            client.options.setCameraType(CameraType.FIRST_PERSON);
            if (client.gui.hud.isHidden()) {
                client.gui.hud.toggle();
            }
        });
        shot(context, drill, FIRST_PERSON, frame);
        context.runOnClient(client -> client.gui.hud.toggle());
        shot(context, drill, FIRST_PERSON_BARE, frame);
    }

    private static void shot(ClientGameTestContext context, Drill drill, String view, int frame) {
        // 按练法、机位、帧号起名截一张，拼片时按文件名排序就是时间顺序。
        context.takeScreenshot(TestScreenshotOptions.of(
                String.format("training-%s-%s-%04d", drill.tag(), view, frame)).disableCounterPrefix());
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
