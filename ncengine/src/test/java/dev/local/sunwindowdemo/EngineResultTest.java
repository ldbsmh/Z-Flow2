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
@org.robolectric.annotation.Config(sdk=35,manifest=org.robolectric.annotation.Config.NONE,
    shadows=dev.local.sunwindowdemo.ConfigProviderUidShadow.class)
public class EngineResultTest {

    private static final class FakeContext extends android.content.ContextWrapper {
        FakeContext() { super(org.robolectric.RuntimeEnvironment.getApplication()); }
        int broadcasts;
        android.content.Intent lastBroadcast;
        boolean inlineReply;

        @Override public Context getApplicationContext() { return this; }

        @Override
        public String getPackageName() {
            return "io.relimus.zflow";
        }

        @Override
        public android.content.SharedPreferences getSharedPreferences(String name, int mode) {
            return super.getSharedPreferences(name, mode);
        }

        @Override
        public void sendBroadcast(android.content.Intent intent, String permission, android.os.Bundle options) {
            broadcasts++;
            lastBroadcast = intent;
            if (inlineReply) {
                android.os.ResultReceiver reply = intent.getParcelableExtra("openReply", android.os.ResultReceiver.class);
                reply.send(1, new android.os.Bundle());
            }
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
        assertFalse(OpenResult.SUBMITTED.dispatched());
    }

    @Test public void boundContractSendsOneRequestAndMapsActualReply() {
        FakeContext host=new FakeContext();Engine engine=new Engine(host);
        io.relimus.zflow.contracts.OpenHandle handle=engine.open(LaunchRequest.app("com.example",0,-1,false,null));
        assertEquals(OpenResult.SUBMITTED,handle.getSubmissionResult());assertFalse(handle.isDone());assertEquals(1,host.broadcasts);
        android.os.ResultReceiver reply=host.lastBroadcast.getParcelableExtra("openReply",android.os.ResultReceiver.class);
        reply.send(1,new android.os.Bundle());
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(OpenResult.HANDLED,handle.getResult());engine.close();
    }

    @Test public void inlineReplyAndTimeoutNeverCauseSecondDispatch() {
        FakeContext host=new FakeContext();host.inlineReply=true;Engine engine=new Engine(host);
        io.relimus.zflow.contracts.OpenHandle first=engine.open(LaunchRequest.app("com.example",0,-1,false,null));
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(OpenResult.HANDLED,first.getResult());
        host.inlineReply=false;
        io.relimus.zflow.contracts.OpenHandle pending=engine.open(LaunchRequest.app("com.second",0,-1,false,null));
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(16));
        assertEquals(OpenResult.TIMED_OUT,pending.getResult());assertEquals(2,host.broadcasts);engine.close();
    }

    @Test public void waitingTableRejectsBeforeDispatchAndReleasesOnlyCompletedSlot() {
        FakeContext host=new FakeContext();Engine engine=new Engine(host);
        java.util.List<io.relimus.zflow.contracts.OpenHandle> handles=new java.util.ArrayList<>();
        for(int i=0;i<16;i++)handles.add(engine.open(LaunchRequest.app("com.example",0,-1,false,null)));
        assertEquals(16,host.broadcasts);
        assertEquals(OpenResult.REJECTED,engine.open(LaunchRequest.app("com.example",0,-1,false,null)).getSubmissionResult());
        assertEquals(16,host.broadcasts);handles.get(0).close();
        assertEquals(OpenResult.SUBMITTED,engine.open(LaunchRequest.app("com.example",0,-1,false,null)).getSubmissionResult());
        assertEquals(17,host.broadcasts);engine.close();
    }

    @org.robolectric.annotation.Implements(android.app.PendingIntent.class)
    public static class NotificationPendingIntentShadow extends org.robolectric.shadows.ShadowPendingIntent {
        @org.robolectric.annotation.Implementation
        protected android.os.UserHandle getCreatorUserHandle() { return android.os.Process.myUserHandle(); }
    }

    @org.robolectric.annotation.Config(shadows=NotificationPendingIntentShadow.class)
    @Test public void equalNotificationRequestsCannotConsumeEachOthersCredential() {
        FakeContext host=new FakeContext();Engine engine=new Engine(host);
        LaunchRequest owner=LaunchRequest.notification("com.example",0,null);
        LaunchRequest equalRequest=LaunchRequest.notification("com.example",0,null);
        android.app.PendingIntent credential=android.app.PendingIntent.getActivity(host,42,
            new android.content.Intent("android.intent.action.MAIN").setPackage("com.example"),android.app.PendingIntent.FLAG_IMMUTABLE);
        engine.prepareNotification(owner,new Engine.NotificationLaunch(credential,null));
        assertEquals(OpenResult.REJECTED,engine.open(equalRequest).getSubmissionResult());assertEquals(0,host.broadcasts);
        io.relimus.zflow.contracts.OpenHandle handle=engine.open(owner);
        assertEquals(OpenResult.SUBMITTED,handle.getSubmissionResult());assertEquals(1,host.broadcasts);
        assertEquals(credential,host.lastBroadcast.getParcelableExtra("shortcutLaunch",android.app.PendingIntent.class));
        assertEquals(OpenResult.REJECTED,engine.open(owner).getSubmissionResult());assertEquals(1,host.broadcasts);engine.close();
    }

    @Test public void failureWithoutDispatchEvidenceCannotAuthorizeFallback() {
        FakeContext host=new FakeContext();Engine engine=new Engine(host);
        io.relimus.zflow.contracts.OpenHandle handle=engine.open(LaunchRequest.app("com.example",0,-1,false,null));
        android.os.ResultReceiver reply=host.lastBroadcast.getParcelableExtra("openReply",android.os.ResultReceiver.class);
        reply.send(0,null);org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(OpenResult.UNKNOWN,handle.getResult());assertFalse(handle.getResult().mayFallbackToNative());engine.close();
    }

    @Test public void closeCancelsOnlyWaitingObservationAndLateReplyCannotReopenIt() {
        FakeContext host=new FakeContext();Engine engine=new Engine(host);
        io.relimus.zflow.contracts.OpenHandle handle=engine.open(LaunchRequest.app("com.example",0,-1,false,null));
        android.os.ResultReceiver reply=host.lastBroadcast.getParcelableExtra("openReply",android.os.ResultReceiver.class);
        engine.close();reply.send(1,new android.os.Bundle());
        org.robolectric.Shadows.shadowOf(android.os.Looper.getMainLooper()).idle();
        assertEquals(OpenResult.CANCELLED,handle.getResult());assertEquals(1,host.broadcasts);
        assertFalse(handle.getResult().mayFallbackToNative());
    }
}
