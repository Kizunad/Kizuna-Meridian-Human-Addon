package dev.kizuna.meridian.human.fabric;

import java.util.UUID;
import net.minecraft.util.Util;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * 开服时在后台造一具不进世界的身体，照登录的次序走一遍，再丢掉。
 * 头一个玩家进服时，主线程要现载身体、协议消息和吐纳会话的几百个类；机器一忙，这一刻能拖到十几秒。
 * 这具身体有自己的账本和空回调，不碰世界存档，也不碰在线玩家。
 */
final class HumanWarmup {
    private static final Logger LOG = LoggerFactory.getLogger("meridian_human_host");
    /** 头一遍载类，后两遍把 lambda 和方法句柄连齐（12-24 裸跑：头一遍约 10 秒 CPU，第二遍 0.7 秒，之后不到半秒）。 */
    private static final int ROUNDS = 3;
    private static final long STEP_MILLIS = 1000;

    private HumanWarmup() { }

    static void start() {
        Util.backgroundExecutor().execute(() -> {
            long began = System.nanoTime();
            try {
                for (int round = 0; round < ROUNDS; round++) {
                    join();
                }
                LOG.info("预热进服身体：{} 遍，用了 {} ms", ROUNDS, (System.nanoTime() - began) / 1_000_000);
            } catch (RuntimeException | LinkageError failure) {
                // 没走通只是头一次进服慢一点，不影响开服。
                LOG.warn("预热进服身体没走通", failure);
            }
        });
    }

    /** 登录时对身体做的事：出生、接续、结算、接上吐纳会话，再走一步。 */
    static HumanPlayerBody join() {
        var body = HumanPlayerBody.born(UUID.randomUUID(), "warmup", 0);
        body.resume(0);
        body.updateBasicBreathingGrant(BasicBreathingGrant.ABSENT);
        body.settle(0);
        body.connectGathering(0, response -> { });
        body.progressProjection();
        body.observe(STEP_MILLIS, HumanPlayerBody.Motion.WALK);
        body.observe(2 * STEP_MILLIS, HumanPlayerBody.Motion.IDLE);
        return body;
    }
}
