package dev.local.sunwindowdemo;

import org.junit.Test;

import static org.junit.Assert.*;

public class RotationGateTest {

    @Test
    public void sampleRequiresStableSignatureFor64ms() {
        RotationGate gate = new RotationGate();
        gate.begin(1000);
        assertTrue(gate.active());
        assertFalse("未就绪", gate.sample(1000, false, "sig"));
        assertFalse("第一次见到签名", gate.sample(1100, true, "sig"));
        assertFalse("不足 64ms", gate.sample(1150, true, "sig"));
        assertTrue("稳定 64ms", gate.sample(1164, true, "sig"));
    }

    @Test
    public void signatureChangeRestartsStability() {
        RotationGate gate = new RotationGate();
        gate.begin(0);
        assertFalse(gate.sample(10, true, "a"));
        assertFalse(gate.sample(70, true, "a"));
        assertFalse("签名变了重新计时", gate.sample(80, true, "b"));
        assertFalse(gate.sample(120, true, "b"));
        assertTrue(gate.sample(144, true, "b"));
    }

    @Test
    public void expirationAndGeneration() {
        RotationGate gate = new RotationGate();
        gate.begin(1000);
        assertEquals(1, gate.generation());
        assertFalse(gate.expired(3999));
        assertTrue("3 秒后过期", gate.expired(4000));
        gate.defer(5000);
        assertFalse("defer 后重新计时", gate.expired(5500));
        assertTrue(gate.expired(8000));
    }

    @Test
    public void fadeAndClear() {
        RotationGate gate = new RotationGate();
        assertEquals("未激活时完全可见", 1f, gate.alpha(100), 0.0001f);
        gate.begin(1000);
        assertEquals("激活后完全透明", 0f, gate.alpha(1100), 0.0001f);
        gate.startFade(2000);
        assertTrue(gate.fading());
        assertEquals(0.5f, gate.alpha(2075), 0.01f);
        assertEquals(1f, gate.alpha(2150), 0.0001f);
        gate.clear();
        assertFalse(gate.active());
        assertFalse(gate.fading());
        assertEquals(1f, gate.alpha(3000), 0.0001f);
    }
}
