package dev.local.sunwindowdemo;

import android.content.*;
import android.content.res.Configuration;
import android.graphics.*;
import android.os.*;
import android.view.SurfaceControl;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.Consumer;
import org.json.JSONObject;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,manifest=Config.NONE,shadows={WindowCloseTransitionTest.SurfaceShadow.class,WindowCloseTransitionTest.TransactionShadow.class})
public class WindowCloseRecoveryTest {
    private FrameworkAccess access;
    private WindowEngine engine;
    private WindowEngine.Session session;
    private Root root;
    private Atm atm;
    private Task task;
    private final List<String> events=new ArrayList<>();
    public static class Animator { public boolean hasLeash(){return false;} }
    public static class Controller {
        public boolean inTransition(Task task){return false;}
        public void setNoAnimation(Task task){}
    }
    public static class Display { public int mDisplayId=0; }
    public static class Parent {}
    public class Task {
        public int mTaskId=192,mUserId=0;
        public final Animator mSurfaceAnimator=new Animator();
        public final Controller mTransitionController=new Controller();
        public final SurfaceControl mSurfaceControl=ReflectionHelpers.callConstructor(SurfaceControl.class);
        public Rect mLastNonFullscreenBounds=new Rect(0,0,1200,2133);
        public final ComponentName realActivity=new ComponentName("example.app","example.app.Main");
        final Configuration requested=new Configuration();
        final SurfaceControl.Transaction pending=new SurfaceControl.Transaction();
        boolean attached=true,visible=true;
        public Intent getBaseIntent(){return new Intent().setIdentifier("original");}
        public boolean isAttached(){return attached;}
        public Object getDisplayContent(){return new Display();}
        public boolean isRootTask(){return true;}
        public boolean isLeafTask(){return true;}
        public Object getParent(){return new Parent();}
        public int getRelativeDisplayRotation(){return 0;}
        public Object topRunningActivity(){return this;}
        public boolean isVisibleRequested(){return visible;}
        public void setAlwaysOnTop(boolean value){events.add("top");}
        public void setFocusable(boolean value){events.add("focus");}
        public void setWindowingMode(int mode){events.add("mode");}
        public void setBounds(Rect bounds){events.add("bounds");}
        public SurfaceControl.Transaction getPendingTransaction(){return pending;}
        public boolean moveTaskToBack(Task value){
            assertSame(this,value);assertTrue(session.backRequested);
            assertNotNull(session.startMask);assertTrue(session.startMask.holding());
            events.add("back");return true;
        }
        public void onRequestedOverrideConfigurationChanged(Configuration value){events.add("config");requested.setTo(value);}
        public Configuration getRequestedOverrideConfiguration(){return requested;}
        public void forAllActivities(Consumer<Object> action){events.add("compat");}
    }
    public class Root {
        public Object anyTaskForId(int id,int mode){assertEquals(192,id);return task;}
        public void ensureActivitiesVisible(){events.add("visible");task.mLastNonFullscreenBounds=new Rect(0,0,1200,2133);}
        public void resumeFocusedTasksTopActivities(){events.add("resume");}
    }
    public class Atm {
        public void deferWindowLayout(){events.add("defer");}
        public void continueWindowLayout(){events.add("continue");}
    }
    public class Wms { public void requestTraversal(){events.add("traverse");} }
    static void set(Object owner,String name,Object value)throws Exception{
        Field field=owner.getClass().getDeclaredField(name);field.setAccessible(true);field.set(owner,value);
    }
    private Object call(String name,Class<?>[] types,Object...args)throws Throwable{
        Method method=WindowEngine.class.getDeclaredMethod(name,types);method.setAccessible(true);
        try{return method.invoke(engine,args);}catch(InvocationTargetException error){throw error.getCause();}
    }
    static FrameworkAccess access()throws Exception{
        Class<?> unsafe=Class.forName("sun.misc.Unsafe");Field singleton=unsafe.getDeclaredField("theUnsafe");singleton.setAccessible(true);
        FrameworkAccess a=(FrameworkAccess)unsafe.getMethod("allocateInstance",Class.class).invoke(singleton.get(null),FrameworkAccess.class);
        set(a,"methods",new java.util.concurrent.ConcurrentHashMap<>());set(a,"fields",new java.util.concurrent.ConcurrentHashMap<>());
        return a;
    }
    @Before public void setup()throws Exception{
        access=access();set(access,"task",Task.class);set(access,"wc",Task.class);set(access,"tda",Parent.class);
        set(access,"lookup",Root.class.getMethod("anyTaskForId",int.class,int.class));
        engine=new WindowEngine(access,value->{});root=new Root();atm=new Atm();task=new Task();
        set(engine,"root",root);set(engine,"atm",atm);set(engine,"wms",new Wms());set(engine,"lock",new Object());
        session=new WindowEngine.Session();session.task=task;session.taskId=192;session.pkg="example.app";
        session.component=task.realActivity.flattenToString();session.baseId="original";session.token=Wire.token();
        session.bounds=new Rect();session.crop=new Point(1200,2600);session.mode=1;session.topState=2;
        session.advance(WindowSessionState.Event.BEGIN_RESTORE);session.originalConfig=new Configuration();
        Object window=access.field(session.originalConfig,"windowConfiguration");
        access.call(window,"setWindowingMode",new Class<?>[]{int.class},1);
        access.call(window,"setAlwaysOnTop",new Class<?>[]{int.class},2);
        set(engine,"sessions",List.of(session));
    }
    private boolean restore()throws Throwable{return (Boolean)call("restoreTask",new Class<?>[]{WindowEngine.Session.class,boolean.class},session,false);}
    @Test public void backgroundCloseRequestsBackBeforeAnyConfigurationWrite()throws Throwable{
        assertFalse(restore());assertTrue(session.backRequested);assertTrue(events.contains("back"));
        assertFalse(events.contains("mode"));assertFalse(events.contains("bounds"));assertFalse(events.contains("config"));
        engine.afterBackInner(task);assertTrue(session.backComplete);
        events.clear();assertFalse(restore());assertTrue("visible task must keep its old geometry",events.isEmpty());
        task.attached=false;task.visible=false;assertTrue(restore());assertTrue(events.contains("config"));
    }
    @Test public void nativeBoundsCacheRestoresAfterLayoutAndLegacyUnknownIsPreserved()throws Throwable{
        task.attached=false;task.visible=false;
        for(int state=0;state<4;state++){
            session.restoreNonFullscreenBounds=state<3;
            Rect expected=state==0?null:state==1?new Rect():new Rect(20,30,620,1030);
            session.lastNonFullscreenBounds=expected;events.clear();assertTrue(restore());
            assertTrue(events.indexOf("config")<events.indexOf("visible"));
            assertEquals(state<3?expected:new Rect(0,0,1200,2133),task.mLastNonFullscreenBounds);
            if(state<3&&expected!=null)assertNotSame(expected,task.mLastNonFullscreenBounds);
            assertEquals("continue",events.get(events.size()-1));
        }
    }
    @Test public void journalDistinguishesUnknownNullEmptyAndConcreteBounds()throws Throwable{
        JSONObject legacy=(JSONObject)call("encode",new Class<?>[]{WindowEngine.Session.class},session);
        assertFalse(legacy.has("lastNonFullscreenBounds"));
        assertFalse(((WindowEngine.Session)call("decode",new Class<?>[]{JSONObject.class},legacy)).restoreNonFullscreenBounds);
        session.restoreNonFullscreenBounds=true;
        for(Rect bounds:new Rect[]{null,new Rect(),new Rect(20,30,620,1030)}){
            session.lastNonFullscreenBounds=bounds;
            JSONObject saved=(JSONObject)call("encode",new Class<?>[]{WindowEngine.Session.class},session);
            WindowEngine.Session restored=(WindowEngine.Session)call("decode",new Class<?>[]{JSONObject.class},saved);
            assertTrue(restored.restoreNonFullscreenBounds);assertEquals(bounds,restored.lastNonFullscreenBounds);
        }
        legacy.put("lastNonFullscreenBounds","bad rectangle");
        try{call("decode",new Class<?>[]{JSONObject.class},legacy);fail("Damaged cache must reject recovery");}
        catch(java.io.IOException expected){assertTrue(expected.getMessage().contains("边界缓存"));}
    }
}
