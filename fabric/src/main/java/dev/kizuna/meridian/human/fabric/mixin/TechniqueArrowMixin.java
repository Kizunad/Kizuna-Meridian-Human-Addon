package dev.kizuna.meridian.human.fabric.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import dev.kizuna.meridian.human.fabric.HumanArrowLanding;
import dev.kizuna.meridian.human.fabric.HumanArrowTiming;
import dev.kizuna.meridian.human.fabric.HumanTechniqueArrow;
import dev.kizuna.meridian.technique.fabric.world.TechniqueExploitScope;
import dev.kizuna.meridian.technique.fabric.world.TechniqueTimingScope;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Exploit;
import java.util.Optional;
import java.util.function.DoublePredicate;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.level.storage.ValueInput;
import net.minecraft.world.level.storage.ValueOutput;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Invoker;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** 额外穿透、盾冷却、时机、落点与接续附着在原版箭上，不替换实体类型或命中计算。 */
@Mixin(AbstractArrow.class)
public abstract class TechniqueArrowMixin implements HumanTechniqueArrow {
    @Unique
    private static final String SHIELD_COOLDOWN_KEY = "meridian_human:shield_cooldown_millis";
    @Unique
    private static final String TIMING_KEY = "meridian_human:timing";
    @Unique
    private long meridianHumanShieldCooldownMillis;
    @Unique
    private static final String LANDING_KEY = "meridian_human:landing";
    @Unique
    private HumanArrowTiming meridianHumanArrowTiming;
    @Unique
    private HumanArrowLanding meridianHumanArrowLanding;
    @Unique
    private Vec3 meridianHumanImpact;

    @Override
    @Invoker("setPierceLevel")
    public abstract void meridianHumanSetPiercing(byte piercing);

    @Override
    public void meridianHumanShieldCooldown(long millis) {
        // 只由服务端功法执行器写入，普通原版箭保持零。
        meridianHumanShieldCooldownMillis = millis;
    }

    @Override
    public long meridianHumanShieldCooldown() {
        // 伤害入口只读箭自己的参数，施放结束后仍能正确处理晚到的箭。
        return meridianHumanShieldCooldownMillis;
    }

    @Override
    public void meridianHumanTiming(HumanArrowTiming timing) {
        // 只由服务端功法执行器写入，普通原版箭没有时机。
        meridianHumanArrowTiming = timing;
    }

    @Override
    public void meridianHumanLanding(HumanArrowLanding landing) {
        // 只由服务端功法执行器写入，普通原版箭没有落点和接续。
        meridianHumanArrowLanding = landing;
    }

    @Inject(method = "onHitEntity", at = @At("HEAD"))
    private void rememberImpact(EntityHitResult result, CallbackInfo callback) {
        // 原版算出的扎中点，落点按它分组。
        meridianHumanImpact = result.getLocation();
    }

    @WrapOperation(method = "onHitEntity", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/world/entity/Entity;hurtOrSimulate("
                    + "Lnet/minecraft/world/damagesource/DamageSource;F)Z"))
    private boolean landTimedHit(Entity target, DamageSource source, float damage, Operation<Boolean> original) {
        // 时机、落点、接续都没带的箭照原样打；带了的在射中这一刻判。穿透箭不吃盾。
        // 接续在一切结算之前读；写了不被盾挡的先把盾放下，再看盾挡没挡。
        HumanArrowLanding landing = meridianHumanArrowLanding;
        if ((meridianHumanArrowTiming == null && landing == null) || target.level().isClientSide()
                || !(target instanceof LivingEntity living)) {
            return original.call(target, source, damage);
        }
        Optional<Exploit> exploit = landing == null ? Optional.empty() : landing.active(living);
        TechniqueExploitScope.lowerShield(living, exploit);
        boolean shielded = ((AbstractArrow) (Object) this).getPierceLevel() == 0
                && TechniqueTimingScope.shielded(living, source);
        Vec3 impact = meridianHumanImpact == null ? living.position() : meridianHumanImpact;
        DoublePredicate hurt = multiplier -> original.call(target, source, (float) (damage * multiplier));
        DoublePredicate landed = landing == null ? hurt
                : multiplier -> landing.land(living, source, impact, exploit, multiplier, hurt);
        boolean damaged = meridianHumanArrowTiming == null ? landed.test(1)
                : meridianHumanArrowTiming.land(living, source, shielded, landed);
        if (damaged && !shielded && landing != null) {
            landing.settle(living, exploit);
        }
        return damaged;
    }

    @Inject(method = "addAdditionalSaveData", at = @At("TAIL"))
    private void saveShieldCooldown(ValueOutput output, CallbackInfo callback) {
        // 随原版箭保存，卸载区块后不丢失已经发出的破盾语义。
        if (meridianHumanShieldCooldownMillis > 0) {
            output.putLong(SHIELD_COOLDOWN_KEY, meridianHumanShieldCooldownMillis);
        }
        if (meridianHumanArrowTiming != null) {
            output.putString(TIMING_KEY, meridianHumanArrowTiming.save());
        }
        if (meridianHumanArrowLanding != null) {
            output.putString(LANDING_KEY, meridianHumanArrowLanding.save());
        }
    }

    @Inject(method = "readAdditionalSaveData", at = @At("TAIL"))
    private void readShieldCooldown(ValueInput input, CallbackInfo callback) {
        // 未经功法发射的原版箭自然没有附加参数。
        meridianHumanShieldCooldownMillis = input.getLongOr(SHIELD_COOLDOWN_KEY, 0);
        meridianHumanArrowTiming = HumanArrowTiming.load(input.getStringOr(TIMING_KEY, "")).orElse(null);
        meridianHumanArrowLanding = HumanArrowLanding.load(input.getStringOr(LANDING_KEY, "")).orElse(null);
    }
}
