package dev.local.sunwindowdemo;

import android.os.*;
import android.view.SurfaceControl;
import java.util.*;
import java.util.concurrent.Executor;
import org.junit.*;
import org.junit.runner.RunWith;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.*;
import org.robolectric.annotation.Config;
import org.robolectric.shadow.api.Shadow;
import org.robolectric.util.ReflectionHelpers;
import static org.junit.Assert.*;

@RunWith(RobolectricTestRunner.class)
@Config(sdk=35,manifest=Config.NONE,shadows={WindowCloseTransitionTest.SurfaceShadow.class,WindowCloseTransitionTest.TransactionShadow.class})
public class WindowCloseTransitionTest {
    public static class Animator { boolean leashed; public boolean hasLeash(){return leashed;} }
    public static class Node {
        final Node parent;
        public final SurfaceControl mSurfaceControl=ReflectionHelpers.callConstructor(SurfaceControl.class);
        public final Animator mSurfaceAnimator=new Animator();
        final SurfaceControl.Transaction pending=new SurfaceControl.Transaction();
        Node(Node value){parent=value;}
        public boolean isDescendantOf(Node other){return parent!=null&&(parent==other||parent.isDescendantOf(other));}
        public int getRelativeDisplayRotation(){return 0;}
        public SurfaceControl.Transaction getPendingTransaction(){return pending;}
    }
    public static class Target { public final Node mContainer; Target(Node node){mContainer=node;} }
    public static class Change {
        SurfaceControl leash,snapshot;
        final Object container;
        Object parent,lastParent;
        int flags,mode=4,startRotation,endRotation;
        Change(Node node){leash=node.mSurfaceControl;container=node;parent=node.parent;}
        public Object getContainer(){return container;}
        public Object getParent(){return parent;}
        public Object getLastParent(){return lastParent;}
        public SurfaceControl getLeash(){return leash;}
        public SurfaceControl getSnapshot(){return snapshot;}
        public int getFlags(){return flags;}
        public void setFlags(int value){flags=value;}
        public int getMode(){return mode;}
        public int getStartRotation(){return startRotation;}
        public int getEndRotation(){return endRotation;}
    }
    public static class Info {
        final List<Change> changes=new ArrayList<>();
        public List<Change> getChanges(){return changes;}
    }
    public static class Transition {
        public final List<Target> mTargets=new ArrayList<>();
        public final SurfaceControl.Transaction mStartTransaction=new SurfaceControl.Transaction();
        public boolean isCollecting(){return false;}
    }
    private FrameworkAccess access;
    private WindowEngine engine;
    private WindowEngine.Session session;
    private Node display,task,activity;
    private Info info;
    private Transition transition;
    private SurfaceControl.Transaction finish;
    private final List<String> logs=new ArrayList<>();
    @Before public void setup()throws Exception{
        access=WindowCloseRecoveryTest.access();
        WindowCloseRecoveryTest.set(access,"wc",Node.class);WindowCloseRecoveryTest.set(access,"noAnimationFlag",262144);
        engine=new WindowEngine(access,logs::add);
        WindowCloseRecoveryTest.set(engine,"lock",new Object());
        WindowCloseRecoveryTest.set(engine,"handler",new Handler(Looper.getMainLooper()));
        display=new Node(null);task=new Node(display);activity=new Node(task);
        session=new WindowEngine.Session();session.task=task;session.advance(WindowSessionState.Event.BEGIN_RESTORE);session.backRequested=true;
        session.startMask=new TaskVisibilityGuard(access,task);session.startMask.hide();
        WindowCloseRecoveryTest.set(engine,"sessions",List.of(session));
        info=new Info();transition=new Transition();finish=new SurfaceControl.Transaction();
    }
    private Change add(Node node){Change c=new Change(node);transition.mTargets.add(new Target(node));info.changes.add(c);return c;}
    private void built(){engine.transitionBuilt(transition,info,finish);assertFalse(logs.toString(),logs.stream().anyMatch(s->s.startsWith("LINKED_TX_FAILED")));}
    @Test public void closeFamilyStaysOutOfShellButForeignAndDisplayChangesRemain(){
        Change owned=add(task),child=add(activity),foreign=add(new Node(display)),root=add(display);
        child.mode=2;foreign.mode=1;root.mode=6;built();
        assertEquals(List.of(foreign,root),info.changes);assertEquals(4,transition.mTargets.size());
        assertEquals(262144,owned.flags);assertEquals(262144,child.flags);assertEquals(0,foreign.flags);
        transition.mStartTransaction.apply();assertEquals(0,surface(task.mSurfaceControl).alpha,0);
        assertEquals(0,surface(activity.mSurfaceControl).alpha,0);
        finish.apply();assertEquals(0,surface(task.mSurfaceControl).alpha,0);
    }
    @Test public void activityOnlyAndEmptyShellChangesStillPreserveNativeTargets(){
        add(activity);built();assertTrue(info.changes.isEmpty());assertEquals(1,transition.mTargets.size());
    }
    @Test public void taskOnlyCloseMayLeaveShellChangesEmpty(){
        add(task);built();assertTrue(info.changes.isEmpty());assertEquals(1,transition.mTargets.size());
    }
    @Test public void snapshotRotationAndReparentedLeashKeepWholeFamilyForNativeCleanup(){
        Change owned=add(task),child=add(activity);
        child.snapshot=ReflectionHelpers.callConstructor(SurfaceControl.class);built();assertEquals(List.of(owned,child),info.changes);
        child.snapshot=null;child.endRotation=1;built();assertEquals(List.of(owned,child),info.changes);
        child.endRotation=0;child.leash=ReflectionHelpers.callConstructor(SurfaceControl.class);
        built();assertEquals(List.of(owned,child),info.changes);
    }
    @Test public void foregroundSecurityAndUnrequestedTransitionsKeepNativeChanges(){
        Change owned=add(task);
        session.restoreForeground=true;built();assertEquals(List.of(owned),info.changes);
        session.restoreForeground=false;session.prioritySuspended=true;built();assertEquals(List.of(owned),info.changes);
        session.prioritySuspended=false;session.backRequested=false;built();assertEquals(List.of(owned),info.changes);
        session.backRequested=true;owned.mode=1;built();assertEquals(List.of(owned),info.changes);
    }
    @Test public void crossTaskParentOrLastParentDependencyKeepsWholeFamily(){
        Change owned=add(task),child=add(activity),foreign=add(new Node(display));
        foreign.parent=task;built();assertEquals(List.of(owned,child,foreign),info.changes);
        foreign.parent=display;foreign.lastParent=task;built();assertEquals(List.of(owned,child,foreign),info.changes);
    }
    @Test public void nativeAnimationLeashPreventsPartialRetention(){
        Change owned=add(task),child=add(activity);activity.mSurfaceAnimator.leashed=true;
        built();assertEquals(List.of(owned,child),info.changes);
    }
    private static SurfaceShadow surface(SurfaceControl control){return Shadow.extract(control);}
    @Implements(SurfaceControl.class)
    public static class SurfaceShadow {
        float alpha=1;
        @Implementation protected boolean isValid(){return true;}
    }
    @Implements(SurfaceControl.Transaction.class)
    public static class TransactionShadow {
        @RealObject SurfaceControl.Transaction real;
        final List<Runnable> writes=new ArrayList<>();
        @Implementation protected void __constructor__(){}
        @Implementation protected SurfaceControl.Transaction setAlpha(SurfaceControl s,float alpha){writes.add(()->surface(s).alpha=alpha);return real;}
        @Implementation protected SurfaceControl.Transaction addTransactionCommittedListener(Executor executor,SurfaceControl.TransactionCommittedListener listener){return real;}
        @Implementation protected void apply(){List<Runnable> pending=new ArrayList<>(writes);writes.clear();pending.forEach(Runnable::run);}
        @Implementation protected void close(){}
    }
}
