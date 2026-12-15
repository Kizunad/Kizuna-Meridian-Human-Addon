package dev.kizuna.meridian.human.server;

import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthTarget;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.MuscleGrowth;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.MuscleStat;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganGrowth;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.OrganStat;
import dev.kizuna.meridian.protocol.pb.ActivityMessages.ActivityEffort;
import dev.kizuna.meridian.protocol.pb.ActivityMessages.BodyActivity;
import dev.kizuna.meridian.protocol.pb.BodyMessages.BodySnapshot;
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

    /**
     * 练法：完成一次某门功法，按练法表给选中的肌肉、部位或器官各记一份待巩固负荷。
     * 这门功法不是练法、或选中的对象在这具身体上不存在时，那一项不记。
     */
    public static List<HumanGrowth.Load> methodLoads(BodySnapshot body, String techniqueId, HumanGrowthRules rules) {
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
                            .filter(tissue -> tissue.getTagsList().contains(grant.tissueTag()))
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
            result.add(new HumanGrowth.Load(entry.getKey(), entry.getValue()));
        }
        return result;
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
