package dev.kizuna.meridian.human.fabric;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class HumanWarmupTest {
    @Test
    public void walksTheWholeJoinPathWithoutAWorld() {
        var body = HumanWarmup.join();
        assertTrue(body.gatheringConnected());
        assertFalse(body.snapshot().vitality().dead());
        assertEquals(2000, body.snapshot().settledAt().elapsedMillis());
    }
}
