package cn.yingying.tv;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.*;
import java.util.List;
import android.util.Base64;

/** Device-local resume state. Never persist a signed media URL or an account token. */
final class History extends WatchIndex {
    static final class Entry {
        final String path,title;
        final int position,duration;
        final long time;
        Entry(String path,String title,int position,int duration,long time){
            this.path=path;this.title=title;this.position=position;this.duration=duration;this.time=time;
        }
        boolean ended(){return duration>0&&position>=duration;}
    }
    final SharedPreferences store;
    String pref(String key){return store.getString(key,"");}
    void batch(java.util.Map<String,String> changes){
        SharedPreferences.Editor editor=store.edit();
        for(java.util.Map.Entry<String,String> e:changes.entrySet()){
            if(e.getValue().isEmpty())editor.remove(e.getKey());
            else editor.putString(e.getKey(),e.getValue());
        }
        editor.apply();
    }
    History(Context c){store=c.getApplicationContext().getSharedPreferences("yy_watch_v1",Context.MODE_PRIVATE);}
    private Entry read(String key){
        try{
            String record=store.getString(key,null);if(record==null||record.length()>32768)return null;
            DataInputStream in=new DataInputStream(new ByteArrayInputStream(Base64.decode(record,Base64.NO_WRAP)));
            Entry e=new Entry(in.readUTF(),in.readUTF(),in.readInt(),in.readInt(),in.readLong());
            if(e.position<0||e.duration<0||e.time<0||in.available()!=0)return null;
            return e;
        }catch(Exception ex){return null;}
    }
    Entry get(Library.Show show){return read("s"+show.path);}
    Entry episode(Library.Episode ep){
        Entry latest=read("e"+ep.path);
        for(String path:ep.versions){
            if(path.equals(ep.path))continue;
            Entry other=read("e"+path);
            if(other!=null&&(latest==null||other.time>latest.time))latest=other;
        }
        return latest;
    }
    void save(Library.Show show,Library.Episode ep,int position,int duration,boolean complete){
        if(show==null||ep==null||position<0||(!complete&&position<1000))return;
        duration=Math.max(0,duration);
        if(complete){if(duration==0)duration=Math.max(1,position);position=duration;}
        else if(duration>0)position=Math.min(position,duration-1);
        try{
            ByteArrayOutputStream b=new ByteArrayOutputStream();
            DataOutputStream out=new DataOutputStream(b);
            out.writeUTF(ep.path);out.writeUTF(ep.title);
            out.writeInt(position);out.writeInt(duration);out.writeLong(System.currentTimeMillis());out.flush();
            String encoded=Base64.encodeToString(b.toByteArray(),Base64.NO_WRAP);
            SharedPreferences.Editor edit=store.edit().putString("s"+show.path,encoded).putString("e"+ep.path,encoded);
            if(ep.hasPath(pendingPath(show)))edit.remove(pendingPathKey(show)).remove(pendingTitleKey(show));
            for(String path:ep.versions)if(!path.equals(ep.path))edit.remove("e"+path);
            edit.apply();
        }catch(IOException ignored){}
    }
    void clear(){store.edit().clear().apply();}
    int resume(Library.Episode ep){
        Entry e=episode(ep);
        if(e==null||e.ended()||e.position<3000)return 0;
        return e.position;
    }
    static int next(List<Library.Episode> entries,int index){
        return entries!=null&&index>=0&&index+1<entries.size()?index+1:-1;
    }
}
