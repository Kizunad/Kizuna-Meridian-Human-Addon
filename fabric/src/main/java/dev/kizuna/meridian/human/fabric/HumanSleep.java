package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.human.server.HumanErrors;
import dev.kizuna.meridian.human.server.HumanSleepRules;
import dev.kizuna.meridian.protocol.BodyProtobuf;
import dev.kizuna.meridian.protocol.MeridianProtocol;
import dev.kizuna.meridian.protocol.pb.BodyMessages;
import dev.kizuna.meridian.protocol.pb.BodyMessages.HealthTarget;
import dev.kizuna.meridian.protocol.pb.HealthMessages.FatigueRelief;
import dev.kizuna.meridian.protocol.pb.HealthMessages.HealBody;
import dev.kizuna.meridian.protocol.pb.HealthMessages.Healing;
import dev.kizuna.meridian.protocol.pb.HealthMessages.RestoreFatigue;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.BodyCommand;
import dev.kizuna.meridian.protocol.pb.MeridianMessages.RequestEnvelope;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.stream.Collectors;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.food.FoodData;

/**
 * 玩家睡觉恢复。宿主每 tick 看一次谁在床上：
 * <ul>
 *   <li>躺下那一刻按「关掉修炼场景」处理：结束吐纳和维持吐纳的功法、暂停开脉。睡着时不修炼，睡醒的结果与修炼无关。</li>
 *   <li>躺下时自动吐纳开着的，记在身体上（跟存档走），起床后自己接上；耐力不够、肺炼没收尾就等着。手动吐纳不接。</li>
 *   <li>躺着期间每秒给未被动作占用的组织、器官额外卸一点疲劳，合起来是更短半衰期的指数恢复。</li>
 *   <li>从「睡足」状态起床（原版跳过夜晚，或在床上躺满睡足时长）算睡满一觉：疲劳清掉、还活着的部位回血、扣饱食度、动作条提示。
 *       同一夜只算一次。</li>
 * </ul>
 * 原版跳过夜晚只拨世界时钟，身体时间按主世界累计 tick 走，不跟着跳，所以要这里补上。改动都走 Framework 健康事务。
 */
final class HumanSleep {
    static final String SOURCE_ID = "human:sleep";
    private static final int TICKS_PER_BED_STEP = 20;
    /** 起床后没能马上接上自动吐纳时，每隔这么久再看一次，和自动吐纳等耐力的间隔（250 毫秒）一样。 */
    private static final int TICKS_PER_RESUME_CHECK = 5;
    private static final double MILLIS_PER_SECOND = 1000;
    private static final int MAX_FATIGUE_DOSES = 32;
    private static final int MAX_HEAL_DOSES = 256;
    /** 一夜从正午算到下一个正午：主世界时刻 6000 是正午，一天 24000。 */
    private static final long NOON = 6000;
    private static final long TICKS_PER_DAY = 24000;
    /** 在床上的玩家：上一 tick 是否已睡足，以及上次额外恢复结算到的身体时刻。 */
    private final Map<UUID, Bed> beds = new HashMap<>();
    /** 每名玩家上一次睡满算到哪一夜；下线不清，免得重登再刷一次。 */
    private final Map<UUID, Long> rested = new HashMap<>();
    /** 起床时把躺下时关掉的修炼场景接回去，由宿主给。 */
    private final Consumer<ServerPlayer> getUp;

    HumanSleep(Consumer<ServerPlayer> getUp) {
        this.getUp = getUp;
    }

    private static final class Bed {
        final long night;
        boolean sleptLongEnough;
        long recoveredMillis;

        Bed(long night, long millis) {
            this.night = night;
            recoveredMillis = millis;
        }
    }

