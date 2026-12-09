package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthMessages.HpLoss;
import dev.kizuna.meridian.technique.fabric.world.TechniqueAfflictions;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import java.util.Comparator;
import java.util.Optional;

/**
 * 把伤害附属结算出的打中部位告诉功法库：同一刻紧接着挂的内伤照它定哪一路（胸算胸肺、腹算腹中）。
 * 先读本次指定的命中部位；没指定的读扣血最多、写了部位的那一笔。
 */
final class HumanInjuryParts {
    private HumanInjuryParts() {
        // 只登记一个伤害观察方。
    }

    static void initialize() {
        // 观察方只读已提交的结果，出错也不回滚伤害。
        VanillaDamageFabric.registerDamageObserver(event -> part(event)
                .ifPresent(partId -> TechniqueAfflictions.recordHitPart(event.target(), partId)));
    }

    private static Optional<String> part(VanillaDamageFabric.DamageEvent event) {
        // 指定了部位的命中最准；否则从实际扣血里找。
        Optional<String> aimed = event.input().hit().filter(HealthTarget::hasPartId).map(HealthTarget::getPartId);
        if (aimed.isPresent()) {
            return aimed;
        }
        return event.result().health().getDamageResolution().getLossesList().stream()
                .filter(loss -> loss.getTarget().hasPartId())
                .max(Comparator.comparingDouble(HpLoss::getHp))
                .map(loss -> loss.getTarget().getPartId());
    }
}
