package dev.kizuna.meridian.human.fabric.client;

import dev.kizuna.meridian.technique.fabric.client.FightVfxClient;
import dev.kizuna.meridian.technique.fabric.client.TechniqueCastStatusClient;
import dev.kizuna.meridian.technique.fabric.client.TechniqueFeelSettings;
import dev.kizuna.meridian.technique.fabric.client.TechniqueImpactFeel;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.CastStatus;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.FeelHint;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.HitTier;
import dev.kizuna.meridian.technique.protocol.pb.TechniqueMessages.TechniqueFailure;
import dev.kizuna.playeranimation.client.AnimationFeel;
import dev.kizuna.playeranimation.client.SwingTrails;
import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;

/** Human 与功法库、PA 的客户端粘合；只改变本机动画时钟和拖尾颜色。 */
public final class HumanTechniqueFeelClient implements ClientModInitializer {
    private static final int DEFAULT_HEAVY_PAUSE_TICKS = 2;
    private static final int DEFAULT_BREAK_PAUSE_TICKS = 4;
    private static final long BREAK_SLOW_TICKS = 6;
    private static final float BREAK_SLOW_RATE = 0.3f;
    private TechniqueFeelSettings settings;

    @Override
    public void onInitializeClient() {
        // 命中事件来自功法库，动画时钟与拖尾 API 来自 PA，Human 只负责把两者接起来。
        // 命中事件本就只为本机玩家出的招发出；风痕也接到同一个格斗特效总开关，NPC 和别的玩家挥击不画。
        SwingTrails.drawFor(FightVfxClient::shows);
        TechniqueImpactFeel.IMPACT.register(this::impact);
        TechniqueCastStatusClient.addListener(new TechniqueCastStatusClient.Listener() {
            @Override
            public void started(CastStatus status) {
                FeelHint feel = status.getFeel();
                SwingTrails.setTrailColor(feel.getTrailColor());
            }

            @Override
            public void rejected(String technique, TechniqueFailure failure) {
                // 施放被拒时不改变上一式已经确定的拖尾颜色。
            }
        });
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> settings = TechniqueFeelSettings.load());
        // 断线回调从网络线程来，换到客户端主线程再清。
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(() -> {
            settings = null;
            SwingTrails.clear();
            AnimationFeel.reset();
        }));
    }

    private void impact(TechniqueImpactFeel.Impact impact) {
        // 顿帧和破架慢动作只在本地执行，服务端时间与伤害顺序不受影响。
        if (settings == null) {
            return;
        }
        int pauseTicks = pauseTicks(impact.tier(), impact.feel());
        if (pauseTicks > 0) {
            AnimationFeel.pauseTicks(pauseTicks);
        }
        if (settings.slowMotion() && impact.tier() == HitTier.BREAK) {
            AnimationFeel.slowMotion(BREAK_SLOW_TICKS, BREAK_SLOW_RATE);
        }
        if (impact.feel().getTrailColor() != 0) {
            SwingTrails.setTrailColor(impact.feel().getTrailColor());
        }
    }

    private static int pauseTicks(HitTier tier, FeelHint feel) {
        // 目录填写的刻数优先；旧式没有提示时按命中档位使用样板默认值。
        if (feel.getHitPauseTicks() > 0) {
            return feel.getHitPauseTicks();
        }
        if (tier == HitTier.BREAK) {
            return DEFAULT_BREAK_PAUSE_TICKS;
        }
        return tier == HitTier.HEAVY ? DEFAULT_HEAVY_PAUSE_TICKS : 0;
    }
}
