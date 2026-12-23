package dev.local.sunwindowdemo;

import android.content.Context;

import io.relimus.zflow.contracts.LaunchRequest;
import io.relimus.zflow.contracts.OpenResult;

import org.junit.Test;

import static org.junit.Assert.*;

/**
 * Engine 的结果语义：只验证「不抛异常、不猜证据」这几条契约，
 * Wire 的广播构造在真机/真构建环境里验证。
 */
@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner.class)
@org.robolectric.annotation.Config(sdk=35,manifest=org.robolectric.annotation.Config.NONE)
public class EngineResultTest {

    private static final class FakeContext extends android.content.ContextWrapper {
        FakeContext() { super(org.robolectric.RuntimeEnvironment.getApplication()); }
        int broadcasts;

        @Override
        public String getPackageName() {
            return "io.relimus.zflow";
        }

        @Override
        public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
            return null;
        }

        @Override
        public void sendBroadcast(android.content.Intent intent, String permission, android.os.Bundle options) {
            broadcasts++;
        }
    }

    @Test
    public void invalidRequestIsRejected() {
        Engine engine = new Engine();
        assertEquals(OpenResult.REJECTED, engine.submit(new FakeContext(), null));
        assertEquals(OpenResult.REJECTED, engine.submit(new FakeContext(), LaunchRequest.app("", 0, -1, false, null)));
    }

    @Test
    public void missingContextIsUnavailable() {
        Engine engine = new Engine();
        assertEquals(OpenResult.UNAVAILABLE,
                engine.submit(null, LaunchRequest.app("com.a", 0, -1, false, null)));
    }

    @Test
    public void notificationWithoutPreparedLaunchIsRejected() {
        Engine engine = new Engine();
        assertEquals(OpenResult.REJECTED,
                engine.submit(new FakeContext(), LaunchRequest.notification("com.a", 0, null)));
    }

    @Test
    public void submittedResultDoesNotClaimInteraction() {
        // 协议 16 的回执通道不在宿主进程：submit 最多只能说「已提交」。
        assertFalse(OpenResult.SUBMITTED.dispatched());
    }
}
