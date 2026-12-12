package dev.kizuna.meridian.human.fabric;

import com.google.protobuf.InvalidProtocolBufferException;
import dev.kizuna.meridian.technique.fabric.world.TechniqueTimingScope;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Timing;
import java.util.Base64;
import java.util.Optional;
import java.util.function.DoublePredicate;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;

/**
 * 箭带着的时机：式上写的时机和撒放那一刻射手的身体加成。看的是射中那一刻对方在做什么，
 * 所以要随箭飞到目标身上再判。
 */
public record HumanArrowTiming(Timing timing, double casterScale) {
    /** 存档里时机消息和身体加成之间的分隔，Base64 不会用到它。 */
    private static final String SEPARATOR = "@";

    /** 射中一个活物：判时机、按倍率扣血、真打中再断式和硬直；hit 收到的是伤害倍率。 */
    public boolean land(LivingEntity target, DamageSource source, boolean shielded, DoublePredicate hit) {
        // 三步和兵器击、拳脚一样。
        TechniqueTimingScope.Judgement judgement = TechniqueTimingScope.judge(target, timing);
        boolean damaged = TechniqueTimingScope.during(target, source, judgement,
                () -> hit.test(judgement.doseMultiplier()));
        if (damaged && !shielded) {
            TechniqueTimingScope.settle(target, judgement, casterScale);
        }
        return damaged;
    }

    /** 写进箭的存档，卸载区块再回来仍认得。 */
    public String save() {
        return Base64.getEncoder().encodeToString(timing.toByteArray()) + SEPARATOR + casterScale;
    }

    /** 读箭的存档；空的、坏的都当没有时机，箭照常飞。 */
    public static Optional<HumanArrowTiming> load(String saved) {
        // 坏档不该让整个区块读不出来。
        int split = saved.indexOf(SEPARATOR);
        if (split < 0) {
            return Optional.empty();
        }
        try {
            Timing timing = Timing.parseFrom(Base64.getDecoder().decode(saved.substring(0, split)));
            double scale = Double.parseDouble(saved.substring(split + SEPARATOR.length()));
            return Double.isFinite(scale) ? Optional.of(new HumanArrowTiming(timing, scale)) : Optional.empty();
        } catch (InvalidProtocolBufferException | IllegalArgumentException corrupt) {
            return Optional.empty();
        }
    }
}
