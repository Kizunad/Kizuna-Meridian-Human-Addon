package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.technique.fabric.world.TechniqueAimAssist;
import net.fabricmc.fabric.api.gametest.v1.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;

import static dev.kizuna.meridian.human.fabric.HumanGameTestTicks.DEFAULT_TIMEOUT;

/**
 * 拳脚和兵器走同一个辅助瞄准开关。「测试拳」前手是单体、后备锥半角 30°；辅助瞄准把半角放宽到 37.5°。
 * 目标在 2 格外、偏准星 34°：射线和后备锥都够不着，只有开着辅助瞄准才打得到。
 */
public final class HumanFistAimAssistGameTest {
    private static final double TARGET_RANGE = 2;
    private static final double OFF_CROSSHAIR_DEGREES = 34;
    private static final int ONE_HIT = 1;
    private static final int NO_HIT = 0;

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void aimAssistPullsAPunchTargetJustOutsideTheCone(GameTestHelper context) {
        punchAside(context, TechniqueAimAssist.Preference.ON, ONE_HIT, "辅助瞄准开着，锥外几度的目标没有被吸过来");
    }

    @GameTest(maxTicks = DEFAULT_TIMEOUT)
    public void aimAssistOffLeavesTheSamePunchEmpty(GameTestHelper context) {
        punchAside(context, TechniqueAimAssist.Preference.OFF, NO_HIT, "关着辅助瞄准，锥外的目标仍被打中");
    }

    private static void punchAside(GameTestHelper context, TechniqueAimAssist.Preference preference, int hits,
                                   String message) {
        // 玩家朝 +z，目标摆在偏右 34° 处；出拳意图直接交给 Human 玩家宿主，当场结算。
        try (var fixture = new HumanCombatFixture(context)) {
            double radians = Math.toRadians(OFF_CROSSHAIR_DEGREES);
            var target = fixture.target(TARGET_RANGE * Math.sin(radians), TARGET_RANGE * Math.cos(radians));
            TechniqueAimAssist.prefer(fixture.human.player.getUUID(), preference);
            fixture.submit(HumanFistGameTest.punch("front"));
            context.assertTrue(target.doses.size() == hits, message + "：" + target.doses);
            context.succeed();
        }
    }
}
