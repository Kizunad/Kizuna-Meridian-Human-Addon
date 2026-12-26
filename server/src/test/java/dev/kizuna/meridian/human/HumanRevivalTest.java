package dev.kizuna.meridian.human;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.VitalityState;
import dev.kizuna.meridian.human.server.HumanBirth;
import dev.kizuna.meridian.human.server.HumanContent;
import dev.kizuna.meridian.human.server.HumanRevival;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages.TimeCursor;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 复活费用：平时扣满一年；留住最后一年时最多扣到只剩一年，扣光的老存档拉回到剩一年。 */
public final class HumanRevivalTest {
    private static final double YEAR = HumanBirth.SECONDS_PER_YEAR;
    private static final double LIMIT = HumanBirth.LIFESPAN_YEARS * YEAR;
    private static final double AGE = HumanBirth.INITIAL_AGE_YEARS * YEAR;

    @Test
    public void lastYearIsKeptByDefault() {
        assertTrue(HumanRevival.defaults().keepLastYear());
        assertEquals(YEAR, HumanRevival.request("human:respawn").getLifespanSeconds(), 0);
    }

    @Test
    public void keptLastYearCapsTheCost() {
        // 费用必须是正数，不该再扣时只剩可以忽略的一点。
        assertEquals(YEAR, cost(10), 1);
        assertEquals(YEAR / 2, cost(1.5), 1);
        assertTrue(cost(1) > 0 && cost(1) < 0.01);
        assertTrue(cost(0.5) > 0 && cost(0.5) < 0.01);
    }

    @Test
    public void messageClaimsAYearOnlyWhenAYearWasSpent() {
        assertTrue(HumanRevival.paidInFull(YEAR));
        assertTrue(HumanRevival.paidInFull(cost(10)));
        assertFalse(HumanRevival.paidInFull(cost(1.5)));
        assertFalse(HumanRevival.paidInFull(cost(1)));
    }

    @Test
    public void exhaustedSaveComesBackToOneYear() {
        BodySnapshot spent = body(AGE, LIMIT - AGE);
        BodySnapshot restored = HumanRevival.withLastYear(spent);
        assertEquals(YEAR, restored.vitality().remainingSeconds(), 1);
        assertEquals(AGE, restored.vitality().ageSeconds(), 0);
        assertEquals(spent.revision(), restored.revision());
        assertEquals(spent.tissueStates(), restored.tissueStates());

        // 自然老到寿限的，年岁退一年。
        BodySnapshot old = HumanRevival.withLastYear(body(LIMIT, 0));
        assertEquals(YEAR, old.vitality().remainingSeconds(), 1);

        BodySnapshot young = body(AGE, 0);
        assertSame(young, HumanRevival.withLastYear(young));
        assertSame(restored, HumanRevival.withLastYear(restored));
    }

    @Test
    public void brokenConfigIsRejected() {
        assertThrows(IllegalArgumentException.class, () -> HumanRevival.parse("lifespan_cost_years = 1.0"));
        assertThrows(IllegalArgumentException.class,
                () -> HumanRevival.parse("lifespan_cost_years = 0\nkeep_last_year = true"));
        assertTrue(HumanRevival.parse("lifespan_cost_years = 2\nkeep_last_year = true").keepLastYear());
    }

    private static double cost(double remainingYears) {
        var vitality = new VitalityState(AGE, LIMIT, LIMIT - AGE - remainingYears * YEAR, true);
        return HumanRevival.keepingLastYear(HumanRevival.request("human:respawn"), vitality).getLifespanSeconds();
    }

    private static BodySnapshot body(double age, double spent) {
        try {
            var template = HumanContent.bundle().getTemplates(0);
            var time = TimeCursor.newBuilder().setDomain("human:test").setEpoch("epoch").setElapsedMillis(0).build();
            var message = BodyProtobuf.toMessage(BodyProtobuf.decodeSnapshot(
                    HumanBirth.candidate(template, "body", time))).toBuilder();
            message.getVitalityBuilder().setAgeSeconds(age).setSpentLifespanSeconds(spent).setDead(true);
            return BodyProtobuf.fromMessage(message.build());
        } catch (Exception failure) {
            throw new AssertionError(failure);
        }
    }
}
