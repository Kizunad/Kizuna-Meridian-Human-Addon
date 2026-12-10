package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.world.TechniquePlacementScope;
import dev.kizuna.meridian.technique.server.TechniqueProtocol;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Placement;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueDefinition;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueEffect;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueHostRequest;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueReference;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.WeaponStrikeIntent;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestServerContext;
import net.fabricmc.fabric.api.client.gametest.v1.context.TestSingleplayerContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.CameraType;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EntitySpawnReason;
import net.minecraft.world.entity.EntityTypes;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.zombie.Husk;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.GameType;

import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;

/**
 * 落点样例实拍：同一兵器击平视、低头、抬头各打一下站着的尸壳，看落在臂、躯干、头哪一组。
 *
 * <p>落点用《行伍铁枪·挑》在式表里的写法（臂｜低→躯干 仰→头）；铁枪书在别的窗口的树里，这里借破门斩的兵器击参数
 * 发这一下，只验落点，不放式的动作。第一人称和第三人称各录一遍，每一下掉血最多的部位写进结果文件，拼片时烧进画面。
 * 只在 {@code -Dmeridian.human.testPlacement=true} 时由 {@link HumanGuardClientTest} 转进来。</p>
 */
final class HumanPlacementClientTest {
    private static final Path REPORT = Path.of("../placement-client-results.txt");
    private static final Placement LIFT = Placement.newBuilder()
            .setMain("arms").setLow("torso").setHigh("head").build();
    private static final String CLEAVE = "meridian_door_breaker:cleave";
    private static final int STAND_Y = 65;
    private static final double HUSK_DISTANCE = 2;
    private static final float FACING_PLAYER_YAW = 180;
    private static final double LOW_DEGREES = 30;
    private static final double HIGH_DEGREES = -25;
    private static final float PITCH_TOLERANCE = 1;
    private static final int SETTLE_TICKS = 40;
    private static final int SPAWN_TICKS = 10;
    private static final int AIM_TICKS = 4;
    private static final int FRAME_TICKS = 2;
    private static final int AIM_FRAMES = 6;
    private static final int AFTER_FRAMES = 10;
    private static final double EPSILON = 0.00001;
    /** 人形部位组，和伤害附属随包配置的 anatomies."human:adult" 一致。 */
    private static final Map<String, List<String>> GROUPS = Map.of(
            "head", List.of("head"),
            "torso", List.of("neck", "chest", "abdomen", "pelvis"),
            "arms", List.of("left_upper_arm", "left_forearm", "left_hand",
                    "right_upper_arm", "right_forearm", "right_hand"),
            "legs", List.of("left_thigh", "left_lower_leg", "left_foot",
                    "right_thigh", "right_lower_leg", "right_foot"));

    /** 一下的设定：镜头名、俯仰差、应落的组。 */
    private record Shot(String name, double pitchBelowLine, String group) { }

    /** 一个机位：文件名里的标记、原版镜头模式、是不是借侧面那根隐身架子的眼睛看。 */
    private record View(String tag, CameraType type, boolean side) { }

    private static final List<View> VIEWS = List.of(
            new View("fp", CameraType.FIRST_PERSON, false /* side */),
            new View("tp", CameraType.THIRD_PERSON_BACK, false /* side */),
            new View("sd", CameraType.FIRST_PERSON, true /* side */));
    /** 侧面机位：在玩家和尸壳连线的中点正东这么远，朝西看，略往下。 */
    private static final double CAMERA_EAST = 4;
    private static final double CAMERA_MIDDLE_Z = 0.5 + HUSK_DISTANCE / 2;
    private static final float CAMERA_YAW = 90;
    private static final float CAMERA_PITCH = 10;

    private static final List<Shot> SHOTS = List.of(
            new Shot("level", 0, "arms"), new Shot("low", LOW_DEGREES, "torso"),
            new Shot("high", HIGH_DEGREES, "head"));

    private HumanPlacementClientTest() {
        // 只有静态入口。
    }

    /** 建世界、两个视角各打三下，结果写进运行目录上一层的结果文件。 */
    static void run(ClientGameTestContext context) {
        var lines = new ArrayList<String>();
        try (TestSingleplayerContext world = context.worldBuilder().create()) {
            prepare(context, world);
            int camera = world.getServer().computeOnServer(HumanPlacementClientTest::spawnCamera);
            context.waitFor(client -> client.level.getEntity(camera) != null);
            for (View view : VIEWS) {
                look(context, view, camera);
                for (Shot shot : SHOTS) {
                    lines.add(shoot(context, world.getServer(), view, shot));
                }
            }
            context.runOnClient(client -> client.setCameraEntity(client.player));
            report(lines, null);
        } catch (RuntimeException | Error failure) {
            report(lines, failure.toString());
            throw failure;
        }
    }

