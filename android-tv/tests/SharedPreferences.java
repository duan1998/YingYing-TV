package android.content;

public interface SharedPreferences {
    boolean contains(String key);
    String getString(String key, String fallback);
    Editor edit();
    interface Editor {
        Editor remove(String key);
        Editor putString(String key, String value);
        Editor clear();
        void apply();
        boolean commit();
    }
}
