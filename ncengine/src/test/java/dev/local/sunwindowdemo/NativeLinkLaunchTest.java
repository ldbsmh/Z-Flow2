package dev.local.sunwindowdemo;

import android.app.ActivityOptions;
import android.content.Intent;
import android.net.Uri;
import android.os.Binder;
import java.util.List;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,manifest=Config.NONE)
public class NativeLinkLaunchTest {
    public static class Task {
        final Object display=new Object();
        public Object getDisplayContent(){return display;}
    }
    public static class Activity {
        final Task task;final int uid;final Object display;
        Activity(Task task,int uid){this.task=task;this.uid=uid;this.display=task==null?null:task.display;}
        public Task getTask(){return task;}
        public int getUid(){return uid;}
        public Object getDisplayContent(){return display;}
    }
    private FrameworkAccess access;
    private WindowEngine engine;
    private WindowEngine.Session session;
    private Task task;
    @Before public void setup()throws Exception{
        access=WindowCloseRecoveryTest.access();engine=new WindowEngine(access,value->{});
        WindowCloseRecoveryTest.set(engine,"lock",new Object());task=new Task();
        session=new WindowEngine.Session();session.task=task;session.uid=10123;session.userId=0;
        WindowCloseRecoveryTest.set(engine,"sessions",List.of(session));
    }
    private int mode(ActivityOptions options)throws Exception{return access.integer(options,"getLaunchWindowingMode");}
    @Test public void externalLinkDoesNotInheritSourceWindowingMode()throws Exception{
        ActivityOptions explicit=engine.nativeLinkOptions(new Activity(null,10124),new Activity(task,10123),null,null);
        assertNotNull(explicit);assertEquals(1,mode(explicit));assertNull(explicit.getLaunchBounds());
    }
    @Test public void internalPagesAndUnmanagedStartsStayNative()throws Exception{
        assertNull(engine.nativeLinkOptions(new Activity(null,10123),new Activity(task,10123),null,null));
        assertNull(engine.nativeLinkOptions(new Activity(null,10124),new Activity(task,10123),task,null));
        assertNull(engine.nativeLinkOptions(new Activity(null,10124),new Activity(new Task(),10123),null,null));
        assertNull(engine.nativeLinkOptions(new Activity(null,10124),null,null,null));
    }
    @Test public void explicitCallerOptionsAndSelectedShareAreNotRewritten()throws Exception{
        ActivityOptions original=ShareWindow.launchOptions(null,new android.graphics.Rect(0,0,500,900));
        assertNull(engine.nativeLinkOptions(new Activity(null,10124),new Activity(task,10123),null,original));
        assertEquals(5,mode(original));
        engine.shareLaunch.set(new WindowEngine.ShareLaunch(new Object(),original,new Binder(),task,false));
        assertNull(engine.nativeLinkOptions(new Activity(null,10124),new Activity(task,10123),null,null));
    }
    @Test public void onlyRealShareActionsEnterShareWindow(){
        assertTrue(ShareWindow.eligibleIntent(new Intent(Intent.ACTION_SEND).setType("text/plain")));
        assertTrue(ShareWindow.eligibleIntent(new Intent(Intent.ACTION_SEND_MULTIPLE).setType("image/*")));
        assertFalse(ShareWindow.eligibleIntent(new Intent(Intent.ACTION_VIEW,Uri.parse("https://example.com"))));
        assertFalse(ShareWindow.eligibleIntent(new Intent(Intent.ACTION_VIEW,Uri.parse("example://page"))));
        assertFalse(ShareWindow.eligibleIntent(new Intent("example.OPEN")));
        assertFalse(ShareWindow.eligibleIntent(new Intent(Intent.ACTION_GET_CONTENT)));
        assertFalse(ShareWindow.eligibleIntent(null));
    }
    @Test public void ordinaryStartsCannotCreateShareAcquisitionTicket()throws Exception{
        // No active managed window: a launch-chain hop has nothing to follow.
        assertNull(engine.activityStarting(null,new Object(),new Object(),0,10123));
        assertEquals(List.of(session),access.field(engine,"sessions"));
    }
    @Test public void linkedEligibilityFollowsOrdinaryAppStartsOnly(){
        // Splash -> main and other ordinary same-app hops qualify for following.
        assertTrue(ShareWindow.linkedEligibleIntent(new Intent(Intent.ACTION_MAIN)));
        assertTrue(ShareWindow.linkedEligibleIntent(new Intent(Intent.ACTION_VIEW,Uri.parse("https://example.com"))));
        assertTrue(ShareWindow.linkedEligibleIntent(new Intent("example.OPEN")));
        // Native system interactions and dial/call keep native presentation.
        assertFalse(ShareWindow.linkedEligibleIntent(new Intent(Intent.ACTION_GET_CONTENT)));
        assertFalse(ShareWindow.linkedEligibleIntent(new Intent("android.settings.SETTINGS")));
        assertFalse(ShareWindow.linkedEligibleIntent(new Intent(Intent.ACTION_DIAL,Uri.parse("tel:10086"))));
        assertFalse(ShareWindow.linkedEligibleIntent(new Intent(Intent.ACTION_CHOOSER)));
        assertFalse(ShareWindow.linkedEligibleIntent(null));
        // Sharing an APK is not an install request.
        assertFalse(ShareWindow.installerIntent(new Intent(Intent.ACTION_SEND)
            .setType("application/vnd.android.package-archive")));
        assertTrue(ShareWindow.installerIntent(new Intent(Intent.ACTION_VIEW)
            .setType("application/vnd.android.package-archive")));
    }
}
