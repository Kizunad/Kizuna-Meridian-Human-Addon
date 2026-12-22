package dev.kizuna.meridian.human.server;

import com.google.protobuf.Any;
import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.OrganTraits;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.BodyGrowth;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthEntry;

/** 把成长账里器官的摄入、吞吐、恢复三项交给 Framework；进食收益由 HumanMeals 读，容量由构型同步。 */
public final class HumanGrowthOrganTraits implements OrganTraits {
    @Override
    public String progressKey() {
        return HumanGrowth.KEY;
    }

    @Override
    public Factors factors(Any progress, Anatomy.OrganDefinition organ) {
        // 只看这个器官的条目；进食收益由 HumanMeals 读，容量另由构型同步，解毒还没有读者，这里都跳过。
        BodyGrowth growth = HumanGrowth.unpack(progress);
        String id = organ.id().value();
        double intake = 1;
        double throughput = 1;
        double recovery = 1;
        double endurance = 1;
        for (GrowthEntry entry : growth.getEntriesList()) {
            if (!entry.getTarget().hasOrgan() || !entry.getTarget().getOrgan().getOrganId().equals(id)) {
                continue;
            }
            switch (entry.getTarget().getOrgan().getStat()) {
                case ORGAN_INTAKE -> intake += entry.getAmount();
                case ORGAN_THROUGHPUT -> throughput += entry.getAmount();
                case ORGAN_RECOVERY -> recovery += entry.getAmount();
                case ORGAN_ENDURANCE -> endurance += entry.getAmount();
                case ORGAN_DETOX, ORGAN_DIGESTION, ORGAN_CAPACITY -> { }
                default -> throw HumanErrors.invalid(HumanErrors.INVALID_PROGRESS);
            }
        }
        return new Factors(intake, throughput, recovery, endurance);
    }
}
