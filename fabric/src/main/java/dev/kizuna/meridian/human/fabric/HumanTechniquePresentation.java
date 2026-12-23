package dev.kizuna.meridian.human.fabric;

import dev.kizuna.meridian.human.server.HumanTechniqueAnimations;
import dev.kizuna.meridian.human.server.HumanTechniqueAnimations.CastHand;
import dev.kizuna.meridian.human.server.HumanTechniqueAnimations.GuardMotion;
import dev.kizuna.meridian.human.server.HumanTechniqueAnimations.GuardStyle;
import dev.kizuna.meridian.human.server.HumanTechniqueAnimations.Playback;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.EffectIntent;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.Hand;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.PresentationAction;
import dev.kizuna.playeranimation.animation.PlayerAnimationAction;
import dev.kizuna.playeranimation.server.ServerPlayerAnimations;
import net.fabricmc.fabric.api.event.Event;
import net.fabricmc.fabric.api.event.EventFactory;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.HumanoidArm;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 功法表现的服务端钩子；动画适配器负责将原始起播时刻和停止意图同步到客户端。 */
public final class HumanTechniquePresentation {
    private static final long MILLIS_PER_TICK = 50;
    private static final String YUNXI_HOLD = "yunxi_flash_parry";
    private static final String YUNXI_PRESENTATION = "/meridian_story:" + YUNXI_HOLD;
    /** PA 约定：保持动作停循环时由宿主接放的收势剪辑，ID 是保持动作加这个后缀（练身卷举石锁、铁砂掌）。 */
    private static final String EXIT_SUFFIX = "_exit";
    private record PlayingClip(String id, Playback clock, long stopTick) {
        PlayingClip(String id, Playback clock) {
            // 普通片段由目录 STOP 或施放结束直接清理。
            this(id, clock, Long.MAX_VALUE);
        }
    }
    private static final Map<UUID, Map<String, PlayingClip>> playing = new HashMap<>();

    static void apply(ServerPlayer player, EffectIntent effect) {
        // 内容命名空间与 PA 剪辑目录分离，未交付剪辑的表现意图仍然成功。
        var presentation = effect.getPresentation();
        String key = effect.getCastId() + "/" + presentation.getId();
        if (presentation.getAction() == PresentationAction.STOP) {
            if (key.endsWith(YUNXI_PRESENTATION)) {
                deferHoldStop(player, key);
            } else {
                stopClip(player, key);
            }
            return;
        }
        var input = effect.getDirection();
        var direction = new HumanTechniqueAnimations.Direction(player.getYRot(), input.getX(), input.getZ());
        CastHand hand = effect.getSelectedHand() == Hand.OFF_HAND ? CastHand.OFF : CastHand.MAIN;
        boolean leftHanded = player.getMainArm() == HumanoidArm.LEFT;
        String animationId = HumanTechniqueAnimations.resolve(presentation.getId(), direction, hand, leftHanded);
        String selected;
        if (animationId.equals(GuardStyle.ARMS.clip(GuardMotion.HOLD))) {
            selected = HumanGuard.style(player).clip(GuardMotion.HOLD);
        } else {
            selected = animationId;
        }
        PlayerAnimationAction action = PlayerAnimationAction.find(selected);
        if (action == null || !action.delivered()) {
            return;
        }
        long nowMillis = player.level().getServer().overworld().getGameTime() * MILLIS_PER_TICK;
        long lateness = Math.max(0, nowMillis - effect.getScheduledMillis());
        // 没带倍率的旧意图按原速播。
        double speed = 1;
        if (presentation.hasPlaybackSpeedMultiplier()) {
            speed = presentation.getPlaybackSpeedMultiplier();
        }
        var playback = HumanTechniqueAnimations.playback(player.level().getGameTime(), presentation.getStartMillis(),
                lateness, speed);
        ServerPlayerAnimations.playFrom(player, selected, playback.startTick(), playback.rate());
        playing.computeIfAbsent(player.getUUID(), id -> new HashMap<>()).put(key, new PlayingClip(selected, playback));
    }