    /** 每 tick 每名在线玩家调用一次；返回身体是否改动过，由宿主统一记脏。 */
    boolean tick(ServerPlayer player, HumanPlayerBody body, long millis, int tickCount) {
        UUID id = player.getUUID();
        Bed bed = beds.get(id);
        if (player.isSleeping()) {
            if (bed == null) {
                beds.put(id, new Bed(night(player), millis));
                interruptCultivation(player, body, millis);
                return true;
            }
            bed.sleptLongEnough = player.isSleepingLongEnough();
            if (tickCount % TICKS_PER_BED_STEP == 0) {
                return recoverInBed(body, bed, millis);
            }
            return false;
        }
        if (bed == null) {
            // 睡着时下线再进来的、起床时条件不够的，都在这里接。
            if (!body.breathingToResume() || tickCount % TICKS_PER_RESUME_CHECK != 0) {
                return false;
            }
            boolean resumed = body.resumeBreathing(millis);
            if (resumed) {
                player.sendOverlayMessage(Component.translatable(HumanLang.BREATHING_RESUMED));
            }
            return resumed;
        }
        beds.remove(id);
        // 原版躺满 100 tick 就算睡足，起床再躺不用等；同一夜只有第一次睡满算数，反复小睡不再清疲劳、回血。
        boolean counted = bed.sleptLongEnough && !Long.valueOf(bed.night).equals(rested.get(id));
        boolean restored = false;
        if (counted) {
            rested.put(id, bed.night);
            restored = wake(player, body, millis);
        }
        // 不管睡没睡满，起床都把修炼场景接回去，玩家可以照常开吐纳。
        getUp.accept(player);
        boolean resumed = body.resumeBreathing(millis);
        // 动作条只留得住最后一句，睡满又接上了吐纳就合成一句说。
        if (restored) {
            player.sendOverlayMessage(Component.translatable(
                    resumed ? HumanLang.SLEEP_RESTED_BREATHING : HumanLang.SLEEP_RESTED));
        } else if (resumed) {
            player.sendOverlayMessage(Component.translatable(HumanLang.BREATHING_RESUMED));
        }
        return counted || resumed;
    }

    private static long night(ServerPlayer player) {
        // 按上床时主世界的时刻算是哪一夜：正午到下一个正午之间算同一夜，跳夜后的清晨仍属于刚过去的那一夜。
        return Math.floorDiv(player.level().getOverworldClockTime() - NOON, TICKS_PER_DAY);
    }

    boolean inBed(UUID playerId) {
        // 从躺下到宿主结算起床之间都算，被传送走、断线时原版已经先叫醒了也算。
        return beds.containsKey(playerId);
    }

    void forget(UUID playerId) {
        // 断线、换身体都从头算；没起床就下线不算睡满。
        beds.remove(playerId);
    }

    private static void interruptCultivation(ServerPlayer player, HumanPlayerBody body, long millis) {
        // 和关掉修炼场景走同一条收尾：已入脉、在途的真元都留在身体里。
        body.rememberBreathing(millis);
        HumanBreathingPractice.end(player);
        body.disconnectGathering(millis);
    }

    private static boolean recoverInBed(HumanPlayerBody body, Bed bed, long millis) {
        double seconds = (millis - bed.recoveredMillis) / MILLIS_PER_SECOND;
        bed.recoveredMillis = millis;
        if (seconds <= 0) {
            return false;
        }
        body.settle(millis);
        BodyMessages.BodySnapshot snapshot = BodyProtobuf.toMessage(body.snapshot());
        if (snapshot.getVitality().getDead()) {
            return false;
        }
        // 自然恢复也只在模块没被动作占用时发生，这里照同样的规矩。
        Set<String> occupied = new HashSet<>();
        for (BodyMessages.ActiveAction action : snapshot.getActionsList()) {
            occupied.addAll(action.getDefinition().getTissueIdsList());
            occupied.addAll(action.getDefinition().getOrganIdsList());
        }
        HumanSleepRules rules = HumanSleepRules.configured();
        Map<String, BodyMessages.TissueDefinition> tissues = byId(snapshot.getStructure().getTissuesList(),
                BodyMessages.TissueDefinition::getId);
        Map<String, BodyMessages.OrganDefinition> organs = byId(snapshot.getStructure().getOrgansList(),
                BodyMessages.OrganDefinition::getId);
        List<FatigueRelief> doses = new ArrayList<>();
        for (BodyMessages.TissueState state : snapshot.getTissueStatesList()) {
            var definition = tissues.get(state.getId());
            if (definition == null || occupied.contains(state.getId())) {
                continue;
            }
            double relief = rules.bedRelief(state.getFatigue(), definition.getRecoveryHalfLifeSeconds(), seconds);
            if (relief > 0) {
                doses.add(FatigueRelief.newBuilder().setTissueId(state.getId()).setAmount(relief).build());
            }
        }
        for (BodyMessages.OrganState state : snapshot.getOrganStatesList()) {
            var definition = organs.get(state.getId());
            if (definition == null || !definition.hasEndurance() || occupied.contains(state.getId())) {
                continue;
            }
            double relief = rules.bedRelief(state.getFatigueJoules(),
                    definition.getEndurance().getRecoveryHalfLifeSeconds(), seconds);
            if (relief > 0) {
                doses.add(FatigueRelief.newBuilder().setOrganId(state.getId()).setAmount(relief).build());
            }
        }
        return restore(body, millis, doses);
    }

