package cn.yingying.tv;
import android.content.*;
import java.util.*;

public final class HistoryTest {
    static int n;
    static void check(boolean v){if(!v)throw new AssertionError("History "+(n+1));n++;}
    static class Memory extends Context implements SharedPreferences, SharedPreferences.Editor {
        final HashMap<String,String> saved=new HashMap<>();
        public SharedPreferences getSharedPreferences(String name,int mode){
            if(mode!=MODE_PRIVATE||!name.equals("yy_watch_v1"))throw new AssertionError();
            return this;
        }
        public boolean contains(String key){return saved.containsKey(key);}
        public String getString(String key,String value){return contains(key)?saved.get(key):value;}
        public Editor edit(){return this;}
        public Editor clear(){saved.clear();return this;}
        public Editor remove(String key){saved.remove(key);return this;}
        public Editor putString(String key,String value){saved.put(key,value);return this;}
        public void apply(){}
        public boolean commit(){return true;}
    }
}
