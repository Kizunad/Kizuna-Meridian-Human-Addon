package dev.kizuna.meridian.human.fabric;

import com.google.protobuf.InvalidProtocolBufferException;
import dev.kizuna.meridian.technique.fabric.world.TechniqueExploitScope;
import dev.kizuna.meridian.technique.fabric.world.TechniquePlacementScope;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Exploit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.LaunchProjectile;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Placement;
import java.util.Base64;
import java.util.Optional;
import java.util.function.DoublePredicate;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;

/**
 * 箭带着的落点和接续：式上写的「允许的组」、接续，和撒放那一刻射手的身体加成。
 * 扎中那一刻量箭进了哪一组、对方身上有什么，再结算；箭扎在哪儿就伤在哪儿。
 */
public record HumanArrowLanding(Placement placement, Exploit exploit, double casterScale) {
    /** 存档里消息和身体加成之间的分隔，Base64 不会用到它。 */
    private static final String SEPARATOR = "@";

    /** 式上写了落点或接续才带；都没写返回空，箭照原样。 */
    public static Optional<HumanArrowLanding> of(LaunchProjectile settings, double casterScale) {
        // 两样都没写的箭不挂任何东西。
        if (!settings.hasPlacement() && !settings.hasExploit()) {
            return Optional.empty();
        }
        return Optional.of(new HumanArrowLanding(settings.getPlacement(), settings.getExploit(), casterScale));
    }

    /** 扎中这一刻接续成不成立；没写接续永远不成立。 */
    public Optional<Exploit> active(LivingEntity target) {
        // 条件读目标此刻的样子，这一箭自己造成的不算。
        return TechniqueExploitScope.active(target, !exploit.getAnyList().isEmpty(), exploit);
    }

    /**
     * 扣这一箭的血：接续成立就换落点、乘剂量；落点按扎中点量，组在允许的组里才用。hit 收到的是伤害倍率。
     */
    public boolean land(LivingEntity target, DamageSource source, Vec3 impact, Optional<Exploit> active,
                        double multiplier, DoublePredicate hit) {
        // 套法和兵器击一样：落点在外，接续剂量在里。
        Placement allowed = TechniqueExploitScope.placement(placement, active);
        Optional<String> group = TechniquePlacementScope.impactGroup(target, impact, allowed);
        double dose = multiplier * TechniqueExploitScope.doseMultiplier(active);
        return TechniquePlacementScope.landIn(target, source, group,
                () -> TechniqueExploitScope.during(target, source, active, () -> hit.test(dose)));
    }

    /** 真扎中（没被盾挡）以后：接续给的硬直。 */
    public void settle(LivingEntity target, Optional<Exploit> active) {
        // 射手可能已经走远，按箭上记的身体加成。
        TechniqueExploitScope.settleProjectile(target, active, casterScale);
    }

    /** 写进箭的存档，卸载区块再回来仍认得。 */
    public String save() {
        // 借弹丸消息装落点和接续两项，存成一串。
        LaunchProjectile carried = LaunchProjectile.newBuilder().setPlacement(placement).setExploit(exploit).build();
        return Base64.getEncoder().encodeToString(carried.toByteArray()) + SEPARATOR + casterScale;
    }

    /** 读箭的存档；空的、坏的都当没有，箭照常飞。 */
    public static Optional<HumanArrowLanding> load(String saved) {
        // 坏档不该让整个区块读不出来。
        int split = saved.indexOf(SEPARATOR);
        if (split < 0) {
            return Optional.empty();
        }
        try {
            var carried = LaunchProjectile.parseFrom(Base64.getDecoder().decode(saved.substring(0, split)));
            double scale = Double.parseDouble(saved.substring(split + SEPARATOR.length()));
            if (!Double.isFinite(scale)) {
                return Optional.empty();
            }
            return Optional.of(new HumanArrowLanding(carried.getPlacement(), carried.getExploit(), scale));
        } catch (InvalidProtocolBufferException | IllegalArgumentException corrupt) {
            return Optional.empty();
        }
    }
}
