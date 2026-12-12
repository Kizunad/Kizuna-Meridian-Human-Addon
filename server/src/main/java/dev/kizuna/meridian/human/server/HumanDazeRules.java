package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.config.TomlFile;
import java.nio.file.Path;

/** 落点打中头、躯干后挂眩晕、岔气的档位：配置和纯计算；挂状态由宿主交功法库。 */
public final class HumanDazeRules {
    public static final String FILE_NAME = "meridian-human-daze.toml";
    private static final double MAX_SCALE_LIMIT = 4;
    private static HumanDazeRules configuredRules = defaults();
    private final double minShare;
    private final double fullShare;
    private final double minCapability;
    private final double maxScale;

    private HumanDazeRules(double minShare, double fullShare, double minCapability, double maxScale) {
        // 启动时固定，单次结算不会读到半更新的配置。
        this.minShare = minShare;
        this.fullShare = fullShare;
        this.minCapability = minCapability;
        this.maxScale = maxScale;
    }

    public static HumanDazeRules defaults() {
        // 无 Minecraft 宿主的测试沿用随包默认配置。
        return parse(TomlFile.resource(HumanDazeRules.class, "/" + FILE_NAME));
    }

    public static HumanDazeRules configured() {
        // 宿主挂状态时读启动时载入的那份。
        return configuredRules;
    }

    public static void configure(Path file) {
        // 首次启动写出可编辑配置，损坏配置明确拒绝启动。
        configuredRules = TomlFile.load(file, HumanDazeRules.class, "/" + FILE_NAME, HumanDazeRules::parse);
    }

    public static HumanDazeRules parse(String text) {
        // 四项都要有、都在范围内；份额门槛不能高过算满一档的份额。
        var data = TomlFile.parse(text, FILE_NAME);
        double minShare = number(data.get("min_share"), 0, 1, false /* inclusiveMaximum */);
        double fullShare = number(data.get("full_share"), 0, 1, true /* inclusiveMaximum */);
        double minCapability = number(data.get("min_capability"), 0, 1, true /* inclusiveMaximum */);
        double maxScale = number(data.get("max_scale"), 1, MAX_SCALE_LIMIT, true /* inclusiveMaximum */);
        if (minShare > fullShare) {
            throw HumanErrors.invalid(HumanErrors.INVALID_DAZE_RULES);
        }
        return new HumanDazeRules(minShare, fullShare, minCapability, maxScale);
    }

    /**
     * 这一下的档位；份额不到门槛返回 0（不挂）。
     *
     * @param lostHp 这一下打中部位扣掉的 HP
     * @param partMaxHp 打中部位的 HP 上限
     * @param partHpAfter 打中部位挨打后剩下的 HP
     * @param casterScale 施放者这一式的身体加成
     */
    public double scale(double lostHp, double partMaxHp, double partHpAfter, double casterScale) {
        // 份额乘加成，除以部位剩下的能力（有下限），再按算满一档的份额折算，夹在上限内。
        if (!(partMaxHp > 0) || !(lostHp > 0) || !(casterScale > 0)) {
            return 0;
        }
        double share = lostHp / partMaxHp;
        if (share < minShare) {
            return 0;
        }
        double capability = Math.max(minCapability, Math.max(0, partHpAfter) / partMaxHp);
        return Math.min(maxScale, share * casterScale / capability / fullShare);
    }

    private static double number(Object value, double minimum, double maximum, boolean inclusiveMaximum) {
        // 下限开区间；上限按项定开闭。
        if (!(value instanceof Number number)) {
            throw HumanErrors.invalid(HumanErrors.INVALID_DAZE_RULES);
        }
        double result = number.doubleValue();
        boolean aboveMaximum = inclusiveMaximum ? result > maximum : result >= maximum;
        if (!Double.isFinite(result) || result <= minimum || aboveMaximum) {
            throw HumanErrors.invalid(HumanErrors.INVALID_DAZE_RULES);
        }
        return result;
    }
}
