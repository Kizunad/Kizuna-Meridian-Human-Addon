package dev.kizuna.meridian.human.server;

import com.google.protobuf.Any;
import com.google.protobuf.InvalidProtocolBufferException;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.BodyGrowth;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.DailyShares;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthEntry;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthSource;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthTarget;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.HardnessDisplay;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganStat;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.HealthMessages.OrganCapacity;
import dev.kizuna.meridian.protocol.pb.HealthMessages.PartHealthLimit;
import dev.kizuna.meridian.protocol.pb.HealthMessages.SetOrganCapacities;
import dev.kizuna.meridian.protocol.pb.HealthMessages.SetPartHealthLimits;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.SetAddonProgress;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 永久成长账：肌肉三项、器官六项、部位血量与硬度，按 (对象, 来源, 来源 ID) 分条记在身体的 addon_progress 里。
 * 每个来源不超过自己那一份，所有来源合计不超过总上限（配置可切成全部共用）；待巩固负荷和可选衰减按身体时钟懒结算，不另起每刻循环。
 * 这里只算出要提交的命令，提交和事务归各宿主。
 */
public final class HumanGrowth {
    public static final String KEY = "meridian_human:growth";
    public static final int SCHEMA_VERSION = 1;
    private static final double LN2 = Math.log(2);
    /** 剩下这么一点负荷不再保留，免得账里留一串永远巩固不完的零头。 */
    private static final double NEGLIGIBLE_LOAD = 1e-6;

    /** 一次直接给成长的结果：要提交的进度命令，和截到上限后实际给了多少（可以是 0）。 */
    public record Grant(SetAddonProgress command, double granted) { }

    /** 部位上限同步：先提交 limits，再提交 progress 记下已写的点数。 */
    public record PartLimitSync(SetPartHealthLimits limits, SetAddonProgress progress) { }

    private HumanGrowth() {
        // 只有静态入口。
    }

    public static BodyGrowth read(BodySnapshot body) {
        // 0.1.1 及更早的身体没有这个键，等于空账。
        Any saved = body.getAddonProgressMap().get(KEY);
        if (saved == null) {
            return BodyGrowth.newBuilder().setSchemaVersion(SCHEMA_VERSION).build();
        }
        return unpack(saved);
    }

    static BodyGrowth unpack(Any saved) {
        // 类型或版本不对时报存档损坏，不当空账覆盖掉。
        try {
            BodyGrowth growth = saved.unpack(BodyGrowth.class);
            if (growth.getSchemaVersion() != SCHEMA_VERSION) {
                throw HumanErrors.invalid(HumanErrors.INVALID_PROGRESS);
            }
            return growth;
        } catch (InvalidProtocolBufferException invalid) {
            throw HumanErrors.invalid(HumanErrors.INVALID_PROGRESS);
        }
    }

    /** 这个对象各来源已生效成长之和。 */
    public static double total(BodyGrowth growth, GrowthTarget target) {
        double sum = 0;
        for (GrowthEntry entry : growth.getEntriesList()) {
            if (entry.getTarget().equals(target)) {
                sum += entry.getAmount();
            }
        }
        return sum;
    }

    /** 这个对象里某一类来源（训练、丹……）已生效成长之和。 */
    static double fromSourceKind(BodyGrowth growth, GrowthTarget target, GrowthSource source) {
        double sum = 0;
        for (GrowthEntry entry : growth.getEntriesList()) {
            if (entry.getTarget().equals(target) && entry.getSource() == source) {
                sum += entry.getAmount();
            }
        }
        return sum;
    }

    /** 还能给多少：自己那一份的余量和总上限的余量取小，不小于 0。 */
    static double room(BodyGrowth growth, GrowthTarget target, GrowthSource source, HumanGrowthRules rules) {
        var kind = HumanGrowthRules.Kind.of(target);
        double total = rules.target(kind).cap() - total(growth, target);
        double own = rules.sourceCap(kind, source) - fromSourceKind(growth, target, source);
        return Math.max(0, Math.min(total, own));
    }

