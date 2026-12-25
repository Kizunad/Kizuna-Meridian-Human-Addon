package dev.kizuna.meridian.human;

import dev.kizuna.meridian.human.server.HumanSleepRules;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** 睡觉恢复的默认配置与纯计算：疲劳清零、躺床加速、回血按上限比例并受饱食度约束。 */
public final class HumanSleepRulesTest {
    private static final double EPSILON = 1e-9;
    private static final HumanSleepRules RULES = HumanSleepRules.defaults();

    @Test
    public void wakeClearsFatigue() {
        assertEquals(42, RULES.wakeRelief(42), EPSILON);
        assertEquals(0, RULES.wakeRelief(-1), EPSILON);
    }

    @Test
    public void bedReliefComposesToQuarterHalfLife() {
        // 自然恢复一个半衰期剩一半；加上床上额外的部分，合起来应是 4 个半衰期剩 1/16。
        double fatigue = 100;
        double natural = fatigue / 2;
        double extra = RULES.bedRelief(natural, 30, 30);
        assertEquals(fatigue / 16, natural - extra, EPSILON);
        assertEquals(0, RULES.bedRelief(natural, 0, 30), EPSILON);
    }

    @Test
    public void healSkipsDeadPartsAndCapsAtMissingHp() {
        var plan = RULES.heal(List.of(new HumanSleepRules.Part("dead", 0, 18),
                new HumanSleepRules.Part("hurt", 6, 18), new HumanSleepRules.Part("scratched", 16, 18),
                new HumanSleepRules.Part("whole", 18, 18)), 20, 20);
        assertEquals(List.of(0.0, 9.0, 2.0, 0.0), plan.doses());
        assertEquals(11 * 3, plan.exhaustion(), EPSILON);
    }

    @Test
    public void healScalesDownWhenFoodCannotPay() {
        // 饱食度 9、下限 7、饱和度 0：只能付 2 点 = 8 exhaustion，按每 HP 3 只够回 8/3。
        var plan = RULES.heal(List.of(new HumanSleepRules.Part("hurt", 6, 18)), 9, 0);
        assertEquals(8.0 / 3, plan.doses().get(0), EPSILON);
        assertEquals(8, plan.exhaustion(), EPSILON);
    }

    @Test
    public void healDropsDosesTooSmallToMoveHp() {
        // 离上限只差一个浮点零头，饱食度又付不起全额：按比例缩下来的剂量加不动血量，不回也不收饱食度。
        double almostFull = Math.nextDown(18.0);
        var plan = RULES.heal(List.of(new HumanSleepRules.Part("almost", almostFull, 18),
                new HumanSleepRules.Part("hurt", 0.5, 18)), 8, 0);
        assertEquals(0, plan.doses().get(0), 0);
        assertEquals(4.0 / 3, plan.doses().get(1), EPSILON);
    }

    @Test
    public void invalidConfigRejected() {
        String valid = "fatigue_remaining_ratio = 0.0\npart_heal_ratio = 0.5\nheal_exhaustion_per_hp = 3.0\n"
                + "heal_minimum_food = 7\nbed_recovery_speed = 4.0\nbed_natural_healing_speed = 4\n";
        HumanSleepRules.parse(valid);
        assertThrows(IllegalArgumentException.class, () -> HumanSleepRules.parse(valid.replace("0.5", "1.5")));
        assertThrows(IllegalArgumentException.class, () -> HumanSleepRules.parse(valid.replace("= 4\n", "= 2.5\n")));
        assertThrows(IllegalArgumentException.class, () -> HumanSleepRules.parse("part_heal_ratio = 0.5\n"));
    }

    @Test
    public void slowHealRaisesZeroedPartsTissuesAndOrgansByFivePercent() {
        // 归零部位回上限 5%，活着的部位不在慢愈里回；组织、器官低于上限的回 5%，不超过缺口。
        var doses = RULES.slowHeal(
                List.of(new HumanSleepRules.Part("broken", 0, 20), new HumanSleepRules.Part("hurt", 6, 20)),
                List.of(new HumanSleepRules.Part("liver", 10, 20), new HumanSleepRules.Part("eye", 9.5, 10),
                        new HumanSleepRules.Part("heart", 20, 20)));
        assertEquals(List.of(1.0, 0.0, 1.0, 0.5, 0.0), doses);
    }

    @Test
    public void oldConfigWithoutSlowHealKeysStillLoads() {
        // 玩家已有的老配置文件没有这两项：照默认 5% 算，不拒绝启动。
        var old = HumanSleepRules.parse("""
                fatigue_remaining_ratio = 0.0
                part_heal_ratio = 0.5
                heal_exhaustion_per_hp = 3.0
                heal_minimum_food = 7
                bed_recovery_speed = 4.0
                bed_natural_healing_speed = 4
                """);
        assertEquals(List.of(1.0), old.slowHeal(List.of(new HumanSleepRules.Part("broken", 0, 20)), List.of()));
        var off = HumanSleepRules.parse("""
                fatigue_remaining_ratio = 0.0
                part_heal_ratio = 0.5
                heal_exhaustion_per_hp = 3.0
                heal_minimum_food = 7
                bed_recovery_speed = 4.0
                bed_natural_healing_speed = 4
                zeroed_part_sleep_ratio = 0.0
                tissue_organ_sleep_ratio = 0.0
                """);
        assertEquals(List.of(0.0, 0.0), off.slowHeal(List.of(new HumanSleepRules.Part("broken", 0, 20)),
                List.of(new HumanSleepRules.Part("liver", 10, 20))));
    }
}