    static void refreshGuard(ServerPlayer player) {
        // 切槽、缴械和碎裂都从原起播 tick 与倍率续播，保留抬手或呼吸所在的时刻。
        var clips = playing.get(player.getUUID());
        if (clips == null) {
            return;
        }
        var entries = clips.entrySet().iterator();
        while (entries.hasNext()) {
            var entry = entries.next();
            PlayingClip current = entry.getValue();
            String id = current.id();
            if (current.stopTick() <= player.level().getGameTime()) {
                ServerPlayerAnimations.stop(player, id);
                entries.remove();
                continue;
            }
            if (!id.equals(GuardStyle.ARMS.clip(GuardMotion.HOLD))
                    && !id.equals(GuardStyle.WEAPON.clip(GuardMotion.HOLD))) {
                continue;
            }
            String next = HumanGuard.style(player).clip(GuardMotion.HOLD);
            if (!next.equals(id)) {
                var clock = current.clock();
                ServerPlayerAnimations.stop(player, id);
                ServerPlayerAnimations.playFrom(player, next, clock.startTick(), clock.rate());
                entry.setValue(new PlayingClip(next, clock));
            }
        }
        if (clips.isEmpty()) {
            playing.remove(player.getUUID());
        }
    }

    private static void deferHoldStop(ServerPlayer player, String key) {
        // 出口的第一刻覆盖旧守架，STOP 与收势通知任一先到都保留这一刻。
        var clips = playing.get(player.getUUID());
        if (clips != null) {
            long nextTick = player.level().getGameTime() + 1;
            clips.computeIfPresent(key, (ignored, hold) ->
                    new PlayingClip(hold.id(), hold.clock(), Math.min(hold.stopTick(), nextTick)));
        }
    }

    static void exitYunxiGuard(ServerPlayer player, String castId, GuardMotion motion) {
        // 挡中、破防和守空共用一个出口身份。手别与倍率来自本次实际起播的守架，
        // 出口片段只由这次守架记录的手别决定。
        String key = castId + YUNXI_PRESENTATION;
        String exitKey = castId + "/guard/exit";
        var clips = playing.getOrDefault(player.getUUID(), Map.of());
        var hold = clips.get(key);
        boolean hasCast = HumanTechniqueHost.hasCast(player.getUUID(), castId);
        if (hold == null || clips.containsKey(exitKey) || !hasCast) {
            return;
        }
        String side = hold.id().endsWith("_off") ? "_off" : "";
        String exit = motion == GuardMotion.HIT ? "_hit" : "_lower";
        String clip = YUNXI_HOLD + exit + side;
        var clock = new Playback(player.level().getGameTime(), hold.clock().rate());
        ServerPlayerAnimations.playFrom(player, clip, clock.startTick(), clock.rate());
        clips.put(exitKey, new PlayingClip(clip, clock));
        deferHoldStop(player, key);
    }

    private static void stopClip(ServerPlayer player, String key) {
        // 清理后的重复 STOP 不重新建立空记录，也不会影响其他施放。
        UUID playerId = player.getUUID();
        var clips = playing.get(playerId);
        if (clips == null) {
            return;
        }
        PlayingClip previous = clips.remove(key);
        if (previous != null) {
            ServerPlayerAnimations.stop(player, previous.id());
            playExit(player, previous.id());
        }
        if (clips.isEmpty()) {
            playing.remove(playerId);
        }
    }

    private static void playExit(ServerPlayer player, String stopped) {
        // 停下的是带收势的保持动作（PA 交付了「ID_exit」）就从此刻接放一遍收势；收势自己按时长播完，
        // 不记进施放的片段表，随后到的施放结束清理不会把它掐掉。没有收势剪辑的动作什么都不做。
        PlayerAnimationAction exit = PlayerAnimationAction.find(stopped + EXIT_SUFFIX);
        if (exit == null || !exit.delivered() || !exit.naturallyEnds()) {
            return;
        }
        ServerPlayerAnimations.play(player, exit.id());
    }

