package dev.local.sunwindowdemo;

import android.content.Context;
import android.media.AudioManager;
import android.media.AudioPlaybackConfiguration;
import android.media.VolumeShaper;
import android.os.Handler;
import android.os.IBinder;
import android.os.IInterface;
import io.relimus.zflow.audio.core.MuteState;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.*;
import java.util.function.Consumer;

/** Per-UID mute using a separate native volume shaper, never the media stream volume.
 * Player volume, native duck/fade shapers and the user's volume setting stay intact.
 * All player IPC runs on the module worker, outside the WM lock.
 */
final class WindowAudio {
    // Dedicated positive shaper id; separate from Android's small system shaper ids.
    private static final int SHAPER_ID=0x5357;
    private enum Owner { WINDOW }
    private final AudioManager audio;
    private final Handler handler;
    private final Consumer<String> log;
    private final Method uid,id,player,apply;
    private final Object mute,reference,play,terminate;
    private final MuteState state=new MuteState();
    // Retain the exact IPlayer endpoint: neither piid nor a mutable config can route RELEASE.
    private final Map<MuteState.Player,IInterface> shapedObjects=new HashMap<>();
    // 释放失败的重试次数（按播放器）；超限才放弃记录，避免瞬时 IPC 失败
    // 把播放器永久留在静音状态且无人再试。
    private final Map<MuteState.Player,Integer> releaseAttempts=new HashMap<>();
    private static final int MAX_RELEASE_ATTEMPTS=5;
    private boolean registered;
    private final AudioManager.AudioPlaybackCallback callback=new AudioManager.AudioPlaybackCallback(){
        @Override public void onPlaybackConfigChanged(List<AudioPlaybackConfiguration> configs){
            // A queued callback can describe a player older than our last synchronous query.
            try{sync(audio.getActivePlaybackConfigurations());}
            catch(RuntimeException e){log.accept("WINDOW_AUDIO_SYNC_FAILED "+FrameworkAccess.reason(e));}
        }
    };
    // This helper executes only in hooked system_server, which may use these
    // archived API37 volume-shaper members; the app process never invokes them.
    @android.annotation.SuppressLint({"BlockedPrivateApi","SoonBlockedPrivateApi"})
    private WindowAudio(Context context,Handler worker,Consumer<String> logger)throws Exception{
        audio=context.getSystemService(AudioManager.class);handler=worker;log=logger;
        if(audio==null)throw new IllegalStateException("AudioManager missing");
        uid=AudioPlaybackConfiguration.class.getDeclaredMethod("getClientUid");
        id=AudioPlaybackConfiguration.class.getDeclaredMethod("getPlayerInterfaceId");
        player=AudioPlaybackConfiguration.class.getDeclaredMethod("getIPlayer");
        for(Method m:new Method[]{uid,id,player})m.setAccessible(true);
        Method configParcel=VolumeShaper.Configuration.class.getDeclaredMethod("toParcelable");
        Method operationParcel=VolumeShaper.Operation.class.getDeclaredMethod("toParcelable");
        configParcel.setAccessible(true);operationParcel.setAccessible(true);
        apply=player.getReturnType().getDeclaredMethod("applyVolumeShaper",configParcel.getReturnType(),operationParcel.getReturnType());
        apply.setAccessible(true);
        VolumeShaper.Configuration.Builder builder=new VolumeShaper.Configuration.Builder()
            .setDuration(1).setCurve(new float[]{0,1},new float[]{0,0});
        Method setId=builder.getClass().getDeclaredMethod("setId",int.class);setId.setAccessible(true);setId.invoke(builder,SHAPER_ID);
        mute=configParcel.invoke(builder.build());
        Constructor<VolumeShaper.Configuration> constructor=VolumeShaper.Configuration.class.getDeclaredConstructor(int.class);
        constructor.setAccessible(true);reference=configParcel.invoke(constructor.newInstance(SHAPER_ID));
        Class<?> operationBuilder=Class.forName("android.media.VolumeShaper$Operation$Builder");
        Constructor<?> createOperation=operationBuilder.getDeclaredConstructor();createOperation.setAccessible(true);
        Object operation=createOperation.newInstance();
        Method end=operationBuilder.getDeclaredMethod("terminate"),build=operationBuilder.getDeclaredMethod("build");
        end.setAccessible(true);build.setAccessible(true);end.invoke(operation);
        terminate=operationParcel.invoke(build.invoke(operation));
        play=operationParcel.invoke(VolumeShaper.Operation.PLAY);
    }
    static WindowAudio create(Context context,Handler handler,Consumer<String> log){
        try{WindowAudio result=new WindowAudio(context,handler,log);log.accept("WINDOW_AUDIO_READY native per-UID volume shaper");return result;}
        catch(Exception|LinkageError e){log.accept("WINDOW_AUDIO_UNAVAILABLE "+FrameworkAccess.reason(e));return null;}
    }
    boolean isMuted(int clientUid){return state.isMuted(clientUid);}
    // Existing controls own one shared per-UID demand; closing the last window clears it.
    boolean setMuted(int clientUid,boolean value){
        if(clientUid<android.os.Process.FIRST_APPLICATION_UID)return false;
        boolean hadDemand=state.isMuted(clientUid);
        try{
            if(value&&!registered){audio.registerAudioPlaybackCallback(callback,handler);registered=true;}
            List<AudioPlaybackConfiguration> configs=audio.getActivePlaybackConfigurations();
            state.setMuted(clientUid,Owner.WINDOW,value);
            boolean submitted=sync(configs);
            log.accept("WINDOW_AUDIO uid="+clientUid+" muted="+value+" submitted="+submitted);
            return submitted;
        }catch(RuntimeException e){
            // A failed observation must not drop another UID's existing demand or shaper.
            // 本次申请静音却连观察都失败：回滚刚写入的需求，避免 isMuted
            // 长期报 true 却没有任何 shaper、后续 sync 又反复尝试。
            if(!value){state.setMuted(clientUid,Owner.WINDOW,false);releaseUndemanded();}
            else if(!hadDemand){
                // 本次新需求没有落地（注册/观察失败）：回滚，避免
                // isMuted 长期报 true 却没有任何 shaper。
                // 此前已有的需求不受影响。
                state.setMuted(clientUid,Owner.WINDOW,false);
            }
            unregisterIfIdle();
            log.accept("WINDOW_AUDIO_FAILED "+FrameworkAccess.reason(e));return false;
        }
    }
    private void shape(MuteState.Player key,IInterface target,boolean value)throws Exception{
        if(target==null||!key.instance().equals(target.asBinder()))throw new IllegalStateException("Player endpoint missing or changed");
        // Like PlayerProxy, this is a one-way IPlayer call: success means IPC submission, not a mixer acknowledgement.
        apply.invoke(target,value?mute:reference,value?play:terminate);
    }
    private boolean release(MuteState.Player key){
        IInterface target=shapedObjects.get(key);
        try{
            shape(key,target,false);
            shapedObjects.remove(key);releaseAttempts.remove(key);
            state.committedRelease(key);
            return true;
        }catch(Exception e){
            // 端点已死：shaper 随播放器一起消失，放弃记录即可。
            // 端点还活着但 IPC 瞬时失败：保留 shaped 记录并排有界重试，
            // 否则状态被清掉后没人再发 terminate，播放器永久静音。
            boolean endpointAlive=target!=null&&target.asBinder()!=null&&target.asBinder().isBinderAlive()
                &&key.instance().equals(target.asBinder());
            int attempts=releaseAttempts.merge(key,1,Integer::sum);
            if(!endpointAlive||attempts>=MAX_RELEASE_ATTEMPTS){
                shapedObjects.remove(key);releaseAttempts.remove(key);
                state.committedRelease(key);
                log.accept("WINDOW_AUDIO_RELEASE_GIVEN_UP player="+key.playerId()
                    +" attempts="+attempts+" "+FrameworkAccess.reason(e));
            }else{
                log.accept("WINDOW_AUDIO_RELEASE_RETRY player="+key.playerId()
                    +" attempt="+attempts+" "+FrameworkAccess.reason(e));
                handler.postDelayed(()->{
                    if(!state.isMuted(key.uid())&&shapedObjects.containsKey(key))release(key);
                    unregisterIfIdle();
                },500L*attempts);
            }
            return false;
        }
    }
    private void releaseUndemanded(){
        for(MuteState.Player key:new ArrayList<>(shapedObjects.keySet()))if(!state.isMuted(key.uid()))release(key);
    }
    private boolean sync(List<AudioPlaybackConfiguration> configs){
        Map<Integer,MuteState.Player> livePlayers=new LinkedHashMap<>();
        Map<MuteState.Player,IInterface> liveObjects=new HashMap<>();
        boolean submitted=true;
        try{
            for(AudioPlaybackConfiguration config:configs){
                int playerId=(Integer)id.invoke(config),clientUid=(Integer)uid.invoke(config);
                IInterface target=(IInterface)player.invoke(config);
                IBinder binder=target==null?null:target.asBinder();
                if(binder==null){if(state.isMuted(clientUid))submitted=false;continue;}
                MuteState.Player key=new MuteState.Player(playerId,clientUid,binder);
                livePlayers.put(playerId,key);liveObjects.put(key,target);
            }
            for(MuteState.Op op:state.plan(livePlayers)){
                MuteState.Player key=op.player();
                if(op.kind()==MuteState.Op.Kind.MUTE){
                    IInterface target=liveObjects.get(key);
                    try{shape(key,target,true);shapedObjects.put(key,target);state.committedMute(key);}
                    catch(Exception e){submitted=false;log.accept("WINDOW_AUDIO_PLAYER_FAILED player="+key.playerId()+" "+FrameworkAccess.reason(e));}
                }else if(!release(key))submitted=false;
            }
        }catch(Exception e){submitted=false;releaseUndemanded();log.accept("WINDOW_AUDIO_SYNC_FAILED "+FrameworkAccess.reason(e));}
        unregisterIfIdle();
        return submitted;
    }
    private void unregisterIfIdle(){
        if(!state.shouldListen()&&registered){
            try{audio.unregisterAudioPlaybackCallback(callback);registered=false;}
            catch(RuntimeException e){log.accept("WINDOW_AUDIO_UNREGISTER_FAILED "+FrameworkAccess.reason(e));}
        }
    }
}
