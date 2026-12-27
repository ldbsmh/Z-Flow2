package dev.local.sunwindowdemo;


import android.app.KeyguardManager;
import android.content.*;
import android.content.res.Configuration;
import android.graphics.PixelFormat;
import android.graphics.Color;
import android.os.Bundle;
import android.os.ResultReceiver;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.*;

import android.widget.*;
import java.util.ArrayList;
import java.util.List;

public final class SystemUiHost extends ContextWrapper implements ComponentCallbacks {
    static final int OVERLAY_TYPE=2017;
    // Called only inside hooked SystemUI (INTERNAL_SYSTEM_WINDOW), with exact API37 preflight.
    @android.annotation.SuppressLint("BlockedPrivateApi")
    static void trust(WindowManager.LayoutParams p){
        try{WindowManager.LayoutParams.class.getDeclaredMethod("setTrustedOverlay").invoke(p);}
        catch(Exception e){throw new IllegalStateException("trusted overlay preflight",e);}
    }
    static volatile SystemUiHost live;
    private boolean settingsReady;
    boolean ready(){return settingsReady&&!cleaned;}
    /**
     * 通知点击改道的后端就绪判定，对齐上游 notificationWindowReady 的
     * backendReady && state!="recovery"：上游 backendReady 在收到第一帧前为
     * false、conflict 时为 false；Z-Flow 引擎状态只有 idle/active/recovery，
     * 空串表示还没收到帧，同样视为未就绪（走原生，不吞点击）。
     */
    boolean notificationBackendReady(){
        return "idle".equals(backendState)||"active".equals(backendState);
    }
    String notificationBackendState(){return backendState;}
    /** 前台任务的 (包名,userId) 二元组；userId=-1 表示读不到。taskId/windowingMode 只进诊断日志。 */
    record ForegroundApp(String pkg,int userId,int taskId,int windowingMode){}
    private volatile String lastForegroundDiagnostics="fgTasks=not-sampled fgRaw=-1 active=-1 pinned=[]";
    String notificationForegroundDiagnostics(){return lastForegroundDiagnostics;}
    /**
     * 当前全屏前台应用，移植上游 SystemUiHost.notificationForegroundPackage：
     * getRunningTasks(3)，只跳过自家小窗任务，返回第一个 topActivity，
     * 异常/空返回 null。两处适配：Z-Flow 允许多个迷你窗并存，跳过集合是
     * activeTask + 全部 pinnedTasks（上游只有一个 pinnedTask）；且按用户
     * 要求做多用户/分身处理，返回 (包名,userId) 二元组——分身 QQ 在前台时
     * 主 QQ 通知不能只比包名误判 foreground-same（真机 2026-12-25）。
     * 不要改回按 windowingMode 反射跳过所有 freeform/pinned 任务的自创判定：
     * windowingMode 在这里只读进诊断日志，不参与判定。
     * 任务窗口取 10 而非上游的 3：Z-Flow 多个迷你窗并存时 active+多个
     * pinned 可能占满前 3 个，全屏前台在第 4 个之后，取 3 会误报前台
     * 未知走原生；语义仍是「第一个非自家小窗任务」，只是看得更远。
     * 诊断串带 fgRaw（getRunningTasks 原始返回数）与异常类名，区分
     * 「真的返回空」和「没采样/抛异常」；读不到仍返回 null 走原生，
     * foreground-same 语义不放松。
     */
    ForegroundApp notificationForeground(){
        try{
            // A normal window and a mini window can both sit above the fullscreen app.
            var tasks=getSystemService(android.app.ActivityManager.class).getRunningTasks(10);
            int raw=tasks==null?0:tasks.size();
            StringBuilder diag=new StringBuilder("fgTasks=[");
            ForegroundApp foreground=null;
            int shown=0;
            if(tasks!=null)for(var task:tasks){
                if(task.topActivity==null)continue;
                String pkg=task.topActivity.getPackageName();
                int userId=taskUserId(task);
                int mode=taskWindowingMode(task);
                if(shown<5){
                    if(shown>0)diag.append(',');
                    diag.append(pkg).append('#').append(task.taskId)
                        .append("/u").append(userId).append("/m").append(mode);
                    shown++;
                }
                if(foreground==null&&!(task.taskId>0&&(task.taskId==activeTask||pinnedTasks.contains(task.taskId))))
                    foreground=new ForegroundApp(pkg,userId,task.taskId,mode);
            }
            lastForegroundDiagnostics=diag.append("] fgRaw=").append(raw)
                .append(" active=").append(activeTask)
                .append(" pinned=").append(pinnedTasks).toString();
            return foreground;
        }catch(RuntimeException unavailable){
            lastForegroundDiagnostics="fgTasks=unavailable:"+unavailable.getClass().getSimpleName()
                +" fgRaw=-1 active="+activeTask+" pinned="+pinnedTasks;
            return null;
        }
    }
    /** RunningTaskInfo 的 userId 是隐藏字段（公开 SDK TaskInfo 没有），反射读，读不到 -1。 */
    private static int taskUserId(Object task){
        for(String name:new String[]{"userId","mUserId"}){
            try{
                java.lang.reflect.Field field=findField(task.getClass(),name);
                if(field!=null)return field.getInt(task);
            }catch(Exception ignored){}
        }
        return -1;
    }
    /** 只读诊断：任务的 windowingMode（1=全屏 2=画中画 5=自由窗），读不到 -1，不参与判定。 */
    private static int taskWindowingMode(Object task){
        try{
            java.lang.reflect.Field configuration=findField(task.getClass(),"configuration");
            if(configuration==null)return -1;
            Object config=configuration.get(task);
            if(config==null)return -1;
            java.lang.reflect.Field windowConfiguration=findField(config.getClass(),"windowConfiguration");
            if(windowConfiguration==null)return -1;
            Object wc=windowConfiguration.get(config);
            if(wc==null)return -1;
            Object mode=wc.getClass().getMethod("getWindowingMode").invoke(wc);
            return mode instanceof Integer value?value:-1;
        }catch(Exception ignored){return -1;}
    }
    private static java.lang.reflect.Field findField(Class<?> type,String name){
        for(Class<?> current=type;current!=null;current=current.getSuperclass()){
            try{
                java.lang.reflect.Field field=current.getDeclaredField(name);
                field.setAccessible(true);
                return field;
            }catch(NoSuchFieldException ignored){}
        }
        return null;
    }
    /** 通知改道派发前收起等待态，对齐上游 openNotification 的 cancelOpenWait。 */
    void notificationOpenStarted(){main.post(this::cancelOpenWait);}
    private final java.util.concurrent.ExecutorService settingsWorker=java.util.concurrent.Executors.newSingleThreadExecutor();
    private SystemUiHost(Context c){super(c);}
    // The target framework defines TYPE_STATUS_BAR_SUB_PANEL (2017); the public SDK IntDef omits it.
    @android.annotation.SuppressLint("WrongConstant")
    private static Context overlayContext(Context display){return display.createWindowContext(OVERLAY_TYPE,null);}
    static void start(Context c){
        if(live!=null)return;
        trust(new WindowManager.LayoutParams());
        Context display=c.createDisplayContext(c.getSystemService(android.hardware.display.DisplayManager.class).getDisplay(0));
        Context window=overlayContext(display);
        SystemUiHost host=new SystemUiHost(new android.view.ContextThemeWrapper(window,android.R.style.Theme_DeviceDefault_DayNight));
        live=host;
        try{host.initialize();}catch(Throwable failure){
            try{host.cleanup();}catch(Throwable cleanupFailure){failure.addSuppressed(cleanupFailure);}
            finally{if(live==host)live=null;connected=false;}
            android.util.Log.e("NativeComplements","HOST_START_FAILED",failure);
        }
    }
    private final BroadcastReceiver settingsReceiver=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
        try{if(getSentFromUid()==getPackageManager().getApplicationInfo(Wire.PKG,0).uid){
            loadSettings();
        }}catch(Exception ignored){}
    }};
    private int settingsFailures;
    private void loadSettings(){settingsWorker.execute(()->{
        try{android.os.Bundle b=getContentResolver().call(android.net.Uri.parse("content://"+ConfigProvider.AUTHORITY),"read",null,null);
            if(b==null)throw new IllegalStateException("empty settings");
            ConfigProvider.copy(b,config.prefs);
            if(settingsFailures>0)android.util.Log.i("NativeComplements","SETTINGS_READ_RECOVERED");
            settingsFailures=0;
            main.post(()->{settingsReady=true;reloadSettings();});
        }catch(Exception e){
            // The module process may be stopped (force-stop/stay-stopped, task cleaners). The host keeps the
            // last complete snapshot already copied into its own preferences.
            boolean cached;
            try{cached=!config.prefs.getAll().isEmpty();}catch(RuntimeException locked){cached=false;}
            if(settingsFailures++==0)android.util.Log.w("NativeComplements","SETTINGS_READ_FAILED cached="+cached,e);
            boolean usable=cached;long delay=Math.min(60_000L,3000L<<Math.min(settingsFailures-1,5));
            main.post(()->{if(!cleaned&&!settingsReady&&usable){settingsReady=true;reloadSettings();}});
            main.postDelayed(()->{if(!cleaned)loadSettings();},delay);
        }
    });}
    /* STATUS carries foreground/IME/overlay state used by overlay occlusion rules,
     * so it polls at 750ms while interactive. Screen off stops until SCREEN_ON/USER_PRESENT.
     * 亮屏过渡期 isInteractive 可能短暂为 false（指纹快速解锁时广播与交互态
     * 翻转先后不保证）：旧逻辑此时 polling=false 永久终止，解锁帧若再被
     * keyguard 采样隐藏，控制层就永久缺席、手势全丢（真机 2026-12-27）。
     * 现在非交互只重试，停 poll 只由 SCREEN_OFF 处理负责。 */
    private boolean polling;
    private final Runnable poll=new Runnable(){public void run(){
        switch(ScreenResync.poll(cleaned,getSystemService(android.os.PowerManager.class).isInteractive())){
            case STOP->polling=false;
            case RETRY->main.postDelayed(this,ScreenResync.POLL_RETRY_MS);
            case SEND->{Wire.send(SystemUiHost.this,"STATUS");main.postDelayed(this,ScreenResync.POLL_INTERVAL_MS);}
        }
    }};
    private void resumePoll(){if(cleaned||polling)return;polling=true;main.post(poll);}
    /* 亮屏/解锁后延迟复查 STATUS：覆盖 keyguardLocked 采样滞后、引擎
     * SCREEN_RESUME 帧在解锁前到达被隐藏等时序，之后靠 poll 持续兜底。
     * generation 让 SCREEN_OFF 能作废尚未执行的复查。 */
    private int resyncGeneration;
    private void scheduleResync(){
        int generation=++resyncGeneration;
        for(long delay:ScreenResync.RESYNC_DELAYS_MS)main.postDelayed(()->{
            if(!cleaned&&generation==resyncGeneration)Wire.send(this,"STATUS");
        },delay);
    }
    /* 周期对账看门狗（第二轮自愈）：不依赖 SCREEN_ON/USER_PRESENT
     * 广播或任何单帧。广播延迟/乱序/丢失、迟到 SCREEN_OFF 停掉
     * poll、poll 抛异常后 polling 标志卡 true、STATUS 响应被
     * sequence/陈旧采样吞掉，任一单点失效后这里都能发现「亮屏
     * 解锁、有窗口、控制层却没呈现」持续成立并强制重同步。
     * Handler 回调不持唤醒锁：息屏时 CPU 休眠、回调自然延后到
     * 亮屏，采样又以 interactive/locked 为门，不会误触发。 */
    private final ScreenResync.Watchdog controlsWatchdog=new ScreenResync.Watchdog();
    private long lastFrameAt=-1L;
    private boolean lastFrameTransitioning,lastFrameInputPending,lastFramePresented;
    private long watchdogPendingSince=-1L;
    private final Runnable controlsWatchdogTick=new Runnable(){public void run(){
        try{watchdogSample();}catch(Throwable error){
            android.util.Log.e("NativeComplements","CONTROLS_WATCHDOG_FAILED",error);
        }finally{
            if(!cleaned)main.postDelayed(this,ScreenResync.Watchdog.INTERVAL_MS);
        }
    }};
    private boolean expectedControlsPresenting(){
        if("active".equals(backendState)&&(controls==null||!controls.presenting()))return false;
        for(int taskId:pinnedTasks){
            WindowControls mini=minis.get(taskId);
            if(mini==null||!mini.presenting())return false;
        }
        return true;
    }
    private void watchdogSample(){
        if(cleaned||controls==null)return;
        long now=SystemClock.elapsedRealtime();
        boolean interactive=getSystemService(android.os.PowerManager.class).isInteractive();
        boolean locked=getSystemService(KeyguardManager.class).isKeyguardLocked();
        boolean expected="active".equals(backendState)||!pinnedTasks.isEmpty();
        boolean presenting=expected&&expectedControlsPresenting();
        boolean frameFresh=lastFrameAt>=0&&now-lastFrameAt<=2000L;
        boolean suppressed=screenshotVisible||frameFresh&&(systemFocus
            ||lastFrameTransitioning&&!lastFrameInputPending
            ||!lastFramePresented&&!lastFrameInputPending);
        if(!controlsWatchdog.sample(now,cleaned,interactive,locked,expected,presenting,suppressed))return;
        android.util.Log.i("NativeComplements","CONTROLS_WATCHDOG_TRIGGER missingMs="
            +controlsWatchdog.missingDuration(now)+" state="+backendState
            +" activeTask="+activeTask+" pinned="+pinnedTasks+" polling="+polling
            +" lastFrameAgeMs="+(lastFrameAt<0?-1:now-lastFrameAt)
            +" systemBlocked="+(screenshotVisible||systemFocus)
            +" transitioning="+lastFrameTransitioning+" presented="+lastFramePresented);
        watchdogPendingSince=now;
        // 重启 poll 链（可能已被迟到 SCREEN_OFF 停掉或异常后卡死），
        // 清 sequence 门（引擎重连序号重置/乱序帧吞恢复帧），再强制
        // STATUS 并延迟复查；合法抑制仍由帧处理路径把关，不强行呈现。
        main.removeCallbacks(poll);polling=false;resumePoll();
        controls.resetSequence();
        for(WindowControls c:minis.values())c.resetSequence();
        Wire.send(this,"STATUS");
        scheduleResync();
    }
    private void reloadSettings(){
        if(cleaned)return;
        // 快照刚更新：露出比例等只影响摆位的设置要就地重排，不必等引擎再发一帧。
        if(controls!=null)controls.relayout();
        for(WindowControls c:minis.values())c.relayout();
        refresh();Wire.send(this,"STATUS");
    }
    private final Runnable reload=this::reloadSettings;
    private boolean screenshotVisible,systemFocus,immersive;
    private String systemOverlayTitle="";
    private android.window.OnBackInvokedDispatcher openWaitDispatcher;
    private final android.window.OnBackInvokedCallback openWaitBack=this::cancelOpenWait;
    private void syncControlsOcclusion(){
        if(controls==null)return;
        for(WindowControls c:minis.values())c.normalOcclusion(controls.contentOcclusion());
    }
    void controlsChanged(){main.post(()->{syncControlsOcclusion();publish(false);});}
    /**
     * 迷你窗帧列表：新协议是 pinnedFrames，旧引擎只发 pinnedFrame，两者都认。
     * 不按 backendState 门控：只有迷你窗、没有默认窗时引擎 state=idle，
     * 但 fillVisibleFrames 照样把 pinnedFrames 发出来；旧代码 idle 时整份
     * 丢弃，pinnedTasks 被清空，前台检测把自家迷你窗当全屏前台，
     * 迷你窗控制条也被 retainMinis 收掉。引擎发什么就认什么。
     */
    static java.util.ArrayList<Intent> pinnedFramesOf(Intent i){
        java.util.ArrayList<Intent> frames=i.getParcelableArrayListExtra("pinnedFrames",Intent.class);
        if(frames!=null)return frames;
        java.util.ArrayList<Intent> one=new java.util.ArrayList<>(1);
        Intent single=i.getParcelableExtra("pinnedFrame",Intent.class);
        if(single!=null)one.add(single);
        return one;
    }
    private java.util.ArrayList<Intent> framesOf(Intent i){return pinnedFramesOf(i);}
    private boolean publishedImmersive;
    private int activeTask=-1;
    /** 所有挂着的迷你窗任务号，用于跳过浮动窗口找真正的前台应用。 */
    private final java.util.Set<Integer> pinnedTasks=new java.util.HashSet<>();
    private final android.os.Binder dropChannel=new android.os.Binder(){
        @Override protected boolean onTransact(int code,android.os.Parcel data,android.os.Parcel reply,int flags) throws android.os.RemoteException {
            if(code<android.os.IBinder.FIRST_CALL_TRANSACTION||code>android.os.IBinder.FIRST_CALL_TRANSACTION+3)return super.onTransact(code,data,reply,flags);
            try{if(android.os.Binder.getCallingUid()!=getPackageManager().getApplicationInfo(BackBridge.PACKAGE,0).uid)return false;}
            catch(Exception e){return false;}
            data.enforceInterface(BackBridge.CHANNEL);
            if(code==android.os.IBinder.FIRST_CALL_TRANSACTION+3){
                boolean shown=data.readBoolean();data.enforceNoDataAvail();
                main.post(()->{screenshotVisible=shown;updateOverlayPriority();if(!shown)refresh();});return true;
            }
            return false; // Retired gesture Binder operations never open or admit a task.
        }
    };
    static volatile boolean connected;
    private final Handler main=new Handler(Looper.getMainLooper());
    private Config config;
    private WindowManager wm;
    private View openWait;
    private ImageView openWaitIcon;
    private final OpenWaitState openWaitState=new OpenWaitState();
    private WindowControls controls;
    /** 每个迷你窗一个控制条，按 taskId 复用；引擎允许多个迷你窗并存。 */
    private final java.util.Map<Integer,WindowControls> minis=new java.util.LinkedHashMap<>();
    private WindowControls miniFor(int taskId){
        WindowControls c=minis.get(taskId);
        if(c==null){c=new WindowControls(this);minis.put(taskId,c);}
        return c;
    }
    /** 控制层当前是否真在呈现手势面，只用于隐藏/恢复转换的诊断日志去重。 */
    private boolean controlsPresenting;
    private void hideControls(){
        if(controls!=null)controls.hide();
        for(WindowControls c:minis.values())c.hide();
        controlsPresenting=false;
    }
    /**
     * 报文里没有的迷你窗要收起，实例留着复用（下一个迷你窗常常还是同一个应用）。
     *
     * 注意不能调 close()：那是“关闭小窗”指令，会把用户窗口真关掉。
     * 窗口本身已经被 hide() 移除，这里只是控制实例数量，避免 taskId 不断变化时无限增长。
     */
    private static final int MAX_MINI_CONTROLS=8;
    private void retainMinis(java.util.Set<Integer> live){
        for(java.util.Map.Entry<Integer,WindowControls> e:new java.util.ArrayList<>(minis.entrySet()))
            if(!live.contains(e.getKey()))e.getValue().hide();
        while(minis.size()>MAX_MINI_CONTROLS){
            Integer drop=null;
            for(Integer id:minis.keySet())if(!live.contains(id)){drop=id;break;}
            if(drop==null)break;
            minis.remove(drop);
        }
    }
    private int suggestionImeTop=Integer.MAX_VALUE;
    private volatile String backendState="";
    private final BroadcastReceiver backendReceiver=new BroadcastReceiver(){public void onReceive(Context c,Intent i){
        if(getSentFromUid()!=1000||i.getIntExtra("protocol",0)!=Wire.PROTOCOL)return;
        Wire.acceptBackend(i);receiveFrame(i);
    }};
    private void receiveFrame(Intent i){
        if(cleaned||controls==null)return;
        backendState=i.getStringExtra("state");
        lastFrameAt=SystemClock.elapsedRealtime();
        lastFrameTransitioning=i.getBooleanExtra("transitioning",false);
        lastFrameInputPending=i.getBooleanExtra("inputPending",false);
        lastFramePresented=i.getBooleanExtra("presented",false);
        updateOpenWait(i);
        if(i.hasExtra("foreground")){foreground=i.getStringExtra("foreground");keyboard=i.getBooleanExtra("imeVisible",false);systemFocus=i.getBooleanExtra("systemOverlay",false);
            systemOverlayTitle=i.getStringExtra("systemOverlayTitle");
            suggestionImeTop=i.getIntExtra("imeTop",Integer.MAX_VALUE);
            updateOverlayPriority();controls.imeTop(suggestionImeTop);
            for(WindowControls c:minis.values())c.imeTop(suggestionImeTop);refresh();}
        if(i.hasExtra("immersive"))immersive=i.getBooleanExtra("immersive",false);
        activeTask="active".equals(backendState)?i.getIntExtra("taskId",-1):-1;
        java.util.ArrayList<Intent> pinnedFrames=framesOf(i);
        pinnedTasks.clear();
        for(Intent frame:pinnedFrames){int id=frame.getIntExtra("taskId",-1);if(id>0)pinnedTasks.add(id);}
        publish(false);
        if(watchdogPendingSince>=0&&!"active".equals(backendState)&&pinnedTasks.isEmpty()){
            android.util.Log.i("NativeComplements","CONTROLS_WATCHDOG_RESOLVED afterMs="
                +(SystemClock.elapsedRealtime()-watchdogPendingSince)+" state="+backendState);
            watchdogPendingSince=-1L;
        }
        boolean interactive=getSystemService(android.os.PowerManager.class).isInteractive();
        boolean locked=getSystemService(KeyguardManager.class).isKeyguardLocked();
        try{if(!ScreenResync.presentingAllowed(interactive,locked)){
            if(controlsPresenting)android.util.Log.i("NativeComplements","CONTROLS_HIDDEN reason="+(interactive?"keyguard":"screen-off")
                +" seq="+i.getLongExtra("sequence",0)+" state="+backendState+" event="+i.getStringExtra("event"));
            hideControls();
        }else {controls.update(i);
            syncControlsOcclusion();
            java.util.Set<Integer> live=new java.util.HashSet<>();
            for(Intent frame:pinnedFrames){
                int id=frame.getIntExtra("taskId",-1);
                if(id<=0)continue;
                live.add(id);miniFor(id).update(frame);
            }
            retainMinis(live);
            syncControlsOcclusion();
            boolean presenting=controls.presenting();
            if(!presenting)for(WindowControls c:minis.values())if(c.presenting()){presenting=true;break;}
            if(presenting&&!controlsPresenting)android.util.Log.i("NativeComplements","CONTROLS_RESTORED seq="+i.getLongExtra("sequence",0)
                +" state="+backendState+" frame="+i.getStringExtra("frame")+" pinned="+live.size()
                +" systemBlocked="+(screenshotVisible||systemFocus)+" event="+i.getStringExtra("event"));
            controlsPresenting=presenting;
            if(watchdogPendingSince>=0&&expectedControlsPresenting()
                    &&("active".equals(backendState)||!pinnedTasks.isEmpty())){
                android.util.Log.i("NativeComplements","CONTROLS_WATCHDOG_RECOVERED afterMs="
                    +(SystemClock.elapsedRealtime()-watchdogPendingSince)
                    +" seq="+i.getLongExtra("sequence",0)+" state="+backendState
                    +" frame="+i.getStringExtra("frame")+" pinned="+live.size());
                watchdogPendingSince=-1L;
            }
        }}catch(RuntimeException e){hideControls();android.util.Log.e("NativeComplements","overlay controls failed",e);}
        if(i.getStringExtra("event")!=null&&(i.getStringExtra("event").endsWith("FAILED")||"BLOCKED".equals(i.getStringExtra("event"))))Toast.makeText(this,WindowPolicy.failureMessage(i.getStringExtra("report")),Toast.LENGTH_SHORT).show();
    }
    private List<AppCatalog.App> all=List.of();
    private String foreground="";
    private boolean keyboard,cleaned;
    private final SharedPreferences.OnSharedPreferenceChangeListener prefListener=(p,k)->{main.removeCallbacks(reload);main.post(reload);};
    private final BroadcastReceiver screenReceiver=new BroadcastReceiver(){
        public void onReceive(Context c,Intent i){
            android.util.Log.i("NativeComplements","SCREEN_EVENT action="+i.getAction()
                +" interactive="+getSystemService(android.os.PowerManager.class).isInteractive()
                +" locked="+getSystemService(KeyguardManager.class).isKeyguardLocked()
                +" polling="+polling+" presenting="+controlsPresenting+" state="+backendState);
            if(Intent.ACTION_SCREEN_ON.equals(i.getAction())){resumePoll();scheduleResync();return;}
            cancelOpenWait();if(controls!=null)hideControls();refresh();Wire.send(SystemUiHost.this,"STATUS");
            if(Intent.ACTION_SCREEN_OFF.equals(i.getAction())){main.removeCallbacks(poll);polling=false;resyncGeneration++;}
            else{resumePoll();scheduleResync();}
        }
    };
    private final BroadcastReceiver packageReceiver=new BroadcastReceiver(){public void onReceive(Context c,Intent i){loadApps();}};
    private int catalogGeneration;
    private final Runnable iconsReloaded=()->main.post(()->{if(!cleaned)loadApps();});
    private void initialize() {
        cleaned=false;connected=true;live=this;
        Config.hostPreferences=getSharedPreferences(Config.HOST_PREFERENCES,Context.MODE_PRIVATE);
        config=new Config(this);wm=getSystemService(WindowManager.class);
        controls=new WindowControls(this);
        Wire.listen(this::receiveFrame);
        registerReceiver(backendReceiver,new IntentFilter(Wire.RESULT),null,main,Context.RECEIVER_EXPORTED);
        Wire.send(this,"STATUS");
        config.prefs.registerOnSharedPreferenceChangeListener(prefListener);
        IntentFilter screen=new IntentFilter(Intent.ACTION_SCREEN_OFF);screen.addAction(Intent.ACTION_USER_PRESENT);screen.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screenReceiver,screen,Context.RECEIVER_NOT_EXPORTED);
        IntentFilter pkgs=new IntentFilter(Intent.ACTION_PACKAGE_ADDED);pkgs.addAction(Intent.ACTION_PACKAGE_REMOVED);pkgs.addAction(Intent.ACTION_PACKAGE_CHANGED);pkgs.addDataScheme("package");
        registerReceiver(packageReceiver,pkgs,Context.RECEIVER_NOT_EXPORTED);
        registerReceiver(settingsReceiver,settingsFilter(),null,main,Context.RECEIVER_EXPORTED);
        getApplicationContext().registerComponentCallbacks(this);
        dev.local.sunwindowdemo.features.iconlayers.IconAssets.onReload(iconsReloaded);
        dev.local.sunwindowdemo.features.iconlayers.IconAssets.connect(getApplicationContext());
        loadApps();loadSettings();resumePoll();
        main.removeCallbacks(controlsWatchdogTick);
        main.postDelayed(controlsWatchdogTick,ScreenResync.Watchdog.INTERVAL_MS);
    }
    private void loadApps() {
        int generation=++catalogGeneration;
        new Thread(()->{
            List<AppCatalog.App> apps=AppCatalog.load(this);
            main.post(()->{
                if(!connected||cleaned||generation!=catalogGeneration)return;all=apps;
                if(openWaitIcon!=null)for(AppCatalog.App app:apps)if(app.pkg.equals(openWaitState.packageName())){openWaitIcon.setImageDrawable(app.icon);break;}
                refresh();
            });
        },"window-app-catalog").start();
    }
    private void updateOverlayPriority(){
        for(View overlay:new View[]{openWait})if(overlay!=null&&overlay.getLayoutParams() instanceof WindowManager.LayoutParams p){
            int mask=WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE|WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE;
            int next=screenshotVisible||systemFocus?p.flags|mask:p.flags&~mask;
            if(next!=p.flags){p.flags=next;try{wm.updateViewLayout(overlay,p);}catch(RuntimeException ignored){}}
        }
        if(controls!=null)controls.systemOverlay(screenshotVisible||systemFocus);
        for(WindowControls c:minis.values())c.systemOverlay(screenshotVisible||systemFocus);
    }
    private int dp(float value){return (int)(value*getResources().getDisplayMetrics().density+.5f);}
    private WindowManager.LayoutParams params(int width,int height,int flags) {
        WindowManager.LayoutParams p=new WindowManager.LayoutParams(width,height,OVERLAY_TYPE,flags,PixelFormat.TRANSLUCENT);
        p.setFitInsetsTypes(0);p.setTitle("NativeComplements-window-menu");trust(p);return p;
    }
    /** 宿主状态广播：截图优先级通道（dropChannel binder）与沉浸标记，只发给 SystemUI 自己的接收器。 */
    static final String STATE=Wire.PKG+".window.STATE";
    private void refresh() {
        publish(false);
    }
    private void remove(View v){try{if(wm!=null)wm.removeViewImmediate(v);}catch(RuntimeException ignored){}}
    void publish(boolean force){
        if(!force&&publishedImmersive==immersive)return;
        publishedImmersive=immersive;
        Intent state=new Intent(STATE).setPackage(BackBridge.PACKAGE).putExtra("immersive",immersive);
        android.os.Bundle extras=new android.os.Bundle();extras.putBinder("dropChannel",dropChannel);state.putExtras(extras);
        sendBroadcast(state,null,android.app.BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
    }
    private IntentFilter settingsFilter(){IntentFilter filter=new IntentFilter(ConfigProvider.CHANGED);return filter;}
    private void updateOpenWait(Intent frame){
        if(!frame.hasExtra("waitingOpen"))return;
        String token=frame.getStringExtra("waitingToken"),pkg=frame.getStringExtra("waitingPackage");
        boolean waiting=frame.getBooleanExtra("waitingOpen",false);
        boolean valid=Wire.validToken(token)&&Wire.allowedPackage(pkg);
        boolean permitted=waiting&&valid&&ready()&&getSystemService(android.os.PowerManager.class).isInteractive()
            &&!getSystemService(KeyguardManager.class).isKeyguardLocked();
        OpenWaitState.Change change=openWaitState.update(true,waiting,valid,permitted,token,pkg);
        if(change==OpenWaitState.Change.KEEP)return;
        removeOpenWait();
        if(change==OpenWaitState.Change.HIDE)return;
        FrameLayout outside=new FrameLayout(this){
            @Override public boolean dispatchKeyEvent(KeyEvent event){
                if(event.getKeyCode()==KeyEvent.KEYCODE_BACK){if(event.getAction()==KeyEvent.ACTION_UP)cancelOpenWait();return true;}
                return super.dispatchKeyEvent(event);
            }
        };
        outside.setOnClickListener(v->cancelOpenWait());
        LinearLayout card=new LinearLayout(this);card.setOrientation(LinearLayout.VERTICAL);card.setGravity(Gravity.CENTER);card.setPadding(dp(32),dp(28),dp(32),dp(28));
        boolean dark=(getResources().getConfiguration().uiMode&Configuration.UI_MODE_NIGHT_MASK)==Configuration.UI_MODE_NIGHT_YES;
        android.graphics.drawable.GradientDrawable background=new android.graphics.drawable.GradientDrawable();
        background.setColor(dark?0xff171717:0xfff0f0f0);background.setCornerRadius(dp(24));card.setBackground(background);card.setOnClickListener(v->{});
        ImageView icon=new ImageView(this);openWaitIcon=icon;String label="";
        for(AppCatalog.App app:all)if(pkg.equals(app.pkg)){icon.setImageDrawable(app.icon);label=app.label;break;}
        icon.setContentDescription(label);card.addView(icon,new LinearLayout.LayoutParams(dp(64),dp(64)));
        ProgressBar progress=new ProgressBar(this);LinearLayout.LayoutParams indicator=new LinearLayout.LayoutParams(dp(28),dp(28));indicator.topMargin=dp(20);card.addView(progress,indicator);
        TextView text=new TextView(this);text.setText("正在打开…");text.setTextSize(14);text.setTextColor(dark?Color.WHITE:Color.BLACK);
        LinearLayout.LayoutParams caption=new LinearLayout.LayoutParams(-2,-2);caption.topMargin=dp(12);card.addView(text,caption);
        outside.addView(card,new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER));
        outside.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener(){
            public void onViewAttachedToWindow(View view){openWaitDispatcher=view.findOnBackInvokedDispatcher();if(openWaitDispatcher!=null)openWaitDispatcher.registerOnBackInvokedCallback(android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT,openWaitBack);}
            public void onViewDetachedFromWindow(View view){if(openWaitDispatcher!=null){openWaitDispatcher.unregisterOnBackInvokedCallback(openWaitBack);openWaitDispatcher=null;}}
        });
        WindowManager.LayoutParams params=params(-1,-1,WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN);
        params.setTitle("NativeComplements-opening");params.windowAnimations=0;openWait=outside;
        try{wm.addView(outside,params);updateOverlayPriority();}
        catch(RuntimeException failure){hideOpenWait();}
        main.postDelayed(()->{if(openWaitState.timeoutMatches(token))cancelOpenWait();},13000);
    }
    private void removeOpenWait(){
        if(openWait!=null){remove(openWait);openWait=null;}
        openWaitIcon=null;updateOverlayPriority();
    }
    private void hideOpenWait(){openWaitState.hide();removeOpenWait();}
    private void cancelOpenWait(){
        OpenWaitState.Request request=openWaitState.cancel();removeOpenWait();
        if(request!=null)Wire.send(this,"CANCEL_OPEN",request.pkg(),-1,request.token(),false);
    }
    @Override public void onConfigurationChanged(Configuration c){cancelOpenWait();refresh();Wire.send(this,"STATUS");}
    @Override public void onLowMemory(){}
    private void cleanup(){if(cleaned)return;dev.local.sunwindowdemo.features.iconlayers.IconAssets.removeOnReload(iconsReloaded);cancelOpenWait();settingsWorker.shutdownNow();try{getApplicationContext().unregisterComponentCallbacks(this);}catch(RuntimeException ignored){}for(BroadcastReceiver receiver:new BroadcastReceiver[]{settingsReceiver,backendReceiver,screenReceiver,packageReceiver})try{unregisterReceiver(receiver);}catch(RuntimeException ignored){}if(controls!=null){controls.close();}for(WindowControls c:minis.values())c.close();minis.clear();Wire.listen(null);cleaned=true;connected=false;if(live==this)live=null;main.removeCallbacks(controlsWatchdogTick);main.removeCallbacksAndMessages(null);publish(true);if(config!=null)config.prefs.unregisterOnSharedPreferenceChangeListener(prefListener);}
}