    static void forget(UUID playerId) {
        // 断开后不保留旧施放与实际方向剪辑的关联。
        playing.remove(playerId);
    }

    static void guardMotion(ServerPlayer player, String castId, GuardMotion motion, GuardStyle style) {
        // 受击只叠加短反馈，不重启保持段；收势片段按施放身份去重。
        String key = castId + "/guard/" + motion.name();
        var clips = playing.computeIfAbsent(player.getUUID(), id -> new HashMap<>());
        if (clips.containsKey(castId + "/guard/" + GuardMotion.LOWER.name())) {
            return;
        }
        String animation = style.clip(motion);
        var previous = clips.get(key);
        if (previous != null) {
            String previousId = previous.id();
            if (!previousId.equals(animation)) {
                ServerPlayerAnimations.stop(player, previousId);
            }
        }
        ServerPlayerAnimations.play(player, animation);
        clips.put(key, new PlayingClip(animation, new Playback(player.level().getGameTime(), 1)));
    }

    static void lowerGuard(ServerPlayer player, String castId) {
        // 只在真实收势通知时落手；先停保持和受击，重复阶段通知不能重播落手。
        UUID playerId = player.getUUID();
        if (!HumanTechniqueHost.hasCast(playerId, castId)) {
            return;
        }
        var clips = playing.getOrDefault(playerId, Map.of());
        if (clips.containsKey(castId + "/guard/" + GuardMotion.LOWER.name())) {
            return;
        }
        stopCast(player, castId);
        guardMotion(player, castId, GuardMotion.LOWER, HumanGuard.style(player));
    }

    static void breakGuard(ServerPlayer player, String castId, GuardStyle style) {
        // 收势期间用破防短片替换保持，死亡和卸载仍按本次施放清理。
        UUID playerId = player.getUUID();
        String key = castId + "/guard/break";
        if (!HumanTechniqueHost.hasCast(playerId, castId)
                || playing.getOrDefault(playerId, Map.of()).containsKey(key)) {
            return;
        }
        stopCast(player, castId);
        String clip = style.clip(GuardMotion.HIT);
        ServerPlayerAnimations.play(player, clip);
        var clock = new Playback(player.level().getGameTime(), 1);
        playing.computeIfAbsent(playerId, id -> new HashMap<>()).put(key, new PlayingClip(clip, clock));
    }

    static void stopCast(ServerPlayer player, String castId) {
        // 停实际播过的片段，包含中途选出的受击和收势，不能影响下一次施放。
        UUID playerId = player.getUUID();
        var clips = playing.get(playerId);
        if (clips == null) {
            return;
        }
        for (String key : List.copyOf(clips.keySet())) {
            if (key.startsWith(castId + "/")) {
                String stopped = clips.remove(key).id();
                ServerPlayerAnimations.stop(player, stopped);
                playExit(player, stopped);
            }
        }
        if (clips.isEmpty()) {
            playing.remove(playerId);
        }
    }

    static void clear() {
        // 服务器生命周期结束时释放表现引用。
        playing.clear();
    }

    @FunctionalInterface
    public interface Listener {
        /** 主线程通知；重试须按 requestId 幂等，异常会保留效果供功法服务重试。 */
        void apply(ServerPlayer player, String requestId, EffectIntent effect);
    }

    public static final Event<Listener> EVENT = EventFactory.createArrayBacked(Listener.class,
            listeners -> (player, requestId, effect) -> {
                // 完整保留 cast/effect 身份、START/PLAY_ONCE/STOP 和剪辑起播毫秒。
                for (Listener listener : listeners) {
                    listener.apply(player, requestId, effect);
                }
            });

    private HumanTechniquePresentation() {
        // 静态接线只保存施放与实际片段的关联，身体状态仍由 Framework 持有。
    }
}
