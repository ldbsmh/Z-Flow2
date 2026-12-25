package dev.local.sunwindowdemo;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.os.*;
import java.util.*;
import io.relimus.zflow.contracts.*;

/** Android transport bound to one host environment. Task and input effects remain with the backend. */
public final class Engine implements WindowBackend {
    public static final Engine INSTANCE=new Engine();
    private static final long REPLY_TIMEOUT_MS=15_000;
    private static final int MAX_WAITING=16;
    private final Context context;
    private final Map<LaunchRequest,NotificationLaunch> notifications=Collections.synchronizedMap(new IdentityHashMap<>());
    private final Set<OpenHandle> waiting=Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
    private volatile boolean closed;
    public Engine(){context=null;}
    public Engine(Context host){Context app=host.getApplicationContext();context=app==null?host:app;}

    public static final class NotificationLaunch {
        public final PendingIntent launch;
        public final Intent fill;
        public NotificationLaunch(PendingIntent launch,Intent fill){this.launch=launch;this.fill=fill;}
    }
    public void prepareNotification(LaunchRequest request,NotificationLaunch launch){
        if(request==null)throw new IllegalArgumentException("request");
        synchronized(notifications){
            if(launch==null)notifications.remove(request);
            else{
                if(closed||notifications.size()>=MAX_WAITING&&!notifications.containsKey(request))throw new IllegalStateException("Notification preparation unavailable");
                notifications.put(request,launch);
            }
        }
    }
    public void discardNotification(LaunchRequest request){notifications.remove(request);}

    @Override public OpenHandle open(LaunchRequest request){return open(context,request);}
    @Override public OpenResult submit(LaunchRequest request){return open(request).getSubmissionResult();}
    /** Compatibility entry for existing Android callers; the actual request uses the same observation path. */
    public OpenResult submit(Context host,LaunchRequest request){return open(host,request).getSubmissionResult();}
    private OpenHandle open(Context host,LaunchRequest request){
        NotificationLaunch launch=notifications.remove(request);
        if(request==null||!request.isValid())return OpenObservation.finished(OpenResult.REJECTED);
        if(request.isNotification()&&(launch==null||launch.launch==null))return OpenObservation.finished(OpenResult.REJECTED);
        if(host==null||closed)return OpenObservation.finished(OpenResult.UNAVAILABLE);
        Handler handler=new Handler(Looper.getMainLooper());
        final OpenObservation[] holder=new OpenObservation[1];
        final Runnable[] deadline=new Runnable[1];
        OpenObservation observation=new OpenObservation(()->{
            handler.removeCallbacks(deadline[0]);waiting.remove(holder[0]);
        });
        holder[0]=observation;
        deadline[0]=()->observation.complete(OpenResult.TIMED_OUT);
        synchronized(waiting){
            if(closed)return OpenObservation.finished(OpenResult.UNAVAILABLE);
            if(waiting.size()>=MAX_WAITING)return OpenObservation.finished(OpenResult.REJECTED);
            waiting.add(observation);
        }
        ResultReceiver reply=new ResultReceiver(handler){
            @Override protected void onReceiveResult(int code,Bundle data){
                OpenResult result=data!=null&&data.getBoolean("superseded",false)?OpenResult.SUPERSEDED
                    :code==1?OpenResult.HANDLED:data!=null&&data.getBoolean("dispatched",false)
                    ?OpenResult.FAILED_AFTER_DISPATCH:data!=null&&data.containsKey("dispatched")
                    ?OpenResult.REJECTED:OpenResult.UNKNOWN;
                observation.complete(result);
            }
        };
        if(!handler.postDelayed(deadline[0],REPLY_TIMEOUT_MS)){
            observation.submitted(OpenResult.UNAVAILABLE);observation.complete(OpenResult.UNAVAILABLE);return observation;
        }
        try{
            if(request.isNotification())Wire.openNotification(host,request.getPackageName(),request.getUserId(),launch.launch,launch.fill,reply);
            else Wire.openApp(host,request.getPackageName(),request.getTaskId(),true,request.isMini(),request.getUserId(),reply);
            observation.submitted(OpenResult.SUBMITTED);
        }catch(RuntimeException|LinkageError failure){
            OpenResult result=request.isNotification()?OpenResult.FAILED_AFTER_DISPATCH:OpenResult.REJECTED;
            observation.submitted(result);observation.complete(result);
        }
        return observation;
    }
    @Override public void close(){
        List<OpenHandle> handles;
        synchronized(waiting){closed=true;handles=new ArrayList<>(waiting);}
        notifications.clear();handles.forEach(OpenHandle::close);
    }
    /**
     * 通知点击改道在 SystemUI 宿主进程内读取的宿主状态，对齐上游
     * NotificationWindow 直接读 SystemUiHost.live 的做法。app 侧只能经
     * Engine 门面访问（架构边界），实现都在 SystemUiHost。
     * 宿主未启动时一律未就绪/未知，调用方走原生，不吞点击。
     */
    public static boolean notificationHostReady(){
        SystemUiHost host=SystemUiHost.live;
        return host!=null&&host.ready();
    }
    public static boolean notificationBackendReady(){
        SystemUiHost host=SystemUiHost.live;
        return host!=null&&host.notificationBackendReady();
    }
    public static String notificationBackendState(){
        SystemUiHost host=SystemUiHost.live;
        return host==null?"no-host":host.notificationBackendState();
    }
    /** 前台任务 (包名,userId)；userId=-1 表示读不到。taskId/windowingMode 只作诊断。 */
    public static final class NotificationForeground {
        public final String packageName;
        public final int userId;
        public final int taskId;
        public final int windowingMode;
        NotificationForeground(String packageName,int userId,int taskId,int windowingMode){
            this.packageName=packageName;this.userId=userId;
            this.taskId=taskId;this.windowingMode=windowingMode;
        }
    }
    public static NotificationForeground notificationForeground(){
        SystemUiHost host=SystemUiHost.live;
        if(host==null)return null;
        SystemUiHost.ForegroundApp foreground=host.notificationForeground();
        return foreground==null?null:new NotificationForeground(
            foreground.pkg(),foreground.userId(),foreground.taskId(),foreground.windowingMode());
    }
    /** 上一次前台采样时的任务栈快照（判定日志用，区分全屏/迷你/分身现场）。 */
    public static String notificationForegroundDiagnostics(){
        SystemUiHost host=SystemUiHost.live;
        return host==null?"fgTasks=no-host":host.notificationForegroundDiagnostics();
    }
    public static void notificationOpenStarted(){
        SystemUiHost host=SystemUiHost.live;
        if(host!=null)host.notificationOpenStarted();
    }
    public static void notifySettingsChanged(Context context){
        context.sendBroadcast(new Intent(ConfigProvider.CHANGED).setPackage("com.android.systemui"),
            null,android.app.BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
    }
}
