package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.human.server.HumanContent;
import dev.kizuna.meridian.human.server.HumanDazeRules;
import dev.kizuna.meridian.protocol.pb.ActivityMessages.BodyActivity;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.BodyMessages.CapabilityModifier;
import dev.kizuna.meridian.protocol.pb.BodyMessages.CurvePoint;
import dev.kizuna.meridian.protocol.pb.HealthMessages.HpLoss;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.StatusBenefit;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TargetStatus;
import dev.kizuna.meridian.technique.fabric.world.TechniqueAfflictions;
import dev.kizuna.meridian.technique.fabric.world.TechniqueDazeWinding;
import dev.kizuna.meridian.technique.fabric.world.TechniquePlacementScope;
import dev.kizuna.meridian.technique.fabric.world.TechniqueStatusBenefits;
import dev.kizuna.meridian.technique.fabric.world.TechniqueStrikeScope;
import dev.kizuna.meridian.vanilla.fabric.VanillaDamageFabric;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.TickTask;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.damagesource.DamageSource;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 落点的后果：式上写了落点、这一下落在头部组挂眩晕，落在躯干组挂岔气，档位按 {@link HumanDazeRules}。
 * 岔气挂到玩家身上时，照睡觉那样收功、断开运功吐纳，并把肌肉的耐力回复和呼吸器官的摄入压慢到状态结束；
 * 状态结束后宿主把修炼场景接回，吐纳由玩家自己再开。
 */
final class HumanDazeWinding {
    static final String DAZED = "meridian_technique:dazed";
    static final String WINDED = "meridian_technique:winded";
    static final String HEAD = "head";
    static final String TORSO = "torso";
    /** 压回复的能力倍率用这个调用身份提交，修饰 ID 也在这个命名空间下。 */
    static final String CALLER = "meridian_human_host:winded";
    private static final String MODIFIER_PREFIX = CALLER + "/";
    private static final String MUSCLE_KIND = "human:muscle";
    private static final long MILLIS_PER_TICK = 50;
    private static final double UNCHANGED = 1;
    private static final Logger LOG = LoggerFactory.getLogger("meridian_human_host/winded");
    /** 拳脚不在功法库的兵器击作用域里，出手这一下的施放身份由人体自己带。 */
    private static final ThreadLocal<EffectIntent> LIMB_STRIKE = new ThreadLocal<>();

    private HumanDazeWinding() {
        // 只登记一个伤害观察方和一个岔气监听。
    }

    static void initialize() {
        // 观察方只读已提交的伤害结果；岔气事件由功法库在挂上时发。
        VanillaDamageFabric.registerDamageObserver(HumanDazeWinding::observe);
        TechniqueDazeWinding.WINDED.register(HumanDazeWinding::winded);
    }

    static boolean during(EffectIntent effect, BooleanSupplier hit) {
        // 拳脚的一下套在这里面，伤害观察方才读得到施放者的身体加成。
        EffectIntent previous = LIMB_STRIKE.get();
        LIMB_STRIKE.set(effect);
        try {
            return hit.getAsBoolean();
        } finally {
            LIMB_STRIKE.set(previous);
        }
    }

    private static void observe(VanillaDamageFabric.DamageEvent event) {
        // 只认落点选出的组；头挂眩晕，躯干挂岔气，其它组不挂。
        LivingEntity target = event.target();
        if (event.bodyDead()) {
            return;
        }
        Optional<String> status = TechniquePlacementScope.aimedGroup(target, event.source()).flatMap(group ->
                switch (group) {
                    case HEAD -> Optional.of(DAZED);
                    case TORSO -> Optional.of(WINDED);
                    default -> Optional.empty();
                });
        if (status.isEmpty()) {
            return;
        }
        double scale = scale(event, casterScale(event.source()));
        if (scale > 0) {
            // 走命中那条路：挂上的同时在目标处播这个状态自己的声音和粒子，只调 apply 是不出声、不出粒子的。
            LivingEntity caster = event.source().getEntity() instanceof LivingEntity living ? living : target;
            var statuses = List.of(TargetStatus.newBuilder().setStatusId(status.get()).build());
            TechniqueAfflictions.strike(new TechniqueAfflictions.Hit(caster, target, statuses, scale));
        }
    }

    private static double scale(VanillaDamageFabric.DamageEvent event, double casterScale) {
        // 打中部位取扣血最多的那一笔所在部位；这一下在该部位扣的 HP 合起来算份额，挨打后剩下的 HP 算能力。
        List<HpLoss> losses = event.result().health().getDamageResolution().getLossesList();
        Optional<String> part = losses.stream().filter(loss -> loss.getTarget().hasPartId())
                .max((left, right) -> Double.compare(left.getHp(), right.getHp()))
                .map(loss -> loss.getTarget().getPartId());
        if (part.isEmpty()) {
            return 0;
        }
        String partId = part.get();
        double lost = losses.stream().filter(loss -> partId.equals(loss.getTarget().getPartId()))
                .mapToDouble(HpLoss::getHp).sum();
        BodyMessages.BodySnapshot body = event.result().body();
        double maxHp = body.getStructure().getPartsList().stream().filter(item -> item.getId().equals(partId))
                .mapToDouble(BodyMessages.PartDefinition::getMaxHp).findFirst().orElse(0);
        double hpAfter = body.getPartStatesList().stream().filter(item -> item.getId().equals(partId))
                .mapToDouble(BodyMessages.PartState::getHp).findFirst().orElse(0);
        return HumanDazeRules.configured().scale(lost, maxHp, hpAfter, casterScale);
    }

