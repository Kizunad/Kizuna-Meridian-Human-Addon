package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.core.BodySnapshot;
import dev.kizuna.meridian.core.VitalityState;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.pb.HealthMessages.ReviveBody;
import dev.kizuna.meridian.config.TomlFile;

import java.nio.file.Path;
import java.util.Locale;

/** 重生与调试复活共用人体内容费用，不保存独立寿元账户。 */
public final class HumanRevival {
    public static final String FILE_NAME = "meridian-human-revival.toml";
    /** 开了「留住最后一年」时，寿元不会低于这么多生理秒。 */
    public static final double LAST_YEAR_SECONDS = HumanBirth.SECONDS_PER_YEAR;
    /** 框架的复活命令只收正数费用；不该再扣时用一毫秒，几十亿次才抵得上一年。 */
    static final double SPARED_COST_SECONDS = 0.001;
    private static volatile HumanRevival configured = defaults();
    private final double costYears;
    private final boolean keepLastYear;

    private HumanRevival(double costYears, boolean keepLastYear) {
        // 启动时固定；真正扣款由 Framework 的健康事务执行。
        this.costYears = costYears;
        this.keepLastYear = keepLastYear;
    }

    public static HumanRevival defaults() {
        // 无 Minecraft 宿主的测试沿用随包默认配置。
        return parse(TomlFile.resource(HumanRevival.class, "/" + FILE_NAME));
    }

    public static HumanRevival configured() {
        return configured;
    }

    public static void configure(Path file) {
        // 首次启动写出可编辑配置，损坏配置明确拒绝启动。
        configured = TomlFile.load(file, HumanRevival.class, "/" + FILE_NAME, HumanRevival::parse);
    }

    public static HumanRevival parse(String text) {
        // 缺失或损坏的必需数据明确报错，不让两个入口使用不同默认值。
        var data = TomlFile.parse(text, FILE_NAME);
        if (!(data.get("lifespan_cost_years") instanceof Number number)
                || !(data.get("keep_last_year") instanceof Boolean keep)) {
            throw HumanErrors.invalid(HumanErrors.INVALID_REVIVAL);
        }
        double seconds = number.doubleValue() * HumanBirth.SECONDS_PER_YEAR;
        if (!Double.isFinite(seconds) || seconds <= 0) {
            throw HumanErrors.invalid(HumanErrors.INVALID_REVIVAL);
        }
        return new HumanRevival(number.doubleValue(), keep);
    }

    public boolean keepLastYear() {
        return keepLastYear;
    }

    public static ReviveBody request(String sourceId) {
        // 调用方只提供可信来源，不能在调试路径省略或降低复活费用。
        return request(sourceId, configured.costYears * HumanBirth.SECONDS_PER_YEAR);
    }

    /** 留住最后一年：费用最多扣到只剩一年。重复套用结果不变，重生和调试指令都在宿主提交前过这一道。 */
    public static ReviveBody keepingLastYear(ReviveBody request, VitalityState vitality) {
        double spendable = vitality.remainingSeconds() - LAST_YEAR_SECONDS;
        double cost = Math.max(SPARED_COST_SECONDS, Math.min(request.getLifespanSeconds(), spendable));
        return request.toBuilder().setLifespanSeconds(cost).build();
    }

    private static ReviveBody request(String sourceId, double seconds) {
        return ReviveBody.newBuilder().setSourceId(sourceId).setLifespanSeconds(seconds).build();
    }

    /** 这次是否扣满了一次复活费用；没扣满的，提示不能照报折损几年。 */
    public static boolean paidInFull(double spentSeconds) {
        // 实扣数是两笔大数相减，留一秒浮点余地。
        return spentSeconds >= configured.costYears * HumanBirth.SECONDS_PER_YEAR - 1;
    }

    public static String message() {
        // 提示随内容费用变化，初值使用自然的中文年数。
        String years;
        if (configured.costYears == 1) {
            years = "一年";
        } else {
            years = String.format(Locale.ROOT, "%.1f 年", configured.costYears);
        }
        return HumanErrors.REVIVAL_MESSAGE.formatted(years);
    }

    /** 读档用：寿元已经不足一年的身体拉回到剩一年；够一年的原样返回。版本、伤势和其他状态都不动。 */
    public static BodySnapshot withLastYear(BodySnapshot body) {
        VitalityState vitality = body.vitality();
        // 留一点浮点余地，正常停在最后一年的身体不会每次读档都改一遍。
        if (vitality.remainingSeconds() >= LAST_YEAR_SECONDS - 1) {
            return body;
        }
        double usable = Math.max(0, vitality.lifespanLimitSeconds() - LAST_YEAR_SECONDS);
        // 先退额外支出；自然年岁本身已经越过时，年岁也退到同一处。
        double age = Math.min(vitality.ageSeconds(), usable);
        var message = BodyProtobuf.toMessage(body).toBuilder();
        message.getVitalityBuilder().setAgeSeconds(age).setSpentLifespanSeconds(usable - age);
        return BodyProtobuf.fromMessage(message.build());
    }
}
