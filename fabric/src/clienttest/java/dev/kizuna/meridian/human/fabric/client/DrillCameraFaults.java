package dev.kizuna.meridian.human.fabric.client;

import dev.kizuna.playeranimation.client.RenderGuard;
import net.fabricmc.fabric.api.client.gametest.v1.context.ClientGameTestContext;
import net.fabricmc.fabric.api.client.gametest.v1.screenshot.TestScreenshotOptions;
import net.minecraft.client.Minecraft;

import java.util.List;

/** 真渲染里往练功镜头的两个入口各注入一次故障；放在同包里，测试入口不必公开。 */
public final class DrillCameraFaults {
    /** 踏阶一圈 40 刻，这么多刻内镜头总会抬起来一次。 */
    private static final int RISE_DEADLINE_TICKS = 60;
    /** 出错后再画这么多刻，看起伏确实关住、没有再试。 */
    private static final int AFTER_TICKS = 5;
    /** 镜头离眼位超过这么多格算有起伏。 */
    private static final double VISIBLE_LIFT = 0.005;
    private static final double SAME = 1e-4;

    private DrillCameraFaults() {
        // 只有静态入口。
    }

    /** 玩家已在练踏阶、第一人称；step 让世界走一刻。返回写进结果文件的一行。 */
    public static String run(ClientGameTestContext context, Runnable step) {
        var line = new StringBuilder("faults");
        for (String entry : List.of(HumanDrillCamera.CAMERA, HumanDrillCamera.BODY)) {
            double before = rise(context, step, entry);
            try {
                context.runOnClient(client -> {
                    RenderGuard.strictOverride(false);
                    HumanDrillCamera.GUARD.faultForTest(entry);
                });
                // 身体入口出错的那一帧镜头已经抬了，从下一刻起两边都不加。
                shot(context, entry, "hit");
                check(context.computeOnClient(client -> HumanDrillCamera.GUARD.failed()), entry + "故障没有打到");
                for (int tick = 0; tick < AFTER_TICKS; tick++) {
                    step.run();
                    shot(context, entry, "after-" + tick);
                    double lift = context.computeOnClient(DrillCameraFaults::lift);
                    check(Math.abs(lift) < SAME, entry + "出错后镜头还离眼位 " + lift);
                }
                line.append(' ').append(entry).append("：出错前 ").append(before).append("，出错后 0");
            } finally {
                context.runOnClient(client -> {
                    HumanDrillCamera.GUARD.resetForTest();
                    RenderGuard.strictOverride(null);
                });
            }
        }
        double recovered = rise(context, step, "撤掉故障后");
        return line.append(" 撤掉后 ").append(recovered).toString();
    }

    private static double rise(ClientGameTestContext context, Runnable step, String stage) {
        // 一刻一刻走到镜头明显离开眼位为止，返回那时的高度差。
        for (int tick = 0; tick < RISE_DEADLINE_TICKS; tick++) {
            step.run();
            shot(context, stage, "rise");
            double lift = context.computeOnClient(DrillCameraFaults::lift);
            if (Math.abs(lift) > VISIBLE_LIFT) {
                return lift;
            }
        }
        throw new AssertionError(stage + "：踏阶时镜头一直没有起伏");
    }

    private static double lift(Minecraft client) {
        // 世界冻着、人站着不动，眼位就是没有起伏时镜头该在的高度。
        return client.gameRenderer.mainCamera().position().y - client.player.getEyeY();
    }

    private static void shot(ClientGameTestContext context, String entry, String stage) {
        // 截图逼着真画一帧；同名覆盖，只留最后一张。
        String tag = entry.equals(HumanDrillCamera.CAMERA) ? "camera" : "body";
        context.takeScreenshot(TestScreenshotOptions.of("drill-fault-" + tag + "-" + stage).disableCounterPrefix());
    }

    private static void check(boolean condition, String message) {
        if (!condition) {
            throw new AssertionError(message);
        }
    }
}
