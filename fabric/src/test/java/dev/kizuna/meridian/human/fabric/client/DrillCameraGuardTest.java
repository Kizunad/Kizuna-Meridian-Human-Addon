package dev.kizuna.meridian.human.fabric.client;

import dev.kizuna.playeranimation.client.RenderGuard;
import org.junit.After;
import org.junit.Test;

import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

/** 起伏兜底：正式行为下接住一次就关掉，开发行为照抛。 */
public final class DrillCameraGuardTest {
    private static final String ENTRY = "测试";
    private final DrillCameraGuard guard = new DrillCameraGuard();

    @After
    public void restore() {
        RenderGuard.strictOverride(null);
    }

    @Test
    public void releaseFallsBackAndStopsTrying() {
        // 第二帧起不再进正文，日志因此只有一条，镜头和身体也一起停。
        RenderGuard.strictOverride(false);
        var calls = new AtomicInteger();
        for (int frame = 0; frame < 3; frame++) {
            assertEquals("原值", guard.attempt(ENTRY, () -> {
                calls.incrementAndGet();
                throw new IllegalStateException("坏了");
            }, "原值"));
        }
        assertEquals(1, calls.get());
        assertTrue(guard.failed());
        assertEquals("原值", guard.attempt("另一个入口", () -> "起伏", "原值"));
    }

    @Test
    public void developmentStillThrows() {
        RenderGuard.strictOverride(true);
        assertThrows(IllegalStateException.class, () -> guard.attempt(ENTRY, () -> {
            throw new IllegalStateException("坏了");
        }, "原值"));
        assertFalse(guard.failed());
    }

    @Test
    public void healthyFramesPassThrough() {
        RenderGuard.strictOverride(false);
        assertEquals("起伏", guard.attempt(ENTRY, () -> "起伏", "原值"));
        assertFalse(guard.failed());
    }
}
