package dev.local.sunwindowdemo;

import android.app.KeyguardManager;
import android.app.ActivityOptions;
import android.content.*;
import android.content.res.Configuration;
import android.view.WindowManager;
import android.graphics.*;
import android.os.*;
import android.util.AtomicFile;
import android.view.Choreographer;
import android.view.animation.PathInterpolator;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.function.Consumer;
import org.json.*;

/** Related freeform tasks share one presentation and a live host lease.
 * No global freeform override or system configuration writes. Explicit suggestion input is isolated.
 */
final class WindowEngine {
    final FrameworkAccess a;
    private final AndroidWindowPresentation presentation;
    private final Consumer<String> log;
    private final AtomicFile journal = new AtomicFile(new java.io.File("/data/system","sunwindow-demo5.json"));
    private final WindowOrientation orientations=new WindowOrientation(new java.io.File("/data/system","nativecomplements-window-orientation.json"));
    private final java.util.concurrent.atomic.AtomicBoolean orientationSaveQueued=new java.util.concurrent.atomic.AtomicBoolean();
    private boolean launchRoutingReady;
    void launchRoutingReady(){launchRoutingReady=true;}
    private Context context;
    private Object wms, root, lock, atm;
    private Handler handler;
    private Choreographer frames;
    private WindowAudio audio;
    private TaskCleanupGuard cleanup;
    /** 返回句柄供外层纳入安装回滚列表；失败返回 null。 */
    io.github.libxposed.api.XposedInterface.HookHandle installCleanupGuard(
            io.github.libxposed.api.XposedModule module,ClassLoader loader){
        TaskCleanupGuard guard=new TaskCleanupGuard(log);
        io.github.libxposed.api.XposedInterface.HookHandle handle=guard.install(module,loader);
        if(handle!=null)cleanup=guard;
        return handle;
    }
    /** 外层安装失败回滚时清掉本引擎已置位的就绪标记，避免半装状态被当可用。 */
    void rollbackInstall(){
        cleanup=null;continuationReady=false;visibleResumeReady=false;
        launchRoutingReady=false;hooksReady=false;drawHookReady=false;
    }
    private boolean visibleResumeReady;
    void visibleResumeReady(){visibleResumeReady=true;}
    /** finishDrawing 钩子就绪后，入场才可要求接管后的真实绘制（见 EntryDrawPolicy）。 */
    private volatile boolean drawHookReady;
    void drawHookReady(){drawHookReady=true;}
    private IBinder frameSink;
    private volatile int clientUid=-1,uiUid=-1;
    private IBinder uiLease;
    private long uiSeen;
    private boolean uiReady;
    private volatile boolean landscapeShareWindow,endOnClose,keepEdgeAwake;
    private volatile boolean autoMinimizeOnOpen=true;
    private WindowContinuation continuation;
    private boolean continuationReady;
    void continuationReady(){continuationReady=true;}
    record ShareLaunch(Object request,ActivityOptions options,IBinder lease,Object sourceTask,boolean nativeFullscreen) {}
    private record ShareStarted(Session target,Session displaced,Session previous,java.util.List<Session> previousPinned) {}
    private record ShareReused(Session target) {}
    final ThreadLocal<ShareLaunch> shareLaunch=new ThreadLocal<>();
    /** fullscreen: the topmost visible, unmanaged fullscreen app task captured before this start.
     * It equals task when that task holds focus, and differs when a focused floating window covers it. */
    record NativeForeground(Object task,String pkg,int userId,Object display,int mode,boolean owned,Object fullscreen) {}
    final ThreadLocal<NativeForeground> launchForeground=new ThreadLocal<>();
    NativeForeground nativeForeground()throws Exception{
        if(lock==null||root==null)return null;
        synchronized(lock){
            Object task=a.focused.invoke(root);if(task==null)return null;
            Object top=a.call(task,"topRunningActivity");if(top==null)return null;
            int mode=a.integer(task,"getWindowingMode");boolean owned=owns(task);
            Object display=a.call(task,"getDisplayContent");
            // Without any floating session the focused task is the fullscreen foreground; skip the scan.
            Object fullscreen=mode==1&&!owned?task:sessions.isEmpty()?null:visibleFullscreen(display);
            return new NativeForeground(task,(String)a.field(top,"packageName"),(Integer)a.field(task,"mUserId"),
                display,mode,owned,fullscreen);
        }
    }
    /** Topmost visible standard fullscreen leaf task on display that no session manages; null when Home or nothing is beneath. */
    private Object visibleFullscreen(Object display)throws Exception{
        if(display==null)return null;
        Object[] found={null};boolean[] done={false};
        a.call(display,"forAllTasks",new Class<?>[]{Consumer.class},(Consumer<Object>)t->{
            if(done[0])return;
            try{
                if(!a.bool(t,"isLeafTask")||owns(t)||!a.bool(t,"isVisibleRequested")||a.integer(t,"getWindowingMode")!=1)return;
                done[0]=true;
                if(a.integer(t,"getActivityType")==1&&a.call(t,"topRunningActivity")!=null)found[0]=t;
            }catch(Exception e){throw new IllegalStateException(e);}
        });
        return found[0];
    }
    private boolean keepNativeForeground(NativeForeground before,Object task,String pkg,int user,Object display){
        if(before==null)return false;
        if(WindowPolicy.nativeForeground(before.task!=null&&before.task==task,before.pkg,pkg,before.userId,user,
            before.display!=null&&before.display==display,before.mode,before.owned))return true;
        // A focused floating window may cover the real fullscreen app. Starting that exact
        // task must bring it forward natively instead of converting it into a window.
        return WindowPolicy.coveredFullscreen(before.fullscreen!=null&&before.fullscreen!=before.task&&before.fullscreen==task,
            before.display!=null&&before.display==display);
    }
    private String uiTouch="尚未收到角落触摸";
    private boolean controlUid(int uid){return uid>=0&&(uid==clientUid||uid==uiUid);}
    /** Pixel Launcher：分享/跨应用跳转不作为发起源（扇区已删，排除语义保留给分享门控）。 */
    private static final String LAUNCHER_PACKAGE="com.google.android.apps.nexuslauncher";
    private volatile boolean hideRecents;
    private long frameSequence;
    private final WindowHistory history=new WindowHistory();
    private final AtomicFile historyFile=new AtomicFile(new java.io.File("/data/system","sunwindow-hidden-tasks.json"));

