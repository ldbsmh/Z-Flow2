package android.content;
public interface SharedPreferences {
    boolean getBoolean(String key, boolean def);
    int getInt(String key, int def);
}
