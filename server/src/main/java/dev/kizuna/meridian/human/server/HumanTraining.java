package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthTarget;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.MuscleGrowth;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.MuscleStat;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganGrowth;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganStat;
import dev.kizuna.meridian.protocol.pb.ActivityMessages.ActivityEffort;
import dev.kizuna.meridian.protocol.pb.ActivityMessages.BodyActivity;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
import dev.kizuna.meridian.protocol.pb.BodyMessages.OrganDefinition;
import dev.kizuna.meridian.protocol.pb.BodyMessages.TissueDefinition;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 训练骨架：重复某个动作 → 做功（疲劳）→ 休息时巩固成成长。
 * 功法里标了 training 的做功照旧进 Framework 的耐力训练；这里按训练权重表把同样的焦耳另记进成长账。
 */
public final class HumanTraining {
    public static final String SOURCE_ID = "meridian_human:training";

    private HumanTraining() {
        // 只有静态入口。
    }

    /** 这次活动的训练做功按权重表换成成长负荷；没配权重的肌肉不记。 */
    public static List<HumanGrowth.Load> loads(BodySnapshot body, BodyActivity activity, HumanGrowthRules rules) {
        var merged = new LinkedHashMap<GrowthTarget, Double>();
        for (ActivityEffort effort : activity.getEffortsList()) {
            if (!effort.getTraining() || !effort.hasTissueId()) {
                continue;
            }
            Optional<TissueDefinition> tissue = body.getStructure().getTissuesList().stream()
                    .filter(item -> item.getId().equals(effort.getTissueId())).findFirst();
            if (tissue.isEmpty()) {
                continue;
            }
            double joules = effort.getWatts() * effort.getSeconds();
            if (!(joules > 0)) {
                continue;
            }
            for (String tag : tissue.get().getTagsList()) {
                rules.training(tag).ifPresent(weights -> add(merged, tissue.get(), weights, joules));
            }
        }
        var result = new ArrayList<HumanGrowth.Load>();
        for (Map.Entry<GrowthTarget, Double> entry : merged.entrySet()) {
            result.add(new HumanGrowth.Load(entry.getKey(), entry.getValue()));
        }
        return result;
    }

    /** 起式那一刻各组织、器官的疲劳比例（0 = 不累，1 = 全累），收势时拿来给这次练法打折。 */
    public record Readiness(Map<String, Double> tissueFatigue, Map<String, Double> organFatigue) {
        public Readiness {
            tissueFatigue = Map.copyOf(tissueFatigue);
            organFatigue = Map.copyOf(organFatigue);
        }
    }

    /** 量一下这具身体现在各组织、器官有多累；没有疲劳上限的组织（皮、骨）和没有耐力的器官不记。 */
    public static Readiness readiness(BodySnapshot body) {
        var tissues = new java.util.HashMap<String, Double>();
        for (TissueDefinition tissue : body.getStructure().getTissuesList()) {
            if (tissue.getFatigueCapacity() > 0) {
                double fatigue = body.getTissueStatesList().stream().filter(state -> state.getId().equals(tissue.getId()))
                        .findFirst().map(state -> state.getFatigue()).orElse(0.0);
                tissues.put(tissue.getId(), fatigue / tissue.getFatigueCapacity());
            }
        }
        var organs = new java.util.HashMap<String, Double>();
        for (OrganDefinition organ : body.getStructure().getOrgansList()) {
            double capacity = organ.getEndurance().getEnduranceJoules();
            if (capacity > 0) {
                double fatigue = body.getOrganStatesList().stream().filter(state -> state.getId().equals(organ.getId()))
                        .findFirst().map(state -> state.getFatigueJoules()).orElse(0.0);
                organs.put(organ.getId(), fatigue / capacity);
            }
        }
        return new Readiness(tissues, organs);
    }

    /** 同下，疲劳按这具身体现在的样子量（没有起式快照的调用方用）。 */
    public static List<HumanGrowth.Load> methodLoads(BodySnapshot body, String techniqueId, HumanGrowthRules rules) {
        return methodLoads(body, techniqueId, rules, readiness(body));
    }

