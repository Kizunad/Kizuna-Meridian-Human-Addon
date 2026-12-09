package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.config.TomlFile;
import java.nio.file.Path;

/** 磨石的配置与纯计算：第几次磨补多少、读条多长。改物品、播动作由宿主做。 */
public final class HumanWhetstoneRules {
    public static final String FILE_NAME = "meridian-human-whetstone.toml";
    private static final double MAX_BURST_SCALE = 3;
    private static HumanWhetstoneRules configuredRules = defaults();
    private final double baseRatio;
    private final double decayStep;
    private final int maxSharpenings;
    private final int useTicks;
    private final double burstMinimum;
    private final double burstMaximum;

    private HumanWhetstoneRules(double baseRatio, double decayStep, int maxSharpenings, int useTicks,
                                double burstMinimum, double burstMaximum) {
        // 启动时固定，一次打磨不会读到半更新的配置。
        this.baseRatio = baseRatio;
        this.decayStep = decayStep;
        this.maxSharpenings = maxSharpenings;
        this.useTicks = useTicks;
        this.burstMinimum = burstMinimum;
        this.burstMaximum = burstMaximum;
    }

    public static HumanWhetstoneRules defaults() {
        // 无 Minecraft 宿主的测试沿用随包默认配置。
        return parse(TomlFile.resource(HumanWhetstoneRules.class, "/" + FILE_NAME));
    }

    public static HumanWhetstoneRules configured() {
        return configuredRules;
    }

    public static void configure(Path file) {
        // 首次启动写出可编辑配置，损坏配置明确拒绝启动。
        configuredRules = TomlFile.load(file, HumanWhetstoneRules.class, "/" + FILE_NAME, HumanWhetstoneRules::parse);
    }

    public static HumanWhetstoneRules parse(String text) {
        // 每项都校验范围；整数项必须写成整数。
        var data = TomlFile.parse(text, FILE_NAME);
        double base = number(data.get("base_ratio"), 0, 1);
        double decay = number(data.get("decay_step"), 0, 1);
        double count = number(data.get("max_sharpenings"), 1, Integer.MAX_VALUE);
        double ticks = number(data.get("use_ticks"), 1, Integer.MAX_VALUE);
        double minimum = number(data.get("burst_minimum"), Double.MIN_VALUE, 1);
        double maximum = number(data.get("burst_maximum"), 1, MAX_BURST_SCALE);
        if (count != Math.rint(count) || ticks != Math.rint(ticks)) {
            throw HumanErrors.invalid(HumanErrors.INVALID_WHETSTONE_RULES);
        }
        return new HumanWhetstoneRules(base, decay, (int) count, (int) ticks, minimum, maximum);
    }

    private static double number(Object value, double minimum, double maximum) {
        // 缺项、非数字、越界一律拒绝。
        if (!(value instanceof Number number)) {
            throw HumanErrors.invalid(HumanErrors.INVALID_WHETSTONE_RULES);
        }
        double result = number.doubleValue();
        if (!Double.isFinite(result) || result < minimum || result > maximum) {
            throw HumanErrors.invalid(HumanErrors.INVALID_WHETSTONE_RULES);
        }
        return result;
    }

    public double baseRatio() {
        return baseRatio;
    }

    /** 已经磨过 sharpened 次，这次还能不能磨。 */
    public boolean exhausted(int sharpened) {
        return sharpened >= maxSharpenings;
    }

    /**
     * 这次补回最大耐久的比例。基准由兵器决定（普通兵器用 base_ratio，附属可为自家兵器另给基准），
     * 每磨过一次少 decay_step 份基准；磨不动或算到零以下时为 0。
     */
    public double ratio(double base, int sharpened) {
        if (exhausted(sharpened)) {
            return 0;
        }
        return Math.max(0, base * (1 - sharpened * decayStep));
    }

    /** 这次补回的耐久点数，至少 1 点（比例为正时），不超过已损的量。 */
    public int repair(double base, int sharpened, int maxDamage, int damage) {
        double ratio = ratio(base, sharpened);
        if (ratio <= 0 || damage <= 0) {
            return 0;
        }
        int amount = Math.max(1, (int) Math.round(maxDamage * ratio));
        return Math.min(damage, amount);
    }

    /** 双臂爆发系数（此刻能力 ÷ 基础值）夹进配置范围。 */
    public double burstScale(double rawScale) {
        return Math.clamp(rawScale, burstMinimum, burstMaximum);
    }

    /** 按身体系数算出的读条 tick 数：系数越大越快，至少 1 tick。 */
    public int useTicks(double rawScale) {
        return Math.max(1, (int) Math.round(useTicks / burstScale(rawScale)));
    }
}
