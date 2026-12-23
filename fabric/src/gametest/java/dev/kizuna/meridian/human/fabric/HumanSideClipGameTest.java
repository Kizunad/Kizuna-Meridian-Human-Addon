package dev.kizuna.meridian.human.fabric;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Hand;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HorizontalDirection;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Impulse;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.ImpulseDirection;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.PresentationAction;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.PresentationIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueHostRequest;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Unit;
import dev.kizuna.meridian.technique.server.TechniqueHostEntrypoint;
import dev.kizuna.meridian.technique.server.TechniqueProtocol;
import dev.kizuna.playeranimation.animation.AnimationClip;
import dev.kizuna.playeranimation.animation.AnimationEntry;
import dev.kizuna.playeranimation.animation.AnimationPlayer;
import dev.kizuna.playeranimation.model.BoneId;
import dev.kizuna.playeranimation.model.Pose;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.phys.Vec3;

import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 侧步、轻步侧移时身子往哪边倾，人就得往哪边挪，左右惯用手都一样。
 * 剪辑名取自真正发出去的播放包，姿势用 PA 客户端的同一个播放器采样（惯用左手时它会整段镜像），位移取宿主给的速度。
 */
public final class HumanSideClipGameTest {
    private static final String DASH = "meridian_basic_techniques:technique_dash";
    private static final String SIDE_STEP = "meridian_story:xunxi_side_step";
    private static final String ASSETS = "assets/kizuna_players_animation/";
    private static final String CLIP_KEY = "animation.kizuna_players_animation.player.";
    private static final String PLAY = "play:";
    private static final float QUARTER_TURN = 90;
    /** 这一刻四套侧移剪辑都已把腰侧倾到底附近。 */
    private static final double LEAN_SECONDS = 0.25;
    private static final double MINIMUM_LEAN_DEGREES = 2;
    private static final double SPEED = 10;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void bodyLeansTheWayItMoves(GameTestHelper context) {
        // 四种组合全跑完再报，一次就能看全哪几种反了。
        List<String> wrong = new ArrayList<>();
        int checked = 0;
        for (HumanoidArm mainArm : HumanoidArm.values()) {
            for (Hand hand : List.of(Hand.MAIN_HAND, Hand.OFF_HAND)) {
                for (float yaw : new float[] {0, QUARTER_TURN}) {
                    for (boolean toLeft : new boolean[] {true, false}) {
                        check(context, new Case(DASH, ImpulseDirection.INPUT, mainArm, hand, yaw, toLeft), wrong);
                        check(context, new Case(SIDE_STEP, ImpulseDirection.SIDE, mainArm, hand, yaw, toLeft), wrong);
                        checked += 2;
                    }
                }
            }
        }
        context.assertTrue(wrong.isEmpty(), "身子倾向和位移相反 " + wrong.size() + "/" + checked + "：" + wrong);
        context.succeed();
    }

    private record Case(String presentation, ImpulseDirection impulse, HumanoidArm mainArm, Hand hand, float yaw,
                        boolean toLeft) { }