    private static boolean wake(ServerPlayer player, HumanPlayerBody body, long millis) {
        body.settle(millis);
        BodyMessages.BodySnapshot snapshot = BodyProtobuf.toMessage(body.snapshot());
        if (snapshot.getVitality().getDead()) {
            return false;
        }
        HumanSleepRules rules = HumanSleepRules.configured();
        List<FatigueRelief> doses = new ArrayList<>();
        for (BodyMessages.TissueState state : snapshot.getTissueStatesList()) {
            double relief = rules.wakeRelief(state.getFatigue());
            if (relief > 0) {
                doses.add(FatigueRelief.newBuilder().setTissueId(state.getId()).setAmount(relief).build());
            }
        }
        for (BodyMessages.OrganState state : snapshot.getOrganStatesList()) {
            double relief = rules.wakeRelief(state.getFatigueJoules());
            if (relief > 0) {
                doses.add(FatigueRelief.newBuilder().setOrganId(state.getId()).setAmount(relief).build());
            }
        }
        restore(body, millis, doses);
        heal(player, body, millis, snapshot, rules);
        return true;
    }

    private static void heal(ServerPlayer player, HumanPlayerBody body, long millis,
                             BodyMessages.BodySnapshot snapshot, HumanSleepRules rules) {
        // 活着的部位按上限比例回，照原版自然回血的规矩扣饱食度；HP 归零的部位和组织、器官另按慢愈比例回，不扣饱食度。
        Map<String, BodyMessages.PartDefinition> definitions = byId(snapshot.getStructure().getPartsList(),
                BodyMessages.PartDefinition::getId);
        List<HumanSleepRules.Part> parts = new ArrayList<>();
        for (BodyMessages.PartState state : snapshot.getPartStatesList()) {
            var definition = definitions.get(state.getId());
            if (definition != null) {
                parts.add(new HumanSleepRules.Part(state.getId(), state.getHp(), definition.getMaxHp()));
            }
        }
        FoodData food = player.getFoodData();
        var plan = rules.heal(parts, food.getFoodLevel(), food.getSaturationLevel());
        List<Healing> doses = new ArrayList<>();
        for (int index = 0; index < parts.size(); index++) {
            double hp = plan.doses().get(index);
            if (hp > 0) {
                doses.add(Healing.newBuilder()
                        .setTarget(HealthTarget.newBuilder().setPartId(parts.get(index).id()))
                        .setHp(hp).build());
            }
        }
        // 慢愈：归零部位、组织、器官（用户 12-04 定）。待接：医疗附属的「接骨中」部位要跳过，
        // 等 opus-medical 的 HealingTreatments.suspended 合进主线后在这里接上。
        List<HumanSleepRules.Part> inner = new ArrayList<>();
        List<HealthTarget> innerTargets = new ArrayList<>();
        Map<String, BodyMessages.TissueDefinition> tissues = byId(snapshot.getStructure().getTissuesList(),
                BodyMessages.TissueDefinition::getId);
        for (BodyMessages.TissueState state : snapshot.getTissueStatesList()) {
            var definition = tissues.get(state.getId());
            if (definition != null && state.hasHp() && definition.getMaxHp() > 0) {
                inner.add(new HumanSleepRules.Part(state.getId(), state.getHp(), definition.getMaxHp()));
                innerTargets.add(HealthTarget.newBuilder().setTissueId(state.getId()).build());
            }
        }
        Map<String, BodyMessages.OrganDefinition> organs = byId(snapshot.getStructure().getOrgansList(),
                BodyMessages.OrganDefinition::getId);
        for (BodyMessages.OrganState state : snapshot.getOrganStatesList()) {
            var definition = organs.get(state.getId());
            if (definition != null && state.hasHp() && definition.getMaxHp() > 0) {
                inner.add(new HumanSleepRules.Part(state.getId(), state.getHp(), definition.getMaxHp()));
                innerTargets.add(HealthTarget.newBuilder().setOrganId(state.getId()).build());
            }
        }
        var slow = rules.slowHeal(parts, inner);
        for (int index = 0; index < slow.size(); index++) {
            double hp = slow.get(index);
            if (hp <= 0) {
                continue;
            }
            var target = index < parts.size()
                    ? HealthTarget.newBuilder().setPartId(parts.get(index).id()).build()
                    : innerTargets.get(index - parts.size());
            doses.add(Healing.newBuilder().setTarget(target).setHp(hp).build());
        }
        if (doses.isEmpty()) {
            return;
        }
        for (int from = 0; from < doses.size(); from += MAX_HEAL_DOSES) {
            var batch = HealBody.newBuilder().setSourceId(SOURCE_ID)
                    .addAllDoses(doses.subList(from, Math.min(doses.size(), from + MAX_HEAL_DOSES)));
            submit(body, millis, BodyCommand.newBuilder().setHealBody(batch));
        }
        charge(food, plan.exhaustion(), rules.healMinimumFood());
    }

