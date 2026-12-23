package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class MiniMagnetTest {

    @Test
    public void followLatchesAtHalf() {
        MiniMagnet magnet = new MiniMagnet();
        magnet.follow(0.4f);
        assertFalse("不到一半不吸附", magnet.latched());
        magnet.follow(0.5f);
        assertTrue("到达一半即吸附", magnet.latched());
        magnet.follow(0.2f);
        assertFalse("退回后解除", magnet.latched());
    }

    @Test
    public void advanceTakes120msToReachTarget() {
        MiniMagnet magnet = new MiniMagnet();
        magnet.follow(1f);
        magnet.advance(60_000_000L);
        assertEquals(0.5f, magnet.progress(), 0.1f);
        assertTrue(magnet.animating());
        magnet.advance(60_000_000L);
        assertEquals(1f, magnet.progress(), 0.0001f);
        assertFalse("到达目标后不再动画", magnet.animating());
    }

    @Test
    public void progressIsSmoothstepAndClamped() {
        MiniMagnet magnet = new MiniMagnet();
        magnet.follow(2f);
        magnet.advance(1_000_000_000L);
        assertEquals("进度上限 1", 1f, magnet.progress(), 0.0001f);
        magnet.reset();
        assertEquals(0f, magnet.progress(), 0.0001f);
        assertFalse(magnet.latched());
    }

    @Test
    public void scaleAndAlphaFactors() {
        assertEquals(1f, MiniMagnet.scaleFactor(0f), 0.0001f);
        assertEquals(0.35f, MiniMagnet.scaleFactor(1f), 0.0001f);
        assertEquals(0.15f, MiniMagnet.alphaFactor(1f), 0.0001f);
        assertEquals(1f, MiniMagnet.scaleFactor(Float.NaN), 0.0001f);
        assertEquals(0.35f, MiniMagnet.scaleFactor(5f), 0.0001f);
    }
}