    private static void check(GameTestHelper context, Case tested, List<String> wrong) {
        // 每种组合用新玩家，播放包和速度都不受上一种影响。
        try (var fixture = new HumanTechniqueTestPlayer(context)) {
            fixture.player.setMainArm(tested.mainArm());
            fixture.player.setYRot(tested.yaw());
            fixture.player.setDeltaMovement(Vec3.ZERO);
            Vec3 left = Vec3.directionFromRotation(0, tested.yaw() - QUARTER_TURN);
            Vec3 input = tested.toLeft() ? left : left.reverse();
            var effect = EffectIntent.newBuilder()
                    .setCastId("side_clip")
                    .setSelectedHand(tested.hand())
                    .setDirection(HorizontalDirection.newBuilder().setX(input.x).setZ(input.z));
            var presentation = PresentationIntent.newBuilder()
                    .setId(tested.presentation())
                    .setAction(PresentationAction.PLAY_ONCE);
            accept(context, fixture, "side_clip_visual", effect.clone().setPresentation(presentation));
            var impulse = Impulse.newBuilder()
                    .setDirection(tested.impulse())
                    .setSpeed(HumanTechniqueTestCatalog.quantity(SPEED, Unit.METERS_PER_SECOND));
            accept(context, fixture, "side_clip_impulse", effect.clone().setImpulse(impulse));

            double moved = fixture.player.getDeltaMovement().dot(left);
            context.assertTrue(tested.toLeft() == moved > 0 && moved != 0, "位移方向和输入不符：" + tested);
            List<String> played = GuardAnimationProbe.events(fixture).stream()
                    .filter(event -> event.startsWith(PLAY)).toList();
            context.assertTrue(played.size() == 1, "应当只播一段：" + tested + " / " + played);
            String clip = played.getFirst().substring(PLAY.length());
            double lean = leanToLeft(clip, tested.mainArm());
            context.assertTrue(Math.abs(lean) >= MINIMUM_LEAN_DEGREES, "这一刻看不出侧倾：" + clip + " " + lean);
            if (lean > 0 != moved > 0) {
                wrong.add(tested + " 播 " + clip);
            }
        }
    }

    private static double leanToLeft(String id, HumanoidArm mainArm) {
        // 腰的 Z 旋转：负的朝人的左侧倾。
        var hand = mainArm == HumanoidArm.LEFT ? AnimationPlayer.Handedness.LEFT : AnimationPlayer.Handedness.RIGHT;
        var player = new AnimationPlayer();
        player.play(entry(id), 0, new AnimationPlayer.PlaybackRequest(0, hand, null, null));
        Pose[] base = new Pose[BoneId.ALL.length];
        Arrays.fill(base, Pose.ZERO);
        Pose[] shown = player.sample(base, LEAN_SECONDS, false /* firstPerson */);
        return -shown[BoneId.WAIST.ordinal()].rotation().z();
    }

    private static AnimationEntry entry(String id) {
        // 和客户端加载资源走同一套解析，索引里的 hand 决定要不要镜像。
        for (var element : asset("player_anim_index.json").getAsJsonArray("animations")) {
            JsonObject raw = element.getAsJsonObject();
            if (raw.get("id").getAsString().equals(id)) {
                var clip = AnimationClip.parse(asset(raw.get("file").getAsString()), CLIP_KEY + id, message -> {
                    throw new AssertionError(message);
                }, AnimationEntry.rigOf(raw));
                return AnimationEntry.parse(raw, clip);
            }
        }
        throw new AssertionError("PA 索引里没有 " + id);
    }

    private static JsonObject asset(String path) {
        // 服务端没有资源管理器，直接从模组文件里读。
        var file = FabricLoader.getInstance().getModContainer("kizuna_players_animation").orElseThrow()
                .findPath(ASSETS + path).orElseThrow();
        try (var reader = Files.newBufferedReader(file)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (IOException failure) {
            throw new AssertionError(path, failure);
        }
    }

    private static void accept(GameTestHelper context, HumanTechniqueTestPlayer fixture, String requestId,
                               EffectIntent.Builder effect) {
        // 经正式宿主入口交付，不直接调映射函数。
        var host = FabricLoader.getInstance().getEntrypoints(TechniqueHostEntrypoint.ENTRYPOINT_ID,
                TechniqueHostEntrypoint.class).stream().filter(HumanTechniqueHost.class::isInstance)
                .findFirst().orElseThrow();
        var request = TechniqueHostRequest.newBuilder()
                .setEntityUuid(fixture.player.getStringUUID())
                .setRequestId(requestId)
                .setEffect(effect)
                .build();
        var response = TechniqueProtocol.decodeHostResponse(host.exchange(TechniqueProtocol.encodeHost(request)));
        context.assertTrue(response.getEffectAccepted(), requestId + " 未受理：" + response);
    }
}
