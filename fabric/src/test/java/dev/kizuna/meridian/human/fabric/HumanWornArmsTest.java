package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.human.fabric.HumanWornArmsTable.Form;
import dev.kizuna.meridian.human.fabric.HumanWornArmsTable.Spec;
import org.junit.Test;

import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 穿戴兵器数据的解析校验，和破甲叠加的下限。 */
public class HumanWornArmsTest {
    private static final String FILE = "meridian_forge:worn_arms/iron_claws.json";

    @Test
    public void parsesTheFourFields() {
        assertEquals(new Spec(Form.CLAW, 1.2, 0.9, 1), HumanWornArmsTable.parse(FILE, """
                {"form": "claw", "damage": 1.2, "armor_multiplier": 0.9, "durability_cost": 1}"""));
    }

    @Test
    public void everyBadFileIsRejectedWithItsName() {
        for (String json : List.of("", "[]", "{}",
                "{\"form\": \"claw\", \"damage\": 1, \"armor_multiplier\": 1}",
                "{\"form\": \"claw\", \"damage\": 1, \"armor_multiplier\": 1, \"durability_cost\": 1, \"x\": 1}",
                "{\"form\": \"elbow\", \"damage\": 1, \"armor_multiplier\": 1, \"durability_cost\": 1}",
                "{\"form\": \"claw\", \"damage\": -1, \"armor_multiplier\": 1, \"durability_cost\": 1}",
                "{\"form\": \"claw\", \"damage\": null, \"armor_multiplier\": 1, \"durability_cost\": 1}",
                "{\"form\": \"claw\", \"damage\": 1, \"armor_multiplier\": 1.1, \"durability_cost\": 1}",
                "{\"form\": \"claw\", \"damage\": 1, \"armor_multiplier\": 1, \"durability_cost\": 1.5}")) {
            var failure = assertThrows(json, IllegalArgumentException.class, () -> HumanWornArmsTable.parse(FILE, json));
            assertTrue(failure.getMessage(), failure.getMessage().contains(FILE));
        }
    }

    @Test
    public void piercingStacksWithTheTechniqueDownToTheFloor() {
        // 返回兵器这一层的倍数：乘上招式的以后不低于 0.2；招式自己写得更低时兵器不再加，也不把护甲抬回去。
        assertEquals(0.8, HumanWornArms.remaining(1, 0.8), 0);
        assertEquals(0.4, 0.5 * HumanWornArms.remaining(0.5, 0.8), 1e-12);
        assertEquals(0.2, 0.5 * HumanWornArms.remaining(0.5, 0.1), 1e-12);
        assertEquals(1, HumanWornArms.remaining(0.1, 0.5), 0);
        assertEquals(1, HumanWornArms.remaining(0, 0.5), 0);
        assertEquals(1, HumanWornArms.remaining(0.5, 1), 0);
    }
}