    private final PathInterpolator modeCurve=new PathInterpolator(.2f,0,0,1);
    private final Binder controlChannel=new Binder(){
        @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags) throws RemoteException {
            if(code!=Wire.MESSAGE)return super.onTransact(code,data,reply,flags);
            if(!controlUid(Binder.getCallingUid()))return false;
            data.enforceInterface(Wire.CHANNEL);
            Intent i=Intent.CREATOR.createFromParcel(data);data.enforceNoDataAvail();
            String op=i.getStringExtra("op");
            if(!java.util.Set.of("RESIZE","END_RESIZE","DOCK","MINI","NORMAL","FULL","CLOSE","MINI_SIZE","MUTE","RESTORE_MINI","MINI_DRAG","MINI_DRAG_CANCEL","EDGE_BAR_DRAG","EDGE_BAR_DOCK","EDGE_DRAG_CANCEL").contains(op==null?"":op))return false;
            handler.post(()->enqueueControl(i));return true;
        }
    };
    private void enqueueControl(Intent i){
        if(i.getIntExtra("protocol",0)!=Wire.PROTOCOL)return;
        Session s=controlled(i);
        if(s==null||s.state().restoring())return;
        String op=i.getStringExtra("op");
        command(i);
    }
    private volatile Session active;
    /**
     * 同时挂起的迷你窗，按“最近使用”排序（末尾最新）。
     *
     * 容量是固定值 [MINI_WINDOW_LIMIT]：上游把它做成打开请求携带的参数，
     * 而 Z-Flow 的设置项 `max_freeform_windows` 已删除，没有任何请求带这个值。
     */
    private volatile java.util.List<Session> pinned=java.util.List.of();
    /** 同时存在的小窗上限（含前台窗）。固定 2：超出时淘汰最旧的迷你窗。 */
    private static final int MINI_WINDOW_LIMIT=2;
    private boolean visible(Session s){return s!=null&&(s==active||pinned.contains(s));}
    private boolean isPinned(Session s){return s!=null&&pinned.contains(s);}
    /** 追加/刷新一个挂起的迷你窗；同一会话重复调用只更新顺序。 */
    private void addPinned(Session s){
        if(s==null)return;
        java.util.ArrayList<Session> next=new java.util.ArrayList<>(pinned);
        next.remove(s);next.add(s);
        pinned=java.util.List.copyOf(next);
    }
    private void removePinned(Session s){
        if(s==null||!pinned.contains(s))return;
        java.util.ArrayList<Session> next=new java.util.ArrayList<>(pinned);next.remove(s);
        pinned=java.util.List.copyOf(next);
    }
    private void clearPinned(){pinned=java.util.List.of();}
    /** 加入后按上限淘汰最旧的迷你窗（Z-Flow 语义：超出时自动关闭最早的小窗）。 */
    private void retainPinned(Session s,String why){
        addPinned(s);
        evictPinned(s,why);
    }
    /** 超出上限时淘汰最旧的迷你窗，[keep] 一定不会被淘汰。 */
    private void evictPinned(Session keep,String why){
        int limit=MINI_WINDOW_LIMIT;
        while(WindowSet.overLimit(active!=null,pinned.size())){
            int idx=WindowSet.evictCandidate(pinned.size(),keep==null?-1:pinned.indexOf(keep));
            if(idx<0)break;
            Session oldest=pinned.get(idx);
            removePinned(oldest);
            log.accept("MINI_EVICT task="+oldest.taskId+" limit="+limit);
            finishGroup(oldest,false,why);
        }
    }
    private boolean normalOccupied(){Session s=active;return WindowSet.normalOccupied(s!=null,s==null?null:s.state());}
    private boolean entryInputPending(Session s){
        return WindowSet.entryInputPending(visible(s),s.state().restoring(),s.state().closing(),s.state().fullTransition(),s.screenSuspended,
            s.prioritySuspended,s.rotation.active(),s.state().entering(),s.cover!=null,s.coverFullscreen);
    }
    /** 把「打开落迷你」翻译成一条标准的 MINI 控制指令，复用已有的形态切换。 */
    private Intent miniControl(Session s){
        return new Intent(Wire.COMMAND).putExtra("protocol",Wire.PROTOCOL).putExtra("op","MINI")
            .putExtra("taskId",s.taskId).putExtra("token",s.token).putExtra("hideRecents",hideRecents);
    }
    private void completeEntryInput(Session s)throws Exception{
        if(!visible(s)||s.state().restoring()||s.state().closing()||s.state().fullTransition()||s.prioritySuspended||s.screenSuspended||entryInputPending(s))return;
        if("normal".equals(s.state().frame()))focusExpanded(s);
        else settleAsMini(s);
        // settleAsMini 摘焦点后 activity 可能被原生暂停（Bug3 黑窗的一环）：
        // 复查一轮绘制保证，已就绪时首轮采样即 READY 退出，不就绪则分级
        // 升级（焦点弹跳）把它拉回 RESUMED+新帧。
        scheduleEntryDrawKick(s);
        Intent pending=s.entryControl;s.entryControl=null;
        frameReport("ENTRY_INPUT_READY");
        if(pending!=null)handler.post(()->{if(visible(s)&&!s.state().restoring()&&!s.state().closing())command(pending);});
    }
    /**
     * 入场收尾时已是迷你形态的会话（如入场中手势收成迷你）：补上
     * {@code state("mini")} 原本由 animate() 收尾做的那几步。
     * 卡片触发的新会话已改 normal 入场后落 mini，正常走 animate 收尾，
     * 这里保留作兜底。
     *
     * 迷你窗不该持有焦点，否则桌面/最近任务会被它抢走，返回键也跟着乱；
     * 这几步失败不影响窗口本身，只记一条日志。
     */
    private void settleAsMini(Session s){
        try{
            synchronized(lock){
                // 迷你窗既不显示把手条，也不该让 dim 压暗屏幕；入场收尾可能把它设回来，这里兜底。
                if(s.barAlpha!=0){s.barAlpha=0;renderFrame(s);}
                a.call(s.task,"setFocusable",new Class<?>[]{boolean.class},false);
                a.call(wms,"updateFocusedWindowLocked",new Class<?>[]{int.class,boolean.class},0,true);
                a.call(root,"resumeFocusedTasksTopActivities");
                // 上面恢复的是焦点任务（桌面/最近任务），不是这个迷你窗本身；
                // 不在这里补一次非焦点恢复，暂停中的 activity 要等 tick 且
                // animating 为假才恢复，期间小窗就是一块黑矩形（Bug3）。
                // resumeMini 的 finally 还会 yieldMiniFocus，把 mFocusedApp
                // 让给下一个可聚焦任务，mini 不再长期挂着 focusedApp。
                resumeMini(s);
                a.call(wms,"requestTraversal");
                log.accept("MINI_SETTLED task="+s.taskId+" bar="+s.barAlpha+" entering="+s.state().entering()+" cover="+(s.cover!=null));
            }
        }catch(Throwable error){log.accept("MINI_SETTLE_FAILED "+FrameworkAccess.reason(error));}
    }
    /**
     * 入场绘制保证（Bug3）：创建/接管完成后有界轮询，分级升级直到主窗口
     * 在最终 bounds/方向下真实绘制且顶层 activity 已恢复。
     *
     * 上一轮只重复软 kick（同步 bounds/resumeMini/reportResized）已被真机
     * 证伪：resumeMini 的门控（可见请求/fragment visibility/shouldSleep 等）
     * 对接管自最近任务的 activity 可以恒不满足且静默返回，redraw 请求发给
     * 暂停中的客户端也不会产生新帧，3 秒 GIVE_UP 后遮罩放行露出的就是黑窗。
     * 点击能恢复是因为点击迷你窗走 NORMAL 展开的原生焦点 resume 路径
     * （setFocusable+moveFocusableActivityToTop+setFocusedApp+
     * resumeFocusedTasksTopActivities）。本轮把这条路径程序化：软 kick
     * 无效就借焦点走原生 resume（焦点弹跳），绘制就绪后还焦点并恢复迷你
     * 非焦点形态；已 RESUMED 无新帧则硬 relayout。策略见 EntryDrawPolicy，
     * 每步采样与动作都打 ENTRY_* 日志（tag SunWindowDemo5）。
     * 世代号防止同一会话多次入场时旧轮询与新轮询叠加。
     */
    private void scheduleEntryDrawKick(Session s){scheduleEntryDrawKick(s,false);}
    /**
     * @param resampleBaseline 已有会话重新收成迷你窗（queueMini）时重采样
     *        mSyncSeqId 基线；新接管入场保留接管前采样的基线，入场期间
     *        已前进的 seq 仍可作为接管后新帧证据，不被调度时刻覆盖。
     */
    private void scheduleEntryDrawKick(Session s,boolean resampleBaseline){
        if(s==null||handler==null)return;
        // 世代隔离：旋转阶梯运行中，入场调度不得 ++generation 顶替它
        // （completeEntryInput/queueMini 都会走到这里）。旋转阶梯的
        // freshRequired 已包含入场新帧要求，READY/GIVE_UP 时一并清掉
        // entryNeedsFreshDraw，入场保证不丢失，只是归旋转阶梯执行。
        if(s.rotationKickActive){
            log.accept("ENTRY_KICK_DEFERRED_ROTATION task="+s.taskId
                +" frame="+s.state().frame()+" needsFresh="+s.entryNeedsFreshDraw
                +" freshRequired="+s.rotationFreshRequired);
            return;
        }
        int generation=++s.entryKickGeneration;
        s.entryBounces=0;s.entryHardKicks=0;s.rotationKickActive=false;
        s.kickCommitPending=false;
        if(resampleBaseline||s.drawKickBaselineWindow==null)sampleDrawBaseline(s);
        log.accept("ENTRY_KICK_SCHEDULE task="+s.taskId+" generation="+generation
            +" frame="+s.state().frame()+" needsFresh="+s.entryNeedsFreshDraw
            +" fresh="+s.entryFreshDraw+" focusHeld="+s.entryFocusHeld
            +" baselineSyncSeq="+s.drawKickBaselineSyncSeq);
        handler.postDelayed(()->drawKick(s,generation,0),EntryDrawPolicy.KICK_DELAY_MS);
    }
    /** 采样新帧证据基线：当前主窗口对象 + 其 mSyncSeqId。失败时 seq=-1，只剩事务提交证据。 */
    private void sampleDrawBaseline(Session s){
        Object main=null;int seq=-1;
        try{main=a.call(s.task,"getTopVisibleAppMainWindow");}catch(Throwable ignored){}
        if(main!=null)try{seq=(Integer)a.field(main,"mSyncSeqId");}catch(Throwable ignored){}
        s.drawKickBaselineWindow=main;s.drawKickBaselineSyncSeq=seq;
    }
    /** 记录武装/接管后的真实新帧证据（事务提交或 syncSeq 前进，调用方已校验严格配置）。 */
    private void noteFreshDraw(Session s,String source,int seq){
        if(!s.entryFreshDraw)log.accept((s.rotationKickActive?"ROTATION":"ENTRY")
            +"_FRESH_DRAW task="+s.taskId+" source="+source+" seq="+seq
            +" baselineSyncSeq="+s.drawKickBaselineSyncSeq);
        s.entryFreshDraw=true;s.coverDrawn=true;
    }
    private boolean canvasLandscape(Session s){
        return s.placement!=null?s.placement.width()>s.placement.height():s.landscape;
    }
    /**
     * 旋转后绘制保证武装（Bug3 补强）：旋转完成点（probe 淡入、超时放行、
     * refresh 检出旋转）调用，复用入场 kick 的采样/软 kick/焦点弹跳/硬
     * relayout 阶梯，只换就绪判定（RotationDrawPolicy）：朝向一致且首轮
     * 健康立即 READY 不打扰；迷你画布与 display 朝向不一致时武装即要求
     * 武装后的真实新帧（事务提交或 mSyncSeqId 越过武装基线），残留
     * drawn/resumed 不再首轮假阳性 READY。
     * 调用方须持有 lock。force 用于旋转完成点（新一轮旋转 supersede 旧
     * kick）；refresh 兜底用非 force，同签名已在跑就不重复武装。
     */
    private void armRotationDrawKick(Session s,String reason,boolean force){
        if(s==null||handler==null||!visible(s)||s.state().restoring()
                ||s.state().closing()||s.state().parked())return;
        if(!force&&s.rotationKickActive&&s.rotationArmRotation==s.displayRotation
                &&s.rotationArmW==s.displayW&&s.rotationArmH==s.displayH)return;
        int generation=++s.entryKickGeneration;
        s.entryBounces=0;s.entryHardKicks=0;s.rotationKickWaits=0;
        s.rotationKickActive=true;s.kickCommitPending=false;
        s.entryFreshDraw=false;s.entryDrawSignals=0;
        s.rotationArmRotation=s.displayRotation;
        s.rotationArmW=s.displayW;s.rotationArmH=s.displayH;
        Object main=null,top=null;String topState="none";boolean drawn=false,mainVisible=false;
        boolean displayLandscape=s.displayW>s.displayH;int baselineSyncSeq=-1;
        try{
            main=a.call(s.task,"getTopVisibleAppMainWindow");
            top=a.call(s.task,"topRunningActivity");
            if(top!=null)topState=String.valueOf(a.call(top,"getState"));
            drawn=main!=null&&a.bool(main,"isDrawn");
            mainVisible=main!=null&&a.bool(main,"isVisible");
            Object display=a.call(s.task,"getDisplayContent");
            if(display!=null){
                Rect displayBounds=(Rect)a.call(display,"getBounds");
                if(displayBounds!=null&&!displayBounds.isEmpty())
                    displayLandscape=displayBounds.width()>displayBounds.height();
            }
        }catch(Throwable ignored){}
        if(main!=null)try{baselineSyncSeq=(Integer)a.field(main,"mSyncSeqId");}
            catch(Throwable ignored){}
        // 新帧证据基线在武装时刻采样：arm 后旧帧的 finishDrawing（事务
        // 未提交）或未前进的 mSyncSeqId 都不能把 entryFreshDraw 置上。
        s.drawKickBaselineWindow=main;s.drawKickBaselineSyncSeq=baselineSyncSeq;
        boolean canvasLandscape=canvasLandscape(s);
        // 入场尚未完成保留其要求；迷你画布朝向≠display 朝向默认要求新帧。
        s.rotationFreshRequired=RotationDrawPolicy.freshRequiredAtArm(
            s.entryNeedsFreshDraw,"mini".equals(s.state().frame()),
            canvasLandscape,displayLandscape);
        log.accept("ROTATION_DRAW_ARM task="+s.taskId+" reason="+reason+" generation="+generation
            +" frame="+s.state().frame()+" entering="+s.state().entering()
            +" landscape="+s.landscape+" freshRequired="+s.rotationFreshRequired
            +" canvasLandscape="+canvasLandscape+" displayLandscape="+displayLandscape
            +" entryNeedsFresh="+s.entryNeedsFreshDraw
            +" baselineSyncSeq="+baselineSyncSeq
            +" coverCommitPending="+s.coverCommitPending
            +" coverNeedsFresh="+s.coverNeedsFreshDraw
            +" topState="+topState+" drawn="+drawn+" mainVisible="+mainVisible
            +" placement="+(s.placement==null?"null":s.placement.width()+"x"+s.placement.height()
                +"@"+s.placement.scale()+"+"+Math.round(s.placement.x())+","+Math.round(s.placement.y()))
            +" bounds="+safeBounds(s)+" display="+s.displayW+"x"+s.displayH
            +" rotation="+s.displayRotation+" crop="+s.lastSurfaceCrop
            +" opacity="+s.opacity+" surfaceHidden="+s.surfaceHidden
            +" rotationActive="+s.rotation.active()+" rotationFading="+s.rotation.fading());
        handler.postDelayed(()->drawKick(s,generation,0),EntryDrawPolicy.KICK_DELAY_MS);
    }
    private String safeBounds(Session s){
        try{return String.valueOf(a.call(s.task,"getBounds"));}catch(Throwable e){return "?";}
    }
    private void drawKick(Session s,int generation,int attempt){
        boolean repost=false;int repostAttempt=attempt+1;
        try{synchronized(lock){
            if(generation!=s.entryKickGeneration||!sessions.contains(s))return;
            boolean rotation=s.rotationKickActive;
            String prefix=rotation?"ROTATION":"ENTRY";
            // 方向/几何先对齐：placement 朝向与 landscape 不一致或显示尺寸
            // 变了就 refresh 全量同步，内容不能画在逻辑画布外。
            boolean orientationMismatch=updateOrientation(s);
            Object main=a.call(s.task,"getTopVisibleAppMainWindow");
            Object top=a.call(s.task,"topRunningActivity");
            String topState=top==null?"none":String.valueOf(a.call(top,"getState"));
            boolean drawn=main!=null&&a.bool(main,"isDrawn");
            int syncSeq=-1;
            if(main!=null)try{syncSeq=(Integer)a.field(main,"mSyncSeqId");}
                catch(Throwable ignored){}
            // 配置全量严格匹配（上游 coverConfigurationMatches），旋转模式
            // 不再放宽 rotation：reported/live rotation 本就是 native 值，
            // 与 display 不一致说明客户端还没按新方向报告，不能放行。
            boolean configStrict=main!=null&&s.placement!=null
                &&coverConfigurationMatches(s,main);
            // 入场特例只放宽 rotation 一项，且仅在已有严格证据的新帧之后：
            // 其余全量校验（density/orientation/screenDp/appBounds/resolved
            // 包含）照查。旋转模式连这一项也不放宽。
            boolean config=configStrict||!rotation&&s.entryFreshDraw
                &&main!=null&&s.placement!=null
                &&coverConfigurationMatches(s,main,true);
            // 新帧证据之二：同一主窗口 mSyncSeqId 越过武装/接管基线，且
            // 已绘制、配置严格匹配。事务提交证据由 drawingTransaction 的
            // committed 回调置位（noteFreshDraw），不在这里凭残留状态推断。
            if(!s.entryFreshDraw&&drawn&&configStrict&&main!=null
                    &&main==s.drawKickBaselineWindow
                    &&EntryDrawPolicy.freshEvidence(false,s.drawKickBaselineSyncSeq,syncSeq))
                noteFreshDraw(s,"syncSeq-advance",syncSeq);
            boolean mainVisible=main!=null&&a.bool(main,"isVisible");
            Object display=a.call(s.task,"getDisplayContent");
            Rect displayBounds=display==null?null:(Rect)a.call(display,"getBounds");
            boolean canvasLandscape=canvasLandscape(s);
            boolean displayLandscape=displayBounds!=null&&!displayBounds.isEmpty()
                ?displayBounds.width()>displayBounds.height():s.displayW>s.displayH;
            Object focus=display==null?null:a.field(display,"mCurrentFocus");
            Object focusTask=focus==null?null:a.call(focus,"getTask");
            boolean focusOurs=focusTask==s.task;
            boolean mini="mini".equals(s.state().frame());
            boolean topResumed="RESUMED".equals(topState);
            // 几何对齐：朝向、task bounds、display 尺寸、geometryDirty 全同步，
            // 否则旧几何的 drawn+RESUMED 不能放行（内容可能被 crop/画在画布外）。
            boolean geometryAligned=!orientationMismatch&&!s.geometryDirty&&s.placement!=null
                &&new Rect(0,0,s.placement.width(),s.placement.height())
                    .equals(a.call(s.task,"getBounds"))
                &&displayBounds!=null&&s.displayW==displayBounds.width()
                &&s.displayH==displayBounds.height();
            boolean contentVisible=mainVisible&&!s.surfaceHidden&&s.opacity>0
                &&!(s.rotationMask!=null&&s.rotationMask.holding());
            if(rotation){
                // 每轮再 OR 武装规则：形态中途变迷你、或武装时 display
                // 朝向采样滞后，朝向不一致一旦被采样到就粘性要求新帧。
                s.rotationFreshRequired|=RotationDrawPolicy.freshRequiredAtArm(
                    s.entryNeedsFreshDraw,mini,canvasLandscape,displayLandscape);
                s.rotationFreshRequired=RotationDrawPolicy.freshRequiredAfter(
                    s.rotationFreshRequired,topResumed,drawn);
            }
            EntryDrawPolicy.Action action=rotation
                ?RotationDrawPolicy.decide(new RotationDrawPolicy.Facts(
                    visible(s),s.state().restoring(),s.state().closing(),s.state().parked(),
                    s.prioritySuspended||s.screenSuspended
                        ||s.rotation.active()&&!s.rotation.fading(),
                    geometryAligned,s.rotationFreshRequired,s.entryFreshDraw,drawn,config,
                    contentVisible,topResumed,mini,s.entryFocusHeld,focusOurs,
                    s.entryBounces,s.entryHardKicks,attempt,s.rotationKickWaits))
                :EntryDrawPolicy.decide(new EntryDrawPolicy.Facts(
                    visible(s),s.state().restoring(),s.state().closing(),s.state().parked(),
                    s.prioritySuspended||s.screenSuspended||s.rotation.active(),
                    !s.entryNeedsFreshDraw||s.entryFreshDraw,drawn,config,mainVisible,
                    topResumed,mini,s.entryFocusHeld,focusOurs,
                    s.entryBounces,s.entryHardKicks,attempt));
            log.accept(prefix+"_STATE task="+s.taskId+" attempt="+attempt+" action="+action
                +" frame="+s.state().frame()+" entering="+s.state().entering()
                +" transitioning="+s.state().transitioning()+" cover="+(s.cover!=null)
                +" topState="+topState+" drawn="+drawn+" fresh="+s.entryFreshDraw
                +" needsFresh="+s.entryNeedsFreshDraw+" config="+config
                +" configStrict="+configStrict+" syncSeq="+syncSeq
                +" baselineSyncSeq="+s.drawKickBaselineSyncSeq
                +" canvasLandscape="+canvasLandscape+" displayLandscape="+displayLandscape
                +" coverCommitPending="+s.coverCommitPending
                +" coverNeedsFresh="+s.coverNeedsFreshDraw
                +" kickCommitPending="+s.kickCommitPending
                +" geometryAligned="+geometryAligned+" contentVisible="+contentVisible
                +" freshRequired="+s.rotationFreshRequired+" waits="+s.rotationKickWaits
                +" rotationActive="+s.rotation.active()+" rotationFading="+s.rotation.fading()
                +" crop="+s.lastSurfaceCrop
                +" mainVisible="+mainVisible+" focusOurs="+focusOurs
                +" focusHeld="+s.entryFocusHeld+" bounces="+s.entryBounces
                +" hardKicks="+s.entryHardKicks+" landscape="+s.landscape
                +" placement="+(s.placement==null?"null":s.placement.width()+"x"+s.placement.height()
                    +"@"+s.placement.scale()+"+"+Math.round(s.placement.x())+","+Math.round(s.placement.y()))
                +" bounds="+a.call(s.task,"getBounds")
                +" display="+s.displayW+"x"+s.displayH+" rotation="+s.displayRotation
                +" "+entryDiagnostics(s,main,top,focusTask));
            switch(action){
                case STOP -> {s.rotationKickActive=false;s.kickCommitPending=false;
                    entryReleaseFocus(s,"stop",prefix);return;}
                case READY -> {
                    s.entryNeedsFreshDraw=false;s.rotationKickActive=false;
                    s.kickCommitPending=false;
                    log.accept(prefix+"_DRAW_READY task="+s.taskId+" attempt="+attempt
                        +" topState="+topState+" fresh="+s.entryFreshDraw
                        +" freshRequired="+s.rotationFreshRequired
                        +" syncSeq="+syncSeq+" baselineSyncSeq="+s.drawKickBaselineSyncSeq
                        +" bounces="+s.entryBounces+" hardKicks="+s.entryHardKicks);
                    return;
                }
                case GIVE_UP -> {
                    // 放弃强等新绘制：清掉 needsFresh 让遮罩按 isDrawn 放行，
                    // 避免遮罩 5s 超时把整个窗口恢复全屏；借走的焦点必须归还。
                    // 上面 *_STATE 已全量记录状态，供真机定位卡在哪一环。
                    entryReleaseFocus(s,"give-up",prefix);
                    s.entryNeedsFreshDraw=false;s.rotationKickActive=false;
                    s.kickCommitPending=false;
                    log.accept(prefix+"_DRAW_GIVE_UP task="+s.taskId+" drawn="+drawn
                        +" config="+config+" mainVisible="+mainVisible+" topState="+topState
                        +" fresh="+s.entryFreshDraw+" bounds="+a.call(s.task,"getBounds")
                        +" placement="+(s.placement==null?"null"
                            :s.placement.width()+"x"+s.placement.height())
                        +" display="+s.displayW+"x"+s.displayH+" rotation="+s.displayRotation
                        +" landscape="+s.landscape+" frame="+s.state().frame()
                        +" bounces="+s.entryBounces+" hardKicks="+s.entryHardKicks);
                    return;
                }
                case WAIT -> {
                    // 旋转模式 WAIT 不消耗尝试（只受等待上限约束），避免
                    // 旋转门控/锁屏期间把升级预算耗光；入场保持原语义。
                    if(rotation){s.rotationKickWaits++;repostAttempt=attempt;}
                    repost=true;
                }
                case RESTORE_FOCUS -> {entryReleaseFocus(s,"ready",prefix);repost=true;}
                case FOCUS_BOUNCE -> {
                    entrySoftKick(s,main,orientationMismatch,prefix);
                    entryFocusBounce(s,top,display,focusTask,prefix);
                    repost=true;
                }
                case HARD_RELAYOUT -> {
                    entrySoftKick(s,main,orientationMismatch,prefix);
                    entryHardRelayout(s,main,prefix);
                    repost=true;
                }
                case KICK -> {entrySoftKick(s,main,orientationMismatch,prefix);repost=true;}
            }
        }}catch(Throwable error){
            // kick 失败不能进恢复路径：记日志后继续有界重试，到上限自然 GIVE_UP。
            log.accept((s.rotationKickActive?"ROTATION":"ENTRY")+"_DRAW_KICK_FAILED task="
                +s.taskId+" attempt="+attempt+" "+FrameworkAccess.reason(error));
            repost=attempt<EntryDrawPolicy.MAX_KICK_ATTEMPTS
                &&sessions.contains(s)&&!s.state().restoring()&&!s.state().closing();
            if(!repost)try{synchronized(lock){
                String prefix=s.rotationKickActive?"ROTATION":"ENTRY";
                s.rotationKickActive=false;s.kickCommitPending=false;
                entryReleaseFocus(s,"kick-failed",prefix);
            }}catch(Throwable ignored){}
        }
        if(repost&&handler!=null){
            int nextAttempt=repostAttempt;
            handler.postDelayed(()->drawKick(s,generation,nextAttempt),
                EntryDrawPolicy.KICK_DELAY_MS);
        }
    }
    /** 软 kick：几何同步 + 可见性 + 非焦点恢复（迷你）/焦点恢复（默认）+ 客户端重绘请求。 */
    private void entrySoftKick(Session s,Object main,boolean orientationMismatch,String prefix)throws Exception{
        Object display=a.call(s.task,"getDisplayContent");
        Rect displayBounds=display==null?null:(Rect)a.call(display,"getBounds");
        boolean geometryStale=orientationMismatch||s.geometryDirty||s.placement==null
            ||!new Rect(0,0,s.placement.width(),s.placement.height())
                .equals(a.call(s.task,"getBounds"))
            ||displayBounds!=null&&(s.displayW!=displayBounds.width()
                ||s.displayH!=displayBounds.height());
        if(geometryStale)refresh(s);
        a.call(root,"ensureActivitiesVisible");
        if("mini".equals(s.state().frame()))resumeMini(s,true);
        else{
            a.call(root,"resumeFocusedTasksTopActivities");
            if(!s.state().entering())focusExpanded(s);
        }
        requestEntryRedraw(s,main,prefix);
        renderFrame(s);
        a.call(wms,"requestTraversal");
    }
    /**
     * 焦点弹跳：等价点击展开触发的原生 resume 路径。迷你窗临时借焦点
     * （setFocusable+moveToFront+setFocusedApp+resumeFocused），activity
     * 随之 resume、relayout、建 surface 并绘制；就绪后 entryReleaseFocus
     * 把焦点还给借之前的任务并恢复非焦点形态。默认窗不借还，焦点本就是
     * 它的最终形态，直接走 focusExpanded。
     */
    private void entryFocusBounce(Session s,Object top,Object display,Object focusTask,String prefix)throws Exception{
        s.entryBounces++;
        if(!"mini".equals(s.state().frame())){
            // 入场期软 kick 不抢焦点（等遮罩收尾），弹跳是例外：activity
            // 不 resume 就永远画不出来，焦点本来就是默认窗的最终形态。
            focusExpanded(s);
            a.call(root,"ensureActivitiesVisible");
            a.call(root,"resumeFocusedTasksTopActivities");
            a.call(wms,"requestTraversal");
            log.accept(prefix+"_FOCUS_BOUNCE task="+s.taskId+" frame="+s.state().frame()
                +" bounce="+s.entryBounces+" mode=expand-focus");
            return;
        }
        if(focusTask!=null&&focusTask!=s.task){
            s.entryPrevFocusTask=focusTask;
            s.entryPrevFocusActivity=a.call(focusTask,"topRunningActivity");
        }
        a.call(s.task,"setFocusable",new Class<?>[]{boolean.class},true);
        a.call(s.task,"moveToFront",new Class<?>[]{String.class},"NativeComplements-entry-focus");
        if(top!=null&&display!=null){
            a.call(top,"moveFocusableActivityToTop",new Class<?>[]{String.class},
                "NativeComplements-entry-focus");
            a.call(display,"setFocusedApp",new Class<?>[]{a.activity},top);
        }
        a.call(wms,"updateFocusedWindowLocked",new Class<?>[]{int.class,boolean.class},0,true);
        a.call(root,"ensureActivitiesVisible");
        a.call(root,"resumeFocusedTasksTopActivities");
        a.call(wms,"requestTraversal");
        s.entryFocusHeld=true;
        Object focusAfter=display==null?null:a.field(display,"mCurrentFocus");
        Object focusTaskAfter=focusAfter==null?null:a.call(focusAfter,"getTask");
        log.accept(prefix+"_FOCUS_BOUNCE task="+s.taskId+" bounce="+s.entryBounces
            +" prevTask="+(s.entryPrevFocusTask==null?"none":a.field(s.entryPrevFocusTask,"mTaskId"))
            +" focusOursAfter="+(focusTaskAfter==s.task)
            +" focusable="+a.bool(s.task,"isFocusable"));
    }
    /**
     * 归还借走的焦点：迷你窗恢复非焦点，焦点还给借之前的任务（桌面/最近
     * 任务），再 resumeMini 保住它非焦点 RESUMED。借之前的任务已消失时
     * 只做 updateFocusedWindowLocked 让原生自己选焦点。未借焦点时无操作。
     */
    private void entryReleaseFocus(Session s,String why,String prefix)throws Exception{
        if(!s.entryFocusHeld)return;
        s.entryFocusHeld=false;
        Object prevTask=s.entryPrevFocusTask,prevActivity=s.entryPrevFocusActivity;
        s.entryPrevFocusTask=null;s.entryPrevFocusActivity=null;
        boolean restored=false;
        if("mini".equals(s.state().frame())&&!s.state().restoring()&&!s.state().closing()){
            a.call(s.task,"setFocusable",new Class<?>[]{boolean.class},false);
            Object display=a.call(s.task,"getDisplayContent");
            if(prevTask!=null&&prevActivity!=null&&display!=null
                    &&a.bool(prevTask,"isAttached")
                    &&a.call(prevTask,"topRunningActivity")==prevActivity){
                a.call(prevActivity,"moveFocusableActivityToTop",new Class<?>[]{String.class},
                    "NativeComplements-entry-focus-restore");
                a.call(display,"setFocusedApp",new Class<?>[]{a.activity},prevActivity);
                restored=true;
            }
            a.call(wms,"updateFocusedWindowLocked",new Class<?>[]{int.class,boolean.class},0,true);
            a.call(root,"ensureActivitiesVisible");
            a.call(root,"resumeFocusedTasksTopActivities");
            resumeMini(s,true);
            a.call(wms,"requestTraversal");
        }
        log.accept(prefix+"_FOCUS_RELEASE task="+s.taskId+" why="+why+" restoredPrev="+restored
            +" prevTask="+(prevTask==null?"none":a.field(prevTask,"mTaskId")));
    }
    /**
     * 硬 relayout：activity 已 RESUMED 却不按新几何绘制时，bounds 微扰
     * （高 -1）触发客户端 resize，下一轮软 kick 的 geometryStale 判定会把
     * bounds 同步回逻辑画布，形成完整的 relayout 往返；同时重发
     * reportResized/redraw 并重绘 surface 变换。次数由策略封顶。
     */
    private void entryHardRelayout(Session s,Object main,String prefix)throws Exception{
        s.entryHardKicks++;
        Rect logical=s.placement==null?null:new Rect(0,0,s.placement.width(),s.placement.height());
        boolean nudged=false;
        if(logical!=null&&logical.height()>2){
            a.call(s.task,"setBounds",new Class<?>[]{Rect.class},
                new Rect(0,0,logical.width(),logical.height()-1));
            nudged=!logical.equals(a.call(s.task,"getBounds"));
        }
        a.call(root,"ensureActivitiesVisible");
        requestEntryRedraw(s,main,prefix);
        renderFrame(s);
        a.call(wms,"requestTraversal");
        log.accept(prefix+"_HARD_RELAYOUT task="+s.taskId+" hardKick="+s.entryHardKicks
            +" nudged="+nudged+" boundsNow="+a.call(s.task,"getBounds")
            +" logical="+logical);
    }
    /**
     * 入场采样诊断：resumeMini 门控与 surface/配置状态的原始值。任一反射
     * 失败只降级为 ?，不能让诊断本身打断 kick。日志 tag 沿用 SunWindowDemo5
     * （log.accept 的去向），`adb logcat -s SunWindowDemo5` 即可过滤。
     */
    private String entryDiagnostics(Session s,Object main,Object top,Object focusTask){
        StringBuilder out=new StringBuilder();
        try{out.append("taskVisibleReq=").append(a.bool(s.task,"isVisibleRequested"));}
        catch(Throwable e){out.append("taskVisibleReq=?");}
        try{out.append(" focusable=").append(a.bool(s.task,"isFocusable"));}
        catch(Throwable e){out.append(" focusable=?");}
        try{out.append(" focusTask=").append(focusTask==null?"none":a.field(focusTask,"mTaskId"));}
        catch(Throwable e){out.append(" focusTask=?");}
        try{out.append(" leashed=").append(a.presentationLeashed(s.task));}
        catch(Throwable e){out.append(" leashed=?");}
        try{out.append(" animating=").append(a.animating(s.task));}
        catch(Throwable e){out.append(" animating=?");}
        out.append(" visibleResumeReady=").append(visibleResumeReady)
            .append(" drawHookReady=").append(drawHookReady);
        if(top!=null){
            try{out.append(" topVisibleReq=").append(a.bool(top,"isVisibleRequested"));}
            catch(Throwable e){out.append(" topVisibleReq=?");}
            try{out.append(" topAttached=").append(a.bool(top,"attachedToProcess"));}
            catch(Throwable e){out.append(" topAttached=?");}
            try{
                Object fragment=a.call(top,"getTaskFragment");
                out.append(" fragVisibility=")
                    .append(a.call(fragment,"getVisibility",new Class<?>[]{a.activity},(Object)null));
                out.append(" shouldSleep=").append(a.bool(fragment,"shouldSleepOrShutDownActivities"));
            }catch(Throwable e){out.append(" fragVisibility=? shouldSleep=?");}
            try{out.append(" shouldMakeActive=")
                .append(a.call(top,"shouldMakeActive",new Class<?>[]{a.activity},(Object)null));}
            catch(Throwable e){out.append(" shouldMakeActive=?");}
            try{out.append(" canResumeByCompat=").append(a.bool(top,"canResumeByCompat"));}
            catch(Throwable e){out.append(" canResumeByCompat=?");}
            try{out.append(" requestedOrientation=").append(a.integer(top,"getRequestedOrientation"));}
            catch(Throwable e){out.append(" requestedOrientation=?");}
        }
        if(main!=null){
            try{out.append(" drawState=").append(a.field(main,"mDrawState"));}
            catch(Throwable e){out.append(" drawState=?");}
            try{out.append(" syncSeq=").append(a.field(main,"mSyncSeqId"));}
            catch(Throwable e){out.append(" syncSeq=?");}
            try{
                Configuration reported=(Configuration)a.call(
                    a.field(main,"mLastReportedConfiguration"),"getMergedConfiguration");
                Object wc=a.field(reported,"windowConfiguration");
                out.append(" reportedBounds=").append(a.call(wc,"getBounds"))
                    .append(" reportedMode=").append(a.integer(wc,"getWindowingMode"))
                    .append(" reportedRotation=").append(a.integer(wc,"getRotation"))
                    .append(" reportedOrientation=").append(reported.orientation);
            }catch(Throwable e){out.append(" reported=?");}
            try{out.append(" mainFrame=").append(a.call(main,"getFrame"));}
            catch(Throwable e){out.append(" mainFrame=?");}
        }
        try{
            android.view.SurfaceControl surface=
                (android.view.SurfaceControl)a.field(s.task,"mSurfaceControl");
            out.append(" surfaceValid=").append(surface!=null&&surface.isValid());
        }catch(Throwable e){out.append(" surfaceValid=?");}
        out.append(" opacity=").append(s.opacity).append(" surfaceHidden=").append(s.surfaceHidden);
        return out.toString();
    }
    /** 请求客户端按当前几何重绘/relayout；框架方法缺失时只记一次，不阻断 kick。 */
    private void requestEntryRedraw(Session s,Object main,String prefix){
        if(main==null)return;
        boolean sent=false;
        try{a.call(main,"reportResized");sent=true;}catch(Throwable ignored){}
        try{a.call(main,"requestRedrawForSync");sent=true;}catch(Throwable ignored){}
        if(!sent&&!s.entryRedrawUnavailable){
            s.entryRedrawUnavailable=true;
            log.accept(prefix+"_REDRAW_UNAVAILABLE task="+s.taskId);
        }
    }
    private Session controlled(Intent i){
        int id=i.getIntExtra("taskId",-1);
        Session s=id<0?active:sessions.stream().filter(v->v.taskId==id).findFirst().orElse(null);
        return visible(s)&&s.token.equals(i.getStringExtra("token"))?s:null;
    }
    private void completeOpen(Intent request,boolean success){
        if(recoveryOpen!=null&&java.util.Objects.equals(recoveryOpen.getStringExtra("token"),request.getStringExtra("token"))){
            recoveryOpen=null;report("OPEN_WAIT_END");
        }
        ResultReceiver reply=request.getParcelableExtra("openReply",ResultReceiver.class);
        request.removeExtra("openReply");
        if(reply!=null){
            Bundle result=new Bundle();result.putBoolean("dispatched",request.getBooleanExtra("launchDispatched",false));result.putBoolean("superseded",request.getLongExtra("generation",-1)!=openGeneration);
            AndroidWindowLaunch ticket=pendingShortcutLaunch.get();
            result.putInt("taskId",ticket!=null&&ticket.state.generation==request.getLongExtra("generation",-1)?ticket.state.taskId:request.getIntExtra("taskId",-1));
            reply.send(success?1:0,result);
        }
    }
    private volatile java.util.List<Session> sessions=java.util.List.of();
    // A task is not owned yet during preflight. Keep that permission on this
    // thread only, then use the ordinary session lifetime after acquisition.
    private final ThreadLocal<Object> resizeCandidate=new ThreadLocal<>();
    private final java.util.Map<Object,Session> coverTasks=new java.util.IdentityHashMap<>();
    private volatile boolean recovering;
    final EntryTrace trace;
    private Session pendingRecovery;
    private final WindowRecoveryPolicy.Retry recoveryRetryState=new WindowRecoveryPolicy.Retry();
    private volatile int windowDim=Config.DEFAULT_WINDOW_DIM;
    private Runnable recoveryRetry;

    private Intent recoveryOpen;
    private int endedTaskId=-1;
    private volatile long openGeneration;
    private final java.util.concurrent.atomic.AtomicReference<AndroidWindowLaunch> pendingShortcutLaunch=
        new java.util.concurrent.atomic.AtomicReference<>();
    private volatile boolean refreshQueued;
    private String last = "后端正在初始化";
    private boolean attached;
    private volatile boolean hooksReady;
    void preflightReady(){hooksReady=true;}

    static final class Session {
        // Exact native identity and saved rollback facts; sampled before task mutation.
        Object task,parent;
        int taskId,userId,mode,topState,uid=-1;
        String pkg,token,component,baseId;
        Point crop;
        Rect bounds,lastNonFullscreenBounds;
        boolean restoreNonFullscreenBounds,alwaysOnTop,forceTranslucent,restoreTranslucent;
        Configuration originalConfig;
        IBinder lease;
        IBinder.DeathRecipient death;
        long startedAt=SystemClock.elapsedRealtime();

        private volatile WindowSessionState state=WindowSessionState.initial();
        WindowSessionState state(){return state;}
        synchronized void advance(WindowSessionState.Event event){state=state.next(event);}
        LaunchCoverFlow launchFlow;
        boolean restoreForeground,endOnClose,backRequested,backComplete;
        String recoveryReason;

        // Presentation and native resources stay on the Android adapter.
        TaskDecoration decoration;
        TaskCover cover;
        TaskVisibilityGuard startMask,rotationMask;
        volatile boolean presented;
        boolean surfaceHidden,coverDrawn,coverFullscreen,entryStarted,entryFade,coverFollowing,transitionHandle;
        // 上游遮罩绘制语义：coverCommitPending 表示 finishDrawing 事务已
        // 注册 committed 回调但未提交，此时 coverDrawn 不得置位；提交后
        // 配置全量严格匹配才清 coverNeedsFreshDraw（见 drawingTransaction）。
        boolean coverCommitPending,coverNeedsFreshDraw;
        int coverGeneration,coverDrawSerial,coverDrawSeq;
        Object coverDrawWindow;
        // Bug3 入场绘制保证：needsFresh 时遮罩不凭残留 isDrawn 放行，
        // kick 轮询分级升级把 activity 恢复到真实绘制（见 EntryDrawPolicy）。
        // 新帧证据基线：接管/武装时刻的主窗口 + mSyncSeqId；kickCommitPending
        // 表示 kick 阶梯在等 finishDrawing 事务提交，提交前旧帧不算新帧。
        boolean entryNeedsFreshDraw,entryFreshDraw,entryRedrawUnavailable;
        int entryKickGeneration,entryBounces,entryHardKicks,entryDrawSignals;
        boolean kickCommitPending;Object kickCommitWindow;int kickCommitSeq;
        Object drawKickBaselineWindow;int drawKickBaselineSyncSeq=-1;
        // 焦点弹跳状态：借走焦点后必须归还（就绪/放弃/停止时），
        // prev 记录借之前的焦点任务/activity，还焦点时原样恢复。
        boolean entryFocusHeld;
        Object entryPrevFocusTask,entryPrevFocusActivity;
        // Bug3 旋转补强：旋转后绘制复查与入场 kick 共用采样/升级阶梯，
        // rotationKickActive 区分就绪判定与日志前缀；freshRequired 武装时
        // 按朝向不一致默认置位，采样到暂停/未绘制也置位且不可逆。
        boolean rotationKickActive,rotationFreshRequired;
        int rotationKickWaits,rotationArmRotation,rotationArmW,rotationArmH;
        Intent entryControl;
        volatile Geometry.Placement placement;
        Geometry.Placement normalPlacement,miniPlacement;
        volatile float radiusFactor=1,barAlpha=1,opacity=1;
        float defaultScale,placementMargin;
        int logicalShort,displayW,displayH,displayRotation=-1;
        Rect safeBounds,miniBounds,lastSurfaceCrop;
        boolean miniLarge,geometryDirty,refreshingGeometry,resizing,landscape;
        // hideRecent 在 WM 锁路径无锁读取（见其注释），贴边状态必须 volatile 发布。
        volatile boolean edgeHidden;
        int edgeSide;
        Object orientationActivity;
        int orientationRequest;
        boolean orientationBaseline;
        Geometry.Placement miniDragBase;
        float miniDragOpacity;
        Geometry.Placement edgeDragBase,edgeDragMini;
        int edgeDragSide;
        boolean edgeBarDragging;
        float edgeBarCenterX,edgeBarCenterY;
        long nextStatus;
        String lastRuntimeState;

        // Guards retain their existing native owner and thread/lock boundaries.
        final RotationGate rotation=new RotationGate();
        final java.util.Set<Object> rotationTransitions=java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<>());
        boolean rotationProbeQueued;
        volatile boolean screenSuspended,prioritySuspended,priorityHideTask;
        boolean priorityWasFocusable;
        long priorityFocusUntil;
    }

    // Accept existing recovery journals, including groups saved by older engine versions.
    private static final int MAX_RECOVERY_TASKS=8;
    /**
     * 动画暂停 repost 的看门狗上限：priority/screen/rotation/leash 任一
     * 标志卡住时，visibility/animate 的帧回调会无限 repost，会话永久
     * 停在 transitioning。暂停累计超过上限就直接跳到动画终点收尾。
     */
    private static final long ANIMATION_PAUSE_MAX_NS=10_000_000_000L;
    /** 遮罩轮询上限：可见状态下超过仍未就绪就摘掉遮罩，不无限 repost。 */
    private static final long COVER_POLL_MAX_MS=15_000L;
    WindowEngine(FrameworkAccess access, Consumer<String> logger) {
        a=access;log=logger;trace=new EntryTrace(a,logger);presentation=new AndroidWindowPresentation(this);
    }

    void attach(Object service) {
        if (attached) return;
        // 事务式 attach：中途失败要回滚已启动的线程/已注册的接收器并
        // 保持 attached=false，否则重试会重复注册、旧线程也泄漏；
        // attached=true 之后再失败更糟——永远不再重试却只有半套设施。
        HandlerThread worker=null;
        BroadcastReceiver commandReceiver=null,screenReceiver=null;
        try {
            wms = service; context = (Context) a.field(wms, "mContext");
            dev.local.sunwindowdemo.features.diagnostics.Diagnostics.initialize(context,"system");
            root = a.field(wms, "mRoot"); lock = a.field(wms, "mGlobalLock"); atm = a.field(wms, "mAtmService");
            trace.attach(lock);
            worker = new HandlerThread("SunWindowDemo5",android.os.Process.THREAD_PRIORITY_DISPLAY); worker.start();
            handler = new Handler(worker.getLooper());
            if(cleanup!=null)cleanup.connect(context,handler,this::cleanupVisible);
            handler.post(()->{
                try{dev.local.sunwindowdemo.features.iconlayers.IconAssets.connect(context);}
                catch(RuntimeException unavailable){log.accept("ICON_ASSETS_UNAVAILABLE "+unavailable.getClass().getSimpleName());}
                audio=WindowAudio.create(context,handler,log);
                try{frames=(Choreographer)Choreographer.class.getDeclaredMethod("getSfInstance").invoke(null);}
                catch(Exception e){frames=Choreographer.getInstance();log.accept("SF_CLOCK_FALLBACK "+e.getClass().getSimpleName());}
            });
            commandReceiver=new BroadcastReceiver() {
                @Override public void onReceive(Context c, Intent i) {
                    if (!Wire.COMMAND.equals(i.getAction())) return;
                    // Permission is enforced by registerReceiver; validate the originating UID too.
                    try {
                        int expected = context.getPackageManager().getApplicationInfo(Wire.PKG, 0).uid;
                        clientUid=expected;uiUid=context.getPackageManager().getApplicationInfo(BackBridge.PACKAGE,0).uid;
                        if(!controlUid(getSentFromUid()))return;
                        Bundle extras=i.getExtras();
                        if(getSentFromUid()==uiUid&&i.getIntExtra("protocol",0)==Wire.PROTOCOL&&extras!=null){
                            uiLease=extras.getBinder("lease");uiSeen=SystemClock.elapsedRealtime();
                            uiReady=i.getBooleanExtra("hostReady",false);
                            landscapeShareWindow=i.getBooleanExtra("landscapeShareWindow",false);
                            autoMinimizeOnOpen=i.getBooleanExtra("autoMinimizeOnOpen",true);
                            endOnClose=i.getBooleanExtra("endOnClose",false);keepEdgeAwake=i.getBooleanExtra("keepEdgeAwake",false);
                            windowDim=Rules.clamp(i.getIntExtra("windowDim",Config.DEFAULT_WINDOW_DIM),0,100);
                            handler.post(WindowEngine.this::updateContinuation);
                            if(extras.getBinder("frameChannel")!=null)frameSink=extras.getBinder("frameChannel");
                        }
                    } catch (Exception e) { return; }
                    String op=i.getStringExtra("op");
                    if("RESIZE".equals(op)||"END_RESIZE".equals(op)||"DOCK".equals(op))enqueueControl(i);
                    else command(i);
                }
            };
            context.registerReceiver(commandReceiver, new IntentFilter(Wire.COMMAND), null, handler, Context.RECEIVER_EXPORTED);
            try{continuation=new WindowContinuation(context,log);}catch(Exception e){log.accept("EDGE_CONTINUATION_UNAVAILABLE "+FrameworkAccess.reason(e));}
            IntentFilter screen=new IntentFilter(Intent.ACTION_SCREEN_OFF);
            screen.addAction(Intent.ACTION_SCREEN_ON);screen.addAction(Intent.ACTION_USER_PRESENT);
            screenReceiver=new BroadcastReceiver(){
                @Override public void onReceive(Context c,Intent i){
                    if(Intent.ACTION_SCREEN_OFF.equals(i.getAction()))cancelRecoveryOpen(null);
                    if(screenBlocked())synchronized(lock){
                        // A sleeping display may stop delivering vsync callbacks entirely.
                        for(Session s:new java.util.ArrayList<>(coverTasks.values()))if(s.cover!=null)try{s.cover.step(false,false);}
                        catch(Exception error){log.accept("COVER_SUSPEND_FAILED "+FrameworkAccess.reason(error));endCover(s);}
                    }
                    for(Session s:sessions)if(visible(s)&&!s.state().restoring()){
                        try{synchronized(lock){updateScreenState(s);}}catch(Exception e){failure(s,e);}
                    }
                }
            };
            context.registerReceiver(screenReceiver,screen,null,handler,Context.RECEIVER_NOT_EXPORTED);
            // 全部设施就绪后才标记 attached；此前失败走下面的回滚。
            attached = true;
            handler.post(() -> {
                try{orientations.load();}catch(Exception error){log.accept("ORIENTATION_MEMORY_LOAD_FAILED "+FrameworkAccess.reason(error));}
                loadHistory();historyTick();
                note("READY: Android " + Build.VERSION.SDK_INT + "；仅系统框架；默认无窗口改动\n" + capabilities());
                if (journal.getBaseFile().exists()) recover("初始化恢复");
            });
        } catch (Throwable e) {
            log.accept("ATTACH_FAILED " + FrameworkAccess.reason(e));
            // 回滚本次已装部分，保持可重试：注销接收器、停工作线程、清字段。
            attached=false;
            if(context!=null){
                if(screenReceiver!=null)try{context.unregisterReceiver(screenReceiver);}catch(RuntimeException ignored){}
                if(commandReceiver!=null)try{context.unregisterReceiver(commandReceiver);}catch(RuntimeException ignored){}
            }
            if(cleanup!=null)cleanup.disconnect();
            if(handler!=null)handler.removeCallbacksAndMessages(null);
            if(worker!=null)worker.quitSafely();
            handler=null;frames=null;audio=null;continuation=null;
            wms=null;root=null;lock=null;atm=null;context=null;
        }
    }

    private volatile String staticCapabilities;
    private volatile long staticCapabilitiesAt;
    private String capabilities() {
        try {
            String fixed=staticCapabilities;long now=SystemClock.elapsedRealtime();
            // ATMS support flags change only through settings that normally need a reboot; refresh every 30s
            // instead of taking the WM lock for each 750ms heartbeat.
            if(fixed==null||now-staticCapabilitiesAt>30000)synchronized (lock) {
                fixed="multiWindow=" + a.field(atm, "mSupportsMultiWindow")
                    + "\nfreeform=" + a.field(atm, "mSupportsFreeformWindowManagement");
                if(attached){staticCapabilities=fixed;staticCapabilitiesAt=now;}
            }
            return fixed + "\n恢复记录=" + journal.getBaseFile().exists();
        } catch (Exception e) { return "能力读取失败：" + FrameworkAccess.reason(e); }
    }

    private void command(Intent i) {
        try {
            String op = i.getStringExtra("op");
            if(i.getIntExtra("protocol",0)==Wire.PROTOCOL&&i.hasExtra("hideRecents")){
                boolean next=i.getBooleanExtra("hideRecents",false);
                if(next!=hideRecents){hideRecents=next;saveHistory();notifyRecents();}
            }
            // Heartbeats republish recents history only when it changed; explicit queries always publish.
            if ("STATUS".equals(op)) {
                String requestId=i.getIntExtra("protocol",0)==Wire.PROTOCOL?i.getStringExtra("requestId"):null;
                report("STATUS",requestId);return;
            }
            if(i.getIntExtra("protocol",0)!=Wire.PROTOCOL) throw new IllegalStateException("请重启加载 0.2.0 后端");
            if ("CANCEL_OPEN".equals(op)) { cancelRecoveryOpen(i.getStringExtra("token"));return; }
            if ("OPEN".equals(op)) { openGeneration++;cancelRecoveryOpen(null);trace.stop();open(new Intent(i).putExtra("generation",openGeneration),0); return; }
            if ("CLOSE".equals(op)||"NORMAL".equals(op)||"MINI".equals(op)||"FULL".equals(op)||"RESIZE".equals(op)||"END_RESIZE".equals(op)||"DOCK".equals(op)||"MINI_SIZE".equals(op)||"MUTE".equals(op)||"RESTORE_MINI".equals(op)||"MINI_DRAG".equals(op)||"MINI_DRAG_CANCEL".equals(op)||"EDGE_BAR_DRAG".equals(op)||"EDGE_BAR_DOCK".equals(op)||"EDGE_DRAG_CANCEL".equals(op)) {
                control(i); return;
            }
            if ("RESTORE".equals(op)) {
                openGeneration++;cancelRecoveryOpen(null);trace.stop();recoveryRetryState.resetWaits();
                // An explicit recovery must also escape a stalled native close queue.
                Session s=active;if(s!=null){s.advance(WindowSessionState.Event.MANUAL_RESTORE);}
                // An already pending queue must receive the explicit recovery intent
                // too; otherwise its boot-time reason keeps missing tasks blocked.
                synchronized(lock){if(recovering)for(Session pending:sessions)pending.recoveryReason="手动恢复";}
                recover("手动恢复");return;
            }
            if ("CANVAS".equals(op)) {
                Session s = active;
                if (s == null || s.state().restoring() || !s.token.equals(i.getStringExtra("token")))
                    throw new IllegalStateException("没有对应测试任务");
                s.landscape = i.getBooleanExtra("landscape", false);
                refresh(s); note("CANVAS：逻辑画布已切换"); return;
            }
            if (!"START".equals(op)) return;
            if(waitForRecovery(i,()->command(i)))return;
            if (Build.VERSION.SDK_INT != 37) throw new IllegalStateException("首版仅验证 Android 17 / API 37");
            requireUnlocked("先解锁屏幕");
            String pkg = i.getStringExtra("package"), token = i.getStringExtra("token");
            if (!Wire.allowedPackage(pkg) || !Wire.validToken(token)) throw new IllegalArgumentException("目标或标识不匹配");
            // 卡片上滑开小窗的入口标记：`adb logcat -s SunWindowDemo5` 能直接看到,
            // 用来区分「请求根本没到引擎」和「到了但被准入拒绝」。
            if(i.getBooleanExtra("mini",false))android.util.Log.i("SunWindowDemo5",
                "OPEN_MINI task="+i.getIntExtra("taskId",-1)+" pkg="+pkg);
            Bundle extras = i.getExtras();
            final int targetUser=i.getIntExtra("userId",0);
            requireTargetUserUnlocked(targetUser);
            // Z-Flow 的「最多同时小窗数量」随请求下发（1~5）。引擎不读对方 SP，
            IBinder lease = uiLease;
            if (lease == null || !lease.isBinderAlive()) throw new IllegalStateException("控制进程已退出");
            Session previous=active;java.util.List<Session> previousPinned=pinned;
            Session displaced=normalOccupied()?active:null;
            rememberOrientation(previous);
            Session s;
            synchronized (lock) {
                int requestTask=i.getIntExtra("taskId",-1);
                Session retained=sessionFor(taskForOpen(requestTask,pkg));
                if(retained!=null&&(!pkg.equals(retained.pkg)||retained.userId!=targetUser)){
                    // 复用已存在会话前必须核对包名与用户：请求方指定任意
                    // taskId 不能把别人的会话当成自己的窗口呈现/收成迷你窗。
                    log.accept("START_REUSE_REJECTED task="+retained.taskId+" want="+pkg+"/"+targetUser
                        +" session="+retained.pkg+"/"+retained.userId);
                    throw new IllegalStateException("目标任务与请求不匹配");
                }
                if(retained!=null){
                    if(!presentExisting(retained,false)){if(waitStart(i))return;throw new EntryNotReady();}
                    // 多任务卡片上滑：这个应用已经有窗口了，把它收成迷你窗，而不是留在默认窗。
                    // 已有会话没有入场序列，直接 queueMini（EntryFormPolicy.RETAINED_MINI）。
                    if(EntryFormPolicy.queueMiniImmediately(
                        EntryFormPolicy.plan(i.getBooleanExtra("mini",false),true)))queueMini(retained);
                    completeOpen(i,true);return;
                }
                try{s = snapshot(requestTask, pkg, token,i.getBooleanExtra("allowInheritedFreeform",false),targetUser);}
                catch(EntryNotReady pending){if(waitStart(i))return;throw pending;}
                if(i.hasExtra("entryBegan"))log.accept("ENTRY_READY task="+s.taskId+" waitedMs="+(SystemClock.elapsedRealtime()-i.getLongExtra("entryBegan",0)));
                if(i.getBooleanExtra("morphEntry",false)){
                    s.landscape=WindowPolicy.currentLandscape(a.config(s.task,false).orientation,s.orientationRequest,s.landscape);
                    log.accept("CONVERT_ORIENTATION task="+s.taskId+" landscape="+s.landscape);
                }
            }
            trace.arm(pkg,openGeneration);
            s.entryFade=!i.getBooleanExtra("morphEntry",false);
            bindLease(s,lease);
            try {
                save(s); // Durable original state BEFORE the first task mutation.
                synchronized (lock) {
                    if (find(s.taskId) != s.task || !identity(s.task, s) || !lease.isBinderAlive())
                        throw new IllegalStateException("准备期间任务或控制进程已改变");
                    validate(s.task,targetUser);
                    a.call(atm,"deferWindowLayout");
                    try {
                        /*
                         * 卡片上滑（mini=true）改走长按的 normal 入场序列，
                         * mini 只是落点（EntryFormPolicy.NORMAL_THEN_MINI）。
                         *
                         * 此前「出生即迷你」（START_MINI + 迷你 placement +
                         * disableDim，入场收尾 settleAsMini 摘焦点）是为避免
                         * 默认窗先出来约 1 秒再缩迷你的 UX 改动；真机证伪：
                         * 横屏应用卡片触发小窗、转回竖屏黑屏，三轮绘制恢复
                         * 兜底未生效，而长按 normal 入场无黑屏。出生即迷你
                         * 时 activity 易被原生暂停、旋转后不重绘。
                         *
                         * 现在几何/cover/dim/焦点/resume 与 mini=false 完全
                         * 一致地完整入场（taskId 保留，不开错同包多任务），
                         * MINI 指令挂 entryControl，completeEntryInput 在
                         * focusExpanded 原生焦点 resume 之后立刻 post 执行，
                         * 经 state("mini")/animate 落到迷你形态（cascadeMini
                         * 避让已挂迷你窗、animate 收尾摘焦点+yield+resumeMini
                         * 都在那条已验证路径里）。视觉上 cover 淡出（150ms）
                         * 露出默认窗后随即 320ms 缩成迷你，不再有约 1 秒的
                         * 静态默认窗；入场期间用户手势/新指令仍可覆盖
                         * entryControl（最新意图优先，与 retained 一致）。
                         */
                        EntryFormPolicy.Plan entryPlan=
                            EntryFormPolicy.plan(i.getBooleanExtra("mini",false),false);
                        if(EntryFormPolicy.deferMiniToEntryControl(entryPlan)){
                            s.entryControl=miniControl(s);
                            log.accept("MINI_LANDING_QUEUED task="+s.taskId
                                +" entryFrame="+EntryFormPolicy.entryFrame(entryPlan));
                        }
                        prepareGeometry(s); // Bounds hook must know the canvas before switching mode.
                        s.decoration=new TaskDecoration(a);
                        // Bug3：改 bounds/模式之前采样接管前状态。最近任务里的任务
                        // 暂停中、bounds 是全屏（横屏时为横屏全屏），isDrawn 是残留值；
                        // 这类入场必须等接管后的真实绘制，遮罩不能凭残留值放行黑窗。
                        Object entryMain=a.call(s.task,"getTopVisibleAppMainWindow");
                        boolean wasVisible=a.bool(s.task,"isVisibleRequested");
                        boolean wasDrawn=entryMain!=null&&a.bool(entryMain,"isDrawn");
                        boolean boundsLogical=new Rect(0,0,s.placement.width(),s.placement.height())
                            .equals(a.call(s.task,"getBounds"));
                        s.entryFreshDraw=false;s.entryDrawSignals=0;
                        s.kickCommitPending=false;
                        // 新帧证据基线在改 bounds/模式之前采样：之后同一主
                        // 窗口 mSyncSeqId 前进（或事务提交）才算接管后新帧。
                        s.drawKickBaselineWindow=entryMain;
                        s.drawKickBaselineSyncSeq=-1;
                        if(entryMain!=null)try{s.drawKickBaselineSyncSeq=
                            (Integer)a.field(entryMain,"mSyncSeqId");}
                            catch(Throwable ignored){}
                        s.entryNeedsFreshDraw=EntryDrawPolicy.needsFreshDraw(drawHookReady,
                            wasVisible,wasDrawn,boundsLogical);
                        log.accept("ENTRY_DRAW task="+s.taskId+" needsFresh="+s.entryNeedsFreshDraw
                            +" wasVisible="+wasVisible+" wasDrawn="+wasDrawn
                            +" boundsLogical="+boundsLogical+" landscape="+s.landscape
                            +" display="+s.displayW+"x"+s.displayH+" rotation="+s.displayRotation
                            +" baselineSyncSeq="+s.drawKickBaselineSyncSeq
                            +" frame="+s.state().frame());
                        s.advance(WindowSessionState.Event.BEGIN_ENTRY);s.opacity=0;s.barAlpha=0;
                        if(previous!=null&&displaced!=null){
                            previous.advance(WindowSessionState.Event.PARK);previous.opacity=0;a.opacity(previous.task,0);
                            a.call(previous.task,"setFocusable",new Class<?>[]{boolean.class},false);
                            if(previous.decoration!=null)previous.decoration.hide(previous.task);
                        }
                        active = s;
                        // 前台窗已被新窗口取代，旧的保持迷你形态挂着；超过上限时淘汰最旧的。
                        if(previous!=null&&displaced==null&&previous!=s)retainPinned(previous,"超出小窗上限");
                        frameReport("ENTRY_TOUCH_GUARD");
                        a.call(a.field(s.task,"mTransitionController"),"setNoAnimation",new Class<?>[]{a.wc},s.task);
                        beginCover(s,s.entryFade?s.placement:new Geometry.Placement(s.displayW,s.displayH,1,0,0),s.placement,false);
                        a.opacity(s.task,0);
                        a.call(s.task,"setForceTranslucent",new Class<?>[]{boolean.class},true);
                        if(!a.bool(s.task,"isForceTranslucent"))throw new IllegalStateException("系统未保留小窗下方的内容");
                        a.call(s.task, "setWindowingMode", new Class<?>[]{int.class}, 5);
                        if (a.integer(s.task, "getWindowingMode") != 5) throw new IllegalStateException("系统未进入 freeform");
                        a.call(s.task, "setAlwaysOnTop", new Class<?>[]{boolean.class}, true);
                        refresh(s);
                        a.call(s.task,"moveToFront",new Class<?>[]{String.class},"SunWindowDemo8.2");
                        a.call(root,"ensureActivitiesVisible");
                        a.call(root,"resumeFocusedTasksTopActivities");
                    } finally { a.call(atm,"continueWindowLayout"); }
                }
                history.windowed(new WindowHistory.Entry(s.taskId,s.userId,s.pkg,s.component,s.baseId));saveHistory();
                notifyRecents();
                settleNewDefault(displaced,s);
                // 入场绘制保证：有界 kick 同步 bounds/恢复 activity/请求重绘，
                // 直到真实绘制就绪，不靠用户点击黑窗触发 focus/relayout。
                scheduleEntryDrawKick(s);
                completeOpen(i,true);
                note("ACTIVE：小窗已开启，无定时退出");
                if(SystemClock.elapsedRealtime()>=s.nextStatus) {s.nextStatus=SystemClock.elapsedRealtime()+1000;report("TICK");}
            handler.postDelayed(() -> tick(s), WindowLifecycle.Pause.LIVE.delay);
            } catch (Throwable e) {
                completeOpen(i,false);
                synchronized(lock){
                    active=previous;pinned=previousPinned;
                    if(previous!=null){
                        previous.advance(WindowSessionState.Event.UNPARK);previous.opacity=1;
                        a.call(previous.task,"setFocusable",new Class<?>[]{boolean.class},"normal".equals(previous.state().frame()));
                        renderFrame(previous);a.call(root,"ensureActivitiesVisible");a.call(root,"resumeFocusedTasksTopActivities");
                    }
                }
                if(sessions.contains(s))finishGroup(s,false,"启动未完成");
                else lease.unlinkToDeath(s.death,0);
                throw e;
            }
        } catch (Throwable e) { completeOpen(i,false);note("BLOCKED：" + FrameworkAccess.reason(e) + "\n" + capabilities()); }
    }

    /** 启动回退：按目标用户解析并启动（主用户仍走原来的 getLaunchIntentForPackage）。 */
    private void startLaunchIntent(String pkg,int targetUser,ActivityOptions options)throws Exception {
        UserLaunch.start(context,pkg,targetUser,options);
    }

    private void open(Intent request,int attempt) {
        String pkg=request.getStringExtra("package");
        final long generation=request.getLongExtra("generation",-1);
        try {
            if(generation!=openGeneration){clearShortcutLaunch(generation);completeOpen(request,false);return;}
            long began=request.getLongExtra("began",0);
            if(began==0){began=SystemClock.elapsedRealtime();request.putExtra("began",began);}
            if(SystemClock.elapsedRealtime()-began>12000)throw new IllegalStateException("等待应用/转场超时，phase="+request.getStringExtra("phase"));
            if(!Wire.allowedPackage(pkg)||Wire.PKG.equals(pkg))throw new IllegalArgumentException("请选择可启动应用");
            requireUnlocked("请先解锁");
            if(waitForRecovery(request,()->open(request,attempt+1)))return;
            boolean shortcut=request.hasExtra("shortcutLaunch");
            android.app.PendingIntent shortcutLaunch=request.getParcelableExtra("shortcutLaunch",android.app.PendingIntent.class);
            if(shortcut&&(shortcutLaunch==null||!shortcutLaunch.isActivity()||!android.os.Process.myUserHandle().equals(request.getParcelableExtra("shortcutUser",UserHandle.class))))
                throw new IllegalArgumentException("shortcut identity");
            final int shortcutUser=shortcut?(Integer)a.call(request.getParcelableExtra("shortcutUser",UserHandle.class),"getIdentifier"):-1;
            final int targetUser=request.getIntExtra("userId",0);
            requireTargetUserUnlocked(shortcut?shortcutUser:targetUser);
            if(shortcut){
                // PendingIntent 的创建者必须是目标包本身或系统应用（如桌面
                // 发出的快捷方式）。第三方应用伪造指向别家包名的 PI 不放行，
                // fill-in 不再无条件以系统身份 BAL 发送。
                String creator=shortcutLaunch.getCreatorPackage();
                if(creator==null||(!creator.equals(pkg)&&!isSystemPackage(creator)))
                    throw new IllegalArgumentException("shortcut creator mismatch");
            }
            if(!shortcut){
                // Package opens intentionally select the task of the requested user before retained mini-programs.
                Session retained=null;
                synchronized(lock){for(Session s:sessions)if(pkg.equals(s.pkg)&&s.userId==targetUser&&live(s)){retained=s;break;}}
                if(retained!=null){
                    if(!presentExisting(retained,request.getBooleanExtra("wakeStep",false))){
                        waitOpen(request,attempt,"wait-session",retained.taskId);return;
                    }
                    if(EntryFormPolicy.queueMiniImmediately(
                        EntryFormPolicy.plan(request.getBooleanExtra("mini",false),true)))queueMini(retained);
                    request.putExtra("taskId",retained.taskId);completeOpen(request,true);report("REOPEN");return;
                }
            }
            final Object[] candidate={null};final long[] newest={Long.MIN_VALUE};
            if(shortcut){
                if(request.getBooleanExtra("launched",false)){
                    AndroidWindowLaunch ticket=pendingShortcutLaunch.get();
                    if(ticket==null||!ticket.state.currentRequest(generation,pkg,shortcutUser))
                        throw new IllegalStateException("快捷功能启动请求已失效");
                    if(ticket.state.dispatched&&ticket.state.taskId>=0)synchronized(lock){
                        Object task=find(ticket.state.taskId);
                        ComponentName component=task==null?null:(ComponentName)a.field(task,"realActivity");
                        if(task!=null&&(task!=ticket.task||(Integer)a.field(task,"mUserId")!=ticket.state.userId
                            ||component==null||!component.getPackageName().equals(ticket.state.targetPackage)
                            ||!a.bool(task,"isRootTask")||!a.bool(task,"isLeafTask")))
                            throw new IllegalStateException("快捷功能目标任务已改变");
                        candidate[0]=task;
                    }
                }
            }else synchronized(lock){a.call(root,"forAllTasks",new Class<?>[]{Consumer.class},(Consumer<Object>)task->{
                try{ComponentName component=(ComponentName)a.field(task,"realActivity");
                    if(component!=null&&pkg.equals(component.getPackageName())&&(Integer)a.field(task,"mUserId")==targetUser
                        &&a.bool(task,"isRootTask")&&a.bool(task,"isLeafTask")){
                        // 请求显式指定 taskId 时优先选它（同包多任务不能开错）；
                        // 指定任务不存在/不匹配时才退回最近使用的。
                        int wanted=request.getIntExtra("taskId",-1);
                        if(wanted>=0&&(Integer)a.field(task,"mTaskId")==wanted){candidate[0]=task;newest[0]=Long.MAX_VALUE;}
                        else{long moved=(Long)a.field(task,"mLastTimeMoved");if(moved>newest[0]){newest[0]=moved;candidate[0]=task;}}
                    }
                }catch(Exception e){throw new IllegalStateException(e);}
            });}
            int id=candidate[0]==null?-1:(Integer)a.field(candidate[0],"mTaskId");
            if(!request.getBooleanExtra("launched",false)&&candidate[0]!=null)synchronized(lock){
                if(WindowPolicy.morphEntry(shortcut,candidate[0]==a.focused.invoke(root),
                    a.bool(candidate[0],"isVisibleRequested"),a.integer(candidate[0],"getWindowingMode"))){
                    // Already on screen: convert the current page without sending MAIN again.
                    request.putExtra("morphEntry",true).putExtra("launched",true);
                    log.accept("OPEN_CONVERT task="+id+" package="+pkg);
                }
            }
            if(!request.getBooleanExtra("launched",false)){
                ActivityOptions options=ActivityOptions.makeBasic();a.call(options,"setAvoidMoveToFront");
                if(shortcut)options.setPendingIntentBackgroundActivityStartMode(ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS);
                request.putExtra("launched",true);openPhase(request,"launch",id);trace.arm(pkg,openGeneration);
                if(shortcut){
                    // The system-issued shortcut PendingIntent preserves its real intent stack.
                    // Do not replace it with the launcher activity or force it into the old task.
                    if(!launchRoutingReady)throw new IllegalStateException("原始跳转任务识别尚未就绪");
                    String foregroundPackage=null;
                    if(request.getBooleanExtra("notificationLaunch",false))synchronized(lock){
                        Object focused=a.focused.invoke(root),top=focused==null?null:a.call(focused,"topRunningActivity");
                        if(top!=null)foregroundPackage=(String)a.field(top,"packageName");
                    }
                    String expected=request.getBooleanExtra("notificationLaunch",false)?null:pkg;
                    IBinder sender=ShortcutStarter.sender(shortcutLaunch);
                    AndroidWindowLaunch ticket=new AndroidWindowLaunch(new WindowNavigation.Launch(generation,pkg,
                        expected,shortcutUser,SystemClock.elapsedRealtime(),foregroundPackage),sender);
                    // Every PendingIntent jump (notification or suggestion) compares its bound target with the
                    // pre-send fullscreen foreground: landing in that exact task keeps it native.
                    ticket.foreground=nativeForeground();
                    pendingShortcutLaunch.set(ticket);
                    int result=ShortcutStarter.send(shortcutLaunch,context,request.getParcelableExtra("launchFillIn",Intent.class),(pi,intent,code,data,extras)->{
                        synchronized(ticket){
                            if(pendingShortcutLaunch.get()==ticket&&ticket.state.generation==openGeneration)ticket.state.dispatched(openGeneration);
                        }
                    },handler,options);
                    if(result<0||result>3)throw new IllegalStateException("快捷功能启动未获系统接受，result="+result);
                    request.putExtra("launchDispatched",true);
                }else{
                    if(id>=0)a.call(options,"setLaunchTaskId",new Class<?>[]{int.class},id);
                    startLaunchIntent(pkg,targetUser,options);
                    request.putExtra("launchDispatched",true);
                }
                handler.postDelayed(()->open(request,attempt+1),32);return;
            }
            if(shortcut){
                AndroidWindowLaunch ticket=pendingShortcutLaunch.get();
                if(ticket==null||ticket.state.generation!=generation)throw new IllegalStateException("快捷功能启动请求已失效");
                if(!ticket.state.dispatched){waitOpen(request,attempt,"wait-shortcut",-1);return;}
            }
            // A delegated launch may finish its intermediate task before opening the target.
            // Keep observing this exact send until the common bounded launch deadline.
            if(candidate[0]==null){waitOpen(request,attempt,"wait-task",-1);return;}
            AndroidWindowLaunch resolved=pendingShortcutLaunch.get();
            if(shortcut&&resolved!=null&&resolved.state.keepNativeForeground()){
                // The notification publisher may differ from the actual PendingIntent target.
                // Compare with the foreground before send, not with the task the send just raised.
                synchronized(lock){
                    a.call(candidate[0],"moveToFront",new Class<?>[]{String.class},"NativeComplements-notification-native");
                    a.call(root,"ensureActivitiesVisible");a.call(root,"resumeFocusedTasksTopActivities");
                }
                completeOpen(request,true);clearShortcutLaunch(generation);
                log.accept("NOTIFICATION_NATIVE_FOREGROUND package="+resolved.state.targetPackage+" task="+id);return;
            }
            synchronized(lock){if(a.entryBusy(candidate[0],false)){
                waitOpen(request,attempt,"wait-native",id);return;}
            }
            request.putExtra("taskId",id);
            Session retained=sessionFor(candidate[0]);
            if(retained!=null&&!retained.state().restoring()){
                if(!presentExisting(retained,false)){
                    waitOpen(request,attempt,"wait-session",id);return;
                }
                completeOpen(request,true);clearShortcutLaunch(generation);report("INTENT_REUSED");return;
            }
            String actual=shortcut&&resolved!=null&&resolved.state.targetPackage!=null?resolved.state.targetPackage:pkg;
            clearShortcutLaunch(generation);
            openPhase(request,"start",id);command(new Intent(request).putExtra("package",actual).putExtra("op","START")
                .putExtra("taskId",id).putExtra("fadeEntry",true).putExtra("allowInheritedFreeform",shortcut));
        }catch(Throwable e){completeOpen(request,false);clearShortcutLaunch(generation);note("OPEN_FAILED："+pkg+"："+FrameworkAccess.reason(e));}
    }
    private void clearShortcutLaunch(long generation){
        AndroidWindowLaunch ticket=pendingShortcutLaunch.get();
        if(ticket!=null&&ticket.state.generation==generation)pendingShortcutLaunch.compareAndSet(ticket,null);
    }
    private boolean recoveryPending(){return recovering||anyRestoring()||unrecoveredJournal();}
    /** Retain this exact request through one bounded recovery; never redispatch its PendingIntent. */
    private boolean waitForRecovery(Intent request,Runnable resume)throws Exception{
        if(!request.hasExtra("generation"))request.putExtra("generation",openGeneration);
        if(request.getLongExtra("generation",-1)!=openGeneration){completeOpen(request,false);return true;}
        if(!recoveryPending())return false;
        if(screenBlocked()||uiLease==null||!uiLease.isBinderAlive())throw new IllegalStateException("打开请求已取消");
        long now=SystemClock.elapsedRealtime();
        if(!request.hasExtra("recoveryBegan")){
            request.putExtra("recoveryBegan",now);recoveryOpen=request;recoveryRetryState.resetWaits();
            log.accept("OPEN_AUTO_RECOVERY_BEGIN package="+request.getStringExtra("package"));
            recover("自动恢复后续接");report("OPEN_RECOVERING");
        }
        if(now-request.getLongExtra("recoveryBegan",now)>=4000)
            throw new IllegalStateException("等待旧窗口恢复超时");
        handler.postDelayed(resume,64);return true;
    }
    private void cancelRecoveryOpen(String token){
        Intent request=recoveryOpen;
        if(request==null||token!=null&&!token.equals(request.getStringExtra("token")))return;
        if(request.getLongExtra("generation",-1)==openGeneration)openGeneration++;
        clearShortcutLaunch(request.getLongExtra("generation",-1));
        completeOpen(request,false);
    }
    private void fillOpenWait(Intent result){
        Intent request=recoveryOpen;
        boolean waiting=request!=null&&request.getLongExtra("generation",-1)==openGeneration;
        result.putExtra("waitingOpen",waiting);
        if(waiting)result.putExtra("waitingPackage",request.getStringExtra("package")).putExtra("waitingToken",request.getStringExtra("token"));
    }
    Object shortcutLaunchTicket(Object originating,Object source){
        AndroidWindowLaunch ticket=pendingShortcutLaunch.get();
        if(ticket!=null&&ticket.state.generation!=openGeneration){pendingShortcutLaunch.compareAndSet(ticket,null);return null;}
        if(ticket==null)return null;
        try{
            IBinder sender=originating instanceof IBinder binder?binder:null;
            Object sourceTask=source==null?null:a.call(source,"getTask");
            return ticket.accepts(openGeneration,sender,sourceTask)?ticket:null;
        }catch(Exception error){log.accept("WINDOW_LAUNCH_MATCH_FAILED "+FrameworkAccess.reason(error));return null;}
    }
    /** The existing start-result hook calls this only after a successful native start.
     * Keep the last matching activity in a shortcut's real intent stack, including
     * singleTask/onNewIntent reuse; never guess from the package's recent tasks. */
    void shortcutActivityStarted(Object value,Object started){
        if(!(value instanceof AndroidWindowLaunch ticket)||started==null||lock==null)return;
        try{synchronized(lock){
            if(pendingShortcutLaunch.get()!=ticket||ticket.state.generation!=openGeneration)return;
            Object task=a.call(started,"getTask");
            if(task==null||(Integer)a.field(task,"mUserId")!=ticket.state.userId)return;
            ComponentName component=(ComponentName)a.field(task,"realActivity");
            if(component==null||!ticket.targetAllowed(component.getPackageName(),(Integer)a.field(task,"mUserId"))
                ||Wire.PKG.equals(component.getPackageName())||BackBridge.PACKAGE.equals(component.getPackageName())
                ||LAUNCHER_PACKAGE.equals(component.getPackageName())||a.integer(task,"getActivityType")!=1)return;
            synchronized(ticket){
                if(pendingShortcutLaunch.get()!=ticket||ticket.state.generation!=openGeneration)return;
                ticket.task=task;ticket.state.bind((Integer)a.field(task,"mTaskId"),component.getPackageName());
                ticket.state.nativeTarget=keepNativeForeground(ticket.foreground,task,ticket.state.targetPackage,ticket.state.userId,a.call(task,"getDisplayContent"));
            }
            log.accept("WINDOW_LAUNCH_BOUND generation="+ticket.state.generation+" source="+ticket.state.hint+" package="+ticket.state.targetPackage+" task="+ticket.state.taskId);
        }}catch(Exception e){log.accept("SHORTCUT_TASK_BIND_FAILED "+FrameworkAccess.reason(e));}
    }
    /** One bounded retry step of open(): record the phase, then poll again in 32ms. */
    private void waitOpen(Intent request,int attempt,String phase,int id){
        openPhase(request,phase,id);handler.postDelayed(()->open(request,attempt+1),32);
    }
    private void openPhase(Intent request,String phase,int id){
        if(phase.equals(request.getStringExtra("phase")))return;request.putExtra("phase",phase);
        log.accept("OPEN_PHASE package="+request.getStringExtra("package")+" phase="+phase+" task="+id);
    }

    void appResumed(IBinder token){
        if(lock==null)return;
        try{synchronized(lock){
            Object record=a.method(a.activity,"forTokenLocked",IBinder.class).invoke(null,token);
            if(record!=null){
                dev.local.sunwindowdemo.features.iconlayers.IconAssets.started((String)a.field(record,"packageName"));
                Object task=a.call(record,"getTask");Session s=sessionFor(task);
                if(cleanup!=null){
                    if(visible(s)&&!s.state().parked()&&!s.state().restoring())cleanup.acquired(s.pkg,s.userId,s.uid);
                    else if(s==null&&task!=null&&a.bool(task,"isVisibleRequested")){
                        int uid=a.integer(record,"getUid");
                        cleanup.resumed((String)a.field(record,"packageName"),uid/100000,uid);
                    }
                }
            }
        }}catch(Exception error){log.accept("ICON_LAUNCH_OBSERVER_FAILED "+FrameworkAccess.reason(error));}
    }
    /** Resolve source-less app-context starts only for the real foreground caller. */
    private Object launchSource(Object request,Object source,int realCallingUid)throws Exception{
        if(source!=null)return source;
        Object focused=a.focused.invoke(root),caller=focused==null?null:a.call(focused,"topRunningActivity");
        return caller!=null&&WindowPolicy.sameWindowCaller((Integer)a.field(request,"launchedFromUid"),realCallingUid,
            a.integer(caller,"getUid"),(String)a.field(request,"launchedFromPackage"),(String)a.field(caller,"packageName"))?caller:null;
    }
    ShareLaunch prepareInstaller(Object request,Object source,ActivityOptions options,int realCallingUid)throws Exception{
        if(lock==null||context==null||request==null||!ShareWindow.installerIntent((Intent)a.field(request,"intent")))return null;
        synchronized(lock){
            source=launchSource(request,source,realCallingUid);
            Object task=source==null?null:a.call(source,"getTask");Session owner=sessionFor(task);
            if(owner==null||owner.state().restoring()||owner.state().closing()||recovering||screenBlocked()
                ||!a.bool(task,"isVisibleRequested"))return null;
            log.accept("INSTALLER_NATIVE_FULLSCREEN source="+owner.taskId);
            return new ShareLaunch(request,ShareWindow.installerOptions(options),null,task,true);
        }
    }
    ShareLaunch prepareShare(Object request,Object source,ActivityOptions options,int realCallingUid)throws Exception{
        if(lock==null||handler==null||context==null||request==null||!landscapeShareWindow
            ||!uiReady||uiLease==null||!uiLease.isBinderAlive()||SystemClock.elapsedRealtime()-uiSeen>3000)return null;
        synchronized(lock){
            if(recovering||anyRestoring()
                ||screenBlocked())return null;
            source=launchSource(request,source,realCallingUid);if(source==null)return null;
            if((Boolean)a.call(request,"isResolverOrDelegateActivity")||a.integer(request,"getUid")<10000)return null;
            String pkg=(String)a.field(request,"packageName");
            if(!Wire.allowedPackage(pkg)||Wire.PKG.equals(pkg)||BackBridge.PACKAGE.equals(pkg)
                ||LAUNCHER_PACKAGE.equals(pkg)||!UserHandle.getUserHandleForUid(a.integer(request,"getUid")).equals(android.os.Process.myUserHandle()))return null;
            Intent intent=(Intent)a.field(request,"intent");boolean chooser=(Boolean)a.call(source,"isResolverOrDelegateActivity");
            String sourcePkg=(String)a.field(source,"packageName");
            if(!chooser&&(a.integer(source,"getUid")<10000||Wire.PKG.equals(sourcePkg)||BackBridge.PACKAGE.equals(sourcePkg)||LAUNCHER_PACKAGE.equals(sourcePkg)))return null;
            if(pkg.equals(a.call(context.getPackageManager(),"getPermissionControllerPackageName")))return null;
            if(!ShareWindow.eligibleIntent(intent)||(intent.getFlags()&Intent.FLAG_ACTIVITY_CLEAR_TASK)!=0||pkg.equals(a.field(source,"packageName")))return null;
            Object sourceTask=a.call(source,"getTask");
            if(sourceTask==null||sourceTask!=a.focused.invoke(root)||!a.bool(sourceTask,"isVisibleRequested")
                ||a.integer(sourceTask,"getWindowingMode")!=1)return null;
            Object display=a.call(sourceTask,"getDisplayContent");Rect bounds=(Rect)a.call(display,"getBounds");
            if((Integer)a.field(display,"mDisplayId")!=0||a.integer(sourceTask,"getActivityType")!=1)return null;
            if(options!=null){int mode=(Integer)a.call(options,"getLaunchWindowingMode");if(mode!=0&&mode!=1)return null;}
            NativeForeground before=launchForeground.get();
            if(before!=null&&keepNativeForeground(before,before.task,pkg,
                a.integer(request,"getUid")/100000,display))return null;
            boolean horizontal=initialLandscape(request,pkg,0);
            Geometry.Placement p=Geometry.place(Math.min(bounds.width(),bounds.height()),horizontal,0,0,bounds.width(),bounds.height(),0);
            ActivityOptions next=ShareWindow.launchOptions(options,new Rect(0,0,p.width(),p.height()));
            log.accept("SHARE_WINDOW_PREPARE package="+pkg+" landscape="+horizontal);
            return new ShareLaunch(request,next,uiLease,sourceTask,false);
        }
    }
    private Object startShare(Object request,Object started,ShareLaunch launch)throws Exception{
        Object task=a.call(started,"getTask");
        if(task==null||!launch.lease.isBinderAlive())return null;
        Session retained=sessionFor(task);
        if(retained!=null){
            // Native ActivityStarter has already delivered the real Intent/grants/result chain.
            // Re-present that exact task; never substitute the package's launcher page.
            if(retained.launchFlow==null||!retained.launchFlow.continuing(SystemClock.elapsedRealtime()))retained.launchFlow=new LaunchCoverFlow(SystemClock.elapsedRealtime());
            else retained.launchFlow.changed(SystemClock.elapsedRealtime());
            if("normal".equals(retained.state().frame())&&!retained.state().parked())beginCover(retained,retained.placement,retained.placement,false);
            return new ShareReused(retained);
        }
        String pkg=(String)a.field(request,"packageName");Session s;
        try{s=snapshot((Integer)a.field(task,"mTaskId"),pkg,Wire.token(),true);}
        catch(Exception error){
            // An unsupported target keeps its native launch rather than an unmanaged freeform task.
            if(a.integer(task,"getWindowingMode")==5&&!owns(task)){
                releaseToFullscreen(task);
            }
            throw error;
        }
        s.entryFade=true;
        s.launchFlow=new LaunchCoverFlow(SystemClock.elapsedRealtime());
        try{bindAndSave(s,launch.lease);}catch(Exception error){releaseToFullscreen(task);throw error;}
        Session previous=active;java.util.List<Session> previousPinned=pinned;Session displaced=normalOccupied()?previous:null;
        if(displaced==null){if(previous!=null)addPinned(previous);active=null;}
        try{
            ++openGeneration;trace.arm(pkg,openGeneration);
            maskAndActivate(s,task,null);
            log.accept("SHARE_WINDOW_ACQUIRED task="+s.taskId+" package="+pkg);
            return new ShareStarted(s,displaced,previous,previousPinned);
        }catch(Exception error){
            rollbackDefault(s,previous,previousPinned);retire(s);throw error;
        }
    }
    private void presentShared(Session target,int attempt){
        try{
            if(!sessions.contains(target)||target.state().restoring())return;
            if(presentExisting(target,false)){report("SHARE_WINDOW_REUSED");return;}
            if(attempt<100)handler.postDelayed(()->presentShared(target,attempt+1),32);
            else log.accept("SHARE_WINDOW_REUSE_PENDING task="+target.taskId);
        }catch(Exception error){log.accept("SHARE_WINDOW_REUSE_FAILED "+FrameworkAccess.reason(error));}
    }
    /** Hide and present an explicitly admitted share target before native animation playback. */
    private void maskAndActivate(Session s,Object task,Geometry.Placement placement)throws Exception{
        s.startMask=new TaskVisibilityGuard(a,task);s.startMask.hide();
        activate(s,placement);
        a.call(a.field(task,"mTransitionController"),"setNoAnimation",new Class<?>[]{a.wc},task);
    }
    /** True while any retained session is still being restored to its original task state. */
    private boolean anyRestoring(){return sessions.stream().anyMatch(s->s.state().restoring());}
    /** True while the keyguard is showing or the screen is not interactive. */
    private boolean screenBlocked(){
        return context.getSystemService(KeyguardManager.class).isKeyguardLocked()
            ||!context.getSystemService(PowerManager.class).isInteractive();
    }
    /** Shared entry precondition: opening or starting a window requires an unlocked keyguard. */
    private void requireUnlocked(String message){
        KeyguardManager keyguard=context.getSystemService(KeyguardManager.class);
        if(keyguard==null||keyguard.isKeyguardLocked())throw new IllegalStateException(message);
    }
    /**
     * 跨用户（工作资料/分身）打开前检查目标用户已解锁且不在 quiet mode，
     * 否则等于绕过工作资料锁。主用户走 keyguard 检查即可。
     * isUserUnlocked(int) 是 SystemApi，system_server 上下文反射可达；
     * 查不到时 fail-closed 拒绝跨用户打开。
     */
    private void requireTargetUserUnlocked(int targetUser){
        if(targetUser<0||targetUser>100000)throw new IllegalArgumentException("目标用户不合法");
        if(targetUser==0)return;
        try{
            android.os.UserManager um=context.getSystemService(android.os.UserManager.class);
            if(um==null)throw new IllegalStateException("用户服务不可用");
            UserHandle handle=(UserHandle)UserHandle.class
                .getMethod("of",int.class).invoke(null,targetUser);
            if(um.isQuietModeEnabled(handle))
                throw new IllegalStateException("目标用户处于静默模式");
            Object unlocked=android.os.UserManager.class
                .getMethod("isUserUnlocked",int.class).invoke(um,targetUser);
            if(!Boolean.TRUE.equals(unlocked))
                throw new IllegalStateException("目标用户尚未解锁");
        }catch(IllegalStateException e){throw e;}
        catch(Exception e){throw new IllegalStateException("无法确认目标用户解锁状态");}
    }
    private boolean isSystemPackage(String pkg){
        try{
            android.content.pm.ApplicationInfo info=context.getPackageManager().getApplicationInfo(pkg,0);
            return (info.flags&(android.content.pm.ApplicationInfo.FLAG_SYSTEM
                |android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP))!=0;
        }catch(Exception e){return false;}
    }
    /** A recovery journal with no live session means a previous window still awaits restoration. */
    private boolean unrecoveredJournal(){return sessions.isEmpty()&&journal.getBaseFile().exists();}
    /** Links the control lease death recipient that recovers this session if the controller exits. */
    private void bindLease(Session s,IBinder lease)throws Exception{
        s.lease=lease;
        s.death=()->handler.post(()->{if(sessions.contains(s))recover("控制进程退出");});
        lease.linkToDeath(s.death,0);
    }
    /** Shared by task acquisition: bind the control lease and persist the original state before any task mutation. */
    private void bindAndSave(Session s,IBinder lease)throws Exception{
        bindLease(s,lease);
        try{save(s);}catch(Exception error){lease.unlinkToDeath(s.death,0);throw error;}
        if(cleanup!=null)cleanup.acquired(s.pkg,s.userId,s.uid);
    }

    /** Sample on the engine worker. The cleanup hook never acquires the WM lock. */
    private java.util.Set<TaskCleanupGuard.Key> cleanupVisible(java.util.Set<TaskCleanupGuard.Key> keys){
        java.util.Set<TaskCleanupGuard.Key> present=new java.util.HashSet<>();
        boolean screen=context.getSystemService(PowerManager.class).isInteractive()
            &&!context.getSystemService(KeyguardManager.class).isKeyguardLocked();
        synchronized(lock){
            for(Session s:sessions)if(visible(s)&&!s.state().parked()&&!s.state().restoring()&&!s.state().closing()&&s.edgeHidden)
                present.add(new TaskCleanupGuard.Key(s.pkg,s.userId));
            if(screen)try{
                a.call(root,"forAllTasks",new Class<?>[]{Consumer.class},(Consumer<Object>)task->{
                    try{
                        if(!a.bool(task,"isLeafTask")||!a.bool(task,"isVisibleRequested"))return;
                        Session managed=sessionFor(task);
                        if(managed!=null&&(managed.state().parked()||managed.screenSuspended
                            ||managed.state().restoring()&&!managed.restoreForeground))return;
                        Object top=a.call(task,"topRunningActivity");
                        if(top!=null){
                            var key=new TaskCleanupGuard.Key((String)a.field(top,"packageName"),a.integer(top,"getUid")/100000);
                            if(keys.contains(key))present.add(key);
                        }
                    }catch(Exception error){throw new IllegalStateException(error);}
                });
            }catch(Exception error){throw new IllegalStateException("cleanup visibility unavailable",error);}
        }
        return present;
    }
    /** One native-fullscreen exit for a freeform task the module does not (or no longer) manage. */
    private void releaseToFullscreen(Object task)throws Exception{
        a.call(task,"setWindowingMode",new Class<?>[]{int.class},1);
        a.call(task,"setBounds",new Class<?>[]{Rect.class},new Rect());
        try{restoreFloatingCompat(task);}
        catch(Exception error){log.accept("FULLSCREEN_COMPAT_RELEASE_FAILED "+FrameworkAccess.reason(error));}
    }
    void shareFinished(ShareLaunch launch,Object starter){
        try{synchronized(lock){
            Object started=a.field(starter,"mLastStartActivityRecord");
            Object task=started==null?null:a.call(started,"getTask");
            if(task==null||owns(task)||a.integer(task,"getWindowingMode")!=5)return;
            ComponentName component=(ComponentName)a.field(task,"realActivity");
            if(component==null||!component.getPackageName().equals(a.field(launch.request,"packageName")))return;
            // A failed/unsupported acquisition must not leave a raw freeform task behind.
            releaseToFullscreen(task);
            log.accept("SHARE_WINDOW_NATIVE_FALLBACK task="+a.field(task,"mTaskId"));
        }}catch(Exception error){log.accept("SHARE_WINDOW_FALLBACK_FAILED "+FrameworkAccess.reason(error));}
    }
    private void rollbackDefault(Session failed,Session previous,java.util.List<Session> previousPinned)throws Exception{
        active=previous;pinned=previousPinned;
        if(previous==null)return;
        previous.advance(WindowSessionState.Event.ROLLBACK);previous.opacity=1;
        if(failed.decoration!=null&&previous.decoration!=null)failed.decoration.transferDimTo(previous.decoration,previous.task);
        endCover(previous);a.call(previous.task,"setFocusable",new Class<?>[]{boolean.class},"normal".equals(previous.state().frame()));
        renderFrame(previous);a.call(previous.task,"moveToFront",new Class<?>[]{String.class},"NativeComplements-rollback");
        a.call(root,"ensureActivitiesVisible");a.call(root,"resumeFocusedTasksTopActivities");
        notifyRecents();
    }
    private void shareResult(ShareStarted ticket,boolean success){
        handler.post(()->{try{synchronized(lock){
            Session s=ticket.target;
            if(!sessions.contains(s)||s.state().restoring())return;
            if(!success){
                rollbackDefault(s,ticket.previous,ticket.previousPinned);retire(s);return;
            }
            if(s.startMask!=null)s.startMask.transfer();
            a.call(s.task,"moveToFront",new Class<?>[]{String.class},"NativeComplements-share");
            a.call(root,"ensureActivitiesVisible");a.call(root,"resumeFocusedTasksTopActivities");
            focusExpanded(s);renderFrame(s);
            settleNewDefault(ticket.displaced,s);
            history.windowed(new WindowHistory.Entry(s.taskId,s.userId,s.pkg,s.component,s.baseId));saveHistory();notifyRecents();
            handler.postDelayed(()->tick(s),250);report("SHARE_WINDOW_ACTIVE");
        }}catch(Throwable error){recover("分享小窗启动失败："+FrameworkAccess.reason(error));}});
    }
    /** Do not let ordinary cross-app links inherit a module-owned source's freeform mode. */
    ActivityOptions nativeLinkOptions(Object request,Object source,Object target,ActivityOptions options)throws Exception{
        if(request==null||source==null||lock==null||shareLaunch.get()!=null)return null;
        synchronized(lock){
            Object sourceTask=a.call(source,"getTask");Session owner=sessionFor(sourceTask);
            if(owner==null||owner.state().restoring()||target==sourceTask)return null;
            int targetUid=a.integer(request,"getUid");
            if(targetUid==owner.uid||targetUid/100000!=owner.userId)return null;
            Object sourceDisplay=a.call(sourceTask,"getDisplayContent"),requestDisplay=a.call(request,"getDisplayContent");
            if(sourceDisplay==null||requestDisplay!=null&&requestDisplay!=sourceDisplay)return null;
            if(options!=null&&a.integer(options,"getLaunchWindowingMode")!=0)return null;
            return ShareWindow.fullscreenOptions(options);
        }
    }
    Object shareActivityStarting(Object requestActivity,Object started)throws Exception{
        ShareLaunch share=shareLaunch.get();
        if(share==null||share.request!=requestActivity||share.nativeFullscreen||started==null)return null;
        synchronized(lock){return startShare(requestActivity,started,share);}
    }
    void shareActivityStartResult(Object value,boolean success){
        if(value instanceof ShareReused reused){
            if(success)handler.post(()->presentShared(reused.target,0));
            return;
        }
        if(value instanceof ShareStarted shared)shareResult(shared,success);
    }
    private Session sessionFor(Object task){
        if(task==null)return null;
        for(Session s:sessions)if(s.task==task)return s;
        return null;
    }
    private boolean live(Session s)throws Exception{
        return s!=null&&!s.state().restoring()&&find(s.taskId)==s.task&&a.call(s.task,"topRunningActivity")!=null;
    }
    /** Every package open and original-intent reuse goes through the same presentation path. */
    private boolean presentExisting(Session next,boolean step)throws Exception{
        synchronized(lock){
            if(!live(next)||next.state().closing()||next.state().fullTransition()||next.state().returning()||next.state().entering()||next.state().transitioning())return false;
            if(cleanup!=null)cleanup.acquired(next.pkg,next.userId,next.uid);
            if(updateOrientation(next)&&visible(next))refresh(next);
            String target=WindowNavigation.wakeForm(next.state().frame(),next.edgeHidden,step);
            if(visible(next)){
                if("restore-mini".equals(target)){changeForm(next,target);return true;}
                if("mini".equals(next.state().frame()))changeForm(next,"normal");
            }else{
                Session previous=active;
                Session displaced=normalOccupied()&&previous!=next&&!previous.token.equals(next.token)?previous:null;
                // 同一任务组里另一个窗口被叫到前台时，它自己的迷你窗要让位，
                // 但不能顺手清掉其它应用的迷你窗。
                for(Session other:new java.util.ArrayList<>(pinned)){
                    if(other==next||!other.token.equals(next.token))continue;
                    other.advance(WindowSessionState.Event.PARK_AND_CANCEL);other.opacity=0;
                    a.call(other.task,"setFocusable",new Class<?>[]{boolean.class},false);
                    if(other.decoration!=null)other.decoration.hide(other.task);
                    renderFrame(other);removePinned(other);
                }
                removePinned(next);
                if(previous!=null&&previous!=next&&"mini".equals(previous.state().frame())&&!previous.token.equals(next.token)){
                    active=null;retainPinned(previous,"超出小窗上限");
                }
                java.util.List<Session> previousPinned=pinned;
                try{activate(next,next.placement);settleNewDefault(displaced,next);}
                catch(Exception error){rollbackDefault(next,previous,previousPinned);next.advance(WindowSessionState.Event.PARK);next.opacity=0;renderFrame(next);throw error;}
            }
            a.call(next.task,"setAlwaysOnTop",new Class<?>[]{boolean.class},true);
            a.call(next.task,"moveToFront",new Class<?>[]{String.class},"NativeComplements-present");
            a.call(root,"ensureActivitiesVisible");a.call(root,"resumeFocusedTasksTopActivities");
            if(!next.state().transitioning()&&!next.state().entering()&&!entryInputPending(next))focusExpanded(next);
            renderFrame(next);rememberOrientation(next);
            log.accept("WINDOW_PRESENT task="+next.taskId+" frame="+next.state().frame()+" landscape="+next.landscape);
            return true;
        }
    }
    private void activate(Session next,Geometry.Placement placement)throws Exception{
        if(recovering||next.state().restoring()||!sessions.contains(next))throw new IllegalStateException("关联任务已退出");
        if(screenBlocked())throw new IllegalStateException("解锁后再切换小窗");
        if(cleanup!=null)cleanup.acquired(next.pkg,next.userId,next.uid);
        next.screenSuspended=false;
        Session previous=active;
        boolean continuousDim=previous!=null&&previous!=next&&"normal".equals(previous.state().frame())&&"normal".equals(next.state().frame())
            &&previous.decoration!=null&&!previous.screenSuspended;
        if(next.decoration==null)next.decoration=new TaskDecoration(a);
        if(continuousDim)previous.decoration.transferDimTo(next.decoration,next.task);
        else next.decoration.enableDim();
        boolean continueCover=previous!=null&&previous!=next&&next.launchFlow!=null&&next.launchFlow.active()
            &&previous.launchFlow==next.launchFlow&&previous.cover!=null&&previous.cover.canRetarget();
        long entryDelay=previous!=null&&previous!=next&&!previous.state().parked()&&!continueCover?exitCover(previous):0;
        endCover(next);
        if(previous!=null&&previous!=next){
            rememberOrientation(previous);
            previous.advance(WindowSessionState.Event.PARK_FOR_SWITCH);previous.opacity=0;
            a.call(previous.task,"setFocusable",new Class<?>[]{boolean.class},false);
            if(previous.decoration!=null)previous.decoration.hide(previous.task);
            a.opacity(previous.task,0);
        }
        next.advance(WindowSessionState.Event.ACTIVATE);next.backRequested=false;next.backComplete=false;
        next.edgeHidden=false;next.edgeBarDragging=false;
        next.entryStarted=false;next.entryFade=true;
        next.presented=false;next.opacity=0;next.barAlpha=0;
        active=next;
        a.call(atm,"deferWindowLayout");
        try{
            prepareGeometry(next);
            if(next.decoration==null)next.decoration=new TaskDecoration(a);
            if(continueCover){
                TaskCover cover=previous.cover;
                try{
                    float density=a.config(next.task,false).densityDpi/160f;
                    cover.handoff(next.task,next.parent,visualBounds(next.placement),density*MotionStyle.radius(next.placement.scale(),next.defaultScale));
                    previous.cover=null;coverTasks.remove(previous.task);
                    next.cover=cover;next.coverDrawn=false;next.coverFullscreen=false;
                    // 交接后旧会话注册的 committed 回调靠世代号失效。
                    next.coverCommitPending=false;next.coverGeneration++;
                    next.coverNeedsFreshDraw=false;
                    prepareCover(next,cover);pollCover(next,cover);
                    log.accept("COVER_CHAIN_HANDOFF from="+previous.taskId+" to="+next.taskId);
                }catch(Exception error){
                    endCover(previous);beginCover(next,next.placement,next.placement,false);
                    log.accept("COVER_CHAIN_REPLACED "+FrameworkAccess.reason(error));
                }
            }else beginCover(next,next.placement,next.placement,false);
            // A retained parent can already have a valid buffer and need no relayout.
            Object top=a.call(next.task,"topRunningActivity");
            Object main=top==null?null:a.call(top,"findMainWindow",new Class<?>[]{boolean.class},false);
            if(main!=null&&a.bool(main,"isDrawn")&&coverConfigurationMatches(next,main))next.coverDrawn=true;
            if(next.cover!=null){next.cover.delayEntry(entryDelay);if(continuousDim)next.cover.continuousDim();}
            frameReport("LINKED_TOUCH_GUARD");
            a.opacity(next.task,0);
            a.call(next.task,"setFocusable",new Class<?>[]{boolean.class},true);
            a.call(next.task,"setForceTranslucent",new Class<?>[]{boolean.class},true);
            a.call(next.task,"setWindowingMode",new Class<?>[]{int.class},5);
            a.call(next.task,"setAlwaysOnTop",new Class<?>[]{boolean.class},true);
            a.call(next.task,"setBounds",new Class<?>[]{Rect.class},new Rect(0,0,next.placement.width(),next.placement.height()));
            if(a.integer(next.task,"getWindowingMode")!=5)throw new IllegalStateException("关联任务未进入 freeform");
            a.call(wms,"requestTraversal");
        }finally{a.call(atm,"continueWindowLayout");}
        // previous 被停放（卡片恢复）、next 恢复可见（卡片隐藏），统一刷新一次。
        notifyRecents();
    }
    private void retire(Session s){
        if(s==active||s.state().restoring())return;
        s.advance(WindowSessionState.Event.RETIRE);
        notifyRecents();
        restoreRetired(s,0);
    }
    private void restoreRetired(Session s,int attempt){
        if(recovering||!sessions.contains(s))return;
        try{synchronized(lock){
            if(restoreTask(s,false)){forget(s);report("LINKED_REMOVED");return;}
        }
            if(!WindowRecoveryPolicy.retry(attempt)){recover("关联任务恢复超时");return;}
            handler.postDelayed(()->restoreRetired(s,attempt+1),WindowRecoveryPolicy.RETRY_DELAY_MS);
        }catch(Throwable e){recover("关联任务恢复失败："+FrameworkAccess.reason(e));}
    }

    private float coverRadius(Session s,Geometry.Placement p)throws Exception{
        return a.config(s.task,false).densityDpi/160f*MotionStyle.radius(p.scale(),s.defaultScale);
    }
    /** The white handle owns the preview; native content stays masked until the final geometry is drawn. */
    private boolean entryGesture(Session s,Intent i,String op)throws Exception{
        if(s.cover==null||!s.cover.canRetarget()||s.placement==null)return false;
        if(!WindowControl.entryRequest(op))return false;
        synchronized(lock){
            boolean starting=!s.coverFollowing;
            s.entryControl=null;s.advance(WindowSessionState.Event.TAKE_ENTRY_GESTURE);s.entryStarted=true;s.opacity=1;s.barAlpha=1;
            s.resizing="RESIZE".equals(op);s.coverFollowing=true;
            Geometry.Placement p=s.placement;
            if("RESIZE".equals(op)||"END_RESIZE".equals(op)){
                float scale=i.getFloatExtra("scale",p.scale());
                s.placement=WindowControl.resize(p,scale,s.defaultScale,s.landscape,s.displayW>s.displayH);
            }
            s.cover.gesturePose(visualBounds(s.placement),coverRadius(s,s.placement));
            renderFrame(s);
            if(starting){
                if(s.launchFlow!=null)s.launchFlow.finish();
                log.accept("ENTRY_GESTURE_BEGIN task="+s.taskId);
            }
            if("RESIZE".equals(op)){frameReport("ENTRY_GESTURE");return true;}
            String target=WindowControl.form(op);
            if(target==null)target=GestureMath.release(s.placement.scale(),s.defaultScale,s.landscape,s.displayW>s.displayH);
            s.resizing=false;
            if("full".equals(target)||"closed".equals(target)){
                s.coverFollowing=false;s.cover.finishGesture(visualBounds(s.placement),coverRadius(s,s.placement));
                openGeneration++;trace.stop();
            }
            log.accept("ENTRY_GESTURE_COMMIT task="+s.taskId+" target="+target);
            changeForm(s,target);return true;
        }
    }
    private void control(Intent i) throws Exception {
        Session s=controlled(i);
        if(s==null||s.state().restoring())throw new IllegalStateException("小窗已结束");
        synchronized(lock){updatePriorityState(s);if(s.prioritySuspended)return;}
        String op=i.getStringExtra("op");
        if(entryInputPending(s)){
            if(entryGesture(s,i,op))return;
            if(WindowControl.entryRequest(op)){
                // A cover already revealing cannot be revived; retain only the final request.
                s.entryControl=new Intent(i);return;
            }
        }
        if(WindowControl.cancelsLaunch(op)){
            openGeneration++;trace.stop();
        }
        WindowControl.Route route=WindowControl.route(op,controlFacts(s));
        if(route==WindowControl.Route.IGNORE)return;
        if(route==WindowControl.Route.MUTE){
            if(audio==null||!audio.setMuted(s.uid,!audio.isMuted(s.uid)))note("MUTE_FAILED：应用静音暂不可用");
            else report("MUTE");
            return;
        }
        if(route==WindowControl.Route.RESTORE_MINI){restoreMini(s);return;}
        if(route==WindowControl.Route.MINI_SIZE){resizeMini(s);return;}
        if(route==WindowControl.Route.EDGE){edgeControl(s,i,op);return;}
        if(route==WindowControl.Route.MINI_DRAG){
            synchronized(lock){
                if("MINI_DRAG_CANCEL".equals(op))endMiniDrag(s,true);
                else{
                    Geometry.Placement p=s.placement;if(p==null)return;
                    if(s.miniDragBase==null){s.miniDragBase=p;s.miniDragOpacity=s.opacity;}
                    Geometry.Placement base=s.miniDragBase;
                    float progress=i.getFloatExtra("scale",0),cx=i.getFloatExtra("x",p.x()+p.width()*p.scale()/2),cy=i.getFloatExtra("y",p.y()+p.height()*p.scale()/2);
                    WindowControl.Drag drag=WindowControl.drag(base,s.miniDragOpacity,progress,cx,cy);if(drag==null)return;
                    s.placement=drag.placement();s.opacity=drag.opacity();
                }
                renderFrame(s);
            }
            frameReport(op);return;
        }
        s.resizing="RESIZE".equals(op);
        s.advance(WindowSessionState.Event.INTERRUPT_MOTION);s.radiusFactor=1;
        if("CLOSE".equals(op)){s.miniDragBase=null;s.edgeDragBase=null;s.edgeBarDragging=false;}
        if("DOCK".equals(op))endMiniDrag(s,false);
        String form=WindowControl.form(op);if(form!=null){changeForm(s,form);return;}
        Geometry.Placement p=s.placement;
        if(p==null)return;
        synchronized(lock){
            if("RESIZE".equals(op)||"END_RESIZE".equals(op)) {
                s.barAlpha=1;
                float scale=i.getFloatExtra("scale",p.scale());
                s.placement=WindowControl.resize(p,scale,s.defaultScale,s.landscape,s.displayW>s.displayH);
                if("END_RESIZE".equals(op)){
                    String target=GestureMath.release(s.placement.scale(),s.defaultScale,s.landscape,s.displayW>s.displayH);
                    changeForm(s,target);
                    return;
                }
            } else if("DOCK".equals(op)) {
                if(!"mini".equals(s.state().frame())||s.edgeHidden)return;
                float x=i.getFloatExtra("x",p.x()),y=i.getFloatExtra("y",p.y());
                if(!Float.isFinite(x)||!Float.isFinite(y))throw new IllegalArgumentException("position");
                Rect safe=s.miniBounds==null?safeArea(a.call(s.task,"getDisplayContent"),false):new Rect(s.miniBounds);
                float margin=s.placementMargin;
                WindowControl.Dock moved=WindowControl.move(p,x,y,controlSafe(safe,margin),s.displayW);
                if(moved.hiddenSide()!=0){hideMini(s,p,moved.hiddenSide(),y,safe,margin);return;}
                Geometry.Placement destination=moved.placement();
                s.miniPlacement=destination;animate(s,p,destination,false,0,0);
            }
            renderFrame(s);
        }
        if("RESIZE".equals(op))frameReport(op);else report(op);
    }

    private void endMiniDrag(Session s,boolean cancel){
        Geometry.Placement base=s.miniDragBase,current=s.placement;if(base==null||current==null)return;
        s.placement=WindowControl.endDrag(base,current,cancel);
        s.opacity=s.miniDragOpacity;s.miniDragBase=null;
    }

    private static WindowControl.Facts controlFacts(Session s){
        return new WindowControl.Facts(s.state().frame(),s.state().closing(),s.state().fullTransition(),s.state().transitioning(),s.state().entering(),s.edgeHidden);
    }
    private static WindowControl.Safe controlSafe(Rect safe,float margin){return new WindowControl.Safe(safe.left,safe.top,safe.right,safe.bottom,margin);}
    private void edgeControl(Session s,Intent i,String op)throws Exception{
        if(WindowControl.route(op,controlFacts(s))!=WindowControl.Route.EDGE)return;
        synchronized(lock){
            Geometry.Placement p=s.placement;if(p==null||s.miniPlacement==null)return;
            if("EDGE_DRAG_CANCEL".equals(op)){
                WindowControl.Edge current=new WindowControl.Edge(s.placement,s.miniPlacement,s.edgeSide,s.edgeHidden,s.edgeBarDragging,s.edgeBarCenterX,s.edgeBarCenterY);
                WindowControl.Edge base=s.edgeDragBase==null?null:new WindowControl.Edge(s.edgeDragBase,s.edgeDragMini,s.edgeDragSide,s.edgeHidden,false,0,0);
                WindowControl.Edge cancelled=WindowControl.cancelEdge(current,base);
                s.placement=cancelled.placement();s.miniPlacement=cancelled.mini();s.edgeSide=cancelled.side();
                s.edgeDragBase=null;s.edgeBarDragging=cancelled.barDragging();renderFrame(s);frameReport(op);return;
            }
            if(s.edgeDragBase==null){s.edgeDragBase=p;s.edgeDragMini=s.miniPlacement;s.edgeDragSide=s.edgeSide;}
            float x=i.getFloatExtra("x",p.x()),y=i.getFloatExtra("y",p.y());
            if(!Float.isFinite(x)||!Float.isFinite(y))return;
            Rect safe=s.miniBounds==null?safeArea(a.call(s.task,"getDisplayContent"),false):new Rect(s.miniBounds);
            float margin=s.placementMargin;
            if("EDGE_BAR_DRAG".equals(op)){
                s.edgeBarDragging=true;s.edgeBarCenterX=x;s.edgeBarCenterY=y;
            }else if("EDGE_BAR_DOCK".equals(op)){
                WindowControl.Edge docked=WindowControl.edgeBarDock(s.miniPlacement,x,y,controlSafe(safe,margin),s.displayW);
                s.miniPlacement=docked.mini();s.edgeSide=docked.side();s.placement=docked.placement();
                s.edgeDragBase=null;s.edgeBarDragging=docked.barDragging();
            }
            renderFrame(s);frameReport(op);
        }
    }

    record BackRoot(Object activity,Object window,Object display,int uid,int taskId) {}
    boolean backCaller(int uid){return uid==1000||uid>=0&&uid==uiUid;}
    BackRoot linkedBackRoot(){
        Session s=active;
        if(s==null||lock==null||handler==null)return null;
        try{synchronized(lock){
            // 准入判定在 window-core 的 BackRootPolicy（JVM 可测）；这里只采样事实。
            if(!BackRootPolicy.eligible(new BackRootPolicy.Facts(
                true,active==s,recovering,s.state().restoring(),s.state().closing(),s.state().transitioning(),s.state().fullTransition(),s.state().parked(),
                s.prioritySuspended,s.screenSuspended,s.state().frame(),s.lease.isBinderAlive(),
                context.getSystemService(KeyguardManager.class).isKeyguardLocked(),
                context.getSystemService(PowerManager.class).isInteractive(),
                false)))return null;
            Object top=a.call(s.task,"topRunningActivity"),first=a.call(s.task,"getRootActivity");
            if(!BackRootPolicy.sameTop(top!=null,top==first,top!=null&&(Boolean)a.field(top,"finishing")))return null;
            Object display=a.call(s.task,"getDisplayContent");
            Object focus=display==null?null:a.field(display,"mCurrentFocus");
            if(!BackRootPolicy.focusOnWindow(focus!=null,focus!=null&&a.call(focus,"getTask")==s.task,
                focus!=null&&a.field(focus,"mActivityRecord")==top,
                focus!=null&&a.call(top,"findMainWindow",new Class<?>[]{boolean.class},false)==focus))return null;
            Object ime=a.call(display,"getImeWindow");if(ime!=null&&a.bool(ime,"isVisible"))return null;
            return new BackRoot(top,focus,display,a.integer(top,"getUid"),s.taskId);
        }}catch(Exception e){log.accept("LINKED_BACK_ROOT_FAILED "+FrameworkAccess.reason(e));return null;}
    }
    boolean sameBackRoot(BackRoot expected){
        BackRoot current=linkedBackRoot();
        return current!=null&&current.activity()==expected.activity()&&current.taskId()==expected.taskId();
    }
    boolean isBackRootToken(BackRoot expected,IBinder token){
        if(lock==null||token==null)return false;
        try{synchronized(lock){return sameBackRoot(expected)
            &&a.method(a.activity,"forTokenLocked",IBinder.class).invoke(null,token)==expected.activity();}}
        catch(Exception e){return false;}
    }
    boolean returnLinkedBack(BackRoot expected,IBinder token,String source){
        if(lock==null)return false;
        try{synchronized(lock){
            if(!sameBackRoot(expected)||token!=null&&!isBackRootToken(expected,token))return false;
            Session s=active;
            close(s);
            log.accept("WINDOW_BACK_INTERCEPTED task="+s.taskId+" source="+source+" retained=true");return true;
        }}catch(Exception e){log.accept("LINKED_BACK_INTERCEPT_FAILED "+FrameworkAccess.reason(e));return false;}
    }

    boolean suppressLinkedBackPreview(){
        // Only a focused root Back exits our presentation. Internal pages, dialogs
        // and the IME keep their native callbacks and predictive animations.
        BackRoot root=linkedBackRoot();
        if(root!=null)log.accept("WINDOW_BACK_PREVIEW_SUPPRESSED task="+root.taskId());
        return root!=null;
    }
    boolean backToClose(Object task){
        Session s=active;if(s==null||s.task!=task||s.state().restoring()||s.state().closing())return false;
        boolean back=false;
        for(StackTraceElement frame:Thread.currentThread().getStackTrace()){
            String n=frame.getMethodName();
            if(n.contains("onBackPressed")||n.contains("moveActivityTaskToBack")){back=true;break;}
        }
        if(!back)return false;
        log.accept("CLOSE_REQUEST source=application-back task="+s.taskId);
        try{a.call(a.field(task,"mTransitionController"),"setNoAnimation",new Class<?>[]{a.wc},task);}
        catch(Exception e){log.accept("BACK_CLOSE_NO_ANIMATION_FAILED "+FrameworkAccess.reason(e));}
        handler.post(()->{if(active==s&&!s.state().restoring())close(s);});return true;
    }
    private void close(Session s){
        if(!visible(s)||s.state().restoring()||s.state().closing())return;
        log.accept("CLOSE_REQUEST source=control-or-switch task="+s.taskId);
        rememberOrientation(s);
        s.endOnClose=endOnClose;
        s.advance(WindowSessionState.Event.CLOSE);
        // 关闭（含滑到屏幕底部消失）从这一刻起窗口不可见，卡片立刻回到多任务。
        notifyRecents();
        handler.post(WindowEngine.this::updateContinuation);
        visibility(s,false);
    }
    /** All handle/gesture/button form requests share these endpoints and their slot rules. */
    private void changeForm(Session s,String target)throws Exception{
        switch(target){
            case "closed" -> close(s);
            case "full" -> fullscreen(s);
            case "restore-mini" -> restoreMini(s);
            case "normal","mini" -> state(s,target);
            default -> throw new IllegalArgumentException("unknown window form");
        }
    }
    private void visibility(Session s,boolean show){visibility(s,show,null);}
    private void visibility(Session s,boolean show,Runnable afterHide){
        s.advance(WindowSessionState.Event.BEGIN_VISIBILITY);int revision=s.state().revision();
        Geometry.Placement target=s.placement;
        float startAlpha=show?1:s.opacity,startBar=show?1:s.barAlpha;
        float durationScale=android.provider.Settings.Global.getFloat(context.getContentResolver(),
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,1f);
        final long duration=VisibilityMotion.durationNs(durationScale);
        report(show?"APPEARING":"CLOSING");
        frames.postFrameCallback(new Choreographer.FrameCallback(){
            long began=-1,lastFrame=-1,maxGap,pausedSince=-1;int callbacks;boolean forceFinish;
            public void doFrame(long now){
                if(!visible(s)||s.state().restoring()||revision!=s.state().revision())return;
                try{
                    synchronized(lock){
                        if(s.prioritySuspended||s.screenSuspended||s.rotation.active()||a.presentationLeashed(s.task)){
                            if(pausedSince<0)pausedSince=now;
                            if(now-pausedSince<=ANIMATION_PAUSE_MAX_NS){
                                began=VisibilityMotion.pausedBegan(now,began,lastFrame,true);
                                lastFrame=now;frames.postFrameCallback(this);return;
                            }
                            // 看门狗：暂停太久，直接跳到终点收尾，不再 repost。
                            log.accept("VISIBILITY_PAUSE_TIMEOUT show="+show+" task="+s.taskId);
                            began=now-Math.max(1,duration);forceFinish=true;
                        }else pausedSince=-1;
                        if(began<0)began=now;
                        if(lastFrame>=0)maxGap=Math.max(maxGap,now-lastFrame);lastFrame=now;
                        float t=VisibilityMotion.linearProgress(show,now,began,duration);
                        float progress=modeCurve.getInterpolation(t);
                        MotionStyle.Visibility sample=MotionStyle.visibility(target,progress);
                        s.placement=show?target:sample.placement();s.opacity=startAlpha*sample.alpha();s.barAlpha=startBar*sample.alpha();
                        renderFrame(s);callbacks++;
                        frameReport(show?"APPEARING":"CLOSING");
                        // hide 方向 t 从 1 降到 0，不能只靠 t<1 判完成；
                        // 看门狗触发时 forceFinish 直接收尾。
                        if(t<1&&!forceFinish){frames.postFrameCallback(this);return;}
                    }
                    log.accept("VISIBILITY_END show="+show+" callbacks="+callbacks+" maxCallbackGapMs="+(maxGap/1000000f));
                    if(show){s.advance(WindowSessionState.Event.APPEARED);s.placement=target;completeEntryInput(s);report("APPEARED");}
                    else if(afterHide!=null)afterHide.run();
                    else finishGroup(s,false,"小窗退出动画完成");
                }catch(Throwable e){failure(s,e);}
            }
        });
    }
    /** 是否已经有别的、仍然活着的迷你窗（决定新默认窗要不要把旧窗留着）。 */
    private boolean anyLiveMiniBesides(Session except){
        for(Session p:pinned){
            if(p==except)continue;
            try{if(live(p)&&"mini".equals(p.state().frame()))return true;}catch(Exception ignored){}
        }
        return false;
    }
    // A destination replaces its occupant; the source never swaps the other slot.
    private void settleNewDefault(Session previous,Session next)throws Exception{
        if(previous==null||previous==next||previous.token.equals(next.token))return;
        WindowControl.Previous decision=WindowControl.previous(true,true,false,previous.state().frame(),autoMinimizeOnOpen,
            !"mini".equals(previous.state().frame())&&anyLiveMiniBesides(previous));
        if(decision==WindowControl.Previous.RETAIN_MINI){
            previous.advance(WindowSessionState.Event.UNPARK);previous.opacity=1;addPinned(previous);renderFrame(previous);
            notifyRecents();return;
        }
        if(decision==WindowControl.Previous.MINIMIZE){
            endCover(previous);
            previous.advance(WindowSessionState.Event.MINIMIZE_PREVIOUS);previous.opacity=1;
            addPinned(previous);state(previous,"mini");notifyRecents();
        }else finishGroup(previous,false,"替换默认窗");
    }
    private Session occupySlot(Session s,String target){
        return switch(WindowControl.slot(target,s==active,isPinned(s))){
            // 迷你窗被提到前台：前台若是另一个迷你窗，它继续挂着；只有默认窗才让位。
            case EXPAND_PINNED -> {
                Session displaced=active;active=s;removePinned(s);
                if(WindowSet.retainDisplaced(displaced!=null,displaced!=s,displaced==null?null:displaced.state().frame())){addPinned(displaced);yield null;}
                yield displaced;
            }
            // active 收成迷你窗只是多挂一个，不需要让出别人的位置。
            case MINIMIZE_ACTIVE -> null;
            case KEEP -> null;
        };
    }
    private void state(Session s,String target) throws Exception {
        // 判什么（入场中忽略 / 要不要建 dim / 起始 bar）由 window-core 的 StateTransition 给出，
        // 这里只负责在同一把锁里读事实、应用决定、再动系统对象。
        StateTransition.Request request=new StateTransition.Request(target,s.state().entering(),
            s.decoration!=null,s.placement!=null,s.state().frame(),s.edgeHidden);
        StateTransition.Decision decision=StateTransition.decide(request,s.barAlpha);
        if(decision.dispose())return;
        if(decision.enableDim())s.decoration.enableDim();
        Session displaced=decision.displaced()?occupySlot(s,target):null;
        if(displaced!=null)finishGroup(displaced,false,"替换"+("mini".equals(target)?"迷你窗":"默认窗"));
        float startBar=decision.startBar();
        if(StateTransition.rememberMiniPlacement(request))s.miniPlacement=s.placement;
        boolean wasInvisible=s.edgeHidden||s.state().parked();
        s.edgeHidden=false;s.advance("mini".equals(target)?WindowSessionState.Event.MINI:WindowSessionState.Event.NORMAL);s.radiusFactor=1;
        if(wasInvisible)notifyRecents();
        Geometry.Placement start=s.placement;
        if(start==null){refresh(s);report("STATE");return;}
        Rect safe=new Rect();
        synchronized(lock){safe.set(safeArea(a.call(s.task,"getDisplayContent"),false));}
        float margin=s.placementMargin;
        Geometry.Placement end=normalForIme(s);
        if("mini".equals(target)) {
            end=WindowControl.miniTarget(start,s.miniPlacement,s.defaultScale,controlSafe(safe,margin),s.miniLarge);
            end=cascadeMini(s,end);
            s.miniPlacement=end;
        }
        // Change focus after the surface morph; avoid starting a competing native transition first.
        animate(s,start,end,false,startBar,"mini".equals(target)?0:1);
    }
    private void hideMini(Session s,Geometry.Placement start,int side,float y,Rect safe,float margin)throws Exception{
        s.miniPlacement=WindowControl.hiddenMini(start,side,y,controlSafe(safe,margin));
        s.edgeHidden=true;s.edgeSide=side;
        // 贴边隐藏后窗口本体不可见，多任务卡片恢复显示。
        notifyRecents();
        animate(s,start,Geometry.offscreen(s.miniPlacement,side,0,s.displayW,margin),false,0,0);
        log.accept("MINI_EDGE_HIDE task="+s.taskId+" side="+side);
    }
    private void restoreMini(Session s)throws Exception{
        Geometry.Placement end=s.miniPlacement;
        if(end==null)return;
        s.advance(WindowSessionState.Event.REVISE);s.edgeHidden=false;
        // 从贴边恢复可见，卡片重新隐藏。
        notifyRecents();
        animate(s,s.placement,end,false,0,0);
        log.accept("MINI_EDGE_RESTORE task="+s.taskId+" side="+s.edgeSide);
    }
    private void resizeMini(Session s)throws Exception{
        synchronized(lock){
            Geometry.Placement start=s.placement;if(start==null)return;
            Rect safe=safeArea(a.call(s.task,"getDisplayContent"),false);
            float margin=s.placementMargin;
            s.miniLarge=!s.miniLarge;s.advance(WindowSessionState.Event.REVISE);s.radiusFactor=1;
            Geometry.Placement end=Geometry.resizeMini(start,s.defaultScale,safe.left,safe.top,safe.right,safe.bottom,margin,s.miniLarge);
            s.miniPlacement=end;animate(s,start,end,false,0,0);
        }
    }
    private void fullscreen(Session s) throws Exception {
        rememberOrientation(s);
        Geometry.Placement start=s.placement;
        Rect bounds;
        synchronized(lock){bounds=new Rect((Rect)a.call(a.call(s.task,"getDisplayContent"),"getBounds"));}
        // Keep the native foreground identity until the morph finishes. The endpoint
        // restores focus/configuration together instead of starting a second transition now.
        // Preserve aspect ratio while expanding. Real fullscreen configuration is restored at
        // the endpoint; Android owns the final app relayout (especially orientation changes).
        float scale=Math.min((float)bounds.width()/start.width(),(float)bounds.height()/start.height());
        Geometry.Placement end=new Geometry.Placement(start.width(),start.height(),scale,
            bounds.centerX()-start.width()*scale/2,bounds.centerY()-start.height()*scale/2);
        beginCover(s,start,new Geometry.Placement(bounds.width(),bounds.height(),1,bounds.left,bounds.top),true);
        s.advance(WindowSessionState.Event.BEGIN_FULLSCREEN);
        animate(s,start,end,true,"mini".equals(s.state().frame())?0:s.barAlpha,0);
    }
    private void animate(Session s,Geometry.Placement start,Geometry.Placement end,boolean full,float startBar,float endBar) {
        s.advance(WindowSessionState.Event.BEGIN_ANIMATION);int revision=s.state().revision();
        s.transitionHandle=startBar>0||endBar>0;
        float durationScale=android.provider.Settings.Global.getFloat(context.getContentResolver(),
            android.provider.Settings.Global.ANIMATOR_DURATION_SCALE,1f);
        boolean modeChange=startBar!=endBar;
        final long duration=VisibilityMotion.durationNs(
            VisibilityMotion.animateBaseNs(full,modeChange),durationScale);
        final android.animation.TimeInterpolator curve=full||modeChange?modeCurve:new android.view.animation.AccelerateDecelerateInterpolator();
        frames.postFrameCallback(new Choreographer.FrameCallback(){
            long began=-1,lastFrame=-1,pausedSince=-1;
            long previousDraw=-1,maxGap,maxWork;int callbacks,nativeWaits;
            public void doFrame(long time){
                if(!visible(s)||s.state().restoring()||s.state().revision()!=revision)return;
                long callbackStart=SystemClock.elapsedRealtimeNanos();
                try{
                    synchronized(lock){
                        if(s.prioritySuspended||s.screenSuspended||s.rotation.active()||a.presentationLeashed(s.task)){
                            if(pausedSince<0)pausedSince=time;
                            if(time-pausedSince<=ANIMATION_PAUSE_MAX_NS){
                                nativeWaits++;
                                if(began>=0&&lastFrame>=0)began+=time-lastFrame;
                                lastFrame=time;frames.postFrameCallback(this);return;
                            }
                            // 看门狗：暂停太久，跳到终点（t=1）收尾。
                            log.accept("ANIMATION_PAUSE_TIMEOUT frame="+s.state().frame()
                                +" full="+full+" task="+s.taskId);
                            began=time-Math.max(1,duration);
                        }else pausedSince=-1;
                    }
                    if(began<0)began=time;
                    lastFrame=time;
                    float t=duration==0?1:Math.min(1,(float)(time-began)/duration);
                    float f=t==1?1:curve.getInterpolation(t);
                    long workStart=SystemClock.elapsedRealtimeNanos();
                    synchronized(lock){
                        s.placement=MotionStyle.interpolate(start,end,f);
                        s.radiusFactor=full?1-f:1;s.barAlpha=startBar+(endBar-startBar)*f;
                        if(s.coverFollowing&&s.cover!=null){
                            s.cover.gesturePose(visualBounds(s.placement),coverRadius(s,s.placement));
                            if(t==1){s.cover.finishGesture(visualBounds(s.placement),coverRadius(s,s.placement));s.coverFollowing=false;}
                        }
                        renderFrame(s);
                    }
                    callbacks++;maxWork=Math.max(maxWork,SystemClock.elapsedRealtimeNanos()-workStart);
                    if(previousDraw>=0)maxGap=Math.max(maxGap,time-previousDraw);previousDraw=time;
                    frameReport("STATE");
                    if(t<1)frames.postFrameCallback(this);
                    else{
                        log.accept("ANIMATION_END frame="+s.state().frame()+" full="+full+" callbacks="+callbacks
                            +" nativeWaits="+nativeWaits+" maxCallbackGapMs="+(maxGap/1000000f)+" maxWorkMs="+(maxWork/1000000f));
                        s.advance(WindowSessionState.Event.ANIMATION_FINISHED);
                        if(full)finishGroup(s,true,"小窗动画进入全屏");
                        else{
                            synchronized(lock){
                                a.call(s.task,"setFocusable",new Class<?>[]{boolean.class},!"mini".equals(s.state().frame()));
                                if(modeChange&&!"mini".equals(s.state().frame()))focusExpanded(s);
                                // Home/recents must see the real foreground task. Resume
                                // the visible mini separately without changing task focus.
                                a.call(wms,"updateFocusedWindowLocked",new Class<?>[]{int.class,boolean.class},0,true);
                                a.call(root,"resumeFocusedTasksTopActivities");resumeMini(s);a.call(wms,"requestTraversal");
                            }
                            report("STATE_END");
                        }
                    }
                }catch(Throwable e){failure(s,e);}
                finally{
                    long total=SystemClock.elapsedRealtimeNanos()-callbackStart;
                    if(total>8_333_333L)log.accept("ANIMATION_SLOW frame="+s.state().frame()+" full="+full+" totalMs="+(total/1_000_000f));
                }
            }
        });
    }

    private Object find(int taskId) throws Exception {
        // MATCH_TASK_IN_STACKS_ONLY=0: never resurrect a recent/background task.
        return a.lookup.invoke(root, taskId, 0);
    }
    /**
     * 按任务号取任务，供开窗入口使用。
     *
     * 先按老规矩只在栈里找（不复活后台任务）。找不到时再看一眼 recent 列表：
     * 多任务卡片上滑开小窗时，被滑的那个任务已经不在任何栈上、只存在于 recent，
     * 只用 `MATCH_TASK_IN_STACKS_ONLY` 会取到 null，表现就是「松手后什么都没发生」。
     *
     * 放宽到 recent 之后仍然要校验包名：任务号可能被回收复用，认错任务比开不出来更糟。
     */
    private Object taskForOpen(int taskId,String pkg)throws Exception{
        if(taskId<0)return a.focused.invoke(root);
        Object task=find(taskId);
        if(task!=null)return task;
        // MATCH_TASK_IN_STACKS_OR_RECENT_TASKS=1：只认 recent 里的现存任务，不做 restore。
        task=a.lookup.invoke(root,taskId,1);
        if(task==null)return null;
        ComponentName real=(ComponentName)a.field(task,"realActivity");
        if(pkg!=null&&(real==null||!pkg.equals(real.getPackageName()))){
            log.accept("OPEN_TASK_REJECTED task="+taskId+" want="+pkg+" real="+(real==null?"?":real.getPackageName()));
            return null;
        }
        log.accept("OPEN_TASK_FROM_RECENTS task="+taskId+" pkg="+pkg);
        return task;
    }
    /** 把「打开落迷你」排进已有会话：入场还没结束就挂成待执行指令，否则立刻补一条 MINI。 */
    private void queueMini(Session s){
        if(s==null||s.state().restoring()||s.state().closing())return;
        // 已有会话被卡片上滑收成迷你窗同样走绘制保证：暂停未绘制时主动恢复，
        // 不等用户点击（Bug3 的接管路径包含这一支）。基线重采样，旧入场
        // 的 syncSeq 前进不能冒充这次收窗后的新帧；旋转阶梯运行中则由
        // scheduleEntryDrawKick 的世代隔离推迟，不顶替旋转阶梯。
        scheduleEntryDrawKick(s,true);
        Intent mini=miniControl(s);
        if(entryInputPending(s)){s.entryControl=mini;return;}
        s.entryControl=null;
        handler.post(()->{
            if(!visible(s)||s.state().restoring()||s.state().closing())return;
            try{command(mini);}catch(Throwable error){log.accept("MINI_OPEN_FAILED "+FrameworkAccess.reason(error));}
        });
    }

    private Session snapshot(int taskId,String pkg,String token)throws Exception{return snapshot(taskId,pkg,token,false);}
    private Session snapshot(int taskId, String pkg, String token,boolean linked) throws Exception {
        return snapshot(taskId,pkg,token,linked,0);
    }
    private Session snapshot(int taskId, String pkg, String token,boolean linked,int expectedUser) throws Exception {
        Object task = taskForOpen(taskId,pkg);
        Session s=new AndroidWindowAdmission(a,atm,resizeCandidate,expectedUser).snapshot(task,pkg,token,linked);
        Object top=s.orientationActivity;
        s.landscape=initialLandscape(top,pkg,s.userId);
        s.orientationActivity=top;
        s.orientationRequest=top==null?-1:a.integer(top,"getRequestedOrientation");
        s.orientationBaseline=true;
        log.accept("INITIAL_ORIENTATION task="+s.taskId+" landscape="+s.landscape+" request="+s.orientationRequest);
        return s;
    }

    private void validate(Object task) throws Exception {validate(task,false,0);}
    private void validate(Object task,int expectedUser) throws Exception {validate(task,false,expectedUser);}
    static final class EntryNotReady extends IllegalStateException {
        EntryNotReady(){super(WindowAdmission.Rejection.WAIT.message);}
    }
    /** Only before lease/journal/task mutation; superseded requests never retry. */
    private boolean waitStart(Intent request){
        long now=SystemClock.elapsedRealtime(),began=request.getLongExtra("entryBegan",now);
        if(now-began>=1800)return false;
        if(!request.hasExtra("entryBegan"))log.accept("ENTRY_WAIT task="+request.getIntExtra("taskId",-1));
        Intent retry=new Intent(request).putExtra("entryBegan",began);long generation=openGeneration;
        handler.postDelayed(()->{
            if(generation!=openGeneration){completeOpen(retry,false);return;}
            command(retry);
        },32);
        return true;
    }
    private void validate(Object task,boolean allowTransition) throws Exception {
        validate(task,allowTransition,0);
    }
    private void validate(Object task,boolean allowTransition,int expectedUser) throws Exception {
        new AndroidWindowAdmission(a,atm,resizeCandidate,expectedUser).validate(task,allowTransition);
    }

    private boolean identity(Object task, Session s) throws Exception {
        if (task == null || (Integer) a.field(task, "mTaskId") != s.taskId || (Integer) a.field(task, "mUserId") != s.userId) return false;
        // A live task may change its root component/base intent after a document or payment return.
        // The in-memory task object, id and user are stronger identity than mutable activity metadata.
        if(s.task!=null&&WindowPolicy.sameLiveTask(task!=null&&task==s.task,(Integer)a.field(task,"mTaskId"),s.taskId,(Integer)a.field(task,"mUserId"),s.userId))return true;
        Intent base = (Intent) a.call(task, "getBaseIntent");
        ComponentName real = (ComponentName) a.field(task, "realActivity");
        return base != null && java.util.Objects.equals(s.baseId,base.getIdentifier()) && real != null
            && s.component.equals(real.flattenToString()) && s.pkg.equals(real.getPackageName());
    }

    private boolean initialLandscape(Object activity,String pkg,int userId)throws Exception{
        if(activity==null)return false;
        android.content.pm.ActivityInfo entry=(android.content.pm.ActivityInfo)a.field(activity,"info");
        android.content.ComponentName component=UserLaunch.resolveComponent(context,pkg,userId);
        int launcher=entry.screenOrientation;
        if(component!=null){
            try{launcher=context.getPackageManager().getActivityInfo(component,0).screenOrientation;}
            catch(android.content.pm.PackageManager.NameNotFoundException missing){return false;}
        }
        Boolean remembered=orientations.get(userId,pkg,entry.name);
        return WindowPolicy.initialLandscape(entry.screenOrientation,launcher,a.integer(activity,"getRequestedOrientation"),remembered);
    }
    private void rememberOrientation(Session s){
        if(s==null||s.state().restoring()||s.orientationActivity==null||handler==null)return;
        try{
            android.content.pm.ActivityInfo info=(android.content.pm.ActivityInfo)a.field(s.orientationActivity,"info");
            if(!orientations.remember(s.userId,s.pkg,info.name,s.landscape)||!orientationSaveQueued.compareAndSet(false,true))return;
            handler.post(()->{
                orientationSaveQueued.set(false);
                try{orientations.flush();}catch(Exception error){log.accept("ORIENTATION_MEMORY_SAVE_FAILED "+FrameworkAccess.reason(error));}
            });
        }catch(Exception error){log.accept("ORIENTATION_MEMORY_UPDATE_FAILED "+FrameworkAccess.reason(error));}
    }
    void orientationRequested(Object activity,int request){
        if(lock==null)return;
        try{synchronized(lock){
            Session s=sessionFor(a.call(activity,"getTask"));
            if(s==null||s.state().restoring()||s.placement==null||a.call(s.task,"topRunningActivity")!=activity)return;
            // A fresh in-window request is meaningful even when it repeats the pre-entry value.
            s.orientationBaseline=false;s.orientationActivity=activity;s.orientationRequest=request;
            s.landscape=WindowPolicy.landscape(request,s.landscape);
            rememberOrientation(s);
        }}catch(Exception error){log.accept("APP_ORIENTATION_OBSERVE_FAILED "+FrameworkAccess.reason(error));}
    }
    private boolean updateOrientation(Session s)throws Exception{
        Object activity=a.call(s.task,"topRunningActivity");if(activity==null)return false;
        int request=a.integer(activity,"getRequestedOrientation");
        boolean unchangedEntry=s.orientationBaseline&&activity==s.orientationActivity&&request==s.orientationRequest;
        if(!unchangedEntry)s.orientationBaseline=false;
        boolean next=unchangedEntry?s.landscape:WindowPolicy.landscape(request,s.landscape);
        s.orientationActivity=activity;s.orientationRequest=request;
        if(next!=s.landscape){
            log.accept("APP_ORIENTATION task="+s.taskId+" request="+request+" landscape="+next+" activity="+activity);
            s.landscape=next;
        }
        rememberOrientation(s);
        // A native transition can defer refresh; retry until the actual canvas matches.
        return s.placement!=null&&(s.placement.width()>s.placement.height())!=s.landscape;
    }
    private Rect safeArea(Object display) throws Exception {return safeArea(display,true);}
    private Rect safeArea(Object display,boolean avoidCutout) throws Exception {
        Rect bounds=(Rect)a.call(display,"getBounds"),safe=new Rect(bounds);
        boolean horizontal=bounds.width()>bounds.height();
        if(!horizontal&&avoidCutout)a.call(display,"getStableRect",new Class<?>[]{Rect.class},safe);
        int types=avoidCutout?android.view.WindowInsets.Type.displayCutout():0;
        if(!horizontal)types|=android.view.WindowInsets.Type.systemBars();
        if(types==0)return safe;
        Object state=a.call(a.call(display,"getInsetsStateController"),"getRawInsetsState");
        Insets insets=(Insets)a.call(state,"calculateInsets",new Class<?>[]{Rect.class,Rect.class,int.class,boolean.class},bounds,bounds,types,true);
        safe.left=Math.max(safe.left,bounds.left+insets.left);safe.top=Math.max(safe.top,bounds.top+insets.top);
        safe.right=Math.min(safe.right,bounds.right-insets.right);safe.bottom=Math.min(safe.bottom,bounds.bottom-insets.bottom);
        return safe;
    }
    private void prepareGeometry(Session s) throws Exception {
            Object display = a.call(s.task, "getDisplayContent");
            Rect displayBounds = (Rect) a.call(display, "getBounds");
            Rect safe = safeArea(display);
            Rect mini = safeArea(display,false);
            int margin = Math.round(a.config(display, false).densityDpi / 160f * (displayBounds.width()>displayBounds.height()?4:12));
            Geometry.Placement p = Geometry.place(s.logicalShort, s.landscape,
                safe.left, safe.top, safe.right, safe.bottom, margin);
            s.defaultScale=p.scale();s.normalPlacement=p;
            s.miniPlacement=Geometry.miniTopRight(p,p.scale(),mini.left,mini.top,mini.right,mini.bottom,margin,s.miniLarge);
            s.placement="mini".equals(s.state().frame())?s.miniPlacement:p;
            s.displayW=displayBounds.width();s.displayH=displayBounds.height();s.displayRotation=a.integer(display,"getRotation");
            s.safeBounds=new Rect(safe);s.miniBounds=mini;s.placementMargin=margin;
    }
    Geometry.Placement normalForIme(Session s)throws Exception{
        Geometry.Placement normal=s.normalPlacement;
        if(normal==null||s.displayW>s.displayH)return normal;
        Object display=a.call(s.task,"getDisplayContent");Rect bounds=(Rect)a.call(display,"getBounds");
        Object state=a.call(a.call(display,"getInsetsStateController"),"getRawInsetsState");
        Insets ime=(Insets)a.call(state,"calculateInsets",new Class<?>[]{Rect.class,Rect.class,int.class,boolean.class},bounds,bounds,android.view.WindowInsets.Type.ime(),false);
        return Geometry.avoidIme(normal,s.displayW,s.displayH,ime.bottom);
    }
    private void refresh(Session s) throws Exception {refresh(s,false);}
    private void refresh(Session s,boolean surfaceOnly) throws Exception {
        synchronized (lock) {
            if (!visible(s) || s.state().restoring()) return;
            if (find(s.taskId) != s.task || !identity(s.task, s) || a.call(s.task, "getParent") != s.parent)
                throw new IllegalStateException("任务身份或父层发生变化");
            if (s.refreshingGeometry||s.state().closing()||s.state().fullTransition()||a.presentationLeashed(s.task)) return;
            s.refreshingGeometry=true;
            try{
            if (a.integer(s.task, "getWindowingMode") != 5) throw new IllegalStateException("任务已退出 freeform");
            ComponentName real=(ComponentName)a.field(s.task,"realActivity");Intent base=(Intent)a.call(s.task,"getBaseIntent");
            if(real!=null&&s.pkg.equals(real.getPackageName())&&base!=null&&(!s.component.equals(real.flattenToString())||!java.util.Objects.equals(s.baseId,base.getIdentifier()))){
                s.component=real.flattenToString();s.baseId=base.getIdentifier();save(s);
                history.windowed(new WindowHistory.Entry(s.taskId,s.userId,s.pkg,s.component,s.baseId));saveHistory();
                log.accept("LIVE_IDENTITY_UPDATED task="+s.taskId);
            }
            Geometry.Placement previous=s.placement,oldMini=s.miniPlacement;
            boolean completingMorph=s.state().transitioning();
            Rect oldSafe=s.safeBounds==null?null:new Rect(s.safeBounds);
            Rect oldMiniSafe=s.miniBounds==null?null:new Rect(s.miniBounds);
            float oldMargin=s.placementMargin;
            int oldW=s.displayW,oldH=s.displayH,oldRotation=s.displayRotation;
            prepareGeometry(s);
            boolean rotated=oldRotation>=0&&oldRotation!=s.displayRotation;
            if(previous!=null&&(previous.width()!=s.placement.width()||previous.height()!=s.placement.height())&&!rotated&&!s.rotation.active())
                beginCover(s,previous,s.placement,false);
            boolean unchanged=!rotated&&previous!=null&&oldW==s.displayW&&oldH==s.displayH
                &&java.util.Objects.equals(oldSafe,s.safeBounds)
                &&java.util.Objects.equals(oldMiniSafe,s.miniBounds)
                &&previous.width()==s.placement.width()&&previous.height()==s.placement.height();
            if(unchanged){s.placement=previous;if(oldMini!=null)s.miniPlacement=oldMini;}
            else{
                Rect safe=s.miniBounds;
                if(oldMiniSafe!=null&&previous!=null){
                    Geometry.Placement mini="mini".equals(s.state().frame())&&!s.edgeHidden?previous:oldMini;
                    if(rotated){
                        // Z 的贴边重置保留：旋转后贴边隐藏失效，窗口回屏幕内。
                        boolean wasEdgeHidden=s.edgeHidden;
                        s.resizing=false;s.edgeHidden=false;s.edgeSide=0;
                        if(wasEdgeHidden)notifyRecents();
                        if(s.miniDragBase!=null)s.opacity=s.miniDragOpacity;
                        s.miniDragBase=null;s.edgeDragBase=null;s.edgeBarDragging=false;
                    }
                    // 上游无条件 remapMini：旋转时也把迷你位置按新安全区
                    // 重映射，旧 else-if 让旋转后的 miniPlacement 停留在
                    // 旧朝向坐标（右上角位置/裁剪随之错位）。
                    if(mini!=null)s.miniPlacement=Geometry.remapMini(mini,s.normalPlacement,s.defaultScale,
                        oldMiniSafe.left,oldMiniSafe.top,oldMiniSafe.right,oldMiniSafe.bottom,oldMargin,
                        safe.left,safe.top,safe.right,safe.bottom,s.placementMargin,s.miniLarge);
                    s.placement="mini".equals(s.state().frame())?s.miniPlacement:s.normalPlacement;
                    if(s.placement==null)s.placement=previous;
                    if(s.edgeHidden)s.placement=Geometry.offscreen(s.miniPlacement,s.edgeSide,0,s.displayW,s.placementMargin);
                }
                if(s.coverFollowing){
                    if(s.cover!=null)s.cover.finishGesture(visualBounds(s.placement),coverRadius(s,s.placement));
                    s.coverFollowing=false;s.entryControl=null;
                }
                s.advance(WindowSessionState.Event.REFRESH_GEOMETRY);s.radiusFactor=1;s.barAlpha="mini".equals(s.state().frame())?0:1;
                if(s.state().entering()){s.entryStarted=false;s.presented=false;s.opacity=0;s.barAlpha=0;}
            }
            s.geometryDirty=false;
            if(!unchanged&&completingMorph&&!s.state().entering()&&!surfaceOnly){
                a.call(s.task,"setFocusable",new Class<?>[]{boolean.class},!"mini".equals(s.state().frame()));
                if(!"mini".equals(s.state().frame()))focusExpanded(s);
                resumeMini(s);
            }
            Geometry.Placement p=s.placement;
            Rect logical = new Rect(0, 0, p.width(), p.height());
            if (!logical.equals(a.call(s.task, "getBounds"))){
                if(surfaceOnly){
                    s.geometryDirty=true;
                    // prepareGeometry 已同步 displayRotation，后续全量 refresh
                    // 检不出 rotated：旋转日志/武装必须在这里兜底（门控进行
                    // 中 armAfterRefresh 为假，仍由 probe 淡入点武装）。
                    if(rotated){
                        log.accept("ROTATION_REFRESH task="+s.taskId+" surfaceOnly=true"
                            +" fromRotation="+oldRotation+" fromDisplay="+oldW+"x"+oldH
                            +" "+rotationState(s));
                        if(RotationDrawPolicy.armAfterRefresh(true,s.rotation.active(),
                                s.state().entering(),s.state().closing()))
                            armRotationDrawKick(s,"refresh-surface-only",false);
                    }
                    configurationChanged(s.task);return;
                }
                a.call(s.task, "setBounds", new Class<?>[]{Rect.class}, logical);
            }
            if(s.cover!=null&&!s.coverFullscreen)s.cover.target(visualBounds(s.placement));
            // Check actual post-configuration geometry, not only the requested rectangle.
            Rect actual = (Rect) a.call(s.task, "getBounds");
            if (actual.width() != p.width() || actual.height() != p.height())
                throw new IllegalStateException("逻辑画布被系统重写：" + actual);
            apply(s);
            if(!surfaceOnly){a.call(root,"ensureActivitiesVisible");a.call(wms,"requestTraversal");}
            if(rotated){
                // 旋转前后对照：from* 是同步前 display，rotationState 是同步后
                // placement/bounds/scale/drawn/activity。逻辑画布不变时这里
                // 没有 setBounds、客户端配置又被 ServerViewport 钉住方向，
                // 不会自发重绘——绘制恢复靠下面武装的复查阶梯。
                log.accept("ROTATION_REFRESH task="+s.taskId+" surfaceOnly="+surfaceOnly
                    +" fromRotation="+oldRotation+" fromDisplay="+oldW+"x"+oldH
                    +" prevPlacement="+(previous==null?"null":previous.width()+"x"+previous.height()
                        +"@"+previous.scale())
                    +" "+rotationState(s));
                if(!surfaceOnly&&RotationDrawPolicy.armAfterRefresh(true,s.rotation.active(),
                        s.state().entering(),s.state().closing()))
                    armRotationDrawKick(s,"refresh",false);
            }
            }finally{s.refreshingGeometry=false;}
        }
    }

    private static RectF visualBounds(Geometry.Placement p){return new RectF(p.x(),p.y(),p.x()+p.width()*p.scale(),p.y()+p.height()*p.scale());}
    /**
     * 多个迷你窗的默认落点都在右上角同一个位置，必须错开。
     *
     * 优先向下堆叠，碰到安全区底部就换到左边一列。由 state("mini")
     * 计算落点时调用（卡片落 mini、手动收迷你都走这里）；
     * 用户自己拖动过之后的窗口不再被自动挪位。
     */
    private Geometry.Placement cascadeMini(Session s,Geometry.Placement base){
        Rect b=s.miniBounds;
        if(base==null||b==null)return base;
        java.util.List<RectF> used=new java.util.ArrayList<>();
        for(Session other:pinned){
            if(other==s||other.placement==null)continue;
            used.add(visualBounds(other.placement));
        }
        if(used.isEmpty())return base;
        float margin=s.placementMargin;
        float w=base.width()*base.scale(),h=base.height()*base.scale();
        float gap=Math.max(margin,8f);
        float left=b.left+margin,top=b.top+margin,right=b.right-margin,bottom=b.bottom-margin;
        float x=base.x(),y=base.y();
        RectF probe=new RectF();
        for(int attempt=0;attempt<32;attempt++){
            probe.set(x,y,x+w,y+h);
            boolean clash=false;
            for(RectF r:used)if(RectF.intersects(probe,r)){clash=true;break;}
            if(!clash)break;
            y+=h+gap;
            if(y+h>bottom){y=top;x-=w+gap;if(x<left)break;}
        }
        if(x==base.x()&&y==base.y())return base;
        Geometry.Placement moved=new Geometry.Placement(base.width(),base.height(),base.scale(),
            Math.max(left,Math.min(x,right-w)),Math.max(top,Math.min(y,bottom-h)));
        log.accept("MINI_CASCADE task="+s.taskId+" x="+Math.round(moved.x())+" y="+Math.round(moved.y()));
        return moved;
    }

    private long exitCover(Session s){
        if(s.cover!=null&&s.cover.exiting())return 0;
        if(s.placement==null||s.prioritySuspended||s.screenSuspended)return 0;
        try{
            if(s.cover!=null&&!s.cover.mask.holding())endCover(s);
            if(s.cover==null)beginCover(s,s.placement,s.placement,false);
            return s.cover==null?0:s.cover.exit();
        }catch(Throwable error){log.accept("COVER_EXIT_SKIPPED "+FrameworkAccess.reason(error));return 0;}
    }
    private void beginCover(Session s,Geometry.Placement from,Geometry.Placement to,boolean fullscreen){
        if(from==null||to==null||s.prioritySuspended)return;
        try{
            TaskCover previous=s.cover;
            boolean sameMode=s.coverFullscreen==fullscreen;
            // 上游语义：画布尺寸变化或模式未切换到目标时，遮罩必须等新帧；
            // 同遮罩改目标时其在途事务提交仍是权威证据，不重置 pending。
            boolean needsFreshDraw=from.width()!=to.width()||from.height()!=to.height()
                ||a.integer(s.task,"getWindowingMode")!=(fullscreen?1:5);
            if(previous!=null&&sameMode&&previous.canRetarget()){
                if(needsFreshDraw){s.coverNeedsFreshDraw=true;s.coverDrawn=false;}
                previous.target(visualBounds(to));return;
            }
            s.coverDrawn=false;s.coverCommitPending=false;s.coverGeneration++;
            s.coverFullscreen=fullscreen;s.coverNeedsFreshDraw=needsFreshDraw;
            float density=a.config(s.task,false).densityDpi/160f;
            float radius=a.integer(s.task,"getWindowingMode")==1?0:density*MotionStyle.radius(from.scale(),s.defaultScale);
            TaskCover cover=new TaskCover(a,context,s.task,s.parent,s.pkg,visualBounds(from),visualBounds(to),radius,fullscreen?0:density*MotionStyle.radius(to.scale(),s.defaultScale),coverReleaseAlpha(s),s.state().entering()&&s.entryFade&&!fullscreen);
            s.cover=cover;prepareCover(s,cover);
            if(previous!=null){
                log.accept("COVER_REPLACED task="+s.taskId+" old="+previous.state());
                previous.ownerAlpha(0);previous.close();previous.mask.continueWith(cover.mask);cover.mask.hide();
            }
            pollCover(s,cover);
            log.accept("COVER_BEGIN task="+s.taskId+" from="+visualBounds(from)+" to="+visualBounds(to)+" fullscreen="+fullscreen);
        }catch(Throwable error){log.accept("COVER_SKIPPED "+FrameworkAccess.reason(error));endCover(s);}
    }
    private void prepareCover(Session s,TaskCover cover)throws Exception{
        cover.beforeReveal(()->{
            renderFrame(s);
            if(s.launchFlow!=null)s.launchFlow.finish();
        });
        cover.entryDecorations(s.state().entering()&&!s.coverFullscreen);
        if(s.startMask!=null&&s.startMask.holding()){
            s.startMask.transfer();s.startMask.continueWith(cover.mask);s.startMask=null;
        }
        // 同一任务只能有一个遮罩 owner：旧会话的遮罩先关闭并把 mask
        // 交接给新遮罩，避免 drawingTransaction 记到过期会话上。
        Session previous=coverTasks.put(s.task,s);
        if(previous!=null&&previous!=s&&previous.cover!=null){
            TaskCover old=previous.cover;previous.cover=null;previous.coverFollowing=false;
            if(old.mask.holding())old.mask.transfer();
            old.mask.continueWith(cover.mask);old.ownerAlpha(0);old.close();cover.mask.hide();
        }
    }
    private boolean coverConfigurationMatches(Session s,Object window)throws Exception{
        return coverConfigurationMatches(s,window,false);
    }
    /**
     * 上游全量校验（NativeComplements WindowEngine.coverConfigurationMatches）：
     * reported 与 live 配置的 rotation 必须等于 display rotation，density、
     * orientation、screenWidthDp/HeightDp、appBounds 必须一致，resolved
     * bounds 必须被逻辑画布包含且与 reported bounds 相等。移植时被阉割成
     * 只剩 mode+bounds 宽高后配置匹配恒真，旧 buffer 也能放行遮罩/READY。
     *
     * @param ignoreRotation 入场特例：已有严格证据的新帧后只放宽 rotation
     *        两项（reported/live），其余全量校验照查。旋转模式与新帧证据
     *        判定不使用放宽版。
     */
    private boolean coverConfigurationMatches(Session s,Object window,boolean ignoreRotation)throws Exception{
        if(((WindowManager.LayoutParams)a.field(window,"mAttrs")).type==WindowManager.LayoutParams.TYPE_APPLICATION_STARTING)return false;
        if(a.integer(s.task,"getWindowingMode")!=(s.coverFullscreen?1:5))return false;
        Configuration reported=(Configuration)a.call(a.field(window,"mLastReportedConfiguration"),"getMergedConfiguration");
        Object wc=a.field(reported,"windowConfiguration"),display=a.call(s.task,"getDisplayContent");
        if(display==null||!ignoreRotation&&a.integer(wc,"getRotation")!=a.integer(display,"getRotation"))return false;
        Rect actual=(Rect)a.call(wc,"getBounds"),expected=s.coverFullscreen?(Rect)a.call(display,"getBounds"):new Rect(0,0,s.placement.width(),s.placement.height());
        if(s.coverFullscreen){
            Configuration live=a.config(window,false);Object current=a.field(live,"windowConfiguration");
            return a.integer(wc,"getWindowingMode")==1&&actual.equals(expected)
                &&actual.equals(a.call(current,"getBounds"))&&a.integer(current,"getWindowingMode")==1
                &&(ignoreRotation||a.integer(current,"getRotation")==a.integer(display,"getRotation"))
                &&reported.densityDpi==live.densityDpi&&reported.orientation==live.orientation
                &&reported.screenWidthDp==live.screenWidthDp&&reported.screenHeightDp==live.screenHeightDp
                &&java.util.Objects.equals(a.call(wc,"getAppBounds"),a.call(current,"getAppBounds"));
        }
        // Non-resizable activities may retain native floating size-compat insets inside the
        // correct task canvas. Match their current resolved window viewport, not task height.
        // Read WM's native cached report, never the outgoing client fullscreen facade.
        Configuration live=a.config(window,false);
        Object current=a.field(live,"windowConfiguration");
        Rect resolved=(Rect)a.call(current,"getBounds");
        return expected.equals(a.call(s.task,"getBounds"))&&!resolved.isEmpty()&&expected.contains(resolved)
            &&a.integer(current,"getWindowingMode")==5
            &&a.integer(wc,"getWindowingMode")==5
            &&(ignoreRotation||a.integer(current,"getRotation")==a.integer(display,"getRotation"))
            &&actual.equals(resolved)&&reported.densityDpi==live.densityDpi
            &&reported.orientation==live.orientation&&reported.screenWidthDp==live.screenWidthDp&&reported.screenHeightDp==live.screenHeightDp
            &&java.util.Objects.equals(a.call(wc,"getAppBounds"),a.call(current,"getAppBounds"));
    }
    /**
     * 上游 drawingTransaction：finishDrawing 之前观察调用方事务并注册
     * committed 回调。事务真正提交且配置全量严格匹配后，才置遮罩新帧
     * （coverNeedsFreshDraw=false/coverDrawn=true）与 kick 新帧证据；
     * finishDrawing 调用本身不算，旧 buffer 的 finishDrawing 同样触发，
     * 上一轮 proceed 后立即置 fresh 正是黑屏假阳性的一环。无遮罩的
     * 迷你旋转同样走 kick 分支注册提交监听。
     */
    void drawingTransaction(Object window,android.view.SurfaceControl.Transaction transaction,int seq){
        if(transaction==null||lock==null||handler==null)return;
        try{synchronized(lock){
            final Object task=a.call(window,"getTask");
            Session found=coverTasks.get(task);
            if(found==null)found=sessionFor(task);
            final Session s=found;
            final boolean coverPath=s!=null&&s.cover!=null;
            final boolean kickPath=s!=null&&(s.entryNeedsFreshDraw||s.rotationKickActive)
                &&!s.entryFreshDraw;
            if(s==null||!coverPath&&!kickPath
                ||a.call(task,"getTopVisibleAppMainWindow")!=window
                ||seq<(Integer)a.field(window,"mSyncSeqId"))return;
            final TaskCover cover=s.cover;
            final int generation=s.coverGeneration,serial=++s.coverDrawSerial;
            final int kickGeneration=s.entryKickGeneration;
            Configuration expected=new Configuration(a.config(window,false));
            if(coverPath){
                s.coverDrawWindow=window;s.coverDrawSeq=seq;
                s.coverCommitPending=true;s.coverNeedsFreshDraw=true;s.coverDrawn=false;
            }
            if(kickPath){
                s.kickCommitWindow=window;s.kickCommitSeq=seq;s.kickCommitPending=true;
            }
            try{
                transaction.addTransactionCommittedListener(command->handler.post(command),()->{
                    try{synchronized(lock){
                        boolean coverCurrent=coverPath&&s.cover==cover
                            &&s.coverGeneration==generation&&s.coverDrawSerial==serial;
                        boolean kickCurrent=kickPath&&s.entryKickGeneration==kickGeneration
                            &&s.coverDrawSerial==serial;
                        if(!coverCurrent&&!kickCurrent)return;
                        if(coverCurrent)s.coverCommitPending=false;
                        if(kickCurrent)s.kickCommitPending=false;
                        if(a.call(task,"getTopVisibleAppMainWindow")!=window
                            ||seq<(Integer)a.field(window,"mSyncSeqId")
                            ||!expected.equals(a.config(window,false))
                            ||!coverConfigurationMatches(s,window))return;
                        if(coverCurrent){s.coverNeedsFreshDraw=false;s.coverDrawn=true;}
                        if(kickCurrent)noteFreshDraw(s,"finishDrawing-commit",seq);
                        Object top=a.call(task,"topRunningActivity"),display=a.call(task,"getDisplayContent");
                        Object focused=display==null?null:a.field(display,"mCurrentFocus");
                        log.accept("COVER_TRANSACTION_COMMITTED task="+s.taskId+" seq="+seq
                            +" cover="+(cover!=null)+" kick="+kickPath
                            +" focused="+(focused==window)
                            +" state="+(top==null?"none":a.call(top,"getState")));
                    }}catch(Exception error){log.accept("COVER_COMMIT_CHECK_FAILED "+FrameworkAccess.reason(error));}
                });
            }catch(RuntimeException|LinkageError failure){
                // 监听不可用时清 pending，drawingFinished 退回上游的
                // 无事务确认语义，不让遮罩/kick 永远等一个不会来的回调。
                if(coverPath)s.coverCommitPending=false;
                if(kickPath)s.kickCommitPending=false;
                log.accept("COVER_COMMIT_LISTENER_UNAVAILABLE "+failure.getClass().getSimpleName());
            }
        }}catch(Exception error){log.accept("COVER_COMMIT_PREPARE_FAILED "+FrameworkAccess.reason(error));}
    }
    void drawingFinished(Object window,int seq){
        if(lock==null)return;
        try{synchronized(lock){
            Object task=a.call(window,"getTask");Session s=coverTasks.get(task);
            // 遮罩已摘但入场/旋转 kick 还在等真实绘制时也要记录这一帧。
            if(s==null)s=sessionFor(task);
            if(s==null||s.cover==null&&!s.entryNeedsFreshDraw&&!s.rotationKickActive)return;
            boolean topMain=a.call(task,"getTopVisibleAppMainWindow")==window;
            int syncSeq=(Integer)a.field(window,"mSyncSeqId");
            // 新帧证据只认严格配置；不再无条件 ignoreRotation。
            boolean config=topMain&&seq>=syncSeq&&coverConfigurationMatches(s,window);
            String prefix=s.rotationKickActive?"ROTATION":"ENTRY";
            if((s.entryNeedsFreshDraw||s.rotationKickActive)&&s.entryDrawSignals<12){
                s.entryDrawSignals++;
                log.accept(prefix+"_DRAW_SIGNAL task="+s.taskId+" seq="+seq+" syncSeq="+syncSeq
                    +" baselineSyncSeq="+s.drawKickBaselineSyncSeq
                    +" topMain="+topMain+" configStrict="+config
                    +" coverCommitPending="+s.coverCommitPending
                    +" kickCommitPending="+s.kickCommitPending
                    +" placement="+(s.placement==null?"null"
                        :s.placement.width()+"x"+s.placement.height()));
            }
            if(!config)return;
            if(s.cover!=null){
                // A newer null-transaction acknowledgement supersedes an older pending draw.
                // A non-null draw registered above has this exact seq/window and must still commit.
                if(s.coverCommitPending&&(s.coverDrawWindow!=window||seq>s.coverDrawSeq)){
                    s.coverDrawSerial++;s.coverCommitPending=false;
                }
                if(!s.coverCommitPending){s.coverNeedsFreshDraw=false;s.coverDrawn=true;}
            }
            if(s.entryNeedsFreshDraw||s.rotationKickActive){
                // 已注册提交监听的同一事务必须等 committed 回调，这里
                // proceed 返回不置 fresh，旧帧不能污染新帧证据。
                if(s.kickCommitPending&&s.kickCommitWindow==window&&seq==s.kickCommitSeq)return;
                if(s.kickCommitPending&&(s.kickCommitWindow!=window||seq>s.kickCommitSeq)){
                    s.coverDrawSerial++;s.kickCommitPending=false;
                }
                if(!s.kickCommitPending)noteFreshDraw(s,"finishDrawing",seq);
            }
        }}catch(Throwable error){log.accept("COVER_DRAW_CHECK_FAILED "+FrameworkAccess.reason(error));}
    }
    /** 上游 coverDrawReady：事务未提交或仍需新帧时遮罩不放行。 */
    private boolean coverDrawReady(Session s,Object window)throws Exception{
        if(window==null||!a.bool(window,"isDrawn")||!coverConfigurationMatches(s,window)||s.coverCommitPending)return false;
        if(s.coverNeedsFreshDraw&&!s.coverFullscreen&&!s.state().entering()&&!s.state().transitioning()&&!s.rotation.active()
            &&a.bool(window,"isDisplayed")&&a.bool(window,"isVisible")&&!a.presentationLeashed(s.task)){
            // The main window can finish drawing while WM still reports the starting window.
            // Accept the current native buffer once WM exposes it at the exact target size.
            s.coverNeedsFreshDraw=false;
        }
        if(!s.coverNeedsFreshDraw)s.coverDrawn=true;
        return s.coverDrawn&&!s.coverNeedsFreshDraw;
    }
    private void pollCover(Session s,TaskCover cover){
        frames.postFrameCallback(new Choreographer.FrameCallback(){
            long previous=-1,maxGap,maxWork,firstFrameAt=-1;int callbacks;
            public void doFrame(long frameTime){
                long started=SystemClock.elapsedRealtimeNanos();
                synchronized(lock){
                    if(s.cover!=cover)return;
                    try{
                        cover.ownerAlpha(coverReleaseAlpha(s));
                        boolean attached=a.bool(s.task,"isAttached");
                        if(!attached||s.state().parked()&&!cover.exiting()||s.state().restoring()&&!s.restoreForeground){endCover(s);return;}
                        Object main=a.call(s.task,"getTopVisibleAppMainWindow");
                        // 上游 coverDrawReady：isDrawn + 配置全量严格匹配 +
                        // 事务已提交 + 不再需要新帧，才算遮罩可放行。
                        // Bug3 入场门：最近任务接管的 isDrawn 是残留值，
                        // entryNeedsFreshDraw 时还必须有接管后的真实新帧
                        // 证据（entryFreshDraw），否则遮罩放行后是黑窗。
                        boolean drawn=coverDrawReady(s,main)
                            &&(!s.entryNeedsFreshDraw||s.entryFreshDraw);
                        boolean ready=drawn&&a.bool(main,"isVisible")&&!a.presentationLeashed(s.task);
                        if(s.coverFullscreen){
                            Object display=a.call(s.task,"getDisplayContent");if(display!=null)cover.target(new RectF((Rect)a.call(display,"getBounds")));
                        }else ready&=!s.state().entering()&&!s.state().transitioning()&&!s.rotation.active();
                        updatePriorityState(s);
                        if(s.cover!=cover)return;
                        boolean visible=!s.prioritySuspended&&context.getSystemService(PowerManager.class).isInteractive()&&!context.getSystemService(KeyguardManager.class).isKeyguardLocked();
                        long frameClock=SystemClock.elapsedRealtime()-Math.max(0,System.nanoTime()-frameTime)/1_000_000L;
                        if(s.launchFlow!=null&&s.launchFlow.active()&&!cover.exiting()){
                            s.launchFlow.visibility(visible,frameClock);
                            if(visible){
                                if(s.launchFlow.timedOut(frameClock)&&!ready)throw new IllegalStateException("launch chain frame timeout drawn="+drawn
                                    +" pending="+s.coverCommitPending+" fresh="+s.coverNeedsFreshDraw+" acknowledged="+s.coverDrawn
                                    +" entryNeedsFresh="+s.entryNeedsFreshDraw+" entryFresh="+s.entryFreshDraw
                                    +" entering="+s.state().entering()+" transition="+s.state().transitioning()+" leashed="+a.presentationLeashed(s.task));
                                ready=s.launchFlow.ready(ready,frameClock);
                            }else ready=false;
                        }
                        if(firstFrameAt<0)firstFrameAt=frameClock;
                        if(visible&&!ready&&frameClock-firstFrameAt>COVER_POLL_MAX_MS){
                            // 看门狗：可见却迟迟不就绪，摘遮罩放行，
                            // 不能让帧回调无限 repost 把任务盖住。
                            log.accept("COVER_POLL_TIMEOUT task="+s.taskId+" state="+cover.state()
                                +" drawn="+drawn+" pending="+s.coverCommitPending
                                +" coverNeedsFresh="+s.coverNeedsFreshDraw+" coverDrawn="+s.coverDrawn
                                +" entryNeedsFresh="+s.entryNeedsFreshDraw+" entryFresh="+s.entryFreshDraw);
                            endCover(s);return;
                        }
                        boolean continuing=cover.step(ready,visible,frameClock);
                        if(s.priorityHideTask){a.opacity(s.task,0);surfaceVisible(s,false);}
                        callbacks++;maxWork=Math.max(maxWork,SystemClock.elapsedRealtimeNanos()-started);
                        if(previous>=0)maxGap=Math.max(maxGap,frameTime-previous);previous=frameTime;
                        if(!continuing){
                            log.accept("COVER_END task="+s.taskId+" callbacks="+callbacks+" maxGapMs="+(maxGap/1_000_000f)
                                +" maxWorkMs="+(maxWork/1_000_000f)+" state="+cover.state());
                            if(cover.exiting())s.barAlpha=0;s.cover=null;coverTasks.remove(s.task);
                            s.coverFollowing=false;
                            if(visible(s)&&!s.state().restoring()){renderFrame(s);completeEntryInput(s);}return;
                        }
                        frames.postFrameCallback(this);
                    }catch(Throwable error){
                        log.accept("COVER_RELEASED task="+s.taskId+" "+FrameworkAccess.reason(error)+" state="+cover.state());
                        s.opacity=0;endCover(s);handler.post(()->{if(sessions.contains(s)&&!s.state().restoring())recover("遮罩目标未就绪");});
                    }
                }
            }
        });
    }
    private float coverReleaseAlpha(Session s){return WindowPresentation.coverReleaseAlpha(presentationState(s));}
    private void endCover(Session s){
        TaskCover cover=s.cover;s.cover=null;s.coverFollowing=false;coverTasks.remove(s.task);
        if(cover!=null){
            cover.ownerAlpha(coverReleaseAlpha(s));cover.close();
            // Releasing the cover mask restores its surface alpha. Reapply the
            // live owner immediately so parked/background tasks stay hidden.
            try{
                if(s.state().restoring()&&!s.restoreForeground)a.opacity(s.task,0);
                else if(sessions.contains(s)&&!s.state().restoring()){renderFrame(s);completeEntryInput(s);}
            }catch(Throwable error){log.accept("COVER_OWNER_REAPPLY_FAILED "+FrameworkAccess.reason(error));}
        }
    }

    private boolean matches(Object task,WindowHistory.Entry e) throws Exception {
        if(task==null||e==null||(Integer)a.field(task,"mTaskId")!=e.taskId()||(Integer)a.field(task,"mUserId")!=e.userId())return false;
        ComponentName c=(ComponentName)a.field(task,"realActivity");Intent intent=(Intent)a.call(task,"getBaseIntent");
        return c!=null&&e.component().equals(c.flattenToString())&&intent!=null&&java.util.Objects.equals(e.baseId(),intent.getIdentifier());
    }
    private void loadHistory(){
        if(!historyFile.getBaseFile().exists())return;
        try{byte[] bytes=historyFile.readFully();if(bytes.length>262144)throw new IOException("history size");
            JSONObject doc=new JSONObject(new String(bytes,StandardCharsets.UTF_8));hideRecents=doc.optBoolean("enabled",false);
            JSONArray entries=doc.getJSONArray("tasks");if(entries.length()>1024)throw new IOException("history count");
            for(int n=0;n<entries.length();n++){JSONObject o=entries.getJSONObject(n);
                if(o.getInt("id")<0||o.getInt("user")!=0||!Wire.allowedPackage(o.getString("pkg")))continue;
                history.windowed(new WindowHistory.Entry(o.getInt("id"),o.getInt("user"),o.getString("pkg"),o.getString("component"),o.isNull("base")?null:o.getString("base")));
            }
        }catch(Exception e){log.accept("HISTORY_LOAD_FAILED "+FrameworkAccess.reason(e));}
    }
    private void saveHistory(){
        FileOutputStream stream=null;
        try{JSONArray entries=new JSONArray();for(WindowHistory.Entry e:history.entries())entries.put(new JSONObject()
                .put("id",e.taskId()).put("user",e.userId()).put("pkg",e.pkg()).put("component",e.component()).put("base",e.baseId()==null?JSONObject.NULL:e.baseId()));
            byte[] bytes=new JSONObject().put("version",1).put("enabled",hideRecents).put("tasks",entries).toString().getBytes(StandardCharsets.UTF_8);
            stream=historyFile.startWrite();stream.write(bytes);historyFile.finishWrite(stream);
        }catch(Exception e){if(stream!=null)historyFile.failWrite(stream);log.accept("HISTORY_SAVE_FAILED "+FrameworkAccess.reason(e));}
    }
    private void historyTick(){
        try{synchronized(lock){
            if(recovering&&recoveryRetryState.needsReadinessCheck()&&pendingRecovery!=null&&recoveryStateReady(pendingRecovery)){
                if(recoveryRetryState.becameReady())recover("系统就绪后恢复");
            }
        }}catch(Exception error){log.accept("RECOVERY_READINESS_FAILED "+FrameworkAccess.reason(error));}
        boolean changed=false;
        for(WindowHistory.Entry e:history.entries())try{synchronized(lock){
            Object task=find(e.taskId());
            if(task==null){Object recent=a.lookup.invoke(root,e.taskId(),1);if(recent==null){history.removed(e.taskId());changed=true;}continue;}
            if(!matches(task,e)){history.removed(e.taskId());changed=true;continue;}
            boolean ours=owns(task);
            Object win=a.call(task,"getTopVisibleAppMainWindow");
            boolean focused=a.focused.invoke(root)==task;
            int mode=a.integer(task,"getWindowingMode");
            boolean animating=a.animating(task);
            boolean drawn=win!=null&&a.bool(win,"isDrawn");
            boolean ready=!ours&&focused&&mode==1&&a.bool(task,"isVisibleRequested")&&!animating
                &&drawn&&a.bool(win,"isVisible");
            boolean backgroundReady=false;
            if(win!=null&&(ready||!ours&&mode==1&&!animating&&drawn)){
                Configuration reported=(Configuration)a.call(a.field(win,"mLastReportedConfiguration"),"getMergedConfiguration");
                Rect expected=(Rect)a.call(task,"getBounds");Rect actual=(Rect)a.call(a.field(reported,"windowConfiguration"),"getBounds");
                Rect frame=(Rect)a.call(win,"getFrame");
                // Letterboxed fullscreen apps may have a smaller app frame. Require the
                // client to report fullscreen mode and its frame to fit the actual task.
                Object reportedWindow=a.field(reported,"windowConfiguration");
                boolean reportedFullscreen=a.integer(reportedWindow,"getWindowingMode")==1;
                if(ready)ready=reportedFullscreen&&!frame.isEmpty()
                    &&expected.contains(frame)&&!actual.isEmpty();
                // 后台关闭（贴边拖到底部）的任务不会聚焦，原来的前台刷新永远等不到；
                // 客户端已按恢复后的全屏 bounds 重报且已绘制时，允许后台刷新一次，
                // 否则卡片一直用进入小窗前的旧快照。严格等宽高挡住小窗逻辑画布，
                // 横竖屏只是宽高互换，判定不变。不释放历史条目：等前台全屏再刷新一次并释放
                // （hideRecent 已改可见性驱动，不再靠历史条目隐藏卡片）。
                else backgroundReady=reportedFullscreen&&SnapshotPolicy.backgroundRefreshReady(
                    new SnapshotPolicy.Refresh(ours,mode,animating,drawn,
                        expected.width(),expected.height(),actual.width(),actual.height(),
                        frame.width(),frame.height()));
            }
            if(!history.observeFullscreen(e.taskId(),ready||backgroundReady,SystemClock.elapsedRealtime()))continue;
            if(!ready){
                if(history.claimBackgroundSnapshotRefresh(e.taskId())){
                    try{a.call(a.field(wms,"mTaskSnapshotController"),"recordSnapshot",new Class<?>[]{a.task},task);
                        log.accept("SNAPSHOT_BACKGROUND_REFRESHED task="+e.taskId());}
                    catch(Exception ex){history.releaseBackgroundSnapshotRefresh(e.taskId());
                        log.accept("SNAPSHOT_REFRESH_FAILED task="+e.taskId()+" "+FrameworkAccess.reason(ex));}
                }
                continue;
            }
            try{a.call(a.field(wms,"mTaskSnapshotController"),"recordSnapshot",new Class<?>[]{a.task},task);}
            catch(Exception ex){log.accept("SNAPSHOT_REFRESH_FAILED task="+e.taskId()+" "+FrameworkAccess.reason(ex));}
            if(history.fullscreenReady(e.taskId(),false,true,true,true,false)){
                history.clearFullscreen(e.taskId());changed=true;log.accept("HISTORY_FULLSCREEN_READY task="+e.taskId());
            }
        }}catch(Exception ex){log.accept("HISTORY_CHECK_FAILED task="+e.taskId()+" "+FrameworkAccess.reason(ex));}
        if(changed){saveHistory();notifyRecents();}
        // 常驻轮询间隔界限：有历史条目/恢复中时 400ms（下限，保证
        // 全屏就绪与恢复就绪的检测延迟）；完全空闲时放宽到 2000ms
        // （上限），避免空转唤醒。合并进 tick(s) 风险高（生命周期不同），
        // 只做间隔分档，不合并。
        boolean busy=recovering||!history.entries().isEmpty();
        handler.postDelayed(this::historyTick,busy?400:2000);
    }
    private void notifyRecents(){
        try{synchronized(lock){a.call(a.field(atm,"mTaskChangeNotificationController"),"notifyTaskStackChanged");}}
        catch(Throwable e){log.accept("RECENTS_REFRESH_FAILED "+FrameworkAccess.reason(e));}
    }
    /**
     * 原生快照捕获守卫（recordSnapshot/createSnapshot Hook 调用）。
     * 会话存续期间任务几何是逻辑画布 + mini scale/crop（贴边时还在屏幕外），
     * 捕获到的快照在任务恢复全屏后会让多任务卡片只显示上半部分。后台关闭
     * 时 moveTaskToBack 先于 bounds 恢复触发捕获，此时 owns() 因 restoring
     * 返回 false，必须按会话是否存在判断。sessions 是不可变快照列表，
     * 这里不取 lock，避免在 WM 锁内重入。
     */
    boolean suppressSnapshotCapture(Object task){
        Session s=sessionFor(task);
        if(!SnapshotPolicy.suppressCapture(s!=null))return false;
        log.accept("SNAPSHOT_CAPTURE_SUPPRESSED task="+s.taskId+" frame="+s.state().frame()
            +" restoring="+s.state().restoring()+" edgeHidden="+s.edgeHidden);
        return true;
    }
    /**
     * 「小窗任务不进最近任务」判定（recentVisible Hook 调用，WM 锁路径）。
     * 可见性驱动：仅当任务有存活会话且窗口当前可见（占可见槽位、非贴边
     * 隐藏、非 closing/restoring、非停放）时隐藏卡片；贴边、滑底关闭、
     * 会话结束即恢复显示，各转换点负责 notifyRecents 刷新列表。
     * 不再靠 history 条目隐藏到下一次前台全屏——history 只留给快照刷新轮询。
     * 这里不取 lock、不做反射：sessions/pinned 是不可变快照列表，
     * active/hideRecents/state/edgeHidden 都是 volatile，避免 WM 锁内重入/死锁
     * （与 suppressSnapshotCapture 同一约束）。
     */
    boolean hideRecent(Object task){
        Session s=sessionFor(task);
        return RecentsPolicy.hide(new RecentsPolicy.Facts(hideRecents,s!=null,visible(s),
            s!=null&&s.edgeHidden,s!=null&&s.state().restoring(),
            s!=null&&s.state().closing(),s!=null&&s.state().parked()));
    }
    boolean preserveImmersive(Object policy,Object focused){
        Session s=active;if(s==null||s.state().restoring()||focused==null)return false;
        try{
            Object display=a.field(policy,"mDisplayContent");
            if(display!=a.call(s.task,"getDisplayContent"))return false;
            Object dp=a.call(display,"getDisplayPolicy");
            Object background=a.field(dp,"mTopFullscreenOpaqueWindowState");
            if(background==null||a.call(background,"getTask")==s.task)return false;
            android.view.WindowManager.LayoutParams attrs=(android.view.WindowManager.LayoutParams)a.field(focused,"mAttrs");
            boolean screenshot="com.android.systemui".equals(attrs.packageName)&&attrs.getTitle()!=null&&attrs.getTitle().toString().contains("Screenshot");
            if(focused!=background&&!owns(a.call(focused,"getTask"))&&!screenshot)return false;
            // Respect all other native multi-window demands; suppress only our freeform force.
            for(Object child:(java.util.List<?>)a.field(s.parent,"mChildren")){
                if(owns(child)||!a.task.isInstance(child)||!a.bool(child,"isVisible"))continue;
                int mode=a.integer(child,"getWindowingMode");if(mode!=1&&mode!=2)return false;
            }
            return true;
        }catch(Exception e){return false;}
    }
    boolean owns(Object task) { Session s=sessionFor(task);return s!=null&&!s.state().restoring(); }
    /** No floating session: session-scoped hooks keep the native result without any reflection. */
    boolean idle(){return sessions.isEmpty();}
    /** Cheap gate before the resize hooks resolve a task: only a preflight candidate or a session can change the result. */
    boolean mayAllowResize(){return !sessions.isEmpty()||resizeCandidate.get()!=null;}
    boolean allowResize(Object task){return task!=null&&(task==resizeCandidate.get()||owns(task));}
    private void focusExpanded(Session s)throws Exception {
        if(active!=s||s.state().restoring()||s.state().closing()||s.prioritySuspended||updatePriorityState(s)
            ||SystemClock.uptimeMillis()<s.priorityFocusUntil||context.getSystemService(KeyguardManager.class).isKeyguardLocked())return;
        Object top=a.call(s.task,"topRunningActivity");if(top==null)return;
        // Same native focus path used by setFocusedTask, without requesting an
        // extra TO_FRONT transition for an already always-on-top freeform task.
        a.call(top,"moveFocusableActivityToTop",new Class<?>[]{String.class},"NativeComplements-expand");
        Object display=a.call(s.task,"getDisplayContent");
        a.call(display,"setFocusedApp",new Class<?>[]{a.activity},top);
        a.call(wms,"updateFocusedWindowLocked",new Class<?>[]{int.class,boolean.class},0,true);
        log.accept("MINI_EXPAND_FOCUS task="+s.taskId+" window="+a.field(display,"mCurrentFocus"));
    }
    private void repairNormalFocus(Session s){
        try{synchronized(lock){
            if(active!=s||!"normal".equals(s.state().frame())||!s.presented||s.state().restoring()||s.state().closing()||s.state().parked()
                ||s.prioritySuspended||s.screenSuspended||s.state().transitioning()||s.state().fullTransition()||s.cover!=null||s.rotation.active()
                ||!s.lease.isBinderAlive()||a.animating(s.task)
                ||screenBlocked())return;
            Object display=a.call(s.task,"getDisplayContent"),focus=display==null?null:a.field(display,"mCurrentFocus");
            if(focus==null)return;
            Object background=a.call(focus,"getTask");if(background==null||background==s.task)return;
            android.view.WindowManager.LayoutParams attrs=(android.view.WindowManager.LayoutParams)a.field(focus,"mAttrs");
            if(!WindowPolicy.mayRestoreNormalFocus(attrs.type,(attrs.flags&android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND)!=0,
                a.integer(background,"getWindowingMode"))||a.animating(background))return;
            focusExpanded(s);renderFrame(s);frameReport("NORMAL_FOCUS_REPAIRED");
            log.accept("NORMAL_FOCUS_REPAIRED task="+s.taskId+" backgroundTask="+a.field(background,"mTaskId"));
        }}catch(Exception|LinkageError error){log.accept("NORMAL_FOCUS_REPAIR_UNAVAILABLE "+FrameworkAccess.reason(error));}
    }
    boolean keepVisibleResumed(Object fragment,Object resuming){
        if(sessions.isEmpty())return false;
        Session s;
        try{s=sessionFor(a.call(fragment,"getTask"));}catch(Exception e){return false;}
        if(s==null||!WindowLifecycle.resumeCandidate(new WindowLifecycle.Resume(visible(s),s.state().restoring(),s.state().closing(),s.state().fullTransition(),s.state().parked(),s.prioritySuspended))||s.screenSuspended&&!continueHidden(s)||lock==null
            ||!("mini".equals(s.state().frame())||"normal".equals(s.state().frame())))return false;
        try{synchronized(lock){
            if(!visible(s)||a.call(fragment,"getTask")!=s.task||!s.lease.isBinderAlive()
                ||context.getSystemService(KeyguardManager.class).isKeyguardLocked()&&!continueHidden(s)
                ||a.bool(fragment,"shouldSleepOrShutDownActivities"))return false;
            Object top=a.call(fragment,"topRunningActivity");
            // Only retain a live visible top Activity. Native pause still owns
            // sleep, shutdown, occlusion, same-task page changes and teardown.
            boolean present=top!=null,finishing=present&&(Boolean)a.field(top,"finishing");
            boolean shown=present&&!finishing&&a.bool(top,"isVisibleRequested"),attached=shown&&a.bool(top,"attachedToProcess");
            int visibility=attached?(Integer)a.call(fragment,"getVisibility",new Class<?>[]{a.activity},resuming):-1;
            return WindowLifecycle.retainTop(new WindowLifecycle.Top(present,finishing,shown,attached,visibility));
        }}catch(Exception e){return false;}
    }
    boolean retainMiniActivity(Object activity,Object resuming){
        if(sessions.isEmpty())return false;
        try{
            Session s=sessionFor(a.call(activity,"getTask"));
            if(!visible(s)||!"mini".equals(s.state().frame()))return false;
            Object fragment=a.call(activity,"getTaskFragment");
            return keepVisibleResumed(fragment,resuming)&&visible(s)
                &&a.call(fragment,"topRunningActivity")==activity;
        }catch(Exception e){return false;}
    }
    boolean shouldResumeMiniActivity(Object activity,Object resuming){
        if(!retainMiniActivity(activity,resuming))return false;
        try{
            // These are the remaining native shouldBeResumed checks. Do not
            // bypass pause completion, same-Activity guards or process compat.
            return (Boolean)a.call(activity,"shouldMakeActive",new Class<?>[]{a.activity},resuming)
                &&a.bool(activity,"canResumeByCompat");
        }catch(Exception e){return false;}
    }
    // Native Task resume is gated on focusability, also used to choose Home and
    // recents' running task. Keep that gate intact. A visible mini can use the
    // same native fragment lifecycle path without becoming the focused task.
    private void resumeMini(Session s){resumeMini(s,false);}
    /**
     * @param entry 入场绘制 kick 专用：入场期 transitioning 恒真，常规门会把
     *        恢复挡到遮罩结束之后，而遮罩又在等 activity 绘制——互相等待正是
     *        Bug3 黑窗的一环。入场期仍走同一套 shouldResumeMiniActivity 校验，
     *        只放宽 transitioning 这一项。
     */
    private void resumeMini(Session s,boolean entry){
        if(s==null||!WindowLifecycle.resumeMini(visibleResumeReady,visible(s),s.state().frame(),
            !entry&&s.state().transitioning(),s.backRequested))return;
        try{
            Object top=a.call(s.task,"topRunningActivity");if(top==null)return;
            String state=String.valueOf(a.call(top,"getState"));
            if(!WindowLifecycle.resumableState(state))return;
            Object fragment=a.call(top,"getTaskFragment");
            if(!shouldResumeMiniActivity(top,null))return;
            a.call(fragment,"resumeTopActivity",new Class<?>[]{a.activity,ActivityOptions.class,boolean.class},null,null,false);
        }catch(Exception e){
            // This optional continuation must not trigger fullscreen recovery.
            visibleResumeReady=false;log.accept("MINI_RESUME_UNAVAILABLE "+FrameworkAccess.reason(e));
        }finally{yieldMiniFocus(s);}
    }
    /**
     * 上游 yieldMiniFocus：迷你窗非焦点恢复后，把 display 的 mFocusedApp
     * 让给下一个可聚焦任务。移植时被删后只剩 settleAsMini 的
     * setFocusable(false)，mini 长期挂着 focusedApp，原生焦点/恢复路径
     * 被它占住（旋转后暂停黑屏的一环）。目标任务经原生
     * getTaskDisplayArea/getNextFocusableRootTask 选取并全量校验
     * （可聚焦、可见请求、同 display、同 user、top activity 存活）。
     */
    private void yieldMiniFocus(Session s){
        try{synchronized(lock){
            if(!visible(s)||!sessions.contains(s)||!"mini".equals(s.state().frame())
                ||s.state().restoring()||s.state().transitioning()||s.state().closing()
                ||s.state().parked()||s.state().fullTransition()
                ||s.screenSuspended||s.prioritySuspended
                ||s.lease==null||!s.lease.isBinderAlive()||screenBlocked()
                ||a.bool(s.task,"isFocusable"))return;
            Object display=a.call(s.task,"getDisplayContent"),focusedApp=a.field(display,"mFocusedApp");
            if(focusedApp==null||a.call(focusedApp,"getTask")!=s.task)return;
            Object target=a.focused.invoke(root);
            // A stale preferred/focused task can still be this now non-focusable mini.
            // Ask its native display area for the next visible focusable root, including Home.
            if(target==null||target==s.task){
                Object area=a.call(s.task,"getTaskDisplayArea");
                if(area==null)return;
                target=a.call(area,"getNextFocusableRootTask",new Class<?>[]{a.task,boolean.class},s.task,true);
            }
            if(target==null||target==s.task||!a.bool(target,"isFocusable")||!a.bool(target,"isVisibleRequested")
                ||a.call(target,"getDisplayContent")!=display||(Integer)a.field(target,"mUserId")!=s.userId)return;
            Object top=a.call(target,"topRunningActivity");
            if(top==null||(Boolean)a.field(top,"finishing")||!a.bool(top,"isVisibleRequested")
                ||!a.bool(top,"attachedToProcess"))return;
            Object leaf=a.call(top,"getTask");
            if(leaf==null||leaf==s.task||(Integer)a.field(leaf,"mUserId")!=s.userId
                ||a.call(leaf,"getDisplayContent")!=display||!a.bool(leaf,"isFocusable"))return;
            // Window focus alone does not update InputDispatcher's focused application.
            a.call(display,"setFocusedApp",new Class<?>[]{a.activity},top);
            a.call(wms,"updateFocusedWindowLocked",new Class<?>[]{int.class,boolean.class},0,true);
            log.accept("MINI_FOCUS_YIELDED task="+s.taskId+" target="+a.field(target,"mTaskId"));
        }}catch(Exception|LinkageError error){log.accept("MINI_FOCUS_YIELD_UNAVAILABLE "+FrameworkAccess.reason(error));}
    }
    boolean ownsActivityToken(IBinder token)throws Exception{
        // A provisional share launch owns its request before any session exists.
        if(lock==null||sessions.isEmpty()&&shareLaunch.get()==null)return false;
        synchronized(lock){Object record=a.method(a.activity,"forTokenLocked",IBinder.class).invoke(null,token);
            ShareLaunch provisional=shareLaunch.get();
            return record!=null&&(owns(a.call(record,"getTask"))||provisional!=null&&!provisional.nativeFullscreen&&provisional.request==record);}
    }
    int clientMode(Object client,boolean activityToken)throws Exception{
        synchronized(lock){
            if(activityToken){
                Object record=a.method(a.activity,"forTokenLocked",IBinder.class).invoke(null,(IBinder)client);
                return record==null?1:WindowPolicy.clientMode((String)a.field(record,"packageName"));
            }
            if(client instanceof IInterface)return clientMode(clientOwner(client));
            return 1;
        }
    }
    int activityClientMode(Object record)throws Exception{return WindowPolicy.clientMode((String)a.field(record,"packageName"));}
    /** The live session whose task holds this client window, from one traversal that stops matching
     * once found; null when no session owns it. Hooks that map one outgoing object call this once. */
    Object clientOwner(Object client)throws Exception{
        if(sessions.isEmpty()||lock==null||!(client instanceof IInterface))return null;
        IBinder token=((IInterface)client).asBinder();Session[] found={null};
        synchronized(lock){for(Session s:sessions){
            if(s.state().restoring()||found[0]!=null)continue;
            a.call(s.task,"forAllWindows",new Class<?>[]{Consumer.class,boolean.class},(Consumer<Object>)window->{
                if(found[0]!=null)return;
                try{if(((IInterface)a.field(window,"mClient")).asBinder().equals(token))found[0]=s;}
                catch(Exception e){throw new IllegalStateException(e);}
            },false);
        }}
        return found[0];
    }
    int clientMode(Object owner){return WindowPolicy.clientMode(owner instanceof Session s?s.pkg:null);}
    Object clientInsets(Object client,Object original)throws Exception{
        if(original==null||!(client instanceof IInterface))return original;
        return ownerInsets(clientOwner(client),original);
    }
    /** Map outgoing InsetsState for an already resolved owner (see clientOwner). */
    Object ownerInsets(Object owner,Object original)throws Exception{
        if(original==null||!(owner instanceof Session s))return original;
        synchronized(lock){
            if(s.state().restoring()||s.placement==null)return original;
            Class<?> type=original.getClass();Object copy=type.getDeclaredConstructor(type,boolean.class).newInstance(original,true);
            Geometry.Placement p="normal".equals(s.state().frame())?normalForIme(s):s.placement;
            // The client is a local fullscreen viewport, not the physical display.
            a.call(copy,"setDisplayFrame",new Class<?>[]{Rect.class},new Rect(0,0,p.width(),p.height()));
            a.call(copy,"setDisplayCutout",new Class<?>[]{android.view.DisplayCutout.class},a.field(android.view.DisplayCutout.class,"NO_CUTOUT").get(null));
            int localBars=android.view.WindowInsets.Type.systemBars()|android.view.WindowInsets.Type.displayCutout();
            int count=a.integer(copy,"sourceSize");
            for(int n=0;n<count;n++){
                Object source=a.call(copy,"sourceAt",new Class<?>[]{int.class},n);
                int sourceType=a.integer(source,"getType");
                if((sourceType&localBars)!=0){
                    a.call(source,"setVisible",new Class<?>[]{boolean.class},false);
                    a.call(source,"setFrame",new Class<?>[]{Rect.class},new Rect());
                    a.call(source,"setVisibleFrame",new Class<?>[]{Rect.class},(Object)null);
                    continue;
                }
                if(sourceType!=android.view.WindowInsets.Type.ime())continue;
                Rect frame=(Rect)a.call(source,"getFrame");
                a.call(source,"setFrame",new Class<?>[]{Rect.class},logicalInsets(frame,p));
                Rect visible=(Rect)a.call(source,"getVisibleFrame");
                if(visible!=null)a.call(source,"setVisibleFrame",new Class<?>[]{Rect.class},logicalInsets(visible,p));
            }
            return copy;
        }
    }
    private static Rect logicalInsets(Rect r,Geometry.Placement p){
        return new Rect(Math.round((r.left-p.x())/p.scale()),Math.round((r.top-p.y())/p.scale()),
            Math.round((r.right-p.x())/p.scale()),Math.round((r.bottom-p.y())/p.scale()));
    }
    // Both WindowState and ActivityRecord input sinks obey the same task state.
    boolean blockContentTouch(Object container){
        if(sessions.isEmpty())return false;
        try{Session s=sessionFor(a.call(container,"getTask"));
            WindowLifecycle.Input input=WindowLifecycle.input(s!=null,s==null?0:priorityState(s));
            if(input!=WindowLifecycle.Input.STATE)return input==WindowLifecycle.Input.BLOCK;
            return WindowLifecycle.blocksContent(new WindowLifecycle.Content(s.state().parked(),s.state().restoring(),s.prioritySuspended,s.screenSuspended,
                s.rotation.active(),s.state().closing(),s.state().frame(),s.startMask!=null&&s.startMask.holding()));
        }catch(Exception e){return false;}
    }
    /* SystemUI's outside-dismiss overlays arrive asynchronously (frame IPC, addView, first draw)
     * and are GONE during non-entry transitions. Until they cover the screen again, tasks behind a
     * normal window would take the touch. Gate those background tasks here, in the same input
     * update that presents the window, for the entry/transition plus a short grace period. */
    private static final long TOUCH_GUARD_GRACE_MS=250,TOUCH_GUARD_MAX_MS=3000;
    private volatile boolean touchGuarded;
    private volatile Session touchGuardOwner;
    private volatile long touchGuardSince,touchGuardUntil;
    private static boolean normalShown(Session s){
        return s!=null&&!s.state().restoring()&&!s.state().closing()&&!s.state().fullTransition()&&!s.state().parked()&&!s.screenSuspended&&!s.prioritySuspended&&"normal".equals(s.state().frame());
    }
    private static boolean entryGuard(Session s){
        return normalShown(s)&&(s.state().entering()||s.state().transitioning()||s.cover!=null&&!s.coverFullscreen);
    }
    /** Called with every frame sent to SystemUI: start the cap timer, or the grace period once the guard ends. */
    private void trackTouchGuard(){
        if(handler==null)return;
        Session owner=active;
        boolean guarded=entryGuard(owner);long now=SystemClock.uptimeMillis();
        if(WindowPolicy.startsTouchGuard(owner==touchGuardOwner,guarded,touchGuarded)){
            touchGuardSince=now;touchGuardUntil=0;
            handler.postDelayed(this::refreshTouchGuard,TOUCH_GUARD_MAX_MS+16);
        }else if(!guarded&&touchGuarded){
            touchGuardUntil=now+TOUCH_GUARD_GRACE_MS;handler.postDelayed(this::refreshTouchGuard,TOUCH_GUARD_GRACE_MS+16);
        }
        touchGuardOwner=normalShown(owner)?owner:null;
        touchGuarded=guarded;
    }
    /** Re-run native input-window population so an expired guard releases the background. */
    private void refreshTouchGuard(){
        if(lock==null)return;
        try{synchronized(lock){a.call(wms,"requestTraversal");}}
        catch(Exception error){log.accept("TOUCH_GUARD_REFRESH_FAILED "+FrameworkAccess.reason(error));}
    }
    /** WindowState.canReceiveTouchInput: false for other tasks on the display while a normal window enters. */
    boolean blockBackgroundTouch(Object window){
        Session s=active;
        if(!normalShown(s))return false;
        long now=SystemClock.uptimeMillis();
        // Before the first frame of this guard reports, the guard has just started.
        boolean reported=touchGuardOwner==s;
        if(!WindowPolicy.backgroundTouchGuard(true,entryGuard(s),reported&&touchGuarded,touchGuardSince,
            reported?touchGuardUntil:0,now,TOUCH_GUARD_MAX_MS))return false;
        try{
            if(priorityState(s)!=0)return false;
            Object task=a.call(window,"getTask");
            return task!=null&&task!=s.task&&sessionFor(task)==null
                &&a.call(task,"getDisplayContent")==a.call(s.task,"getDisplayContent");
        }catch(Exception e){return false;}
    }
    private boolean suppressTransition(Session s){
        return s.state().restoring()?!s.restoreForeground||s.state().fullTransition():!s.state().fullTransition()||s.state().closing();
    }
    // Before native display collection: hide before it can capture/reparent the old geometry.
    void displayTransitionCollecting(Object transition,Object container){
        if(lock==null||handler==null||!a.dc.isInstance(container))return;
        try{synchronized(lock){
            for(Session s:sessions){
            if(!visible(s)||s.state().restoring()||s.state().parked()||s.state().closing()||s.state().fullTransition()
                ||a.call(s.task,"getDisplayContent")!=container)continue;
            if(!(Boolean)a.call(transition,"isCollecting")||!s.rotationTransitions.add(transition))continue;
            beginRotation(s);
            try{a.call(transition,"addTransitionEndedListener",new Class<?>[]{Runnable.class},(Runnable)()->handler.post(()->{
                synchronized(lock){s.rotationTransitions.remove(transition);queueRotationProbe(s,0);}
            }));}catch(Exception e){s.rotationTransitions.remove(transition);log.accept("ROTATION_END_LISTENER_UNAVAILABLE "+FrameworkAccess.reason(e));}
            }
        }}catch(Throwable e){log.accept("ROTATION_HIDE_FAILED "+FrameworkAccess.reason(e));}
    }
    // Also covers display reconfiguration outside a Shell transition. Signature is optional/preflighted.
    void displayConfigurationChanging(Object display,Configuration next){
        if(lock==null||handler==null||next==null)return;
        try{synchronized(lock){
            for(Session s:sessions){
            if(!visible(s)||s.state().restoring()||s.state().parked()||s.state().closing()||s.state().fullTransition()
                ||a.call(s.task,"getDisplayContent")!=display)continue;
            Object old=a.windowConfig(display,true),changed=a.field(next,"windowConfiguration");
            int from=a.integer(old,"getRotation"),to=a.integer(changed,"getRotation");
            Rect before=(Rect)a.call(old,"getBounds"),after=(Rect)a.call(changed,"getBounds");
            if(from!=to&&from>=0&&to>=0||!before.equals(after)&&!after.isEmpty())beginRotation(s);
            }
        }}catch(Throwable e){log.accept("ROTATION_CONFIG_GUARD_FAILED "+FrameworkAccess.reason(e));}
    }
    /**
     * 旋转后绘制保险（Bug3 真机细节：横屏触发小窗、转回竖屏后右上角黑矩形）。
     * 旋转路径原本只等 native 稳定 + refresh 几何 + alpha 淡入，完全不校验
     * activity 是否 RESUMED、客户端是否按新显示方向重绘：逻辑画布 w/h 不变
     * （横屏游戏仍是横屏画布），refresh 不 setBounds，ServerViewport 又把
     * 客户端 rotation 固定映射回横屏，客户端配置无变化、不会自发 relayout；
     * 旋转中被原生暂停的 mini activity 就带着黑 surface 淡入，点击展开靠
     * 焦点 resume 才恢复。旋转开始即作废旋转前的新帧证据并采样旋转前
     * 状态；旋转完成点（probe 淡入/endRotation/refresh 检出）再武装
     * armRotationDrawKick 跑有界保险（软 kick→焦点弹跳→硬 relayout，
     * 就绪判定见 RotationDrawPolicy：朝向一致且健康首轮即退出，迷你画布
     * 与 display 朝向不一致时武装即要求武装后的真实新帧）。
     * 这里不强置 entryNeedsFreshDraw：朝向一致的健康旋转现有 buffer
     * 有效，强等新帧会逼静态页面硬 relayout、还会卡住 normal 遮罩。
     */
    private void armRotationDrawInsurance(Session s,String why){
        // 作废旋转前的新帧证据与基线；武装点再采样新基线。旋转前注册的
        // committed 回调靠武装时 ++entryKickGeneration 的世代号失效。
        s.entryFreshDraw=false;s.entryDrawSignals=0;s.kickCommitPending=false;
        s.drawKickBaselineWindow=null;s.drawKickBaselineSyncSeq=-1;
        log.accept("ROTATION_DRAW_ARM task="+s.taskId+" why="+why+" "+rotationState(s));
    }
    /** 旋转前后状态采样：bounds/方向/scale/drawn/activity 状态，tag SunWindowDemo5。 */
    private String rotationState(Session s){
        StringBuilder out=new StringBuilder();
        out.append("frame=").append(s.state().frame())
            .append(" landscape=").append(s.landscape)
            .append(" placement=").append(s.placement==null?"null"
                :s.placement.width()+"x"+s.placement.height()+"@"+s.placement.scale()
                    +"+"+Math.round(s.placement.x())+","+Math.round(s.placement.y()))
            .append(" display=").append(s.displayW).append("x").append(s.displayH)
            .append(" rotation=").append(s.displayRotation);
        try{
            Object display=a.call(s.task,"getDisplayContent");
            if(display!=null)out.append(" displayNow=").append(a.call(display,"getBounds"))
                .append(" rotationNow=").append(a.integer(display,"getRotation"));
            out.append(" bounds=").append(a.call(s.task,"getBounds"));
            Object main=a.call(s.task,"getTopVisibleAppMainWindow");
            Object top=a.call(s.task,"topRunningActivity");
            out.append(" topState=").append(top==null?"none":a.call(top,"getState"))
                .append(" drawn=").append(main!=null&&a.bool(main,"isDrawn"))
                .append(" mainVisible=").append(main!=null&&a.bool(main,"isVisible"))
                .append(" canvasLandscape=").append(canvasLandscape(s))
                .append(" fresh=").append(s.entryFreshDraw)
                .append(" freshRequired=").append(s.rotationFreshRequired)
                .append(" baselineSyncSeq=").append(s.drawKickBaselineSyncSeq)
                .append(" coverCommitPending=").append(s.coverCommitPending)
                .append(" coverNeedsFresh=").append(s.coverNeedsFreshDraw)
                .append(" kickCommitPending=").append(s.kickCommitPending);
            Object focus=display==null?null:a.field(display,"mCurrentFocus");
            Object focusTask=focus==null?null:a.call(focus,"getTask");
            out.append(" ").append(entryDiagnostics(s,main,top,focusTask));
        }catch(Throwable e){out.append(" sampleFailed=").append(FrameworkAccess.reason(e));}
        return out.toString();
    }
    private void beginRotation(Session s){
        if(s.prioritySuspended)return;
        try{
            armRotationDrawInsurance(s,"begin-rotation");
            if("normal".equals(s.state().frame())&&s.placement!=null&&s.cover==null)beginCover(s,s.placement,s.placement,false);
            if(s.rotationMask==null||!s.rotationMask.holding()){
                TaskVisibilityGuard previous=s.rotationMask,next=new TaskVisibilityGuard(a,s.task);
                next.hide();s.rotationMask=next;
                if(previous!=null)previous.continueWith(next);
            }else s.rotationMask.hide();
            s.rotation.begin(SystemClock.elapsedRealtime());
            s.geometryDirty=true;
            if(s.decoration!=null)s.decoration.hide(s.task);
            frameReport("ROTATION_HIDDEN");queueRotationProbe(s,32);
            log.accept("ROTATION_HIDDEN task="+s.taskId+" frame="+s.state().frame());
        }catch(Throwable e){rotationFailure(s,e);}
    }
    private void queueRotationProbe(Session s,long delay){
        if(s.rotationProbeQueued||!s.rotation.active()||s.rotation.fading())return;
        s.rotationProbeQueued=true;
        handler.postDelayed(()->{synchronized(lock){s.rotationProbeQueued=false;probeRotation(s);}},delay);
    }
    private WindowPresentation.Alpha presentationState(Session s){
        return new WindowPresentation.Alpha(s.prioritySuspended,s.priorityHideTask,s.state().parked(),s.screenSuspended,
            s.state().restoring(),s.restoreForeground,s.startMask!=null&&s.startMask.holding(),
            s.rotationMask!=null&&s.rotationMask.holding(),s.cover!=null&&s.cover.mask.holding(),
            s.cover!=null&&s.cover.exiting(),s.opacity,s.rotation.alpha(SystemClock.elapsedRealtime()));
    }
    float presentationAlpha(Session s){return WindowPresentation.alpha(presentationState(s));}
    private TaskVisibilityGuard presentationMask(Session s){
        if(s.rotationMask!=null&&s.rotationMask.holding())return s.rotationMask;
        if(s.startMask!=null&&s.startMask.holding())return s.startMask;
        return s.cover!=null&&s.cover.mask.holding()?s.cover.mask:s.startMask;
    }
    private void probeRotation(Session s){
        if(!s.rotation.active()||s.rotation.fading())return;
        try{
            if(!sessions.contains(s)||s.state().restoring()){s.rotation.clear();return;}
            if(find(s.taskId)!=s.task||!a.bool(s.task,"isAttached")){
                endRotation(s,false);return;
            }
            long now=SystemClock.elapsedRealtime();
            if(s.prioritySuspended||s.screenSuspended||!context.getSystemService(PowerManager.class).isInteractive()
                ||context.getSystemService(KeyguardManager.class).isKeyguardLocked()){
                s.rotation.defer(now);queueRotationProbe(s,250);return;
            }
            boolean overlap=s.startMask!=null&&s.startMask.holding();
            Object display=a.call(s.task,"getDisplayContent");
            if(display==null){endRotation(s,false);return;}
            Object controller=a.field(s.task,"mTransitionController");
            boolean nativeBusy=a.presentationLeashed(s.task)
                ||(Boolean)a.call(controller,"inTransition",new Class<?>[]{a.wc},display);
            boolean changing=a.bool(display,"isRotationChanging");
            Rect bounds=new Rect((Rect)a.call(display,"getBounds")),safe=safeArea(display);
            int rotation=a.integer(display,"getRotation");
            boolean ready=!overlap&&!nativeBusy&&!changing&&s.rotationTransitions.isEmpty();
            // A missing/aborted callback must never leave a live task transparent forever.
            if(s.rotation.expired(now)&&!overlap){
                log.accept("ROTATION_TIMEOUT_VISIBLE task="+s.taskId);
                endRotation(s,true);return;
            }
            String sample=rotation+"/"+bounds+"/"+safe;
            if(!s.rotation.sample(now,ready,sample)){queueRotationProbe(s,32);return;}
            if(visible(s)){
                refresh(s);
                Geometry.Placement p=s.placement;
                if(s.geometryDirty||p==null||!new Rect(0,0,p.width(),p.height()).equals(a.call(s.task,"getBounds"))){
                    queueRotationProbe(s,32);return;
                }
            }
            // Restore wrapper alphas with the task still at zero. The first visible frame
            // uses the refreshed geometry; its native logical canvas never flashes onscreen.
            if(s.rotationMask!=null)s.rotationMask.transfer();
            int generation=s.rotation.startFade(SystemClock.elapsedRealtime());
            renderFrame(s);frameReport("ROTATION_APPEARING");
            // 淡入开始即武装旋转后绘制复查：健康首轮 READY 不打扰淡入，
            // 暂停/未绘制则软 kick→焦点弹跳→硬 relayout 有界恢复，不等点击。
            armRotationDrawKick(s,"probe-fade",true);
            frames.postFrameCallback(new Choreographer.FrameCallback(){
                public void doFrame(long time){
                    synchronized(lock){
                        if(!s.rotation.active()||s.rotation.generation()!=generation)return;
                        try{
                            if(!sessions.contains(s)||s.state().restoring()){s.rotation.clear();return;}
                            long clock=SystemClock.elapsedRealtime();
                            if(s.prioritySuspended||s.screenSuspended||a.presentationLeashed(s.task)){
                                beginRotation(s);return;
                            }
                            renderFrame(s);frameReport("ROTATION_APPEARING");
                            if(s.rotation.alpha(clock)<1){frames.postFrameCallback(this);return;}
                            s.rotation.clear();renderFrame(s);report("ROTATION_VISIBLE");
                            log.accept("ROTATION_VISIBLE task="+s.taskId+" "+rotationState(s));
                        }catch(Throwable e){rotationFailure(s,e);}
                    }
                }
            });
        }catch(Throwable e){rotationFailure(s,e);}
    }
    private void endRotation(Session s,boolean visible){
        s.rotation.clear();s.rotationTransitions.clear();
        if(s.rotationMask!=null){
            try{if(s.rotationMask.holding())s.rotationMask.transfer();
                s.rotationMask.afterTransaction(visible?presentationAlpha(s):0);
            }catch(Throwable e){log.accept("ROTATION_RELEASE_FAILED "+FrameworkAccess.reason(e));}
        }
        if(visible)try{
            // Clear the pending zero as well as the immediate surface. A native leash
            // can prevent apply() from rewriting the pending transaction after timeout.
            a.opacity(s.task,presentationAlpha(s));
            if(!a.presentationLeashed(s.task)){refresh(s);renderFrame(s);}
            else try(android.view.SurfaceControl.Transaction t=new android.view.SurfaceControl.Transaction()){
                android.view.SurfaceControl surface=(android.view.SurfaceControl)a.field(s.task,"mSurfaceControl");
                if(surface!=null&&surface.isValid())t.setAlpha(surface,presentationAlpha(s)).apply();
            }
            frameReport("ROTATION_VISIBLE");
            log.accept("ROTATION_VISIBLE task="+s.taskId+" via=end-rotation "+rotationState(s));
            armRotationDrawKick(s,"end-rotation",true);
        }catch(Throwable e){log.accept("ROTATION_VISIBLE_FAILED "+FrameworkAccess.reason(e));}
    }
    void rotationFailure(Session s,Throwable e){
        log.accept("ROTATION_GUARD_FAILED "+FrameworkAccess.reason(e));
        endRotation(s,true);
    }
    void collected(Object transition,Object container){
        if(sessions.isEmpty())return;
        for(Session s:sessions)if(suppressTransition(s)&&belongsTo(container,s.task)){
            try{a.call(transition,"setNoAnimation",new Class<?>[]{a.wc},container);}
            catch(Exception e){log.accept("NO_ANIMATION_FAILED "+FrameworkAccess.reason(e));}
            return;
        }
    }
    private boolean belongsTo(Object container,Object task){
        try{return container==task||container!=null&&(Boolean)a.call(container,"isDescendantOf",new Class<?>[]{a.wc},task);}
        catch(Exception e){return false;}
    }
    // Native mode/bounds are already freeform when Shell receives this transaction.
    // Keep retained tasks invisible and repair any late Shell alpha/position reset.
    void transitionBuilt(Object transition,Object info,android.view.SurfaceControl.Transaction finish){
        if(lock==null||sessions.isEmpty())return;
        try{synchronized(lock){
            java.util.List<?> targets=(java.util.List<?>)a.field(transition,"mTargets");
            java.util.List<?> changes=(java.util.List<?>)a.call(info,"getChanges");
            if(targets.size()!=changes.size())return;
            android.view.SurfaceControl.Transaction start=(android.view.SurfaceControl.Transaction)a.field(transition,"mStartTransaction");
            Session expanded=active;
            if(expanded!=null&&"normal".equals(expanded.state().frame())){
                // buildFinishTransaction runs after collection on this framework.
                // Listener failure must never abort the surface-mask/animation loop.
                if((Boolean)a.call(transition,"isCollecting")){
                    try{a.call(transition,"addTransitionEndedListener",new Class<?>[]{Runnable.class},(Runnable)()->handler.post(()->repairNormalFocus(expanded)));}
                    catch(Exception error){log.accept("FOCUS_END_LISTENER_SKIPPED "+FrameworkAccess.reason(error));}
                }
            }
            java.util.ArrayList<Object> steadyMiniChanges=new java.util.ArrayList<>();
            java.util.ArrayList<Object> closedChanges=new java.util.ArrayList<>();
            for(Session s:sessions){
                if(!suppressTransition(s))continue;
                TaskVisibilityGuard mask=presentationMask(s);
                boolean retainClose=s.state().restoring()&&!s.restoreForeground&&s.backRequested&&mask!=null&&mask.holding()
                    &&!s.prioritySuspended&&!s.screenSuspended&&!s.rotation.active();
                for(int i=0;retainClose&&i<targets.size();i++){
                    Object container=a.field(targets.get(i),"mContainer");
                    if(!belongsTo(container,s.task))continue;
                    if(!retainClosingTarget(s,container,changes.get(i))){retainClose=false;break;}
                    Object token=a.call(changes.get(i),"getContainer");
                    for(int j=0;token!=null&&retainClose&&j<targets.size();j++){
                        if(belongsTo(a.field(targets.get(j),"mContainer"),s.task))continue;
                        Object other=changes.get(j);
                        if(token.equals(a.call(other,"getParent"))||token.equals(a.call(other,"getLastParent")))retainClose=false;
                    }
                }
                boolean touched=false;
                for(int i=0;i<targets.size();i++){
                    Object container=a.field(targets.get(i),"mContainer"),change=changes.get(i);
                    if(!belongsTo(container,s.task))continue;
                    if(retainClose)closedChanges.add(change);
                    if(container==s.task&&steadyMiniChange(s,transition,change,targets))steadyMiniChanges.add(change);
                    a.call(change,"setFlags",new Class<?>[]{int.class},a.integer(change,"getFlags")|a.noAnimationFlag);
                    android.view.SurfaceControl leash=(android.view.SurfaceControl)a.call(change,"getLeash");
                    if(mask!=null&&mask.holding()){
                        mask.inTransaction(start,leash);mask.inTransaction(finish,leash);
                    }else if(s.state().parked()&&leash!=null&&leash.isValid()){
                        start.setAlpha(leash,0);finish.setAlpha(leash,0);
                        // Restore wrapper leashes after commit; the task itself stays masked.
                        finish.addTransactionCommittedListener(handler::post,()->{
                            synchronized(lock){
                                try(android.view.SurfaceControl.Transaction tx=new android.view.SurfaceControl.Transaction()){
                                    if(leash.isValid())tx.setAlpha(leash,1);
                                    Session owner=sessionFor(s.task);
                                    android.view.SurfaceControl surface=(android.view.SurfaceControl)a.field(s.task,"mSurfaceControl");
                                    if(owner!=null&&surface!=null&&surface.isValid())
                                        tx.setAlpha(surface,presentationAlpha(owner));
                                    tx.apply();
                                }catch(Exception e){failure(s,e);}
                            }
                            repairTransition(s,mask);
                        });
                    }
                    touched=true;
                }
                if(s.state().parked()||mask!=null&&mask.holding()){
                    android.view.SurfaceControl surface=(android.view.SurfaceControl)a.field(s.task,"mSurfaceControl");
                    if(surface!=null&&surface.isValid()){start.setAlpha(surface,0);finish.setAlpha(surface,0);}
                }
                if(touched&&!s.state().restoring()&&!s.state().parked()&&!s.screenSuspended&&!s.prioritySuspended&&s.placement!=null
                    &&(mask==null||!mask.holding())){
                    // Native finish resets task position/scale/crop even for a no-animation
                    // foreground transition. Put the owned presentation into that same
                    // transaction instead of allowing an identity frame before a later tick.
                    Rect parent=(Rect)a.call(s.parent,"getBounds");
                    Rect crop=s.lastSurfaceCrop==null?new Rect(0,0,s.placement.width(),s.placement.height()):s.lastSurfaceCrop;
                    float radius=surfaceRadius(s,s.placement,crop);
                    a.presentation(s.task,finish,s.placement,parent,crop,radius,presentationAlpha(s));
                }
                // A display-only target also receives task alpha=0 above. Repair its
                // late commits even when the task was not an independent Shell change.
                if(touched||mask!=null&&mask.holding()){
                    start.addTransactionCommittedListener(handler::post,()->repairTransition(s,mask));
                    finish.addTransactionCommittedListener(handler::post,()->repairTransition(s,mask));
                }
            }
            // TransitionInfo.getChanges returns its actual ArrayList; onTransitionReady
            // marshals this same info after this hook. Native mTargets/completion remain
            // intact. Shell must not reset a stationary mini to its logical (0,0) bounds
            // merely because another application is opening/closing in the foreground.
            // Keep at least one unowned change, including every dependent child change.
            if(!steadyMiniChanges.isEmpty()&&steadyMiniChanges.size()<changes.size()){
                changes.removeAll(steadyMiniChanges);
                log.accept("MINI_STEADY_TRANSITION_RETAINED count="+steadyMiniChanges.size());
            }
            // Shell/Launcher can animate its own icon overlay despite FLAG_NO_ANIMATION and alpha=0.
            // Withhold only this masked closing family; native mTargets and finish cleanup stay intact.
            if(!closedChanges.isEmpty()){
                changes.removeAll(closedChanges);
                log.accept("CLOSE_TRANSITION_RETAINED count="+closedChanges.size());
            }
        }}catch(Throwable e){log.accept("LINKED_TX_FAILED "+FrameworkAccess.reason(e));}
    }
    private boolean retainClosingTarget(Session s,Object container,Object change){
        try{
            int mode=a.integer(change,"getMode");
            return (mode==2||mode==4||mode==6)
                &&a.integer(change,"getStartRotation")==a.integer(change,"getEndRotation")
                &&a.call(change,"getSnapshot")==null
                &&a.call(change,"getLeash")==a.field(container,"mSurfaceControl")
                &&a.integer(container,"getRelativeDisplayRotation")==0
                &&!a.bool(a.field(s.task,"mSurfaceAnimator"),"hasLeash")
                &&!a.bool(a.field(container,"mSurfaceAnimator"),"hasLeash");
        }catch(Exception|LinkageError unavailable){return false;}
    }
    private boolean steadyMiniChange(Session s,Object transition,Object change,java.util.List<?> targets){
        try{
            int transitionType=(Integer)a.field(transition,"mType");
            boolean foregroundTransition=transitionType>=1&&transitionType<=4;
            boolean busy=s.state().entering()||s.state().closing()||s.state().restoring()||s.state().parked()||s.prioritySuspended||s.screenSuspended||s.state().transitioning()||s.state().fullTransition()
                ||s.geometryDirty||s.startMask!=null&&s.startMask.holding()
                ||a.bool(a.field(s.task,"mSurfaceAnimator"),"hasLeash");
            boolean dependent=false;
            for(Object target:targets){
                Object container=a.field(target,"mContainer");
                if(container!=s.task&&belongsTo(container,s.task)){dependent=true;break;}
            }
            Object display=a.call(s.task,"getDisplayContent"),top=a.call(s.task,"topRunningActivity");
            Rect bounds=(Rect)a.call(s.task,"getBounds"),displayBounds=display==null?null:(Rect)a.call(display,"getBounds");
            boolean geometry=s.placement!=null&&displayBounds!=null&&top!=null&&s.displayW==displayBounds.width()&&s.displayH==displayBounds.height()
                &&new Rect(0,0,s.placement.width(),s.placement.height()).equals(bounds)
                &&java.util.Objects.equals(s.safeBounds,safeArea(display))
                &&java.util.Objects.equals(s.miniBounds,safeArea(display,false))
                &&(s.orientationBaseline&&top==s.orientationActivity||WindowPolicy.landscape(a.integer(top,"getRequestedOrientation"),s.landscape)==s.landscape)
                &&(s.placement.width()>s.placement.height())==s.landscape
                &&a.call(change,"getStartAbsBounds").equals(a.call(change,"getEndAbsBounds"));
            return WindowPolicy.steadyMiniTransition(visible(s)&&"mini".equals(s.state().frame())&&foregroundTransition,busy,
                a.integer(change,"getMode"),geometry,a.integer(change,"getStartRotation")==a.integer(change,"getEndRotation"),
                dependent,a.call(change,"getSnapshot")!=null);
        }catch(Exception|LinkageError unavailable){return false;}
    }
    private void repairTransition(Session s,TaskVisibilityGuard mask){
        try{synchronized(lock){
            Session owner=sessionFor(s.task);
            if(mask!=null){
                TaskVisibilityGuard next=owner==null?null:presentationMask(owner);
                if(next!=null&&next!=mask&&next.holding())mask.continueWith(next);
                else mask.afterTransaction(owner==null?1:presentationAlpha(owner));
            }
            if(owner!=null&&!owner.state().restoring()&&!a.animating(owner.task))renderFrame(owner);
        }}catch(Throwable e){if(sessions.contains(s))failure(s,e);else log.accept("LINKED_LATE_TX_FAILED "+FrameworkAccess.reason(e));}
    }
    void beforeBackInner(Object task,Object transition){
        Session s=sessionFor(task);if(s==null||!s.backRequested||s.restoreForeground)return;
        if(transition!=null){collected(transition,task);requesting(transition,task);}
    }
    void requesting(Object transition,Object task){
        Session s=sessionFor(task);if(s==null||!s.backRequested||s.restoreForeground||transition==null)return;
            try{
                // Task.moveTaskToBack creates TRANSIT_TO_BACK=4 for this request.
                // The task is already transparent. Shell can finish this invisible
                // transition without constructing a second closing animation.
                // Do not disable a shared opening transition from another task.
                if((Integer)a.field(transition,"mType")==4&&(a.integer(transition,"getFlags")&a.invisibleFlag)==0){
                    a.call(transition,"addFlag",new Class<?>[]{int.class},a.invisibleFlag);
                    log.accept("CLOSE_TRANSITION_INVISIBLE task="+s.taskId+" flag="+a.invisibleFlag);
                }
            }catch(Exception e){log.accept("CLOSE_TRANSITION_FLAG_FAILED "+FrameworkAccess.reason(e));}
    }
    void afterBackInner(Object task){
        Session s=sessionFor(task);if(s==null||!s.backRequested||s.restoreForeground)return;
        s.backComplete=true;
        log.accept("CLOSE_BACK_COMPLETE task="+s.taskId);
    }
    void bounds(Object task, Rect bounds) {
        Session s=sessionFor(task);
        if(s!=null&&!s.state().restoring()&&s.placement!=null)bounds.set(0,0,s.placement.width(),s.placement.height());
    }
    void prepared(Object task) {
        Session s=sessionFor(task);if(s==null||lock==null)return;
        try{synchronized(lock){
            if(!s.state().restoring()&&!s.state().parked()&&!s.refreshingGeometry&&!a.presentationLeashed(task)){
                Object display=a.call(task,"getDisplayContent");
                Rect bounds=display==null?null:(Rect)a.call(display,"getBounds");
                // A native surface traversal may safely update position/scale. It
                // must not change Activity bounds, focus, or visibility mid-traversal.
                if(!s.state().transitioning()&&(s.geometryDirty||bounds!=null&&(s.displayW!=bounds.width()||s.displayH!=bounds.height()))){
                    Geometry.Placement p=s.placement;
                    Rect canvas=(Rect)a.call(task,"getBounds");
                    int expectedWidth=s.landscape?Math.round(s.logicalShort*(16f/9f)):s.logicalShort;
                    int expectedHeight=s.landscape?s.logicalShort:Math.round(s.logicalShort*(16f/9f));
                    if(p!=null&&canvas.equals(new Rect(0,0,expectedWidth,expectedHeight)))refresh(s,true);
                    else configurationChanged(task);
                }
            }
            apply(s);
        }}catch(Throwable e){failure(s,e);}
    }
    // Serialize every frame with native WM traversal, including future control callers.
    private void renderFrame(Session s) throws Exception {
        synchronized(lock){
            a.beginFrame();boolean success=false;
            try{apply(s);success=true;}finally{a.endFrame(success);}
        }
    }
    private void surfaceVisible(Session s,boolean visible)throws Exception{presentation.visible(s,visible);}
    private void apply(Session s) throws Exception {
        boolean managed=sessions.contains(s);
        WindowPresentation.Route admission=WindowPresentation.admission(managed,managed&&a.bool(s.task,"isAttached"),s.state().restoring(),s.placement!=null);
        if(admission==WindowPresentation.Route.RESTORING){
            if(!s.restoreForeground&&s.startMask!=null)s.startMask.hold();
            return;
        }
        if(admission!=WindowPresentation.Route.PROBE_NATIVE)return;
        updatePriorityState(s);
        if(s.decoration!=null)s.decoration.updateBacking(s.task,s.placement.width(),s.placement.height(),
            WindowPresentation.backing(s.prioritySuspended,s.state().parked(),s.screenSuspended));
        WindowPresentation.Route route=WindowPresentation.gate(new WindowPresentation.Facts(true,true,false,true,
            s.prioritySuspended,s.priorityHideTask,s.state().parked(),s.screenSuspended,
            s.startMask!=null&&s.startMask.holding(),s.rotation.active()&&!s.rotation.fading()));
        presentation.apply(s,route);
    }
    void updateDecoration(Session s,Geometry.Placement p,float density,boolean structural)throws Exception{
        if(s.prioritySuspended){if(s.decoration!=null)s.decoration.hide(s.task);return;}
        if(s.decoration!=null){
            boolean wasPresented=s.presented;
            s.decoration.dimAmount(windowDim);
            float decorationAlpha=s.barAlpha*s.rotation.alpha(SystemClock.elapsedRealtime());
            boolean drawn=s.cover==null?s.decoration.update(s.task,s.parent,p,density,s.displayW>s.displayH,decorationAlpha,structural)
                :s.cover.decorate(s.decoration,p,density,s.displayW>s.displayH,decorationAlpha,structural);
            s.presented=wasPresented||drawn;
            if(s.presented&&!wasPresented)handler.post(()->{
                if(!visible(s)||s.state().restoring()||s.state().closing())return;
                log.accept("PRESENTED task="+s.taskId+" elapsedMs="+(SystemClock.elapsedRealtime()-s.startedAt));
                if(s.state().entering()&&!s.entryStarted){
                    s.entryStarted=true;
                    /*
                     * barAlpha 同时驱动把手条和 dim 层：迷你形态给 1 会让整块
                     * 屏幕按 dimAmount 变暗（迷你窗太小，暗区全露在外面），用户看到的就是
                     * 「小窗以外全黑了而且点不动」。所以按当前形态取，迷你窗一律 0。
                     * 卡片触发的新会话入场期是 normal（barAlpha=1、dim 正常），
                     * 落 mini 时 animate 把 barAlpha/dim 一起淡到 0。
                     */
                    if(s.cover!=null){s.advance(WindowSessionState.Event.COVER_READY);s.opacity=1;s.barAlpha="mini".equals(s.state().frame())?0:1;try{synchronized(lock){renderFrame(s);}}catch(Exception e){failure(s,e);}}
                    else visibility(s,true);
                }
                else report("PRESENTED");
            });
        }
    }
    void imePlacementChanged(Session s){handler.post(()->{if(visible(s))frameReport("IME_PLACEMENT");});}
    void presentationCropChanged(Session s,Rect crop,Object main){
        if(!crop.equals(s.lastSurfaceCrop)){
            s.lastSurfaceCrop=new Rect(crop);
            log.accept("VISIBLE_WINDOW_CROP task="+s.taskId+" crop="+crop+" main="+main);
        }
    }
    private float surfaceRadius(Session s,Geometry.Placement p,Rect crop)throws Exception{
        return WindowPresentation.radius(p,a.config(s.task,false).densityDpi/160f,s.defaultScale,s.radiusFactor,crop.height());
    }
    void configurationChanged(Object task) {
        Session changed=sessionFor(task);
        if(changed!=null&&!changed.refreshingGeometry)changed.geometryDirty=true;
        if (!owns(task) || handler == null || refreshQueued) return;
        refreshQueued = true;
        handler.post(() -> {
            refreshQueued = false;
            for(Session s:sessions)if(visible(s)&&!s.state().restoring())try{refresh(s);}catch(Throwable e){failure(s,e);}
        });
    }
    private void failure(Session s, Throwable e) {
        // Disarm transform hooks before posting recovery; never throw into a WM caller.
        s.advance(WindowSessionState.Event.FAIL);
        notifyRecents();
        if (handler != null) handler.post(() -> { if (sessions.contains(s)) recover("适配异常：" + FrameworkAccess.reason(e)); });
    }
    private boolean continueHidden(Session s){
        if(s==null)return false;
        return WindowLifecycle.continuation(new WindowLifecycle.Continuation(continuationReady,continuation!=null,keepEdgeAwake,
            visible(s),s.state().restoring(),s.state().closing(),s.state().parked(),s.state().fullTransition(),s.prioritySuspended,s.edgeHidden,s.state().frame(),s.uid))
            &&s.lease!=null&&s.lease.isBinderAlive();
    }
    boolean continueHiddenTask(Object fragment){
        try{synchronized(lock){return !(Boolean)a.field(atm,"mShuttingDown")&&continueHidden(sessionFor(a.call(fragment,"getTask")));}}
        catch(Exception e){return false;}
    }
    boolean continueHiddenActivity(Object record){
        try{synchronized(lock){Object task=a.call(record,"getTask");Session s=sessionFor(task);
            return !(Boolean)a.field(atm,"mShuttingDown")&&continueHidden(s)&&a.call(task,"topRunningActivity")==record
                &&!(Boolean)a.field(record,"finishing")&&a.bool(record,"attachedToProcess");}}
        catch(Exception e){return false;}
    }
    private void updateContinuation(){
        if(continuation==null||lock==null)return;
        java.util.Map<Integer,String> desired=new java.util.HashMap<>();
        synchronized(lock){for(Session s:sessions)if(continueHidden(s))desired.put(s.uid,s.pkg);}
        continuation.update(desired);
    }
    private final java.util.concurrent.atomic.AtomicBoolean priorityQueued=new java.util.concurrent.atomic.AtomicBoolean();
    private final java.util.concurrent.atomic.AtomicBoolean priorityReportQueued=new java.util.concurrent.atomic.AtomicBoolean();
    void priorityWindowsChanged(){
        if(handler==null||lock==null||sessions.isEmpty()||!priorityQueued.compareAndSet(false,true))return;
        handler.post(()->{
            priorityQueued.set(false);
            try{synchronized(lock){
                boolean changed=false;
                for(Session s:sessions)if(!s.state().restoring()&&updatePriorityState(s)){renderFrame(s);changed=true;}
                if(changed){a.call(wms,"updateFocusedWindowLocked",new Class<?>[]{int.class,boolean.class},0,true);
                    a.call(wms,"requestTraversal");}
            }}catch(Exception error){log.accept("SYSTEM_PRIORITY_FAILED "+FrameworkAccess.reason(error));}
        });
    }
    // 0=native exception/no match; 1=other UID inside this task; 2=external task/window.
    static int systemPriority(Object display,Object task,int uid,Object windowDisplay,Object windowTask,int windowUid,boolean visible){
        return WindowLifecycle.priority(display!=null&&display==windowDisplay,task==windowTask,uid,windowUid,visible);
    }
    private int priorityState(Session s)throws Exception{
        if(a.overlayHidingWindows==null||wms==null)return 0;
        Object display=a.call(s.task,"getDisplayContent");int result=0;
        for(Object window:(java.util.List<?>)a.overlayHidingWindows.get(wms)){
            result=Math.max(result,systemPriority(display,s.task,s.uid,a.call(window,"getDisplayContent"),
                a.call(window,"getTask"),a.integer(window,"getOwningUid"),a.bool(window,"isVisible")));
            if(result==2)break;
        }
        return result;
    }
    private boolean updatePriorityState(Session s)throws Exception{
        WindowLifecycle.Priority priority=WindowLifecycle.priority(priorityState(s));boolean blocked=priority.blocked(),hide=priority.hide();
        if(!priority.changed(s.prioritySuspended,s.priorityHideTask)){
            if(blocked&&a.bool(s.task,"isFocusable")==hide)
                a.call(s.task,"setFocusable",new Class<?>[]{boolean.class},!hide);
            return false;
        }
        boolean wasBlocked=s.prioritySuspended;
        if(blocked&&!wasBlocked)s.priorityWasFocusable=a.bool(s.task,"isFocusable");
        s.prioritySuspended=blocked;s.priorityHideTask=hide;
        // A permission Activity inside a mini needs native key focus, unlike an external installer.
        boolean focusable=priority.focusable(s.priorityWasFocusable,s.state().parked(),s.state().frame());
        if(a.bool(s.task,"isFocusable")!=focusable)
            a.call(s.task,"setFocusable",new Class<?>[]{boolean.class},focusable);
        if(blocked){
            s.entryControl=null;
            if(s.decoration!=null)s.decoration.hide(s.task);
            if(!hide){
                // A permission Activity can share the task: never keep its parent's alpha mask.
                if(s.startMask!=null){s.startMask.release(1);s.startMask=null;}
                if(s.rotationMask!=null){s.rotationMask.release(1);s.rotationMask=null;s.rotation.clear();}
                if(s.cover!=null){
                    TaskCover cover=s.cover;s.cover=null;s.coverFollowing=false;coverTasks.remove(s.task);
                    cover.ownerAlpha(1);cover.close();
                }
            }
        }else s.priorityFocusUntil=SystemClock.uptimeMillis()+1000;
        log.accept((blocked?"SYSTEM_PRIORITY_SUSPEND":"SYSTEM_PRIORITY_RESUME")+" task="+s.taskId+" hideTask="+hide);
        // apply()/focus/input can see the change before the optional after-hook worker does.
        if(handler!=null&&priorityReportQueued.compareAndSet(false,true))handler.post(()->{
            priorityReportQueued.set(false);report("SYSTEM_PRIORITY_CHANGED");
        });
        return true;
    }
    // Screen/keyguard changes suspend presentation, never restore the fullscreen
    // configuration. Keep frame, placement, return chain and recovery journal.
    private void updateScreenState(Session s)throws Exception {
        boolean blocked=!context.getSystemService(PowerManager.class).isInteractive()
            ||context.getSystemService(KeyguardManager.class).isKeyguardLocked();
        if(s.screenSuspended==blocked)return;
        s.screenSuspended=blocked;
        if(!blocked){
            a.call(root,"ensureActivitiesVisible");a.call(root,"resumeFocusedTasksTopActivities");
        }
        if(a.bool(s.task,"isAttached")){renderFrame(s);a.call(wms,"requestTraversal");}
        log.accept((blocked?"SCREEN_SUSPEND":"SCREEN_RESUME")+" task="+s.taskId+" frame="+s.state().frame());
        report(blocked?"SCREEN_SUSPEND":"SCREEN_RESUME");
    }
    // Optional diagnostics must never enter the task recovery path.
    private void traceVisibleRuntime(Session s,Object display){
        try{
            Object top=a.call(s.task,"topRunningActivity");
            Object current=a.field(display,"mCurrentFocus");
            Object focused=a.focused.invoke(root);
            String runtime=s.state().frame()+"/"+a.call(top,"getState")+"/input="+(current!=null&&a.call(current,"getTask")==s.task)
                +"/focusedTask="+(focused==null?-1:(Integer)a.field(focused,"mTaskId"));
            if(!runtime.equals(s.lastRuntimeState)){
                s.lastRuntimeState=runtime;
                log.accept("VISIBLE_RUNTIME task="+s.taskId+" state="+runtime+" focusable="+a.bool(s.task,"isFocusable"));
            }
        }catch(Exception|LinkageError e){
            if(!"diagnostic-unavailable".equals(s.lastRuntimeState))
                log.accept("VISIBLE_RUNTIME_UNAVAILABLE "+FrameworkAccess.reason(e));
            s.lastRuntimeState="diagnostic-unavailable";
        }
    }
    /**
     * 每会话常驻轮询。间隔由 WindowLifecycle.Pause 给出并有界：
     * LIVE/PRIORITY 250ms、SCREEN 500ms、HIDDEN 1000ms；
     * 会话被移除/restoring/recovering 时 admission=STOP 自行终止，
     * 不会无限 repost。不要与 historyTick 合并：两者生命周期与锁需求不同。
     */
    private void tick(Session s) {
        WindowLifecycle.Tick admission=WindowLifecycle.tick(sessions.contains(s),s.state().restoring(),recovering,visible(s));
        if(admission==WindowLifecycle.Tick.STOP)return;
        try {
            if(admission==WindowLifecycle.Tick.HIDDEN){
                synchronized(lock){if(find(s.taskId)!=s.task||a.call(s.task,"topRunningActivity")==null){retire(s);return;}apply(s);}
                handler.postDelayed(()->tick(s),WindowLifecycle.Pause.HIDDEN.delay);return;
            }
            if (!s.lease.isBinderAlive()) { s.advance(WindowSessionState.Event.LEASE_DIED); recover("SystemUI 控制进程退出"); return; }
            synchronized (lock) {
                if(find(s.taskId)!=s.task||a.call(s.task,"topRunningActivity")==null){
                    finishGroup(s,false,"应用任务已结束");
                    return;
                }
                updateScreenState(s);
                if(updatePriorityState(s))renderFrame(s);
                handler.post(this::updateContinuation);
                WindowLifecycle.Pause pause=WindowLifecycle.pause(s.prioritySuspended,s.screenSuspended);
                if(pause==WindowLifecycle.Pause.PRIORITY){renderFrame(s);a.call(wms,"requestTraversal");handler.postDelayed(()->tick(s),pause.delay);return;}
                if(pause==WindowLifecycle.Pause.SCREEN){
                    if(continueHidden(s)){resumeMini(s);traceVisibleRuntime(s,a.call(s.task,"getDisplayContent"));}
                    handler.postDelayed(()->tick(s),pause.delay);return;
                }
                Object display = a.call(s.task, "getDisplayContent");
                if (display == null) throw new IllegalStateException("任务已离开显示器");
                if(!a.animating(s.task))resumeMini(s);
                repairNormalFocus(s);traceVisibleRuntime(s,display);
                Rect b = (Rect) a.call(display, "getBounds");
                boolean displayResized=s.displayW != b.width() || s.displayH != b.height();
                if ((!s.state().transitioning()&&updateOrientation(s)) || displayResized) {
                    refresh(s);
                    // 旋转钩子（transition collect/配置变化）没触发时的兜底：
                    // 显示尺寸已变而旋转门未激活，同样跑旋转后绘制保险。
                    // refresh 检出 rotated 时已武装，这里同签名去重跳过；
                    // refresh 被 leash 挡下时 display 尺寸未更新，留到下一 tick，
                    // 避免每 250ms 重武装把 kick 世代号刷掉、永远走不到弹跳。
                    if(displayResized&&!s.rotation.active()&&!s.state().entering()
                            &&s.displayW==b.width()&&s.displayH==b.height())
                        armRotationDrawKick(s,"tick-display-resized",false);
                }
                else if (!s.state().transitioning() && !a.animating(s.task)) { apply(s); a.call(wms, "requestTraversal"); }
            }
            if(SystemClock.elapsedRealtime()>=s.nextStatus) {s.nextStatus=SystemClock.elapsedRealtime()+1000;report("TICK");}
            handler.postDelayed(() -> tick(s), WindowLifecycle.Pause.LIVE.delay);
        } catch (Throwable e) { failure(s, e); }
    }

    private JSONObject encode(Session s)throws Exception{
        JSONObject o=new JSONObject().put("version",4).put("taskId",s.taskId).put("userId",s.userId)
            .put("package",s.pkg).put("token",s.token).put("component",s.component)
            .put("baseId",s.baseId==null?JSONObject.NULL:s.baseId).put("cropX",s.crop.x).put("cropY",s.crop.y)
            .put("mode",s.mode).put("bounds",s.bounds.flattenToString()).put("alwaysOnTop",s.alwaysOnTop)
            .put("topState",s.topState).put("forceTranslucent",s.forceTranslucent);
        if(s.restoreNonFullscreenBounds)o.put("lastNonFullscreenBounds",s.lastNonFullscreenBounds==null
            ?JSONObject.NULL:s.lastNonFullscreenBounds.flattenToString());
        if(s.originalConfig!=null){Parcel parcel=Parcel.obtain();try{
            s.originalConfig.writeToParcel(parcel,0);
            o.put("originalConfig",android.util.Base64.encodeToString(parcel.marshall(),android.util.Base64.NO_WRAP));
        }finally{parcel.recycle();}}
        return o;
    }
    private void writeJournal(java.util.List<Session> list)throws Exception{
        if(list.isEmpty()){journal.delete();return;}
        JSONArray entries=new JSONArray();for(Session s:list)entries.put(encode(s));
        byte[] bytes=new JSONObject().put("version",5).put("sessions",entries).toString().getBytes(StandardCharsets.UTF_8);
        if(bytes.length>262144)throw new IOException("恢复记录过大");
        FileOutputStream stream=null;
        try{stream=journal.startWrite();stream.write(bytes);journal.finishWrite(stream);}
        catch(Exception e){if(stream!=null)journal.failWrite(stream);throw e;}
    }
    private void save(Session s)throws Exception{
        java.util.ArrayList<Session> next=new java.util.ArrayList<>(sessions);
        if(!next.contains(s))next.add(s);
        writeJournal(next);sessions=java.util.List.copyOf(next);
        handler.post(WindowEngine.this::updateContinuation);
    }
    private Session decode(JSONObject o)throws Exception{
        Session s=new Session();int version=o.getInt("version");
        s.taskId=o.getInt("taskId");s.userId=o.getInt("userId");
        s.pkg=o.getString("package");s.token=o.getString("token");s.component=o.getString("component");
        s.baseId=version==1?s.token:o.isNull("baseId")?null:o.getString("baseId");
        s.crop=version==1?null:new Point(o.getInt("cropX"),o.getInt("cropY"));
        if(o.has("originalConfig")){
            byte[] data=android.util.Base64.decode(o.getString("originalConfig"),android.util.Base64.NO_WRAP);
            Parcel parcel=Parcel.obtain();try{parcel.unmarshall(data,0,data.length);parcel.setDataPosition(0);
                s.originalConfig=Configuration.CREATOR.createFromParcel(parcel);
            }finally{parcel.recycle();}
        }
        s.restoreNonFullscreenBounds=o.has("lastNonFullscreenBounds");
        if(s.restoreNonFullscreenBounds&&!o.isNull("lastNonFullscreenBounds")){
            s.lastNonFullscreenBounds=Rect.unflattenFromString(o.getString("lastNonFullscreenBounds"));
            if(s.lastNonFullscreenBounds==null)throw new IOException("恢复边界缓存不匹配");
        }
        s.mode=o.getInt("mode");s.bounds=Rect.unflattenFromString(o.getString("bounds"));
        s.topState=o.getInt("topState");s.alwaysOnTop=o.getBoolean("alwaysOnTop");
        s.forceTranslucent=version>=3&&o.getBoolean("forceTranslucent");s.restoreTranslucent=version>=3;
        if(version<1||version>4||!Wire.allowedPackage(s.pkg)||!Wire.validToken(s.token)
            ||ComponentName.unflattenFromString(s.component)==null
            ||!s.pkg.equals(ComponentName.unflattenFromString(s.component).getPackageName())||s.userId<0||s.userId>100000||s.taskId<0
            ||(s.mode!=0&&s.mode!=1)||s.bounds==null||!s.bounds.isEmpty()||s.alwaysOnTop||(s.topState!=0&&s.topState!=2))
            throw new IOException("恢复记录不匹配");
        return s;
    }
    private java.util.List<Session> readJournal()throws Exception{
        byte[] bytes=journal.readFully();if(bytes.length>262144)throw new IOException("恢复记录过大");
        JSONObject doc=new JSONObject(new String(bytes,StandardCharsets.UTF_8));
        if(doc.getInt("version")!=5)return java.util.List.of(decode(doc));
        JSONArray entries=doc.getJSONArray("sessions");
        // 单条坏记录不能毒化整个 journal：跳过无法解码/重复的条目，
        // 其余会话照常恢复；全部坏掉时返回空，recover() 会删掉 journal 解堵。
        // 条目数超上限时只取前 MAX 条，而不是整表拒绝。
        java.util.ArrayList<Session> result=new java.util.ArrayList<>();java.util.Set<Integer> ids=new java.util.HashSet<>();
        for(int n=0;n<entries.length()&&result.size()<MAX_RECOVERY_TASKS;n++){
            Session s;
            try{s=decode(entries.getJSONObject(n));}
            catch(Exception e){log.accept("JOURNAL_ENTRY_SKIPPED index="+n+" reason="+FrameworkAccess.reason(e));continue;}
            if(!ids.add(s.taskId)){log.accept("JOURNAL_ENTRY_SKIPPED duplicate task="+s.taskId);continue;}
            result.add(s);
        }
        return java.util.List.copyOf(result);
    }
    private void forget(Session s)throws Exception{
        // 已经退出的会话不能继续挂在迷你窗列表里，否则控制条会留在屏幕上。
        removePinned(s);
        java.util.ArrayList<Session> next=new java.util.ArrayList<>(sessions);next.remove(s);
        writeJournal(next);sessions=java.util.List.copyOf(next);
        handler.post(WindowEngine.this::updateContinuation);
        if(audio!=null&&s.uid>=0)handler.post(()->{
            if(sessions.stream().noneMatch(other->other.uid==s.uid))audio.setMuted(s.uid,false);
        });
        // Successful foreground restoration already verified native fullscreen mode.
        // Release its history now so snapshot polling stops; background restores
        // keep theirs for the one background snapshot refresh. History no longer
        // drives recents hiding (visibility does), so it must not gate the notify:
        // session end always refreshes recents, foreground or background close.
        if(s.restoreForeground){
            history.removed(s.taskId);history.clearFullscreen(s.taskId);
            saveHistory();
            log.accept("HISTORY_FULLSCREEN_RELEASED task="+s.taskId+" source=foreground-restore");
        }
        notifyRecents();
        s.rotation.clear();s.rotationTransitions.clear();
        if(s.rotationMask!=null){
            if(s.rotationMask.holding())s.rotationMask.transfer();
            s.rotationMask.afterTransaction(1);
        }
        if(s.cover!=null&&!s.restoreForeground)endCover(s);
        if(s.decoration!=null)s.decoration.dispose();
        if(s.lease!=null&&s.death!=null)try{s.lease.unlinkToDeath(s.death,0);}catch(RuntimeException ignored){}
        endedTaskId=s.taskId;
    }
    private void holdRestoreMask(Session s,Object task)throws Exception{
        if(s.startMask==null||!s.startMask.holding()){
            TaskVisibilityGuard previous=s.startMask;
            TaskVisibilityGuard mask=new TaskVisibilityGuard(a,task);
            mask.hide();s.startMask=mask;
            if(previous!=null)previous.continueWith(mask);
        }else s.startMask.hold();
    }
    /** A non-resizable activity first launched in freeform freezes that viewport.
     * Restoring its Task alone does not release Android's activity size-compat cache.
     * Use the native reset only for floating caches, preserving pre-existing full-screen letterboxing. */
    void restoreFloatingCompat(Object task)throws Exception{
        a.call(task,"forAllActivities",new Class<?>[]{Consumer.class},(Consumer<Object>)activity->{
            try{
                Object policy=a.call(a.field(activity,"mAppCompatController"),"getSizeCompatModePolicy");
                Object insets=a.call(policy,"getAppCompatDisplayInsets");
                if(insets==null||!(Boolean)a.field(insets,"mIsFloating"))return;
                a.call(policy,"clearSizeCompatMode");
                Object remaining=a.call(policy,"getAppCompatDisplayInsets");
                if(remaining!=null&&(Boolean)a.field(remaining,"mIsFloating"))
                    throw new IllegalStateException("浮动页面兼容配置尚未释放");
                log.accept("FULLSCREEN_COMPAT_RELEASED task="+a.field(task,"mTaskId")
                    +" page="+a.field(activity,"mActivityComponent")+" bounds="+a.call(a.windowConfig(activity,false),"getBounds"));
            }catch(Exception e){throw new IllegalStateException(e);}
        });
    }
    private boolean recoveryStateReady(Session s)throws Exception{
        if(s.task!=null||!context.getSystemService(UserManager.class).isUserUnlocked())return false;
        Object recents=a.field(atm,"mRecentTasks");
        // Called under the WM lock: only inspect the native loaded flag. Calling
        // the loader here could invert its per-user load lock with the WM lock.
        return (Boolean)a.call(recents,"isRecentTasksLoaded",new Class<?>[]{int.class},s.userId);
    }
    private boolean releaseStaleRecovery(Session s,String reason)throws Exception{
        history.removed(s.taskId);history.clearFullscreen(s.taskId);saveHistory();notifyRecents();
        log.accept("RECOVERY_STALE_RELEASED task="+s.taskId+" reason="+reason);return true;
    }
    /** Restore configuration only after a background close is no longer visible. */
    private void applyRestoredConfig(Session s,Object task,boolean surfaceAttached)throws Exception{
        if(s.restoreTranslucent)a.call(task,"setForceTranslucent",new Class<?>[]{boolean.class},s.forceTranslucent);
        if(surfaceAttached)a.call(task,"setAlwaysOnTop",new Class<?>[]{boolean.class},s.alwaysOnTop);
        if(surfaceAttached){
            a.call(task,"setWindowingMode",new Class<?>[]{int.class},s.mode);
            a.call(task,"setBounds",new Class<?>[]{Rect.class},new Rect(s.bounds));
        }
        Configuration restored=new Configuration(s.originalConfig!=null?s.originalConfig:a.config(task,true));
        a.call(a.field(restored,"windowConfiguration"),"setAlwaysOnTop",new Class<?>[]{int.class},s.topState);
        a.call(task,"onRequestedOverrideConfigurationChanged",new Class<?>[]{Configuration.class},restored);
        restoreFloatingCompat(task);
    }
    private boolean restoreTask(Session s,boolean foreground)throws Exception{
        boolean stateReady=recoveryStateReady(s);
        Object task=find(s.taskId);boolean attached=task!=null;
        if(task==null)task=a.lookup.invoke(root,s.taskId,1);
        WindowRecoveryPolicy.Eligibility eligibility=WindowRecoveryPolicy.eligibility(s.task!=null,stateReady,task!=null,
            task!=null&&identity(task,s),s.task==task,s.baseId!=null);
        switch(eligibility){
            case WAIT: return false;
            case COMPLETE: return true; // A live task already finished; unknown boot recents must still wait.
            case RELEASE_STALE: return releaseStaleRecovery(s,task==null?"missing-after-recents-loaded":"task-id-reused");
            case REJECT: throw new IllegalStateException("恢复任务身份已改变");
            case RESTORE: break;
        }
        boolean surfaceAttached=attached&&a.bool(task,"isAttached");
        if(surfaceAttached){
            Object display=a.call(task,"getDisplayContent");
            if(display==null||(Integer)a.field(display,"mDisplayId")!=0||!a.bool(task,"isRootTask")
                ||!a.bool(task,"isLeafTask")||!a.tda.isInstance(a.call(task,"getParent")))
                throw new IllegalStateException("恢复任务层级已改变");
            if(a.integer(task,"getRelativeDisplayRotation")!=0)return false;
            if(s.task==null)s.task=task;
            if(!foreground)holdRestoreMask(s,task);
        }
        if(a.animating(task))return false;
        if(surfaceAttached){
            if(!foreground&&!s.backRequested&&a.call(task,"topRunningActivity")!=null){
                a.call(task,"setAlwaysOnTop",new Class<?>[]{boolean.class},false);
                a.call(task,"setFocusable",new Class<?>[]{boolean.class},true);
                a.call(a.field(task,"mTransitionController"),"setNoAnimation",new Class<?>[]{a.wc},task);
                // moveTaskToBack may invoke its inner callback synchronously or queue it.
                // Register the request before either path can enter the transition hooks.
                s.backRequested=true;s.backComplete=false;
                try{
                    if(!(Boolean)a.call(task,"moveTaskToBack",new Class<?>[]{a.task},task))
                        throw new IllegalStateException("系统未允许任务退到后台");
                }catch(Exception e){s.backRequested=false;throw e;}
                return false;
            }
            // A queued request returning true does not mean the task is already behind Home.
            // Keep freeform geometry and the mask until the native move actually completes.
            if(WindowRecoveryPolicy.waitingForBackground(foreground,s.backRequested,s.backComplete,
                !foreground&&(!s.backRequested||s.backComplete)&&a.bool(task,"isVisibleRequested")))return false;
        }
        a.call(atm,"deferWindowLayout");
        try{
            if(s.decoration!=null&&surfaceAttached)s.decoration.remove(task);
            // Task.setAlwaysOnTop reorders through getParent(). A finished task
            // can survive in native recents without a parent; restore its saved
            // override below, never call hierarchy mutators on that detached task.
            if(surfaceAttached){
                a.call(task,"setFocusable",new Class<?>[]{boolean.class},true);
                if(foreground)a.call(task,"moveToFront",new Class<?>[]{String.class},"NativeComplements-fullscreen-endpoint");
            }
            applyRestoredConfig(s,task,surfaceAttached);
            Object requested=a.windowConfig(task,true);
            if(a.integer(requested,"getWindowingMode")!=s.mode||!s.bounds.equals(a.call(requested,"getBounds"))
                ||(Integer)a.field(requested,"mAlwaysOnTop")!=s.topState)throw new IllegalStateException("原请求配置尚未恢复");
            if(surfaceAttached){
                if(a.integer(task,"getWindowingMode")!=1)throw new IllegalStateException("原全屏模式尚未恢复");
                Point pos=new Point();a.call(task,"getRelativePosition",new Class<?>[]{Point.class},pos);
                a.transform(task,1f,pos.x,pos.y);
                Point cache=(Point)a.field(task,"mLastSurfaceSize");cache.set(-1,-1);
                a.call(task,"updateSurfaceSize",new Class<?>[]{android.view.SurfaceControl.Transaction.class},a.call(task,"getPendingTransaction"));
                if(cache.x<0||cache.y<0){a.style(task,0,0,0);cache.set(0,0);}
                a.call(a.call(task,"getPendingTransaction"),"setCornerRadius",new Class<?>[]{android.view.SurfaceControl.class,float.class},a.field(task,"mSurfaceControl"),0f);
                new TaskDecoration(a).restoreLayer(task);
                if(s.startMask!=null){
                    if(s.startMask.holding())s.startMask.release();
                    s.startMask.afterTransaction(1);
                }
                s.rotation.clear();
                if(s.rotationMask!=null){
                    if(s.rotationMask.holding())s.rotationMask.release();
                    s.rotationMask.afterTransaction(1);
                }
                surfaceVisible(s,true);a.opacity(task,1f);
            }
            a.call(root,"ensureActivitiesVisible");a.call(root,"resumeFocusedTasksTopActivities");a.call(wms,"requestTraversal");
            // Native layout can overwrite this cache after restoring the requested configuration.
            if(s.restoreNonFullscreenBounds){
                a.field(task.getClass(),"mLastNonFullscreenBounds").set(task,
                    s.lastNonFullscreenBounds==null?null:new Rect(s.lastNonFullscreenBounds));
                if(!java.util.Objects.equals(s.lastNonFullscreenBounds,a.field(task,"mLastNonFullscreenBounds")))
                    throw new IllegalStateException("原非全屏边界缓存尚未恢复");
            }
            return true;
        }finally{a.call(atm,"continueWindowLayout");}
    }
    private void finishGroup(Session selected,boolean foreground,String why){
        java.util.ArrayList<Session> group=new java.util.ArrayList<>();
        for(Session s:sessions)if(s.token.equals(selected.token))group.add(s);
        group.remove(selected);group.add(selected);
        try{synchronized(lock){
            // 被关掉的窗口若占着前台位，让最早挂着的迷你窗接替；只清理同一任务组的其它迷你窗。
            if(active!=null&&active.token.equals(selected.token)){
                Session promote=null;
                for(Session p:pinned)if(!p.token.equals(selected.token)){promote=p;break;}
                active=promote;removePinned(promote);
            }
            for(Session p:new java.util.ArrayList<>(pinned))if(p.token.equals(selected.token))removePinned(p);
            for(Session s:group){
                rememberOrientation(s);
                s.restoreForeground=foreground&&s==selected;s.advance(WindowSessionState.Event.BEGIN_RESTORE);
                s.recoveryReason=why;s.backRequested=false;
                if(s.task!=null&&a.bool(s.task,"isAttached")){
                    if(s.decoration!=null)s.decoration.hide(s.task);
                    if(!s.restoreForeground)holdRestoreMask(s,s.task);
                    a.opacity(s.task,0);
                }
            }
        }
            // 整组进入 restoring 且让出可见槽位（关闭/全屏/淘汰/任务结束），卡片恢复。
            notifyRecents();
            restoreGroup(group,0);report("SLOT_RESTORING");
        }catch(Throwable e){recover("窗口恢复失败："+FrameworkAccess.reason(e));}
    }
    private void restoreGroup(java.util.List<Session> group,int attempt){
        if(recovering)return;
        try{synchronized(lock){
            Session next=null;for(Session s:group)if(sessions.contains(s)){next=s;break;}
            if(next==null){handler.post(()->endClosedApplications(group));report("SLOT_CLOSED");return;}
            if(restoreTask(next,next.restoreForeground)){forget(next);handler.post(()->restoreGroup(group,0));return;}
            if(!WindowRecoveryPolicy.retry(attempt)){
                // 重试耗尽不能让会话永久卡在 restoring：放弃这组恢复、
                // 清状态删 journal，任务可见性尽力还原，用户可手动处理。
                abandonRecovery(group,"窗口恢复重试耗尽");return;
            }
            handler.postDelayed(()->restoreGroup(group,attempt+1),WindowRecoveryPolicy.RETRY_DELAY_MS);
        }}catch(Throwable e){
            // 异常同样走有界重试，耗尽后放弃；不能只记日志把会话晾在 restoring。
            if(WindowRecoveryPolicy.retry(attempt)&&handler!=null){
                log.accept("RECOVERY_RETRY attempt="+attempt+" "+FrameworkAccess.reason(e));
                handler.postDelayed(()->restoreGroup(group,attempt+1),WindowRecoveryPolicy.RETRY_DELAY_MS);
            }else{
                try{synchronized(lock){abandonRecovery(group,"窗口恢复异常耗尽："+FrameworkAccess.reason(e));}}
                catch(Throwable abandonFailure){log.accept("RECOVERY_ABANDON_FAILED "+FrameworkAccess.reason(abandonFailure));}
            }
        }
    }
    /**
     * 恢复重试耗尽后的放弃路径（调用方持有 lock）：
     * 清 restoring、尽力把任务可见性还回去、从会话表移除并删 journal，
     * 使后续打开/控制不再被 recoveryPending 永久堵住。
     * 任务几何可能仍停留在 freeform——这是放弃恢复的代价，好过不可见地卡死。
     */
    private void abandonRecovery(java.util.List<Session> group,String why){
        recovering=false;pendingRecovery=null;recoveryRetryState.resetWaits();
        if(recoveryRetry!=null&&handler!=null){handler.removeCallbacks(recoveryRetry);recoveryRetry=null;}
        for(Session s:new java.util.ArrayList<>(group)){
            if(!sessions.contains(s))continue;
            try{
                s.advance(WindowSessionState.Event.RESTORE_FINISHED);
                s.opacity=1;
                if(s.startMask!=null){
                    if(s.startMask.holding())s.startMask.release();
                    s.startMask.afterTransaction(1);s.startMask=null;
                }
                if(s.rotationMask!=null){
                    if(s.rotationMask.holding())s.rotationMask.release();
                    s.rotationMask.afterTransaction(1);
                }
                if(s.task!=null&&a.bool(s.task,"isAttached")){
                    surfaceVisible(s,true);a.opacity(s.task,1f);
                    a.call(wms,"requestTraversal");
                }
            }catch(Throwable e){log.accept("RECOVERY_ABANDON_VISIBILITY_FAILED task="+s.taskId+" "+FrameworkAccess.reason(e));}
            try{forget(s);}
            catch(Throwable e){
                log.accept("RECOVERY_ABANDON_FORGET_FAILED task="+s.taskId+" "+FrameworkAccess.reason(e));
                java.util.ArrayList<Session> next=new java.util.ArrayList<>(sessions);
                next.remove(s);removePinned(s);sessions=java.util.List.copyOf(next);
            }
            if(active==s)active=null;
        }
        if(sessions.isEmpty())journal.delete();
        notifyRecents();
        note("RECOVERY_ABANDONED："+why);
    }
    private void endClosedApplications(java.util.List<Session> group){
        for(Session s:group)if(s.endOnClose){
            s.endOnClose=false;
            try{
                // A different live window is an explicit reason to keep this UID running.
                if(s.uid<10000||s.userId!=0||sessions.stream().anyMatch(other->other.uid==s.uid))continue;
                android.content.pm.ApplicationInfo info=context.getPackageManager().getApplicationInfo(s.pkg,0);
                if(info.uid!=s.uid||(info.flags&android.content.pm.ApplicationInfo.FLAG_PERSISTENT)!=0)continue;
                synchronized(lock){Object focused=a.focused.invoke(root);Object top=focused==null?null:a.call(focused,"topRunningActivity");
                    if(top!=null&&a.integer(top,"getUid")==s.uid){log.accept("CLOSE_END_APP_CANCELLED foreground="+s.pkg);continue;}}
                Object manager=context.getSystemService(android.app.ActivityManager.class);
                a.call(manager,"forceStopPackageAsUser",new Class<?>[]{String.class,int.class},s.pkg,s.userId);
                log.accept("CLOSE_END_APP package="+s.pkg+" uid="+s.uid);
            }catch(Exception e){log.accept("CLOSE_END_APP_FAILED "+FrameworkAccess.reason(e));}
        }
    }
    private void recover(String why){
        try{synchronized(lock){
            // A new open can recheck an existing recovery. Keep one retry queue,
            // otherwise a leftover callback could restore the newly opened task.
            if(recoveryRetry!=null){handler.removeCallbacks(recoveryRetry);recoveryRetry=null;}
            if(!recovering){
                if(sessions.isEmpty()){
                    if(!journal.getBaseFile().exists()){note("IDLE：无需恢复");return;}
                    sessions=readJournal();
                }
                Session selected=active;
                java.util.ArrayList<Session> ordered=new java.util.ArrayList<>(sessions);
                if(selected!=null){ordered.remove(selected);ordered.add(selected);}
                for(Session s:ordered){
                    s.restoreForeground=WindowRecoveryPolicy.foregroundEndpoint(s==selected,why);
                    s.advance(WindowSessionState.Event.BEGIN_RESTORE);s.opacity=0;
                    s.backRequested=false;s.recoveryReason=why;
                    if(s.task!=null&&a.bool(s.task,"isAttached")){
                        if(s.decoration!=null)s.decoration.hide(s.task);
                        if(!s.restoreForeground)holdRestoreMask(s,s.task);
                        a.opacity(s.task,0);
                    }
                }
                sessions=java.util.List.copyOf(ordered);recovering=true;active=null;clearPinned();recoveryRetryState.begin();
                // 全部会话进入 restoring、窗口消失，卡片恢复显示。
                notifyRecents();
            }
            if(sessions.isEmpty()){
                recovering=false;pendingRecovery=null;recoveryRetryState.resetWaits();journal.delete();notifyRecents();note("RESTORED："+why);return;
            }
            Session s=sessions.get(0);pendingRecovery=s;
            if(restoreTask(s,s.restoreForeground)){
                forget(s);pendingRecovery=null;recoveryRetryState.resetWaits();
                handler.post(recoveryRetry=()->recover(why));return;
            }
            if(!recoveryRetryState.failed()){
                // 耗尽：放弃并清 restoring/删 journal，不能让 recovering
                // 与会话状态永久卡住、后续打开全部被堵。
                abandonRecovery(new java.util.ArrayList<>(sessions),"恢复重试耗尽："+why);return;
            }
            handler.postDelayed(recoveryRetry=()->recover(why),WindowRecoveryPolicy.RETRY_DELAY_MS);
        }}catch(Throwable e){
            // 异常也计入重试预算：有界重试，耗尽放弃。
            if(handler!=null&&recoveryRetryState.failed()){
                log.accept("RECOVERY_RETRY waits="+recoveryRetryState.waits()+" "+FrameworkAccess.reason(e));
                handler.postDelayed(recoveryRetry=()->recover(why),WindowRecoveryPolicy.RETRY_DELAY_MS);
            }else{
                try{synchronized(lock){abandonRecovery(new java.util.ArrayList<>(sessions),
                    "恢复异常耗尽："+FrameworkAccess.reason(e));}}
                catch(Throwable abandonFailure){log.accept("RECOVERY_ABANDON_FAILED "+FrameworkAccess.reason(abandonFailure));}
            }
        }
    }

    private String describe(Session s) {
        Geometry.Placement p = s.placement;
        return "taskId=" + s.taskId + " package=" + s.pkg + "\n"
            + (p == null ? "等待转场结束" : "逻辑=" + p.width() + "×" + p.height()
                + "；显示=" + Math.round(p.width() * p.scale()) + "×" + Math.round(p.height() * p.scale())
                + "；scale=" + p.scale())
            + "\n运行时长=" + (SystemClock.elapsedRealtime()-s.startedAt)/1000 + " 秒（无定时退出）"
            + "\n窗口配置=系统统一下发；普通应用无需作用域";
    }
    private void note(String value) { last = value; log.accept(value); report(value.split("：", 2)[0]); }
    private boolean backgroundImmersive(Session s){
        if(s==null||s.state().restoring())return false;
        try{synchronized(lock){Object display=a.call(s.task,"getDisplayContent");Object policy=a.call(display,"getDisplayPolicy");
            Object background=a.field(policy,"mTopFullscreenOpaqueWindowState");
            return background!=null&&a.call(background,"getTask")!=s.task
                &&(a.integer(background,"getRequestedVisibleTypes")&android.view.WindowInsets.Type.systemBars())==0;
        }}catch(Exception e){return false;}
    }
    private void fillFrame(Intent result,Session s){
        if(s==null||s.state().restoring()||s.placement==null)return;
        if(s.prioritySuspended){result.putExtra("systemOverlay",true).putExtra("presented",false).putExtra("inputPending",false);return;}
        Geometry.Placement p=s.placement;
        result.putExtra("token",s.token).putExtra("package",s.pkg).putExtra("taskId",s.taskId)
            .putExtra("frame",s.state().frame()).putExtra("x",p.x()).putExtra("y",p.y())
            .putExtra("width",p.width()*p.scale()).putExtra("height",p.height()*p.scale())
            .putExtra("scale",p.scale()).putExtra("normalScale",s.defaultScale).putExtra("appLandscape",s.landscape).putExtra("logicalW",p.width()).putExtra("logicalH",p.height())
            .putExtra("transitioning",s.state().transitioning()||s.rotation.active()||s.cover!=null).putExtra("fullTransition",s.state().fullTransition())
            .putExtra("transitionHandle",s.transitionHandle).putExtra("presented",s.presented&&!s.rotation.active()).putExtra("inputPending",entryInputPending(s)).putExtra("nativeHandle",true)
            .putExtra("barAlpha",s.barAlpha).putExtra("barColor",s.decoration==null?0xfff0f2f2:s.decoration.color()).putExtra("miniLarge",s.miniLarge)
            .putExtra("edgeHidden",s.edgeHidden).putExtra("edgeSide",s.edgeSide)
            .putExtra("edgeBarDragging",s.edgeBarDragging).putExtra("edgeBarCenterX",s.edgeBarCenterX).putExtra("edgeBarCenterY",s.edgeBarCenterY)
            .putExtra("edgeCenterY",s.miniPlacement==null?p.y()+p.height()*p.scale()/2:s.miniPlacement.y()+s.miniPlacement.height()*s.miniPlacement.scale()/2)
            .putExtra("muted",audio!=null&&audio.isMuted(s.uid));
        if(s.safeBounds!=null)result.putExtra("safeLeft",s.safeBounds.left).putExtra("safeTop",s.safeBounds.top)
            .putExtra("safeRight",s.safeBounds.right).putExtra("safeBottom",s.safeBounds.bottom).putExtra("placementMargin",s.placementMargin);
    }
    private void fillVisibleFrames(Intent result){
        result.putExtra("normalOccupied",normalOccupied());
        // 多个迷你窗同时挂着时，每个都要有自己的控制条；SystemUI 侧按 taskId 复用窗口。
        java.util.ArrayList<Intent> frames=new java.util.ArrayList<>();
        for(Session mini:pinned){
            if(mini.state().restoring())continue;
            Intent frame=new Intent().putExtra("protocol",Wire.PROTOCOL).putExtra("state","active")
                .putExtra("sequence",frameSequence);fillFrame(frame,mini);
            frames.add(frame);
        }
        result.putParcelableArrayListExtra("pinnedFrames",frames);
        // 旧宿主只认单个 pinnedFrame：保留第一个，避免升级时序里控制条整体消失。
        if(!frames.isEmpty())result.putExtra("pinnedFrame",frames.get(0));
    }
    private void frameReport(String event){
        Intent i=new Intent(Wire.RESULT).putExtra("protocol",Wire.PROTOCOL).putExtra("event",event)
            .putExtra("state","active").putExtra("sequence",++frameSequence);
        fillFrame(i,active);fillVisibleFrames(i);fillOpenWait(i);trackTouchGuard();
        if(!Wire.transmit(frameSink,i))frameSink=null;
    }
    private void environment(Intent out){
        synchronized(lock){try{
            Object focused=a.focused.invoke(root);String foreground="";
            if(focused!=null){Object top=a.call(focused,"topRunningActivity");if(top!=null)foreground=(String)a.field(top,"packageName");}
            out.putExtra("foreground",foreground);
            Object display=a.call(root,"getDefaultDisplay");
            Object ime=a.call(display,"getImeWindow");boolean visible=ime!=null&&a.bool(ime,"isVisible");
            Rect bounds=(Rect)a.call(display,"getBounds");
            Object state=a.call(a.call(display,"getInsetsStateController"),"getRawInsetsState");
            Insets insets=(Insets)a.call(state,"calculateInsets",new Class<?>[]{Rect.class,Rect.class,int.class,boolean.class},bounds,bounds,android.view.WindowInsets.Type.ime(),false);
            out.putExtra("imeVisible",visible).putExtra("imeTop",visible&&insets.bottom>0?bounds.bottom-insets.bottom:Integer.MAX_VALUE);
            Object focus=a.field(display,"mCurrentFocus");boolean system=false;
            if(focus!=null){android.view.WindowManager.LayoutParams attrs=(android.view.WindowManager.LayoutParams)a.field(focus,"mAttrs");
                String title=String.valueOf(attrs.getTitle());system=BackBridge.PACKAGE.equals(attrs.packageName)&&!title.startsWith("NativeComplements");
                out.putExtra("systemOverlayTitle",title);}
            boolean priority=sessions.stream().anyMatch(s->visible(s)&&s.prioritySuspended);
            out.putExtra("systemOverlay",system||priority);
        }catch(Exception e){out.putExtra("environmentError",FrameworkAccess.reason(e));}}
    }
    private boolean capabilityKnown,capabilityMultiWindow,capabilityFreeform;
    private static boolean validCapabilityRequest(String event,String requestId){
        return "STATUS".equals(event)&&requestId!=null&&!requestId.isEmpty()&&requestId.length()<=128;
    }
    /** Only a correlated STATUS probes current ATM flags; heartbeat cache is never an enable verdict. */
    void fillCapabilities(Intent out,String event,String requestId){
        boolean fresh=validCapabilityRequest(event,requestId);
        if(fresh){
            capabilityKnown=capabilityMultiWindow=capabilityFreeform=false;
            if(lock!=null&&atm!=null&&a!=null)try{synchronized(lock){
                Object multi=a.field(atm,"mSupportsMultiWindow"),freeform=a.field(atm,"mSupportsFreeformWindowManagement");
                if(multi instanceof Boolean m&&freeform instanceof Boolean f){
                    capabilityMultiWindow=m;capabilityFreeform=f;capabilityKnown=true;
                }
            }}catch(Exception|LinkageError error){log.accept("WINDOW_CAPABILITY_UNAVAILABLE "+FrameworkAccess.reason(error));}
            out.putExtra("requestId",requestId);
        }
        out.putExtra("capabilitiesKnown",capabilityKnown)
            .putExtra("supportsMultiWindow",capabilityMultiWindow).putExtra("supportsFreeform",capabilityFreeform)
            .putExtra("preflightReady",attached&&hooksReady);
    }
    private void report(String event){report(event,null);}
    private void report(String event,String requestId) {
        if (context == null) return;
        Session s = active;
        String state = s == null ? journal.getBaseFile().exists() ? "recovery" : "idle" : s.state().restoring() ? "recovery" : "active";
        String report = last + "\n\n" + capabilities() + (s == null ? "" : "\n" + describe(s));
        Session pending = pendingRecovery;
        Intent result = new Intent(Wire.RESULT).setPackage(Wire.PKG)
            .addFlags(Intent.FLAG_RECEIVER_REGISTERED_ONLY).putExtra("event", event)
            .putExtra("state", state).putExtra("report", report).putExtra("protocol",Wire.PROTOCOL)
            .putExtra("hasJournal",journal.getBaseFile().exists()).putExtra("endedTaskId",endedTaskId);
        fillCapabilities(result,event,requestId);
        result.putExtra("sequence",++frameSequence);
        result.putExtra("hostConnected",uiReady&&uiLease!=null&&uiLease.isBinderAlive()&&SystemClock.elapsedRealtime()-uiSeen<3000);
        result.putExtra("lastTouch",uiTouch);
        environment(result);
        Bundle transport=new Bundle();transport.putBinder("controlChannel",controlChannel);result.putExtras(transport);
        fillFrame(result,s);fillVisibleFrames(result);fillOpenWait(result);trackTouchGuard();
        result.putExtra("immersive",backgroundImmersive(s));
        if ("recovery".equals(state) && pending != null)
            result.putExtra("recoverPackage", pending.pkg).putExtra("recoverToken", pending.token)
                .putExtra("recoverComponent", pending.component);
        handler.post(() -> {
            try { context.sendBroadcast(result, Wire.PERMISSION,
                android.app.BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
                context.sendBroadcast(new Intent(result).setPackage(BackBridge.PACKAGE),null,
                    android.app.BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle()); }
            catch (Throwable e) { log.accept("RESULT_SEND_FAILED " + FrameworkAccess.reason(e)); }
        });
    }
}
