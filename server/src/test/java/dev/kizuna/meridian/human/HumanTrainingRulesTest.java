package dev.kizuna.meridian.human;

import dev.kizuna.meridian.config.TomlFile;
import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.human.server.HumanBirth;
import dev.kizuna.meridian.human.server.HumanContent;
import dev.kizuna.meridian.human.server.HumanTrainingMigration;
import dev.kizuna.meridian.human.server.HumanTrainingRules;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;

/** 人体训练配置：随包默认值、年岁换算、非法值拒绝，以及读档迁移只挑出与配置不一致的训练肌肉。 */
public final class HumanTrainingRulesTest {
    private static final double EPSILON = 1e-9;
    private static final int TRAINED_MUSCLES = 12;
    private static final String DEFAULT_TEXT = TomlFile.resource(HumanTrainingRules.class,
            "/" + HumanTrainingRules.FILE_NAME);

    @Test
    public void defaultsDeclareEveryParameterAndConvertYouthYears() {
        var training = HumanTrainingRules.defaults().training();
        assertEquals(0.5, training.getMaximumGrowth(), EPSILON);
        assertEquals(0.25, training.getBurstMaximumGrowth(), EPSILON);
        assertEquals(600, training.getConsolidationHalfLifeSeconds(), EPSILON);
        assertEquals(3_125_000, training.getWorkJoulesPerGrowth(), EPSILON);
        assertEquals(0.8, training.getExhaustionFatigueRatio(), EPSILON);
        assertEquals(4, training.getExhaustionLoadMultiplier(), EPSILON);
        assertEquals(21.5 * HumanBirth.SECONDS_PER_YEAR, training.getYouthAgeLimitSeconds(), EPSILON);
        assertEquals(1.5, training.getYouthLoadMultiplier(), EPSILON);
    }

    @Test
    public void invalidValuesAreRejected() {
        // 缺项、零倍率、阈值超过 1、负年龄都拒绝加载。
        for (String broken : new String[] {
                DEFAULT_TEXT.replaceFirst("(?m)^youth_load_multiplier = .*$", ""),
                DEFAULT_TEXT.replaceFirst("(?m)^exhaustion_load_multiplier = .*$", "exhaustion_load_multiplier = 0"),
                DEFAULT_TEXT.replaceFirst("(?m)^exhaustion_fatigue_ratio = .*$", "exhaustion_fatigue_ratio = 1.5"),
                DEFAULT_TEXT.replaceFirst("(?m)^youth_age_limit_years = .*$", "youth_age_limit_years = -1")}) {
            assertThrows(RuntimeException.class, () -> HumanTrainingRules.parse(broken));
        }
    }

    @Test
    public void migrationTargetsOnlyOutdatedTrainedMuscles() {
        // 新生身体与默认配置一致，无需迁移；去掉训练定义或换了配置，十二块训练肌肉都要替换。
        BodySnapshot born = born();
        var defaults = HumanTrainingRules.defaults().training();
        assertEquals(0, HumanTrainingMigration.outdated(born, defaults).getTissuesCount());
        var lowered = defaults.toBuilder().setMaximumGrowth(0.3).build();
        assertEquals(TRAINED_MUSCLES, HumanTrainingMigration.outdated(born, lowered).getTissuesCount());
        var message = BodyProtobuf.toMessage(born).toBuilder();
        message.getStructureBuilder().getTissuesBuilderList()
                .forEach(BodyMessages.TissueDefinition.Builder::clearTraining);
        BodySnapshot legacy = BodyProtobuf.fromMessage(message.build());
        assertEquals(TRAINED_MUSCLES, HumanTrainingMigration.outdated(legacy, defaults).getTissuesCount());
    }

    private static BodySnapshot born() {
        var template = HumanContent.bundle().getTemplates(0);
        var time = BodyMessages.TimeCursor.newBuilder()
                .setDomain("human:test")
                .setEpoch("epoch")
                .setElapsedMillis(0)
                .build();
        return BodyProtobuf.decodeSnapshot(HumanBirth.candidate(template, "trainee", time));
    }
}
