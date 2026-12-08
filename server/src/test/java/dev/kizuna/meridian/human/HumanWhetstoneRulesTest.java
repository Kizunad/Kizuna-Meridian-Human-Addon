package dev.kizuna.meridian.human;

import dev.kizuna.meridian.human.server.HumanWhetstoneRules;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 磨石的默认配置与纯计算：逐次递减、补不过量、身体快慢、坏配置拒绝。 */
public final class HumanWhetstoneRulesTest {
    private static final double EPSILON = 1e-9;

    @Test
    public void sharpeningDecaysByOneFifthOfTheBaseAndStopsAfterFive() {
        // 普通兵器 10% → 8% → 6% → 4% → 2% → 磨不动；剧情旧剑基准 25% 走同一条递减。
        var rules = HumanWhetstoneRules.defaults();
        double[] normal = {0.10, 0.08, 0.06, 0.04, 0.02, 0};
        double[] heirloom = {0.25, 0.20, 0.15, 0.10, 0.05, 0};
        for (int count = 0; count < normal.length; count++) {
            assertEquals(normal[count], rules.ratio(rules.baseRatio(), count), EPSILON);
            assertEquals(heirloom[count], rules.ratio(0.25, count), EPSILON);
        }
        assertTrue(rules.exhausted(5));
        assertEquals(0.75, sum(rules, 0.25), EPSILON);
    }

    @Test
    public void repairNeverExceedsTheMissingDurability() {
        // 损耗不足一份时只补到满；比例为零时一点不补。
        var rules = HumanWhetstoneRules.defaults();
        assertEquals(25, rules.repair(rules.baseRatio(), 0, 250, 200));
        assertEquals(3, rules.repair(rules.baseRatio(), 0, 250, 3));
        assertEquals(0, rules.repair(rules.baseRatio(), 5, 250, 200));
        assertEquals(0, rules.repair(rules.baseRatio(), 0, 250, 0));
    }

    @Test
    public void strongerArmsGrindFasterWithinTheConfiguredRange() {
        // 常人 60 tick；爆发系数夹在 0.75–1.25：最快 48 tick，最慢 80 tick。
        var rules = HumanWhetstoneRules.defaults();
        assertEquals(60, rules.useTicks(1));
        assertEquals(48, rules.useTicks(2));
        assertEquals(80, rules.useTicks(0.1));
        assertTrue(rules.useTicks(0.9) > rules.useTicks(1.1));
    }

    @Test
    public void brokenConfigIsRefused() {
        // 次数写成小数、比例越界都拒绝启动。
        String valid = "base_ratio = 0.1\ndecay_step = 0.2\nmax_sharpenings = 5\nuse_ticks = 60\n"
                + "burst_minimum = 0.75\nburst_maximum = 1.25\n";
        HumanWhetstoneRules.parse(valid);
        assertThrows(RuntimeException.class, () -> HumanWhetstoneRules.parse(valid.replace("= 5", "= 5.5")));
        assertThrows(RuntimeException.class, () -> HumanWhetstoneRules.parse(valid.replace("= 0.1", "= 1.5")));
        assertThrows(RuntimeException.class, () -> HumanWhetstoneRules.parse(valid.replace("1.25", "0.9")));
    }

    private static double sum(HumanWhetstoneRules rules, double base) {
        double total = 0;
        for (int count = 0; !rules.exhausted(count); count++) {
            total += rules.ratio(base, count);
        }
        return total;
    }
}
