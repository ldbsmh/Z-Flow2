package dev.local.sunwindowdemo;

import android.app.*;
import android.content.*;
import android.os.*;
import java.util.UUID;

final class Wire {
    static final String PKG = BuildConfig.MODULE_PACKAGE;
    static final String COMMAND = PKG + ".COMMAND", RESULT = PKG + ".RESULT";
    static final String PERMISSION = PKG + ".CONTROL";
    static final int PROTOCOL = 16;
    static final Binder LEASE = new Binder();
    static final String CHANNEL = PKG + ".frames.v16";
    static final int MESSAGE = IBinder.FIRST_CALL_TRANSACTION;
    private static volatile IBinder endpoint;
    private static java.util.function.Consumer<Intent> listener;
    private static Intent pendingFrame;
    private static boolean framePosted;
    private static final Handler main = new Handler(Looper.getMainLooper());
    private static final Binder FRAMES = new Binder(){
        @Override protected boolean onTransact(int code,Parcel data,Parcel reply,int flags) throws RemoteException {
            if(code!=MESSAGE)return super.onTransact(code,data,reply,flags);
            if(Binder.getCallingUid()!=1000)return false;
            data.enforceInterface(CHANNEL);
            Intent frame=Intent.CREATOR.createFromParcel(data);data.enforceNoDataAvail();
            if(frame.getIntExtra("protocol",0)!=PROTOCOL)return false;
            synchronized(Wire.class){
                pendingFrame=frame;
                if(!framePosted){framePosted=true;main.post(Wire::deliverFrame);}
            }
            return true;
        }
    };
    private static void deliverFrame(){
        Intent frame;
        synchronized(Wire.class){frame=pendingFrame;pendingFrame=null;framePosted=false;}
        if(listener!=null&&frame!=null)listener.accept(frame);
    }
    static void listen(java.util.function.Consumer<Intent> sink){listener=sink;if(sink==null){endpoint=null;synchronized(Wire.class){pendingFrame=null;}}}
    // Called only after the RESULT sender UID and protocol have been checked.
    static void acceptBackend(Intent i){Bundle b=i.getExtras();if(b!=null)endpoint=b.getBinder("controlChannel");}
    static boolean transmit(IBinder target,Intent i){
        if(target==null)return false;
        Parcel data=Parcel.obtain();
        try{data.writeInterfaceToken(CHANNEL);i.writeToParcel(data,0);return target.transact(MESSAGE,data,null,IBinder.FLAG_ONEWAY);}
        catch(RemoteException e){return false;}finally{data.recycle();}
    }
    static String token() { return "sunwindow5:" + UUID.randomUUID(); }
    // Checked on Binder input/control paths; compile once instead of on every String.matches.
    private static final java.util.regex.Pattern TOKEN=java.util.regex.Pattern.compile("sunwindow5:[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}");
    private static final java.util.regex.Pattern PACKAGE=java.util.regex.Pattern.compile("[A-Za-z][A-Za-z0-9_]*(\\.[A-Za-z0-9_]+)+");
    static boolean validToken(String value) {
        return value != null && TOKEN.matcher(value).matches();
    }
    static boolean allowedPackage(String value) {
        return value != null && PACKAGE.matcher(value).matches();
    }
    static void send(Context context, String op, String pkg, int taskId, String token, boolean landscape) {
        Intent i = new Intent(COMMAND).setPackage("android").putExtra("protocol", PROTOCOL)
            .putExtra("op", op).putExtra("package", pkg).putExtra("taskId", taskId)
            .putExtra("token", token).putExtra("landscape", landscape).putExtra("hideRecents",new Config(context).hideRecents());
        sendRequest(context,i);
    }
    static void openApp(Context context,String pkg,boolean wakeStep){
        openApp(context,pkg,-1,wakeStep,false);
    }
    /**
     * 打开窗口的客户端入口。
     *
     * @param taskId 目标任务；-1 表示当前前台任务（上游行为）。
     * @param mini   打开后直接进入迷你窗形态。多任务卡片上滑用的就是它：
     *               引擎在入场结束后把这条请求当成一次 MINI 控制指令执行，
     *               因此不需要客户端自己算时机再补一条指令。
     */
    static void openApp(Context context,String pkg,int taskId,boolean wakeStep,boolean mini){
        openApp(context,pkg,taskId,wakeStep,mini,0);
    }
    /**
     * @param userId 目标用户（工作资料 / 分身是 10、999 等）；主用户传 0。
     *               引擎按它挑选同用户的任务、启动时也按用户解析入口。
     */
    static void openApp(Context context,String pkg,int taskId,boolean wakeStep,boolean mini,int userId){
        openApp(context,pkg,taskId,wakeStep,mini,userId,null);
    }
    static void openApp(Context context,String pkg,int taskId,boolean wakeStep,boolean mini,int userId,ResultReceiver reply){
        Intent i=new Intent(COMMAND).setPackage("android").putExtra("protocol",PROTOCOL).putExtra("op","OPEN")
            .putExtra("package",pkg).putExtra("taskId",taskId).putExtra("token",token())
            .putExtra("userId",userId)
            .putExtra("wakeStep",wakeStep).putExtra("hideRecents",new Config(context).hideRecents());
        if(mini)i.putExtra("mini",true);
        if(reply!=null)i.putExtra("openReply",reply);
        sendRequest(context,i);
    }
    static void openNotification(Context context,String pkg,int userId,PendingIntent launch,Intent fill,ResultReceiver reply){
        if(!allowedPackage(pkg)||launch==null||!launch.isActivity())throw new IllegalArgumentException("notification activity");
        Intent request=new Intent(COMMAND).setPackage("android").putExtra("protocol",PROTOCOL).putExtra("op","OPEN")
            .putExtra("package",pkg).putExtra("taskId",-1).putExtra("token",token())
            // 通知所属用户（分身/工作资料不是 0）：引擎 START 按它校验任务，
            // 不带就会默认 0，分身通知在引擎侧被当成主用户任务拒绝。
            .putExtra("userId",userId)
            .putExtra("hideRecents",new Config(context).hideRecents()).putExtra("shortcutLaunch",launch)
            .putExtra("shortcutUser",launch.getCreatorUserHandle()).putExtra("openReply",reply).putExtra("notificationLaunch",true);
        if(fill!=null)request.putExtra("launchFillIn",new Intent(fill));
        sendRequest(context,request);
    }
    private static void sendRequest(Context context,Intent i){
        // 宿主（Z-Flow）与 SystemUI 都会发起请求：配置项两边都要带。
        // 原来只在 SystemUI 侧附带，宿主开窗时 endOnClose / keepEdgeAwake /
        // landscapeShareWindow 永远落在引擎默认值上，设置页等于假开关。
        Config config=new Config(context);
        i.putExtra("landscapeShareWindow",config.landscapeShareWindow())
            .putExtra("endOnClose",config.endOnClose()).putExtra("keepEdgeAwake",config.keepEdgeAwake())
            .putExtra("windowDim",config.windowDim()).putExtra("autoMinimizeOnOpen",config.autoMinimizeOnOpen());
        if(BackBridge.PACKAGE.equals(context.getPackageName())){
            i.putExtra("hostReady",SystemUiHost.live!=null&&SystemUiHost.live.ready());
        }
        Bundle b = new Bundle(); b.putBinder("lease", LEASE); if(listener!=null)b.putBinder("frameChannel",FRAMES); i.putExtras(b);
        // STATUS 是控制层恢复的命脉，不能只走广播：真机 2026-12-27
        // 密码解锁后 SCREEN_RESUME 广播帧 7.87 秒才投递到宿主，
        // 期间 poll 的 STATUS 响应同样排在广播队列里，白条手势
        // 等约 8 秒才恢复。已有 controlChannel 时直达引擎 binder，
        // 广播只作 endpoint 未知/已死的兜底。
        if("STATUS".equals(i.getStringExtra("op"))&&transmit(endpoint,i))return;
        if("STATUS".equals(i.getStringExtra("op")))endpoint=null;
        context.sendBroadcast(i, null, BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
    }
    static void send(Context c, String op) { send(c, op, PKG, -1, null, false); }
    static void control(Context c,String op,String token,float value,float x,float y) { control(c,op,token,-1,value,x,y); }
    static void control(Context c,String op,String token,int taskId,float value,float x,float y) {
        Intent i=new Intent(COMMAND).setPackage("android").putExtra("protocol",PROTOCOL)
            .putExtra("op",op).putExtra("token",token).putExtra("taskId",taskId).putExtra("scale",value).putExtra("x",x).putExtra("y",y);
        if(transmit(endpoint,i))return;
        endpoint=null;
        c.sendBroadcast(i,null,BroadcastOptions.makeBasic().setShareIdentityEnabled(true).toBundle());
    }
    static void notification(Context c, boolean active) {
        NotificationManager nm = c.getSystemService(NotificationManager.class);
        if (!active) { nm.cancel(5); return; }
        nm.createNotificationChannel(new NotificationChannel("test", "小窗测试恢复", NotificationManager.IMPORTANCE_LOW));
        Intent i = new Intent(Intent.ACTION_MAIN).setPackage(PKG)
            .addCategory(Intent.CATEGORY_LAUNCHER)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        PendingIntent p = PendingIntent.getActivity(c, 5, i, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);
        try {
            nm.notify(5, new Notification.Builder(c, "test")
                .setSmallIcon(android.R.drawable.ic_menu_revert).setContentTitle("小窗承载测试进行中")
                .setContentText("点击恢复原窗口；小窗无定时退出")
                .setContentIntent(p).setOngoing(true).build());
        } catch (SecurityException ignored) { /* The launcher entry still provides recovery. */ }
    }
}
