package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.config.TomlFile;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

/** 玩家睡觉恢复的配置与纯计算；实际改疲劳、回血都由宿主走 Framework 健康事务提交。 */
public final class HumanSleepRules {
    public static final String FILE_NAME = "meridian-human-sleep.toml";
    /** 原版每 4 点 exhaustion 折 1 点饱和度或饱食度。 */
    public static final double EXHAUSTION_PER_FOOD = 4;
    private static final int MAX_FOOD = 20;
    private static HumanSleepRules configuredRules = defaults();
    private final double fatigueRemainingRatio;
    private final double partHealRatio;
    private final double healExhaustionPerHp;
    private final int healMinimumFood;
    private final double bedRecoverySpeed;
    private final int bedNaturalHealingSpeed;

    private HumanSleepRules(double fatigueRemainingRatio, double partHealRatio, double healExhaustionPerHp,
                            int healMinimumFood, double bedRecoverySpeed, int bedNaturalHealingSpeed) {
        // 启动时固定，单次结算不会读到半更新的配置。
        this.fatigueRemainingRatio = fatigueRemainingRatio;
        this.partHealRatio = partHealRatio;
        this.healExhaustionPerHp = healExhaustionPerHp;
        this.healMinimumFood = healMinimumFood;
        this.bedRecoverySpeed = bedRecoverySpeed;
        this.bedNaturalHealingSpeed = bedNaturalHealingSpeed;
    }

    public static HumanSleepRules defaults() {
        // 无 Minecraft 宿主的测试沿用随包默认配置。
        return parse(TomlFile.resource(HumanSleepRules.class, "/" + FILE_NAME));
    }

    public static HumanSleepRules configured() {
        return configuredRules;
    }

    public static void configure(Path file) {
        // 首次启动写出可编辑配置，损坏配置明确拒绝启动。
        configuredRules = parse(TomlFile.readOrExport(file, HumanSleepRules.class, "/" + FILE_NAME));
    }

    public static HumanSleepRules parse(String text) {
        var data = TomlFile.parse(text, FILE_NAME);
        double remaining = number(data.get("fatigue_remaining_ratio"), 0, 1);
        double heal = number(data.get("part_heal_ratio"), 0, 1);
        double exhaustion = number(data.get("heal_exhaustion_per_hp"), 0, Double.MAX_VALUE);
        double minimumFood = number(data.get("heal_minimum_food"), 0, MAX_FOOD);
        double bedRecovery = number(data.get("bed_recovery_speed"), 1, Double.MAX_VALUE);
        double bedHealing = number(data.get("bed_natural_healing_speed"), 1, Integer.MAX_VALUE);
        if (minimumFood != Math.rint(minimumFood) || bedHealing != Math.rint(bedHealing)) {
            throw HumanErrors.invalid(HumanErrors.INVALID_SLEEP_RULES);
        }
        return new HumanSleepRules(remaining, heal, exhaustion, (int) minimumFood, bedRecovery, (int) bedHealing);
    }

    private static double number(Object value, double minimum, double maximum) {
        if (!(value instanceof Number number)) {
            throw HumanErrors.invalid(HumanErrors.INVALID_SLEEP_RULES);
        }
        double result = number.doubleValue();
        if (!Double.isFinite(result) || result < minimum || result > maximum) {
            throw HumanErrors.invalid(HumanErrors.INVALID_SLEEP_RULES);
        }
        return result;
    }

    /** 睡满醒来要卸掉的疲劳：留下配置比例，其余清掉。 */
    public double wakeRelief(double fatigue) {
        return Math.max(0, fatigue) * (1 - fatigueRemainingRatio);
    }

    /**
     * 躺在床上时，在 Framework 自然恢复之外额外卸掉的疲劳。自然恢复按半衰期 h 衰减，
     * 额外再乘 2^(-(k-1)t/h)，合起来就是半衰期 h/k 的指数恢复。半衰期为 0 表示该模块不自然恢复，躺着也不加。
     */
    public double bedRelief(double fatigue, double halfLifeSeconds, double seconds) {
        if (fatigue <= 0 || halfLifeSeconds <= 0 || seconds <= 0 || bedRecoverySpeed == 1) {
            return 0;
        }
        return fatigue * (1 - Math.pow(2, -(bedRecoverySpeed - 1) * seconds / halfLifeSeconds));
    }

    /**
     * 睡满回血计划：每个还活着且没满的部位回上限的配置比例（不超过缺口），HP 归零的部位不回；
     * 饱食度付不起时按同一比例少回。返回与输入同序的剂量，0 表示不回。
     */
    public HealPlan heal(List<Part> parts, int foodLevel, float saturation) {
        List<Double> doses = new ArrayList<>();
        double wanted = 0;
        for (Part part : parts) {
            double dose = 0;
            if (part.hp() > 0 && part.hp() < part.maxHp()) {
                dose = Math.min(part.maxHp() * partHealRatio, part.maxHp() - part.hp());
            }
            doses.add(dose);
            wanted += dose;
        }
        double scale = 1;
        if (healExhaustionPerHp > 0 && wanted > 0) {
            double food = Math.max(0, saturation) + Math.max(0, foodLevel - healMinimumFood);
            double affordable = food * EXHAUSTION_PER_FOOD / healExhaustionPerHp;
            scale = Math.min(1, affordable / wanted);
        }
        final double factor = scale;
        List<Double> scaled = doses.stream().map(dose -> dose * factor).toList();
        return new HealPlan(scaled, wanted * scale * healExhaustionPerHp);
    }

    public int bedNaturalHealingSpeed() {
        return bedNaturalHealingSpeed;
    }

    public int healMinimumFood() {
        return healMinimumFood;
    }

    public record Part(String id, double hp, double maxHp) {
    }

    /** 剂量与要扣的饥饿消耗。 */
    public record HealPlan(List<Double> doses, double exhaustion) {
    }
}
