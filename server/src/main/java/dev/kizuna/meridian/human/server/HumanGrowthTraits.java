package dev.kizuna.meridian.human.server;

import com.google.protobuf.Any;
import dev.kizuna.meridian.core.Anatomy;
import dev.kizuna.meridian.core.TissueTraits;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.BodyGrowth;
import dev.kizuna.meridian.human.protocol.pb.HumanGrowthMessages.GrowthEntry;

/** 把成长账里的肌肉三项交给 Framework：倍率 = 1 + 各来源已生效成长之和。 */
public final class HumanGrowthTraits implements TissueTraits {
    @Override
    public String progressKey() {
        return HumanGrowth.KEY;
    }

    @Override
    public Factors factors(Any progress, Anatomy.TissueDefinition tissue) {
        // 只看这块组织的条目；没有条目就是单位倍率。
        BodyGrowth growth = HumanGrowth.unpack(progress);
        String id = tissue.id().value();
        double strength = 1;
        double burst = 1;
        double endurance = 1;
        for (GrowthEntry entry : growth.getEntriesList()) {
            if (!entry.getTarget().hasMuscle() || !entry.getTarget().getMuscle().getTissueId().equals(id)) {
                continue;
            }
            switch (entry.getTarget().getMuscle().getStat()) {
                case MUSCLE_STRENGTH -> strength += entry.getAmount();
                case MUSCLE_BURST -> burst += entry.getAmount();
                case MUSCLE_ENDURANCE -> endurance += entry.getAmount();
                default -> throw HumanErrors.invalid(HumanErrors.INVALID_PROGRESS);
            }
        }
        return new Factors(endurance, burst, strength);
    }
}
