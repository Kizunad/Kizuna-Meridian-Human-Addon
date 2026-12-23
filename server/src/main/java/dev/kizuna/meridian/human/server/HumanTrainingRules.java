package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.config.TomlFile;
import dev.kizuna.meridian.protocol.pb.BodyMessages.TissueTraining;

import java.nio.file.Path;

/** 人体肌肉训练参数的配置；规则由 Framework 的组织训练算子执行，这里只声明人体的数值。 */
public final class HumanTrainingRules {
    public static final String FILE_NAME = "meridian-human-training.toml";
    private static HumanTrainingRules configuredRules = defaults();
    private final TissueTraining training;

    private HumanTrainingRules(TissueTraining training) {
        // 启动时固定，同一次读档迁移不会读到半更新的配置。
        this.training = training;
    }

    public static HumanTrainingRules defaults() {
        // 模板与无 Minecraft 宿主的测试沿用随包默认配置。
        return parse(TomlFile.resource(HumanTrainingRules.class, "/" + FILE_NAME));
    }

    public static HumanTrainingRules configured() {
        // 宿主启动后读取的服务端规则。
        return configuredRules;
    }

    public static void configure(Path file) {
        // 首次启动写出可编辑配置，损坏配置明确拒绝启动。
        configuredRules = parse(TomlFile.readOrExport(file, HumanTrainingRules.class, "/" + FILE_NAME));
    }

    public static HumanTrainingRules parse(String text) {
        var data = TomlFile.parse(text, FILE_NAME);
        double youthAgeYears = number(data.get("youth_age_limit_years"), 0);
        TissueTraining training = TissueTraining.newBuilder()
                .setMaximumGrowth(positive(data.get("maximum_growth")))
                .setBurstMaximumGrowth(number(data.get("burst_maximum_growth"), 0))
                .setConsolidationHalfLifeSeconds(positive(data.get("consolidation_half_life_seconds")))
                .setWorkJoulesPerGrowth(positive(data.get("work_joules_per_growth")))
                .setExhaustionFatigueRatio(ratio(data.get("exhaustion_fatigue_ratio")))
                .setExhaustionLoadMultiplier(positive(data.get("exhaustion_load_multiplier")))
                .setYouthAgeLimitSeconds(youthAgeYears * HumanBirth.SECONDS_PER_YEAR)
                .setYouthLoadMultiplier(positive(data.get("youth_load_multiplier")))
                .build();
        return new HumanTrainingRules(training);
    }

    private static double positive(Object value) {
        double result = number(value, 0);
        if (result == 0) {
            throw HumanErrors.invalid(HumanErrors.INVALID_TRAINING_RULES);
        }
        return result;
    }

    private static double ratio(Object value) {
        double result = number(value, 0);
        if (result > 1) {
            throw HumanErrors.invalid(HumanErrors.INVALID_TRAINING_RULES);
        }
        return result;
    }

    private static double number(Object value, double minimum) {
        if (!(value instanceof Number number)) {
            throw HumanErrors.invalid(HumanErrors.INVALID_TRAINING_RULES);
        }
        double result = number.doubleValue();
        if (!Double.isFinite(result) || result < minimum) {
            throw HumanErrors.invalid(HumanErrors.INVALID_TRAINING_RULES);
        }
        return result;
    }

    /** 12 块训练肌肉共用的训练定义，所有可选参数都显式写出。 */
    public TissueTraining training() {
        return training;
    }

    /** 年少期上限，按生物秒计。 */
    public double youthAgeLimitSeconds() {
        return training.getYouthAgeLimitSeconds();
    }
}
