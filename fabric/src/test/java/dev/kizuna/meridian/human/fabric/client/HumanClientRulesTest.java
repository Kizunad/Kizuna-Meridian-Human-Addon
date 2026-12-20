package dev.kizuna.meridian.human.fabric.client;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** 本机画面设置：随包默认值，0 可关，越界和写错都拒绝。 */
public final class HumanClientRulesTest {
    private static final double EXACT = 0;

    @Test
    public void shippedDefaultIsAQuarter() {
        assertEquals(0.25, HumanClientRules.defaults().drillCameraTravel(), EXACT);
    }

    @Test
    public void bothEndsAreAccepted() {
        // 整数写法也要认，玩家关起伏多半直接写 0。
        assertEquals(0, HumanClientRules.parse("drill_camera_travel = 0").drillCameraTravel(), EXACT);
        assertEquals(1, HumanClientRules.parse("drill_camera_travel = 1.0").drillCameraTravel(), EXACT);
    }

    @Test
    public void badValuesAreRejected() {
        for (String text : new String[] {"drill_camera_travel = -0.1", "drill_camera_travel = 1.1",
                "drill_camera_travel = nan", "drill_camera_travel = \"大\"", "drill_camera_travle = 0.2"}) {
            assertThrows(text, IllegalArgumentException.class, () -> HumanClientRules.parse(text));
        }
    }
}
