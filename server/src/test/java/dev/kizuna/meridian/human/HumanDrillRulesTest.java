package dev.kizuna.meridian.human;

import dev.kizuna.meridian.human.server.HumanDrillRules;
import dev.kizuna.meridian.human.server.HumanDrillRules.Requirement;
import java.util.Set;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 练身器械表：随包默认四门、表外 ID 不认、坏表拒绝。 */
public final class HumanDrillRulesTest {
    private static final String LIFT = "meridian_human_host:stone_lock_lift";
    private static final String PALM = "meridian_human_host:sand_palm";
    private static final String BUCKET = "meridian_human_host:water_bucket_hold";
    private static final String STEP = "meridian_human_host:step_up";

    @Test
    public void defaultTableCoversTheFourDrills() {
        // 举石锁、平举水桶查主手；铁砂掌查面前；踏阶查正前方台阶；提示键各自一句。
        var rules = HumanDrillRules.defaults();
        assertEquals(Set.of(LIFT, PALM, BUCKET, STEP), rules.processorIds());
        var lift = rules.drill(LIFT).orElseThrow();
        assertEquals(Requirement.HELD_ITEM, lift.requirement());
        assertEquals("meridian_human_host:stone_locks", lift.tag());
        var palm = rules.drill(PALM).orElseThrow();
        assertEquals(Requirement.BLOCK_IN_FRONT, palm.requirement());
        assertEquals("message.meridian_human_host.sand_palm.no_basin", palm.refusalKey());
        var bucket = rules.drill(BUCKET).orElseThrow();
        assertEquals(Requirement.HELD_ITEM, bucket.requirement());
        assertEquals("meridian_human_host:drill_water_buckets", bucket.tag());
        var step = rules.drill(STEP).orElseThrow();
        assertEquals(Requirement.STEP_IN_FRONT, step.requirement());
        assertEquals("meridian_human_host:drill_steps", step.tag());
        assertEquals("message.meridian_human_host.step_up.no_step", step.refusalKey());
        assertTrue(rules.drill("meridian_villager:dummy_drill").isEmpty());
    }

    @Test
    public void brokenTableIsRefused() {
        // 两种要求都写、都不写、缺提示键、标签不带命名空间、未知字段、台阶和主手都写，都拒绝启动。
        String head = "[drills.\"a:b\"]\n";
        String key = "refusal_key = \"k\"\n";
        HumanDrillRules.parse(head + "held_item_tag = \"a:t\"\n" + key);
        assertThrows(RuntimeException.class, () -> HumanDrillRules.parse(
                head + "held_item_tag = \"a:t\"\nblock_in_front_tag = \"a:t\"\n" + key));
        assertThrows(RuntimeException.class, () -> HumanDrillRules.parse(head + key));
        assertThrows(RuntimeException.class, () -> HumanDrillRules.parse(head + "held_item_tag = \"a:t\"\n"));
        assertThrows(RuntimeException.class, () -> HumanDrillRules.parse(head + "held_item_tag = \"t\"\n" + key));
        assertThrows(RuntimeException.class, () -> HumanDrillRules.parse(
                head + "held_item_tag = \"a:t\"\nextra = 1\n" + key));
        assertThrows(RuntimeException.class, () -> HumanDrillRules.parse(
                "[drills.\"nons\"]\nheld_item_tag = \"a:t\"\n" + key));
        HumanDrillRules.parse(head + "step_in_front_tag = \"a:t\"\n" + key);
        assertThrows(RuntimeException.class, () -> HumanDrillRules.parse(head + "step_in_front_tag = \"t\"\n" + key));
        assertThrows(RuntimeException.class, () -> HumanDrillRules.parse(
                head + "step_in_front_tag = \"a:t\"\nheld_item_tag = \"a:t\"\n" + key));
    }
}
