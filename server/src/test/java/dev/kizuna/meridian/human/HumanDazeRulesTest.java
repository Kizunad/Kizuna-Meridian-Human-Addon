package dev.kizuna.meridian.human;

import dev.kizuna.meridian.human.server.HumanDazeRules;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 眩晕、岔气的档位：擦一下不挂；份额、加成越大越重，部位越残越重；有上限；配置写错拒绝。 */
public final class HumanDazeRulesTest {
    private static final double EPSILON = 1e-9;
    private static final HumanDazeRules RULES = HumanDazeRules.defaults();
    private static final double PART_MAX = 20;
    private static final double FULL_HIT = 8;
    /** 四十分之一，不到默认门槛 0.05。 */
    private static final double GRAZE = 0.5;
    /** 定向 GameTest 里一记实拳在满血头上打掉的量，约 8.8%。 */
    private static final double SOLID_PUNCH = 1.75;
    private static final String VALID = "min_share = 0.1\nfull_share = 0.4\nmin_capability = 0.25\nmax_scale = 2.0\n";

    /** 擦伤、没掉血、部位没有血量时都不挂。 */
    @Test
    public void grazesDoNotDaze() {
        assertEquals(0, RULES.scale(GRAZE, PART_MAX, PART_MAX - GRAZE, 1), EPSILON);
        assertEquals(0, RULES.scale(0, PART_MAX, PART_MAX, 1), EPSILON);
        assertEquals(0, RULES.scale(FULL_HIT, 0, 0, 1), EPSILON);
    }

    /** 一记实拳要够得上默认门槛，不然空手打头永远不晕。 */
    @Test
    public void solidPunchDazes() {
        assertTrue(RULES.scale(SOLID_PUNCH, PART_MAX, PART_MAX - SOLID_PUNCH, 1) > 0);
    }

    /** 份额、加成越大越重，部位剩得越少越重。 */
    @Test
    public void heavierHitsStrongerCastersAndWeakerPartsDazeHarder() {
        // 满血部位挨 0.4 份额、加成 1：份额 ÷ 剩下 0.6 ÷ 0.4。
        double base = RULES.scale(FULL_HIT, PART_MAX, PART_MAX - FULL_HIT, 1);
        assertEquals(0.4 / 0.6 / 0.4, base, EPSILON);
        assertTrue(RULES.scale(FULL_HIT, PART_MAX, PART_MAX - FULL_HIT, 1.2) > base);
        assertTrue(RULES.scale(FULL_HIT, PART_MAX, 4, 1) > base);
    }

    /** 倍率封顶，打残的部位按最低能力算，不会除爆。 */
    @Test
    public void scaleStopsAtTheCapAndNearlyDeadPartsDoNotBlowUp() {
        assertEquals(2, RULES.scale(PART_MAX, PART_MAX, 0, 3), EPSILON);
        assertEquals(0.1 / 0.25 / 0.4, RULES.scale(2, PART_MAX, 0, 1), EPSILON);
    }

    /** 配置能读进来用；门槛倒挂、超上限、缺字段都拒绝。 */
    @Test
    public void brokenConfigIsRejected() {
        assertEquals(0, HumanDazeRules.parse(VALID).scale(1, PART_MAX, PART_MAX, 1), EPSILON);
        assertThrows(IllegalArgumentException.class,
                () -> HumanDazeRules.parse(VALID.replace("min_share = 0.1", "min_share = 0.5")));
        assertThrows(IllegalArgumentException.class,
                () -> HumanDazeRules.parse(VALID.replace("max_scale = 2.0", "max_scale = 9.0")));
        assertThrows(IllegalArgumentException.class,
                () -> HumanDazeRules.parse(VALID.replace("full_share = 0.4\n", "")));
    }
}
