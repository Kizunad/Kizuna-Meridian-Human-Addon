package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.human.server.HumanErrors;
import dev.kizuna.meridian.human.server.HumanGrowthRules;
import dev.kizuna.meridian.technique.server.TechniqueBreathingPractice;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffects;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BiPredicate;

/**
 * 按时长记份的练法：吐纳（运功中）、闭气潜水（在水下、气泡在掉）、尝毒（中毒在掉血）。
 * 每个玩家每门练法各攒一段秒数，攒满配置里的 seconds 记一份；条件断了就从头攒（不能一段段零碎拼）。
 * 记多少、当天递减和封顶都在 Human 服务端规则里；这里只管看玩家现在在不在做这件事。
 */
final class HumanTimedMethods {
    static final String BREATHING = "meridian_human:breathing";
    static final String DIVE = "meridian_human:dive";
    static final String POISON = "meridian_human:poison";
    private static final Logger LOG = LoggerFactory.getLogger(HumanTimedMethods.class);
    private static final int TICKS_PER_SECOND = 20;
    private static final long TICKS_PER_DAY = 24000;

    private record Method(String id, BiPredicate<ServerPlayer, HumanPlayerBody> doing) { }

    private static final List<Method> METHODS = List.of(
            new Method(BREATHING, (player, body) -> TechniqueBreathingPractice.active(body.snapshot()).isPresent()),
            new Method(DIVE, (player, body) -> player.isUnderWater() && player.getAirSupply() < player.getMaxAirSupply()
                    && !player.hasEffect(MobEffects.WATER_BREATHING) && !player.hasEffect(MobEffects.CONDUIT_POWER)),
            new Method(POISON, (player, body) -> player.hasEffect(MobEffects.POISON) && player.getHealth() > 1));
    /** 玩家 → 练法 ID → 这一段已经连着做了多少刻。 */
    private static final Map<UUID, Map<String, Integer>> RUNS = new HashMap<>();

    private HumanTimedMethods() {
        // 只有静态入口。
    }

    static void initialize() {
        // 每刻看一遍在线玩家；下线、死亡后再上来从头攒。
        ServerTickEvents.END_SERVER_TICK.register(HumanTimedMethods::tick);
        ServerLifecycleEvents.SERVER_STOPPED.register(server -> RUNS.clear());
    }

    static void forget(UUID playerId) {
        RUNS.remove(playerId);
    }

    static long day(MinecraftServer server) {
        // 游戏日号，每日递减和封顶都按它；睡觉跳夜也算跨日。
        return server.overworld().getOverworldClockTime() / TICKS_PER_DAY;
    }

    private static void tick(MinecraftServer server) {
        var rules = HumanGrowthRules.configured();
        long day = day(server);
        for (ServerPlayer player : server.getPlayerList().getPlayers()) {
            HumanPlayerBody body = HumanTechniqueHost.effectBody(player.getUUID());
            if (body == null || !player.isAlive() || player.isSpectator()) {
                RUNS.remove(player.getUUID());
                continue;
            }
            var runs = RUNS.computeIfAbsent(player.getUUID(), ignored -> new HashMap<>());
            for (Method method : METHODS) {
                var timed = rules.timed(method.id());
                if (timed.isEmpty() || !method.doing().test(player, body)) {
                    runs.remove(method.id());
                    continue;
                }
                int ticks = runs.merge(method.id(), 1, Integer::sum);
                if (ticks < timed.get().seconds() * TICKS_PER_SECOND) {
                    continue;
                }
                runs.remove(method.id());
                record(player.getUUID(), body, method.id(), day);
            }
        }
    }

    private static void record(UUID playerId, HumanPlayerBody body, String methodId, long day) {
        // 做满一段记一份；被拒只记日志，不打断这一刻别的玩家。
        try {
            if (body.recordTimedShare(HumanTechniqueHost.nowMillis(), methodId, day)) {
                HumanTechniqueHost.bodyChanged(playerId);
            }
        } catch (HumanErrors.HostRejected rejected) {
            LOG.warn(HumanErrors.TRAINING_REJECTED, rejected);
        }
    }
}
