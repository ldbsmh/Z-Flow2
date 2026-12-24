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
    public void nullSignatureCanBecomeStable() {
        RotationGate gate = new RotationGate();
        gate.begin(1000);
        assertFalse("第一次 null 签名只记时间", gate.sample(1100, true, null));
        assertFalse("不足 64ms", gate.sample(1163, true, null));
        assertTrue("null 签名稳定 64ms 即就绪，不必等 3 秒超时", gate.sample(1164, true, null));
        assertFalse(gate.expired(1164));
    }

    @Test
    public void nullAndValueSignaturesRestartStability() {
        RotationGate gate = new RotationGate();
        gate.begin(0);
        assertFalse(gate.sample(10, true, null));
        assertFalse("null 变为有值重新计时", gate.sample(80, true, "sig"));
        assertFalse(gate.sample(120, true, "sig"));
        assertTrue(gate.sample(144, true, "sig"));
        gate.defer(200);
        assertFalse("defer 后 null 重新计时", gate.sample(210, true, null));
        assertFalse(gate.sample(270, true, null));
        assertTrue(gate.sample(274, true, null));
        gate.begin(1000);
        assertFalse(gate.sample(1010, true, "sig"));
        assertFalse("有值变为 null 重新计时", gate.sample(1080, true, null));
        assertFalse(gate.sample(1140, true, null));
        assertTrue(gate.sample(1144, true, null));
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
