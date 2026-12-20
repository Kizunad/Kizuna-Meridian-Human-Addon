package dev.kizuna.meridian.human.fabric.client;

import dev.kizuna.playeranimation.client.FirstPersonBody;
import dev.kizuna.playeranimation.client.PlayerAnimationClient;
import dev.kizuna.playeranimation.client.PlayerPlayback;
import dev.kizuna.playeranimation.model.BoneId;
import dev.kizuna.playeranimation.model.Pose;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

import java.util.Arrays;
import java.util.List;

/** 练踏阶、蛙跳时，本机第一人称镜头跟着剪辑里胯的高低轻轻起伏；实体位置和眼位判定都不动。 */
public final class HumanDrillCamera implements ClientModInitializer {
    static final String CAMERA = "镜头";
    static final String BODY = "第一人称身体";
    static final DrillCameraGuard GUARD = new DrillCameraGuard();
    /** 有起伏的剪辑，连同各自的收势。 */
    private static final List<String> CLIPS = List.of("step_up", "step_up_exit", "frog_jump", "frog_jump_exit");
    private static final double PIXELS_PER_BLOCK = 16;
    private static final Pose[] STANDING = standing();
    /** 这一帧镜头已经抬了多少，画第一人称身体时照着加。 */
    private static double applied;
    private static HumanClientRules rules = HumanClientRules.defaults();

    @Override
    public void onInitializeClient() {
        // 幅度是本机画面设置，只在客户端读。
        rules = HumanClientRules.load(FabricLoader.getInstance().getConfigDir().resolve(HumanClientRules.FILE_NAME));
    }

    /** 摆镜头时调用：给出加上这一帧起伏的镜头位置，蹲下时往下；没有起伏或出错时原样返回。 */
    public static Vec3 raise(Vec3 eye, float partialTick) {
        // 先清零：这一帧算不出来时，身体也不能照上一帧的量走。
        applied = 0;
        return GUARD.attempt(CAMERA, () -> {
            double lift = lift(partialTick);
            Vec3 raised = shifted(eye, lift);
            applied = lift;
            return raised;
        }, eye);
    }

    /** 第一人称身体跟着镜头走同样一段，手脚才留在动画调好的画面位置；别的绘制（物品栏小人、第三人称）原样返回。 */
    public static Vec3 follow(Vec3 offset) {
        return GUARD.attempt(BODY, () -> {
            var player = Minecraft.getInstance().player;
            return player != null && FirstPersonBody.rendering(player) ? shifted(offset, applied) : offset;
        }, offset);
    }

    private static Vec3 shifted(Vec3 position, double lift) {
        // 没有起伏时还回同一个对象，调用方据此不去动原版的值。
        return lift == 0 ? position : position.add(0, lift, 0);
    }

    /** 不在练这两门、不是第一人称、关了视角摇晃或幅度配成 0 时为零。 */
    private static double lift(float partialTick) {
        if (rules.drillCameraTravel() == 0) {
            return 0;
        }
        Minecraft client = Minecraft.getInstance();
        if (client.player == null || client.getCameraEntity() != client.player
                || !client.options.getCameraType().isFirstPerson() || !client.options.bobView().get()) {
            return 0;
        }
        var playback = PlayerAnimationClient.PLAYBACK.player(client.player.getUUID());
        double now = PlayerPlayback.now(partialTick);
        if (playback == null || CLIPS.stream().noneMatch(clip -> playback.hasActive(clip, now))) {
            return 0;
        }
        // 取整套混合后的姿势，起势、循环接缝和收势的淡入淡出都由 PA 算好，镜头不会跳。
        Pose[] pose = playback.sample(STANDING, now, false /* firstPerson */);
        return pose[BoneId.PELVIS.index()].position().y() / PIXELS_PER_BLOCK * rules.drillCameraTravel();
    }

    private static Pose[] standing() {
        // 只要胯相对站姿的高低，底层用全零姿势即可。
        var pose = new Pose[BoneId.values().length];
        Arrays.fill(pose, Pose.ZERO);
        return pose;
    }
}
