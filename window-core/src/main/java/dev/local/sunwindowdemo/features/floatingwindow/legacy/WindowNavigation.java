package dev.local.sunwindowdemo;

/** Shared navigation values. Native sender/task identities are sampled by AndroidWindowLaunch. */
public final class WindowNavigation {
    public static String wakeForm(String frame,boolean hidden,boolean step){
        return step&&hidden&&"mini".equals(frame)?"restore-mini":"normal";
    }
    public static final class Launch {
        public final long generation,sentAt;
        public final String hint,expectedPackage,foregroundPackage;
        public final int userId;
        public volatile int taskId=-1;
        public volatile String targetPackage;
        public volatile boolean dispatched,nativeTarget;
        public Launch(long generation,String hint,String expectedPackage,int userId,long sentAt,String foregroundPackage){
            this.generation=generation;this.hint=hint;this.expectedPackage=expectedPackage;
            this.userId=userId;this.sentAt=sentAt;this.foregroundPackage=foregroundPackage;
        }
        public boolean currentRequest(long current,String requestHint,int requestUser){
            return generation==current&&hint.equals(requestHint)&&userId==requestUser;
        }
        public boolean accepts(long current,boolean sameSender,boolean sameBoundTask){
            return generation==current&&(sameSender||sameBoundTask);
        }
        public boolean targetAllowed(String pkg,int user,boolean allowedPackage){
            return user==userId&&allowedPackage&&(expectedPackage==null||expectedPackage.equals(pkg));
        }
        public void dispatched(long current){if(generation==current)dispatched=true;}
        public void bind(int id,String pkg){taskId=id;targetPackage=pkg;}
        public boolean keepNativeForeground(){return nativeTarget;}
    }
}