    /** 扣饥饿消耗：和原版一样先扣饱和度，再扣饱食度，饱食度不低于配置下限。 */
    static void charge(FoodData food, double exhaustion, int minimumFood) {
        double units = exhaustion / HumanSleepRules.EXHAUSTION_PER_FOOD;
        float saturation = food.getSaturationLevel();
        float fromSaturation = (float) Math.min(saturation, units);
        food.setSaturation(saturation - fromSaturation);
        double rest = units - fromSaturation;
        int fromFood = (int) Math.min(Math.ceil(rest - 1e-9), Math.max(0, food.getFoodLevel() - minimumFood));
        if (fromFood > 0) {
            food.setFoodLevel(food.getFoodLevel() - fromFood);
        }
    }

    private static boolean restore(HumanPlayerBody body, long millis, List<FatigueRelief> doses) {
        // 每笔最多 32 个目标。
        for (int from = 0; from < doses.size(); from += MAX_FATIGUE_DOSES) {
            var batch = RestoreFatigue.newBuilder().setSourceId(SOURCE_ID)
                    .addAllDoses(doses.subList(from, Math.min(doses.size(), from + MAX_FATIGUE_DOSES)));
            submit(body, millis, BodyCommand.newBuilder().setRestoreFatigue(batch));
        }
        return !doses.isEmpty();
    }

    private static void submit(HumanPlayerBody body, long millis, BodyCommand.Builder command) {
        // 每笔按当前版本提交，健康入口照常做版本与授权校验。
        var request = RequestEnvelope.newBuilder()
                .setProtocolVersion(MeridianProtocol.VERSION)
                .setRequestId(UUID.randomUUID().toString())
                .setBodyCommand(command
                        .setBodyId(body.snapshot().id().value())
                        .setExpectedRevision(body.snapshot().revision()))
                .build();
        var response = body.applyHealth(millis, request);
        if (response.hasFailure()) {
            throw HumanErrors.hostRejected(response.getFailure().getCode());
        }
    }

    private static <T> Map<String, T> byId(List<T> items, Function<T, String> id) {
        return items.stream().collect(Collectors.toMap(id, item -> item, (first, second) -> first));
    }
}
