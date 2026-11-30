package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.technique.fabric.TechniqueFabric;
import dev.kizuna.meridian.technique.fabric.world.TechniqueStrikeScope;
import dev.kizuna.meridian.technique.server.GuardState;
import dev.kizuna.meridian.technique.server.TechniquePractice.Fact;
import dev.kizuna.meridian.technique.server.TechniquePractice.Observation;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import net.minecraft.world.entity.LivingEntity;

/**
 * 守式接住来击的事实，从伤害结算交回功法库裁定练招经验；玩家和生人共用同一套人体守式结算。
 * 守方那次守式得一次「实际减伤」，打出这一击的兵器施放得一次「被守式接住」；拳脚的接住已由肢击执行器按打中报。
 */
final class HumanPracticeFacts {
    private static final double NO_REDUCTION = 1;

    private HumanPracticeFacts() {
        // 只转述伤害附属已经结算的事实。
    }

    static void initialize() {
        // 受伤结算成功后才通知，完全挡住的一击也会补发。
        VanillaDamageFabric.registerDamageObserver(HumanPracticeFacts::observe);
    }

    private static void observe(VanillaDamageFabric.DamageEvent event) {
        // 守式真接住了带剂量的一击、而且确有减免才算；自己打自己和环境伤害不算。
        var guarded = event.input().guarded();
        LivingEntity attacker = event.attacker();
        LivingEntity defender = event.target();
        if (guarded.isEmpty() || attacker == null || attacker == defender || event.input().rawDamage() <= 0) {
            return;
        }
        GuardState guard = guarded.orElseThrow();
        if (guard.guard().getDamageMultiplier().getValue() >= NO_REDUCTION) {
            return;
        }
        var service = TechniqueFabric.service();
        service.recordPractice(new Observation(defender.getUUID(), guard.castId(), attacker.getUUID(),
                Fact.GUARD_PREVENTED));
        TechniqueStrikeScope.current(event.source()).ifPresent(strike -> service.recordPractice(
                new Observation(attacker.getUUID(), strike.effect().getCastId(), defender.getUUID(),
                        Fact.STRIKE_CAUGHT)));
    }
}
