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
    private final double zeroedPartRatio;
    private final double tissueOrganRatio;
    /** 老版本写出的配置文件没有这两项时用的值：每睡满一觉回上限的 5%（用户 12-04 定）。 */
    static final double DEFAULT_SLOW_HEAL_RATIO = 0.05;

    private HumanSleepRules(double fatigueRemainingRatio, double partHealRatio, double healExhaustionPerHp,
                            int healMinimumFood, double bedRecoverySpeed, int bedNaturalHealingSpeed,
                            double zeroedPartRatio, double tissueOrganRatio) {
        // 启动时固定，单次结算不会读到半更新的配置。
        this.fatigueRemainingRatio = fatigueRemainingRatio;
        this.partHealRatio = partHealRatio;
        this.healExhaustionPerHp = healExhaustionPerHp;
        this.healMinimumFood = healMinimumFood;
        this.bedRecoverySpeed = bedRecoverySpeed;
        this.bedNaturalHealingSpeed = bedNaturalHealingSpeed;
        this.zeroedPartRatio = zeroedPartRatio;
        this.tissueOrganRatio = tissueOrganRatio;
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
        configuredRules = TomlFile.load(file, HumanSleepRules.class, "/" + FILE_NAME, HumanSleepRules::parse);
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
        // 这两项后加：玩家已有的配置文件不会自动补上，缺了用默认值，不拒绝启动。
        double zeroed = optional(data.get("zeroed_part_sleep_ratio"), DEFAULT_SLOW_HEAL_RATIO);
        double tissueOrgan = optional(data.get("tissue_organ_sleep_ratio"), DEFAULT_SLOW_HEAL_RATIO);
        return new HumanSleepRules(remaining, heal, exhaustion, (int) minimumFood, bedRecovery, (int) bedHealing,
                zeroed, tissueOrgan);
    }

    private static double optional(Object value, double fallback) {
        return value == null ? fallback : number(value, 0, 1);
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
        // 缩小以后加不动血量的零头置 0：框架会按精度丢失拒绝整笔治疗。
        List<Double> scaled = new ArrayList<>();
        for (int index = 0; index < parts.size(); index++) {
            double hp = parts.get(index).hp();
            double dose = doses.get(index) * scale;
            scaled.add(hp + dose > hp ? dose : 0.0);
        }
        return new HealPlan(scaled, wanted * scale * healExhaustionPerHp);
    }

    /**
     * 睡满醒来的慢愈（不扣饱食度）：HP 归零的部位回上限的 {@code zeroed_part_sleep_ratio}；
     * 组织、器官低于上限的回上限的 {@code tissue_organ_sleep_ratio}，不超过缺口。活着的部位不在这里回（见 {@link #heal}）。
     * 设计文档里原本没有这条，代码注释写的是「归零的归医疗」；用户 12-04 定为「很慢地自愈，医疗只是加快」。
     */
    public List<Double> slowHeal(List<Part> parts, List<Part> tissuesAndOrgans) {
        List<Double> doses = new ArrayList<>();
        for (Part part : parts) {
            doses.add(part.hp() <= 0 && part.maxHp() > 0 ? part.maxHp() * zeroedPartRatio : 0);
        }
        for (Part part : tissuesAndOrgans) {
            double gap = part.maxHp() - Math.max(0, part.hp());
            doses.add(gap > 0 ? Math.min(gap, part.maxHp() * tissueOrganRatio) : 0);
        }
        return doses;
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