    private static double casterScale(DamageSource source) {
        // 兵器击读功法库的出手作用域；拳脚读人体自己带的；都没有按 1。
        Optional<EffectIntent> effect = TechniqueStrikeScope.current(source).map(TechniqueStrikeScope.Strike::effect)
                .or(() -> Optional.ofNullable(LIMB_STRIKE.get()));
        return effect.map(TechniqueAfflictions::bodyScale).orElse(UNCHANGED);
    }

    static boolean active(ServerPlayer player) {
        // 岔气还挂在身上。
        return player.hasEffect(TechniqueStatusBenefits.get(WINDED).effect());
    }

    private static void winded(LivingEntity target, StatusBenefit status) {
        // 只管玩家身体：收功、断开运功吐纳（和睡觉打断同一条路），再压回复到这次岔气结束。
        if (!(target instanceof ServerPlayer player)) {
            return;
        }
        // 挂状态时正在伤害事务的观察方里；server.execute 在服务器线程上会当场跑，嵌进这一下的伤害结算，
        // 所以排成下一刻的任务。
        MinecraftServer server = player.level().getServer();
        server.schedule(new TickTask(server.getTickCount(), () -> interrupt(player, status)));
    }

    private static void interrupt(ServerPlayer player, StatusBenefit status) {
        // 到这时人可能已下线或换了身体，重新认领。
        UUID playerId = player.getUUID();
        HumanPlayerBody body = HumanTechniqueHost.effectBody(playerId);
        if (body == null || player.isRemoved()) {
            return;
        }
        long millis = HumanTechniqueHost.nowMillis();
        HumanBreathingPractice.end(player);
        body.disconnectGathering(millis);
        // 睡觉打断、还等着接的自动吐纳也一并断掉：岔气打断的不自己接。
        body.forgetBreathing();
        MobEffectInstance instance = player.getEffect(TechniqueStatusBenefits.get(status.getId()).effect());
        if (instance != null) {
            slowRecovery(body, millis, instance.getDuration() * MILLIS_PER_TICK,
                    TechniqueDazeWinding.recoveryMultiplier(player));
        }
        HumanTechniqueHost.bodyChanged(playerId);
    }

    private static void slowRecovery(HumanPlayerBody body, long millis, long durationMillis, double multiplier) {
        // 上一次岔气留下的倍率先撤掉再挂新的，到期由框架清；身体修饰满了或被拒只记一笔，不拦这一下。
        BodyMessages.BodySnapshot snapshot = body.techniqueMessage();
        BodyActivity.Builder activity = BodyActivity.newBuilder();
        snapshot.getModifiersList().stream().map(CapabilityModifier::getId)
                .filter(id -> id.startsWith(MODIFIER_PREFIX)).forEach(activity::addRemoveModifiers);
        activity.addAllAddModifiers(modifiers(snapshot, millis, durationMillis, multiplier));
        BodyCommand command = BodyCommand.newBuilder().setBodyId(snapshot.getId())
                .setExpectedRevision(snapshot.getRevision()).setExecuteActivity(activity).build();
        RequestEnvelope request = RequestEnvelope.newBuilder().setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId(UUID.randomUUID().toString()).setBodyCommand(command).build();
        var response = body.applyAddonActivity(millis, CALLER, request);
        if (response.hasFailure()) {
            LOG.warn("岔气压回复没挂上：{}", response.getFailure().getCode());
        }
    }

    static List<CapabilityModifier> modifiers(BodyMessages.BodySnapshot snapshot, long millis, long durationMillis,
                                              double multiplier) {
        // 每块肌肉压耐力回复，每个呼吸器官压摄入（器官修正只认器官维度）；整段平顶，到期即止。
        var modifiers = new ArrayList<CapabilityModifier>();
        for (BodyMessages.TissueDefinition tissue : snapshot.getStructure().getTissuesList()) {
            if (tissue.getKind().equals(MUSCLE_KIND)) {
                modifiers.add(base(tissue.getId(), millis, durationMillis).setTissueId(tissue.getId())
                        .setRecoveryPeak(multiplier).build());
            }
        }
        for (var organ : HumanContent.breathing().getOrgansList()) {
            String organId = organ.getOrganId();
            modifiers.add(base(organId, millis, durationMillis).setOrganId(organId)
                    .setRecoveryPeak(UNCHANGED).setIntakePeak(multiplier).build());
        }
        return modifiers;
    }

    private static CapabilityModifier.Builder base(String targetId, long millis, long durationMillis) {
        // 力量、爆发、耐力上限不动；压哪一项由组织、器官各自填。
        return CapabilityModifier.newBuilder()
                .setId(MODIFIER_PREFIX + targetId)
                .setSource(CALLER)
                .setStartMillis(millis)
                .addCurve(CurvePoint.newBuilder().setOffsetMillis(0).setValue(UNCHANGED))
                .addCurve(CurvePoint.newBuilder().setOffsetMillis(Math.max(1, durationMillis)).setValue(UNCHANGED))
                .setStrengthPeak(UNCHANGED)
                .setBurstPeak(UNCHANGED)
                .setEndurancePeak(UNCHANGED);
    }
}