    /**
     * 练法：完成一次某门功法，按练法表给选中的肌肉、部位或器官各记一份待巩固负荷。
     * 每一项再按身体规则打折：起式时越累记得越少（before），收势时伤着的部位、组织、器官不记或少记（body）。
     * 这门功法不是练法、或选中的对象在这具身体上不存在、或打折到 0 时，那一项不记。
     */
    public static List<HumanGrowth.Load> methodLoads(BodySnapshot body, String techniqueId, HumanGrowthRules rules,
                                                     Readiness before) {
        var merged = new LinkedHashMap<GrowthTarget, Double>();
        for (HumanGrowthRules.MethodGrant grant : rules.method(techniqueId)) {
            switch (grant.kind()) {
                case MUSCLE_STRENGTH, MUSCLE_BURST, MUSCLE_ENDURANCE -> {
                    MuscleStat stat = switch (grant.kind()) {
                        case MUSCLE_STRENGTH -> MuscleStat.MUSCLE_STRENGTH;
                        case MUSCLE_BURST -> MuscleStat.MUSCLE_BURST;
                        default -> MuscleStat.MUSCLE_ENDURANCE;
                    };
                    body.getStructure().getTissuesList().stream()
                            .filter(tissue -> (!grant.tissueTag().isEmpty()
                                    && tissue.getTagsList().contains(grant.tissueTag()))
                                    || grant.ids().contains(tissue.getId()))
                            .forEach(tissue -> put(merged, muscle(tissue, stat), grant.load()));
                }
                case PART_HP, PART_HARDNESS -> grant.ids().stream()
                        .filter(id -> body.getStructure().getPartsList().stream().anyMatch(part -> part.getId().equals(id)))
                        .forEach(id -> put(merged, grant.kind() == HumanGrowthRules.Kind.PART_HP
                                ? GrowthTarget.newBuilder().setPartHp(id).build()
                                : GrowthTarget.newBuilder().setPartHardness(id).build(), grant.load()));
                default -> grant.ids().stream()
                        .filter(id -> body.getStructure().getOrgansList().stream().anyMatch(organ -> organ.getId().equals(id)))
                        .forEach(id -> put(merged, GrowthTarget.newBuilder().setOrgan(OrganGrowth.newBuilder()
                                .setOrganId(id).setStat(organStat(grant.kind()))).build(), grant.load()));
            }
        }
        var result = new ArrayList<HumanGrowth.Load>();
        for (Map.Entry<GrowthTarget, Double> entry : merged.entrySet()) {
            double load = entry.getValue() * factor(body, entry.getKey(), rules.methodBody(), before);
            if (load > 0) {
                result.add(new HumanGrowth.Load(entry.getKey(), load));
            }
        }
        return result;
    }

    private static double factor(BodySnapshot body, GrowthTarget target, HumanGrowthRules.MethodBody rules,
                                 Readiness before) {
        // 肌肉看自己累不累、自己和所在部位伤没伤；部位看部位上各块肌肉平均累不累、部位伤没伤；器官同理看器官。
        return switch (target.getTargetCase()) {
            case MUSCLE -> {
                var tissue = tissue(body, target.getMuscle().getTissueId());
                yield rules.freshness(before.tissueFatigue().getOrDefault(tissue.getId(), 0.0))
                        * rules.health(tissueHp(body, tissue)) * rules.health(partHp(body, tissue.getPartId()));
            }
            case PART_HP, PART_HARDNESS -> {
                String part = target.hasPartHp() ? target.getPartHp() : target.getPartHardness();
                double fatigue = body.getStructure().getTissuesList().stream()
                        .filter(tissue -> tissue.getPartId().equals(part)
                                && before.tissueFatigue().containsKey(tissue.getId()))
                        .mapToDouble(tissue -> before.tissueFatigue().get(tissue.getId())).average().orElse(0);
                yield rules.freshness(fatigue) * rules.health(partHp(body, part));
            }
            case ORGAN -> {
                var organ = body.getStructure().getOrgansList().stream()
                        .filter(item -> item.getId().equals(target.getOrgan().getOrganId())).findFirst().orElseThrow();
                double hp = body.getOrganStatesList().stream().filter(state -> state.getId().equals(organ.getId()))
                        .findFirst().filter(state -> state.hasHp()).map(state -> state.getHp())
                        .orElse(organ.getMaxHp());
                yield rules.freshness(before.organFatigue().getOrDefault(organ.getId(), 0.0))
                        * rules.health(ratio(hp, organ.getMaxHp())) * rules.health(partHp(body, organ.getPartId()));
            }
            case TARGET_NOT_SET -> 0;
        };
    }

