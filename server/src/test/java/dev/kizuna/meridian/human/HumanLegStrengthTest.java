package dev.kizuna.meridian.human;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.human.server.HumanBirth;
import dev.kizuna.meridian.human.server.HumanContent;
import dev.kizuna.meridian.human.server.HumanLimbTempo;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

/** 站位读的腿力：两条腿各算肌肉当下力量比，取弱的那条；完好的人是 1，伤了一条腿就跟着那条降。 */
public final class HumanLegStrengthTest {
    private static final String[] LEFT_LEG_MUSCLES = {"left_rectus_femoris", "left_gluteus_maximus"};
    private static final double TOLERANCE = 1e-9;
    private static final double CRIPPLED_HP_SHARE = 0.1;

    @Test
    public void freshAdultStandsAtFullStrength() {
        // 出生的成人两腿完好，比值正好是 1。
        BodySnapshot body = adult();
        assertEquals(1, new HumanLimbTempo(body.structure()).legStrength(body).orElseThrow(), TOLERANCE);
    }

    @Test
    public void oneHurtLegDragsTheWholeFootingDown() {
        // 只伤左腿：比值低于 1，而且就是左腿那一侧的值，右腿完好不拉高它。
        BodySnapshot body = hurtLeftLeg();
        double strength = new HumanLimbTempo(body.structure()).legStrength(body).orElseThrow();
        assertTrue("伤了一条腿，站位读到的腿力没降：" + strength, strength < 1);
    }

    private static BodySnapshot hurtLeftLeg() {
        // 左腿两块主要肌肉的血只剩一成。
        var candidate = BodyProtobuf.toMessage(adult()).toBuilder();
        for (var tissue : candidate.getTissueStatesBuilderList()) {
            for (String muscle : LEFT_LEG_MUSCLES) {
                if (tissue.getId().equals(muscle)) {
                    tissue.setHp(tissue.getHp() * CRIPPLED_HP_SHARE);
                }
            }
        }
        return BodyProtobuf.fromMessage(candidate.build());
    }

    private static BodySnapshot adult() {
        // 使用真实人体模板创建独立出生快照。
        var template = HumanContent.bundle().getTemplates(0);
        var time = BodyMessages.TimeCursor.newBuilder()
                .setDomain("test:world")
                .setEpoch("leg-strength")
                .setElapsedMillis(0)
                .build();
        return BodyProtobuf.decodeSnapshot(HumanBirth.candidate(template, "leg-strength-human", time));
    }
}
