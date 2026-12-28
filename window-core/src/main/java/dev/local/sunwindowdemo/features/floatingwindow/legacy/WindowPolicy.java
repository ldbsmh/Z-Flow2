package dev.local.sunwindowdemo;

/** Shared, framework-independent geometry and orientation decisions. */
public final class WindowPolicy {
    public static boolean nativeForeground(boolean sameTask,String beforePackage,String targetPackage,
            int beforeUser,int targetUser,boolean sameDisplay,int mode,boolean owned){
        return sameTask&&beforePackage!=null&&beforePackage.equals(targetPackage)
            &&beforeUser==targetUser&&sameDisplay&&mode==1&&!owned;
    }
    /** The start targets the exact fullscreen task that a focused floating window was covering before the start. */
    public static boolean coveredFullscreen(boolean coveredTarget,boolean sameDisplay){
        return coveredTarget&&sameDisplay;
    }
    /** Background touch gate behind a normal window: during its entry/transition (capped), then a short grace
     * while SystemUI re-shows the outside-dismiss overlays. Times share one monotonic clock. */
    public static boolean startsTouchGuard(boolean sameOwner,boolean guarded,boolean reported){
        return guarded&&(!reported||!sameOwner);
    }
    public static boolean backgroundTouchGuard(boolean shown,boolean entering,boolean reported,long since,long graceUntil,long now,long max){
        if(!shown)return false;
        if(entering)return now-(reported?since:now)<max;
        return now<graceUntil;
    }
    public static boolean autoMini(boolean enabled,boolean different,boolean sameToken,String previousForm,boolean validMini){
        return enabled&&different&&!sameToken&&"normal".equals(previousForm)&&!validMini;
    }
    public static boolean entryBusy(boolean animating,int relativeRotation){return animating||relativeRotation!=0;}
    public static boolean morphEntry(boolean delegated,boolean focused,boolean visible,int mode){return !delegated&&focused&&visible&&mode==1;}
    /**
     * Arm the double-buffered launch chain whenever this open actually
     * dispatched a launch into a fresh normal window: notification/shortcut
     * PendingIntents and package opens alike (desktop long-press popup,
     * sidebar, radial) can land on a splash that hops to the real page.
     * Morph entry converts an already-visible page in place and mini entry
     * has no normal-frame hop recovery, so neither arms the chain.
     */
    public static boolean launchChain(boolean shortcut,boolean dispatched,boolean morph,boolean mini){
        return (shortcut||dispatched)&&!morph&&!mini;
    }
    /**
     * A start is a launch-chain hop only when it lands in the exact managed
     * task for the same uid and package while the chain is still running in
     * a normal, non-busy window. Source-activity identity is deliberately
     * not required (see LaunchCoverFlow.hopVerified); cross-app starts fail
     * the task/package checks and keep their native presentation.
     */
    public static boolean chainHop(boolean sameTask,boolean sameUid,boolean samePackage,
            boolean continuing,boolean normalFrame,boolean busy){
        return sameTask&&sameUid&&samePackage&&continuing&&normalFrame&&!busy;
    }
    public static String failureMessage(String report){
        String first=report==null?"":report.split("\n",2)[0];
        if(first.contains("等待当前任务转场")||first.contains("桌面转场尚未结束"))return "系统转场尚未结束，请稍后重试";
        if(first.contains("默认窗已被占用"))return "请先关闭当前默认小窗";
        if(first.contains("先解锁"))return "请先解锁屏幕";
        return "小窗操作未完成，请稍后重试";
    }
    public static boolean mayRestoreNormalFocus(int type,boolean dimmed,int mode){
        // Standard full-screen app windows may change underneath a normal window.
        // System/IME overlays, modal dialogs, PiP and other freeform windows win.
        return type>=1&&type<=99&&!dimmed&&mode==1;
    }
    public static boolean steadyMiniTransition(boolean liveMini,boolean busy,int changeMode,boolean sameGeometry,
            boolean sameRotation,boolean dependentChanges,boolean snapshot){
        return liveMini&&!busy&&changeMode==6&&sameGeometry&&sameRotation&&!dependentChanges&&!snapshot;
    }
    /** A start into the exact managed task stays owned only for the same UID/user on a compatible display. */
    public static boolean ownedLaunch(int targetUid,int ownerUid,int targetUser,int ownerUser,boolean targetDisplayPresent,boolean compatibleDisplay){
        return ownerUid>=10000&&targetUid==ownerUid&&targetUser==ownerUser
            &&targetDisplayPresent&&compatibleDisplay;
    }
    public static boolean sameWindowCaller(int callingUid,int realCallingUid,int ownerUid,String callingPackage,String ownerPackage){
        return ownerUid>=10000&&callingUid==ownerUid&&(realCallingUid<0||realCallingUid==ownerUid)
            &&ownerPackage!=null&&!ownerPackage.isEmpty()&&ownerPackage.equals(callingPackage);
    }
    public static boolean initialLandscape(int entryDeclaration,int launcherDeclaration){
        return landscape(entryDeclaration,false)&&landscape(launcherDeclaration,false);
    }
    public static boolean initialLandscape(int entryDeclaration,int launcherDeclaration,int requested,Boolean remembered){
        if(initialLandscape(entryDeclaration,launcherDeclaration))return true;
        return remembered==null?false:landscape(requested,remembered);
    }
    public static boolean currentLandscape(int orientation,int request,boolean fallback){
        return orientation==2 || orientation!=1&&landscape(request,fallback);
    }
    public static int clientMode(String pkg){return "com.tencent.mm".equals(pkg)?5:1;}
    public static boolean landscape(int requested,boolean previous){
        return switch(requested){case 0,6,8,11 -> true;case 1,7,9,12 -> false;default -> previous;};
    }
    public static boolean sameLiveTask(boolean sameTask,int id,int expectedId,int user,int expectedUser){
        return sameTask&&id==expectedId&&user==expectedUser;
    }
}
