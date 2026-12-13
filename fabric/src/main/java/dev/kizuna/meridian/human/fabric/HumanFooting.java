package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.human.server.HumanLimbTempo;
import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.world.TechniqueShoveScope;
import dev.kizuna.meridian.technique.server.TechniqueErrors;
import java.util.OptionalDouble;
import net.minecraft.world.entity.LivingEntity;

/** 站位要知道目标脚下稳不稳：人体按两条腿的肌肉当下力量报给功法库，弱的那条算数。 */
final class HumanFooting {
    private HumanFooting() {
        // 只登记一个监听。
    }

    static void initialize() {
        // 每次被推、被绊时现读身体，不缓存。
        TechniqueShoveScope.LEG_CAPABILITY.register(HumanFooting::legCapability);
    }

    private static OptionalDouble legCapability(LivingEntity entity) {
        // 没绑身体的生物、宿主拒绝查看的，都不报。
        var host = TechniqueFabric.service().statusHost(entity.getUUID());
        if (host.isEmpty()) {
            return OptionalDouble.empty();
        }
        try {
            var body = host.get().inspect().body();
            return new HumanLimbTempo(body.structure()).legStrength(body);
        } catch (TechniqueErrors.HostRejected rejected) {
            return OptionalDouble.empty();
        }
    }
}
