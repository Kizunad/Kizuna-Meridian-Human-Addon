package dev.kizuna.meridian.human.fabric.client;

import dev.kizuna.playeranimation.client.RenderGuard;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.function.Supplier;

/**
 * 练功镜头起伏在渲染路径上的兜底。开发和测试环境照抛；正式包里接住，警告一次，这次运行不再加起伏。
 *
 * <p>环境判定用 PA 的同一个开关。不直接走 {@link RenderGuard#sample}：它会把玩家记成刚退回原版，
 * 第一人称随之放出原版手臂，和还在正常画的全身重影。出错后整段关掉而不是逐帧重试，
 * 免得镜头和身体一个抬了一个没抬，画面来回跳。</p>
 */
final class DrillCameraGuard {
    private static final Logger LOG = LoggerFactory.getLogger(DrillCameraGuard.class);
    private boolean failed;
    private String faultEntry;

    /** 算一段起伏；出过错或这次出错都返回 fallback，即不加起伏的原值。 */
    <T> T attempt(String entry, Supplier<T> body, T fallback) {
        if (failed) {
            return fallback;
        }
        try {
            if (entry.equals(faultEntry)) {
                throw new IllegalStateException("测试注入的起伏故障");
            }
            return body.get();
        } catch (RuntimeException failure) {
            if (RenderGuard.strict()) {
                throw failure;
            }
            failed = true;
            LOG.warn("练功镜头起伏在{}出错，这次运行不再加起伏；只提示这一次", entry, failure);
            return fallback;
        }
    }

    /** 是否已经出过错、关掉了起伏。 */
    boolean failed() {
        return failed;
    }

    /** 只给测试用：让名为 entry 的入口抛一次异常。 */
    void faultForTest(String entry) {
        faultEntry = entry;
    }

    /** 只给测试用：撤掉注入的故障，重新放开起伏。 */
    void resetForTest() {
        faultEntry = null;
        failed = false;
    }
}