    private static void prepare(ClientGameTestContext context, TestSingleplayerContext world) {
        // 平地、正午、晴天；玩家无敌、拿铁斧（破门斩的兵器规矩要斧），看向 +Z。
        world.getConnection().waitForChunksRender();
        TestServerContext server = world.getServer();
        server.runCommand("fill -8 64 -4 8 90 12 air");
        server.runCommand("fill -8 64 -4 8 64 12 grass_block");
        server.runCommand("time set noon");
        server.runCommand("weather clear");
        server.runCommand("difficulty normal");
        server.runOnServer(host -> {
            ServerPlayer player = player(host);
            player.setGameMode(GameType.SURVIVAL);
            player.teleportTo(0.5, STAND_Y, 0.5);
            player.setInvulnerable(true /* invulnerable */);
            player.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.IRON_AXE));
        });
        context.runOnClient(client -> client.options.chatVisibility().set(ChatVisiblity.HIDDEN));
        context.getInput().lookAt(0, 0);
        context.waitTicks(SETTLE_TICKS);
    }

    private static void look(ClientGameTestContext context, View view, int camera) {
        // 侧面机位借隐身架子的眼睛，玩家自己的视线照旧决定落点；另两个机位看回玩家。
        context.runOnClient(client -> {
            client.options.setCameraType(view.type());
            client.setCameraEntity(view.side() ? client.level.getEntity(camera) : client.player);
        });
    }

    private static int spawnCamera(MinecraftServer host) {
        // 隐身、不落地的盔甲架当机位，摆在出手者和尸壳的正侧面，两人和落点都在画面里。
        ServerPlayer player = player(host);
        var camera = new ArmorStand(EntityTypes.ARMOR_STAND, player.level());
        camera.snapTo(player.getX() + CAMERA_EAST, STAND_Y, CAMERA_MIDDLE_Z, CAMERA_YAW, CAMERA_PITCH);
        camera.setYHeadRot(CAMERA_YAW);
        camera.setYBodyRot(CAMERA_YAW);
        camera.setInvisible(true /* invisible */);
        camera.setNoGravity(true /* noGravity */);
        player.level().addFreshEntity(camera);
        return camera.getId();
    }

    private static String shoot(ClientGameTestContext context, TestServerContext server, View view, Shot shot) {
        // 换一只新尸壳，摆好视线截几帧，打一下，再截几帧；核掉血最多的部位落在应落的组。
        UUID husk = server.computeOnServer(HumanPlacementClientTest::spawnHusk);
        context.waitTicks(SPAWN_TICKS);
        aim(context, server, husk, shot.pitchBelowLine());
        String prefix = "placement-" + view.tag() + "-" + shot.name();
        frames(context, prefix, 0, AIM_FRAMES);
        String result = server.computeOnServer(host -> strike(host, husk, shot));
        frames(context, prefix, AIM_FRAMES, AFTER_FRAMES);
        server.runOnServer(host -> HumanPlacementClientTest.discard(host, husk));
        return prefix + " " + result;
    }

    private static void aim(ClientGameTestContext context, TestServerContext server, UUID husk,
                            double pitchBelowLine) {
        // 先在服务端量出「看向尸壳躯干中心」那条线的俯仰，再把两端视线摆到线下（或线上）这么多度，核服务端已对上。
        float line = server.computeOnServer(host -> {
            ServerPlayer player = player(host);
            float old = player.getXRot();
            player.setXRot(0);
            float measured = (float) -TechniquePlacementScope.pitchBelowLine(player, living(host, husk));
            player.setXRot(old);
            return measured;
        });
        float pitch = (float) (line + pitchBelowLine);
        // 侧面机位时镜头不在玩家身上，客户端不发移动包，服务端视线要一并摆上，不然留着上一下的俯仰。
        context.runOnClient(client -> client.player.setXRot(pitch));
        server.runOnServer(host -> player(host).setXRot(pitch));
        context.waitTicks(AIM_TICKS);
        float synced = server.computeOnServer(host -> player(host).getXRot());
        check(Math.abs(synced - pitch) < PITCH_TOLERANCE, "服务端视线没跟上：要 " + pitch + "，实际 " + synced);
    }

    private static String strike(MinecraftServer host, UUID husk, Shot shot) {
        // 打一下并记各部位掉血；掉得最多的部位要在应落的组，这一组也要掉得最多（溢出摊到全身的那点不算落错）。
        LivingEntity target = living(host, husk);
        target.invulnerableTime = 0;
        var before = body(target);
        submit(host, shot.name());
        var after = body(target);
        Map<String, Double> parts = partLosses(before, after);
        var groups = new TreeMap<String, Double>();
        GROUPS.forEach((group, ids) -> groups.put(group, ids.stream().mapToDouble(id -> parts.getOrDefault(id, 0.0))
                .sum()));
        String struck = parts.entrySet().stream().max(Map.Entry.comparingByValue()).map(Map.Entry::getKey)
                .orElse("");
        String result = "应落 " + shot.group() + "，最重 " + struck + "，各组 " + groups + "，各部位 " + parts;
        check(GROUPS.get(shot.group()).contains(struck), result);
        groups.forEach((group, loss) -> check(group.equals(shot.group()) || loss < groups.get(shot.group()), result));
        return result;
    }

    private static void submit(MinecraftServer host, String castId) {
        // 照宿主的真实入口发一次破门斩的第一击，写上挑的落点；每次新请求号。
        TechniqueDefinition definition = TechniqueFabric.service().registry().findLatest(CLEAVE)
                .orElseThrow(() -> new AssertionError("装配里没有破门斩：" + CLEAVE));
        TechniqueEffect source = definition.getEffectsList().stream().filter(TechniqueEffect::hasWeaponStrike)
                .findFirst().orElseThrow();
        var reference = TechniqueReference.newBuilder().setId(definition.getId())
                .setVersion(definition.getVersion()).build();
        var rules = TechniqueFabric.service().registry().bookOf(reference).orElseThrow().getHeldItemRules();
        var strike = source.getWeaponStrike().toBuilder().setPlacement(LIFT).build();
        var effect = EffectIntent.newBuilder().setCastId("placement-" + castId + "-" + UUID.randomUUID())
                .setEffectId("strike_0").setScheduledMillis(source.getAtMillis())
                .setSelectedHand(TechniqueMessages.Hand.MAIN_HAND)
                .setWeaponStrike(WeaponStrikeIntent.newBuilder().setHeldItemRules(rules).setStrike(strike))
                .build();
        var request = TechniqueHostRequest.newBuilder().setEntityUuid(player(host).getStringUUID())
                .setRequestId(UUID.randomUUID().toString()).setEffect(effect).build();
        var result = TechniqueProtocol.decodeHostResponse(new HumanTechniqueHost().exchange(
                TechniqueProtocol.encodeHost(request)));
        check(result.getEffectAccepted(), "宿主拒绝世界效果：" + result);
    }

    private static Map<String, Double> body(LivingEntity target) {
        // 尸壳此刻各部位 HP。装了不死附属时尸壳是 meridian_undead:corpse，结构取自 human:adult，所以不认模板名，
        // 只要人形四组的部位都在就能拍；缺部位说明装配里没给尸壳人形身体，样例拍不了。
        var snapshot = VanillaDamageFabric.inspectBody(target)
                .orElseThrow(() -> new AssertionError("尸壳没有身体"));
        var hp = new TreeMap<String, Double>();
        snapshot.getPartStatesList().forEach(part -> hp.put(part.getId(), part.getHp()));
        GROUPS.values().forEach(ids -> ids.forEach(id -> check(hp.containsKey(id),
                "尸壳身体缺人形部位 " + id + "：" + snapshot.getTemplate())));
        return hp;
    }

    private static Map<String, Double> partLosses(Map<String, Double> before, Map<String, Double> after) {
        // 只列掉了血的部位。
        var losses = new TreeMap<String, Double>();
        before.forEach((id, hp) -> {
            double lost = hp - after.getOrDefault(id, hp);
            if (lost > EPSILON) {
                losses.put(id, lost);
            }
        });
        return losses;
    }

    private static UUID spawnHusk(MinecraftServer host) {
        // 不开 AI 的尸壳站在玩家正前方，面朝玩家；白天不着火。
        ServerPlayer player = player(host);
        Husk husk = EntityTypes.HUSK.create(player.level(), EntitySpawnReason.COMMAND);
        husk.setPos(player.position().add(0, 0, HUSK_DISTANCE));
        husk.setYRot(FACING_PLAYER_YAW);
        husk.setYHeadRot(FACING_PLAYER_YAW);
        husk.setNoAi(true /* noAi */);
        player.level().addFreshEntity(husk);
        return husk.getUUID();
    }

    private static void frames(ClientGameTestContext context, String prefix, int first, int count) {
        // 每隔两刻截一张，文件名按镜头和帧号排，拼片时按名字排序。
        for (int frame = 0; frame < count; frame++) {
            String file = String.format("%s-%03d", prefix, first + frame);
            context.takeScreenshot(TestScreenshotOptions.of(file).disableCounterPrefix());
            context.waitTicks(FRAME_TICKS);
        }
    }

    private static LivingEntity living(MinecraftServer host, UUID entity) {
        // 场景只在主世界。
        return (LivingEntity) host.overworld().getEntity(entity);
    }

    private static void discard(MinecraftServer host, UUID entity) {
        // 收掉这只尸壳；一刀砍死的已经倒地消失，就不用收了。
        LivingEntity target = living(host, entity);
        if (target != null) {
            target.discard();
        }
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
        // 首行给人看过没过，后面每行一下：镜头名和各部位掉血，拼片时读它烧字幕。
        var text = new StringBuilder("success=" + (failure == null) + "\nfailure=" + failure + "\n");
        lines.forEach(line -> text.append(line).append('\n'));
        try {
            Files.writeString(REPORT, text);
        } catch (IOException exception) {
            throw new UncheckedIOException(exception);
        }
    }
}
