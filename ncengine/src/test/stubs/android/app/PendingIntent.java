package android.app;
public abstract class PendingIntent {
    public boolean isActivity() { return true; }
    public android.os.UserHandle getCreatorUserHandle() { return null; }
}