    private static TissueDefinition tissue(BodySnapshot body, String id) {
        return body.getStructure().getTissuesList().stream().filter(item -> item.getId().equals(id)).findFirst()
                .orElseThrow();
    }

    private static double tissueHp(BodySnapshot body, TissueDefinition tissue) {
        // 状态里没写血量的组织是满的。
        double hp = body.getTissueStatesList().stream().filter(state -> state.getId().equals(tissue.getId()))
                .findFirst().filter(state -> state.hasHp()).map(state -> state.getHp()).orElse(tissue.getMaxHp());
        return ratio(hp, tissue.getMaxHp());
    }

    private static double partHp(BodySnapshot body, String partId) {
        // 部位血量比例；构型里找不到这个部位或上限为 0 时当作满的。
        var part = body.getStructure().getPartsList().stream().filter(item -> item.getId().equals(partId)).findFirst();
        if (part.isEmpty()) {
            return 1;
        }
        double hp = body.getPartStatesList().stream().filter(state -> state.getId().equals(partId)).findFirst()
                .filter(state -> state.hasHp()).map(state -> state.getHp()).orElse(part.get().getMaxHp());
        return ratio(hp, part.get().getMaxHp());
    }

    private static double ratio(double hp, double max) {
        return max > 0 ? hp / max : 1;
    }

    private static OrganStat organStat(HumanGrowthRules.Kind kind) {
        return switch (kind) {
            case ORGAN_INTAKE -> OrganStat.ORGAN_INTAKE;
            case ORGAN_RECOVERY -> OrganStat.ORGAN_RECOVERY;
            case ORGAN_THROUGHPUT -> OrganStat.ORGAN_THROUGHPUT;
            case ORGAN_DETOX -> OrganStat.ORGAN_DETOX;
            case ORGAN_DIGESTION -> OrganStat.ORGAN_DIGESTION;
            case ORGAN_CAPACITY -> OrganStat.ORGAN_CAPACITY;
            case ORGAN_ENDURANCE -> OrganStat.ORGAN_ENDURANCE;
            default -> throw HumanErrors.invalid(HumanErrors.INVALID_GROWTH);
        };
    }

    private static void add(Map<GrowthTarget, Double> merged, TissueDefinition tissue,
                            HumanGrowthRules.TrainingWeights weights, double joules) {
        // 肌肉三项记在这块肌肉上，部位血量和硬度记在它所在的部位上；权重 0 的项不记。
        put(merged, muscle(tissue, MuscleStat.MUSCLE_STRENGTH), weights.strength() * joules);
        put(merged, muscle(tissue, MuscleStat.MUSCLE_BURST), weights.burst() * joules);
        put(merged, muscle(tissue, MuscleStat.MUSCLE_ENDURANCE), weights.endurance() * joules);
        put(merged, GrowthTarget.newBuilder().setPartHp(tissue.getPartId()).build(), weights.partHp() * joules);
        put(merged, GrowthTarget.newBuilder().setPartHardness(tissue.getPartId()).build(),
                weights.partHardness() * joules);
    }

    private static GrowthTarget muscle(TissueDefinition tissue, MuscleStat stat) {
        return GrowthTarget.newBuilder().setMuscle(MuscleGrowth.newBuilder().setTissueId(tissue.getId())
                .setStat(stat)).build();
    }

    private static void put(Map<GrowthTarget, Double> merged, GrowthTarget target, double load) {
        if (load > 0) {
            merged.merge(target, load, Double::sum);
        }
    }
}