    /** 同一对象、同一来源 ID 已经给过多少（供丹药按来源判服用上限）。 */
    public static double fromSource(BodyGrowth growth, GrowthTarget target, String sourceId) {
        double sum = 0;
        for (GrowthEntry entry : growth.getEntriesList()) {
            if (entry.getTarget().equals(target) && entry.getSourceId().equals(sourceId)) {
                sum += entry.getAmount();
            }
        }
        return sum;
    }

    public static Grant grant(BodySnapshot body, GrowthTarget target, GrowthSource source, String sourceId,
                              double amount) {
        return grant(body, target, source, sourceId, amount, HumanGrowthRules.configured());
    }

    static Grant grant(BodySnapshot body, GrowthTarget target, GrowthSource source, String sourceId,
                       double amount, HumanGrowthRules rules) {
        // 先把旧账结算到现在，再在剩余上限里给；超出的部分截掉，回执里报实际给了多少。
        validate(body, target, source, sourceId);
        if (!Double.isFinite(amount) || amount <= 0) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH);
        }
        long now = now(body);
        BodyGrowth settled = settle(read(body), now, rules);
        double granted = Math.min(amount, room(settled, target, source, rules));
        BodyGrowth updated = update(settled, target, source, sourceId, now, granted, 0);
        return new Grant(command(updated), granted);
    }

    public static SetAddonProgress addLoad(BodySnapshot body, GrowthTarget target, GrowthSource source,
                                           String sourceId, double load) {
        return addLoad(body, target, source, sourceId, load, HumanGrowthRules.configured());
    }

    static SetAddonProgress addLoad(BodySnapshot body, GrowthTarget target, GrowthSource source, String sourceId,
                                    double load, HumanGrowthRules rules) {
        // 负荷只进待巩固，之后按半衰期慢慢长成；上限在巩固时才收紧。
        validate(body, target, source, sourceId);
        if (!Double.isFinite(load) || load <= 0) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH);
        }
        long now = now(body);
        BodyGrowth settled = settle(read(body), now, rules);
        return command(update(settled, target, source, sourceId, now, 0, load));
    }

    /** 一笔待巩固负荷。 */
    public record Load(GrowthTarget target, double load) { }

    /** 一次记多笔负荷（同一来源），合成一条进度命令；列表为空时返回空。 */
    public static Optional<SetAddonProgress> addLoads(BodySnapshot body, java.util.List<Load> loads,
                                                      GrowthSource source, String sourceId) {
        return addLoads(body, loads, source, sourceId, HumanGrowthRules.configured());
    }

    static Optional<SetAddonProgress> addLoads(BodySnapshot body, java.util.List<Load> loads, GrowthSource source,
                                               String sourceId, HumanGrowthRules rules) {
        if (loads.isEmpty()) {
            return Optional.empty();
        }
        long now = now(body);
        BodyGrowth growth = settle(read(body), now, rules);
        return Optional.of(command(record(body, growth, loads, source, sourceId, 1)));
    }

    /** 往已结算到现在的账里记一组负荷，每笔乘 factor。 */
    static BodyGrowth record(BodySnapshot body, BodyGrowth settled, java.util.List<Load> loads, GrowthSource source,
                             String sourceId, double factor) {
        // 每笔都校验对象和数值，一笔不对整组不记。
        BodyGrowth growth = settled;
        for (Load load : loads) {
            validate(body, load.target(), source, sourceId);
            if (!Double.isFinite(load.load()) || load.load() <= 0) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH);
            }
            growth = update(growth, load.target(), source, sourceId, now(body), 0, load.load() * factor);
        }
        return growth;
    }

    /**
     * 按时长记份的练法（吐纳、闭气潜水、尝毒）记一份：按当天已记份数递减，封顶后不记。
     * 负荷先由调用方按身体规则（疲劳、伤处）算好；一项都没有（比如伤着）时不记也不占当天份数。
     * day 是游戏日号，跨日从 0 重数；旧存档没有份数表时当作当天还没记过。
     */
    public static Optional<SetAddonProgress> addTimedShare(BodySnapshot body, java.util.List<Load> loads,
                                                           String methodId, long day, HumanGrowthRules rules) {
        var timed = rules.timed(methodId);
        if (loads.isEmpty() || timed.isEmpty()) {
            return Optional.empty();
        }
        long now = now(body);
        BodyGrowth growth = settle(read(body), now, rules);
        DailyShares shares = growth.getDailySharesOrDefault(methodId, DailyShares.getDefaultInstance());
        int count = shares.getDay() == day ? shares.getCount() : 0;
        double factor = timed.get().share(count);
        if (!(factor > 0)) {
            return Optional.empty();
        }
        growth = record(body, growth, loads, GrowthSource.GROWTH_SOURCE_TRAINING, methodId, factor);
        growth = growth.toBuilder().putDailyShares(methodId,
                DailyShares.newBuilder().setDay(day).setCount(count + 1).build()).build();
        return Optional.of(command(growth));
    }

    /** 把账结算到身体当前时刻；没有变化时返回空，宿主不必提交。 */
    public static Optional<SetAddonProgress> settle(BodySnapshot body) {
        return settle(body, HumanGrowthRules.configured());
    }

    static Optional<SetAddonProgress> settle(BodySnapshot body, HumanGrowthRules rules) {
        if (!body.getAddonProgressMap().containsKey(KEY)) {
            return Optional.empty();
        }
        BodyGrowth before = read(body);
        BodyGrowth after = settle(before, now(body), rules);
        return after.equals(before) ? Optional.empty() : Optional.of(command(after));
    }

    static BodyGrowth settle(BodyGrowth growth, long now, HumanGrowthRules rules) {
        // 每条先按衰减半衰期缩，再巩固这段时间里该巩固的负荷；巩固越接近本来源那一份越慢，和组织训练同一形状，
        // 另外不超过总上限的余量。
        var totals = new HashMap<GrowthTarget, Double>();
        var ownTotals = new HashMap<java.util.List<Object>, Double>();
        var decayed = new ArrayList<GrowthEntry.Builder>();
        for (GrowthEntry entry : growth.getEntriesList()) {
            var rule = rules.target(HumanGrowthRules.Kind.of(entry.getTarget()));
            long elapsed = Math.max(0, now - entry.getSettledMillis());
            double amount = entry.getAmount();
            if (rule.decayHalfLifeSeconds() > 0 && elapsed > 0) {
                amount *= remaining(elapsed, rule.decayHalfLifeSeconds());
            }
            decayed.add(entry.toBuilder().setAmount(amount));
            totals.merge(entry.getTarget(), amount, Double::sum);
            ownTotals.merge(java.util.List.of(entry.getTarget(), entry.getSource()), amount, Double::sum);
        }
        var result = growth.toBuilder().clearEntries();
        for (GrowthEntry.Builder entry : decayed) {
            var rule = rules.target(HumanGrowthRules.Kind.of(entry.getTarget()));
            long elapsed = Math.max(0, now - entry.getSettledMillis());
            double pending = entry.getPendingLoad();
            if (pending > 0 && elapsed > 0) {
                double consolidated = pending * (1 - remaining(elapsed, rule.consolidationHalfLifeSeconds()));
                var kind = HumanGrowthRules.Kind.of(entry.getTarget());
                var ownKey = java.util.List.<Object>of(entry.getTarget(), entry.getSource());
                double total = totals.get(entry.getTarget());
                double own = ownTotals.get(ownKey);
                double ownCap = rules.sourceCap(kind, entry.getSource());
                double ownRoom = Math.max(0, ownCap - own);
                double room = Math.min(ownRoom, Math.max(0, rule.cap() - total));
                double gain = 0;
                if (ownCap > 0) {
                    gain = Math.min(room, consolidated / rule.loadPerGrowth() * ownRoom / ownCap);
                }
                entry.setAmount(entry.getAmount() + gain);
                totals.put(entry.getTarget(), total + gain);
                ownTotals.put(ownKey, own + gain);
                pending -= consolidated;
                entry.setPendingLoad(pending < NEGLIGIBLE_LOAD ? 0 : pending);
            }
            entry.setSettledMillis(Math.max(entry.getSettledMillis(), now));
            result.addEntries(entry);
        }
        return result.setHardnessDisplay(hardnessDisplay(rules)).build();
    }

    static HardnessDisplay hardnessDisplay(HumanGrowthRules rules) {
        // 把硬度换算抄进账里给客户端面板显示，面板就不用自己留一份常量；配置改了下次结算就跟上。
        var hardness = rules.hardness();
        return HardnessDisplay.newBuilder().setFractionPerPoint(hardness.fractionPerPoint())
                .setMaxFraction(hardness.maxFraction()).build();
    }

    /** 死亡重生时按配置保留比例缩减已生效成长；保留比例为 1 时返回空。 */
    public static Optional<SetAddonProgress> onDeath(BodySnapshot body) {
        return onDeath(body, HumanGrowthRules.configured());
    }

    static Optional<SetAddonProgress> onDeath(BodySnapshot body, HumanGrowthRules rules) {
        double keep = rules.deathKeepFraction();
        if (keep == 1 || !body.getAddonProgressMap().containsKey(KEY)) {
            return Optional.empty();
        }
        var growth = read(body).toBuilder();
        for (int index = 0; index < growth.getEntriesCount(); index++) {
            var entry = growth.getEntries(index);
            growth.setEntries(index, entry.toBuilder().setAmount(entry.getAmount() * keep)
                    .setPendingLoad(entry.getPendingLoad() * keep));
        }
        return Optional.of(command(growth.build()));
    }

    /**
     * 把部位血量成长同步进构型上限：新上限 = 当前上限 − 上次已写 + 现在的成长。
     * 只补差额，所以和原版生命提升等别的临时上限效果互不覆盖。没有差额时返回空。
     */
    public static Optional<PartLimitSync> partLimits(BodySnapshot body) {
        BodyGrowth growth = read(body);
        var wanted = new HashMap<String, Double>();
        for (GrowthEntry entry : growth.getEntriesList()) {
            if (entry.getTarget().hasPartHp()) {
                wanted.merge(entry.getTarget().getPartHp(), entry.getAmount(), Double::sum);
            }
        }
        Map<String, Double> applied = growth.getAppliedPartHpMap();
        var limits = SetPartHealthLimits.newBuilder().setSourceId(KEY);
        var updated = growth.toBuilder();
        for (var part : body.getStructure().getPartsList()) {
            double want = wanted.getOrDefault(part.getId(), 0.0);
            double had = applied.getOrDefault(part.getId(), 0.0);
            if (want == had) {
                continue;
            }
            double maxHp = part.getMaxHp() - had + want;
            if (!(maxHp > 0)) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH);
            }
            limits.addLimits(PartHealthLimit.newBuilder().setPartId(part.getId()).setMaxHp(maxHp));
            if (want == 0) {
                updated.removeAppliedPartHp(part.getId());
            } else {
                updated.putAppliedPartHp(part.getId(), want);
            }
        }
        if (limits.getLimitsCount() == 0) {
            return Optional.empty();
        }
        return Optional.of(new PartLimitSync(limits.build(), command(updated.build())));
    }

    /** 一次器官容量同步：交给框架的容量命令，和记下「已写多少」的账。 */
    public record OrganCapacitySync(SetOrganCapacities capacities, SetAddonProgress progress) { }

    /**
     * 把器官容量成长同步进构型 volume_capacity：新容量 = 当前容量 − 上次已写 + 原容量 × 现在的成长比例。
     * 原容量 = 当前容量 − 上次已写；只补差额，和别的来源对容量的改动互不覆盖。没有差额时返回空。
     */
    public static Optional<OrganCapacitySync> organCapacities(BodySnapshot body) {
        BodyGrowth growth = read(body);
        var ratios = new HashMap<String, Double>();
        for (GrowthEntry entry : growth.getEntriesList()) {
            if (entry.getTarget().hasOrgan() && entry.getTarget().getOrgan().getStat() == OrganStat.ORGAN_CAPACITY) {
                ratios.merge(entry.getTarget().getOrgan().getOrganId(), entry.getAmount(), Double::sum);
            }
        }
        Map<String, Double> applied = growth.getAppliedOrganCapacityMap();
        var capacities = SetOrganCapacities.newBuilder().setSourceId(KEY);
        var updated = growth.toBuilder();
        for (var organ : body.getStructure().getOrgansList()) {
            double had = applied.getOrDefault(organ.getId(), 0.0);
            double base = organ.getVolumeCapacity() - had;
            double want = base * ratios.getOrDefault(organ.getId(), 0.0);
            // 原容量由「当前 − 已写」反推，浮点往返会有末位误差；差不到原容量的十亿分之一就不重写。
            if (Math.abs(want - had) <= base * 1e-9) {
                continue;
            }
            if (!(base > 0) || !Double.isFinite(want)) {
                throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH);
            }
            capacities.addCapacities(OrganCapacity.newBuilder().setOrganId(organ.getId())
                    .setVolumeCapacity(base + want));
            if (want == 0) {
                updated.removeAppliedOrganCapacity(organ.getId());
            } else {
                updated.putAppliedOrganCapacity(organ.getId(), want);
            }
        }
        if (capacities.getCapacitiesCount() == 0) {
            return Optional.empty();
        }
        return Optional.of(new OrganCapacitySync(capacities.build(), command(updated.build())));
    }

    /** 部位硬度点数（各来源之和）。 */
    public static double hardness(BodySnapshot body, String partId) {
        if (!body.getAddonProgressMap().containsKey(KEY)) {
            return 0;
        }
        return total(read(body), GrowthTarget.newBuilder().setPartHardness(partId).build());
    }

    private static BodyGrowth update(BodyGrowth growth, GrowthTarget target, GrowthSource source, String sourceId,
                                     long now, double amount, double load) {
        // 同一 (对象, 来源, 来源 ID) 合并成一条；新条目追加在末尾，顺序稳定。
        var builder = growth.toBuilder();
        for (int index = 0; index < builder.getEntriesCount(); index++) {
            GrowthEntry entry = builder.getEntries(index);
            if (entry.getTarget().equals(target) && entry.getSource() == source
                    && entry.getSourceId().equals(sourceId)) {
                builder.setEntries(index, entry.toBuilder()
                        .setAmount(entry.getAmount() + amount)
                        .setPendingLoad(entry.getPendingLoad() + load)
                        .setSettledMillis(now));
                return builder.build();
            }
        }
        if (amount == 0 && load == 0) {
            return growth;
        }
        builder.addEntries(GrowthEntry.newBuilder().setTarget(target).setSource(source).setSourceId(sourceId)
                .setAmount(amount).setPendingLoad(load).setSettledMillis(now));
        return builder.build();
    }

    private static void validate(BodySnapshot body, GrowthTarget target, GrowthSource source, String sourceId) {
        // 对象必须是这具身体实际构型里有的；来源和来源 ID 必填。
        if (source == GrowthSource.GROWTH_SOURCE_UNSPECIFIED || source == GrowthSource.UNRECOGNIZED
                || sourceId == null || !sourceId.contains(":")) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH);
        }
        HumanGrowthRules.Kind.of(target);
        var structure = body.getStructure();
        boolean exists = switch (target.getTargetCase()) {
            case MUSCLE -> structure.getTissuesList().stream()
                    .anyMatch(tissue -> tissue.getId().equals(target.getMuscle().getTissueId()));
            case ORGAN -> structure.getOrgansList().stream()
                    .anyMatch(organ -> organ.getId().equals(target.getOrgan().getOrganId()));
            case PART_HP -> structure.getPartsList().stream()
                    .anyMatch(part -> part.getId().equals(target.getPartHp()));
            case PART_HARDNESS -> structure.getPartsList().stream()
                    .anyMatch(part -> part.getId().equals(target.getPartHardness()));
            case TARGET_NOT_SET -> false;
        };
        if (!exists) {
            throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH);
        }
    }

    static long now(BodySnapshot body) {
        // 成长账一律按身体时钟记。
        return body.getSettledAt().getElapsedMillis();
    }

    private static double remaining(long elapsedMillis, double halfLifeSeconds) {
        return Math.exp(-LN2 * elapsedMillis / 1000.0 / halfLifeSeconds);
    }

    static SetAddonProgress command(BodyGrowth growth) {
        return SetAddonProgress.newBuilder().setId(KEY).setProgress(Any.pack(growth)).build();
    }
}
