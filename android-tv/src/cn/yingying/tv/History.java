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
    // Keep the original unprefixed device history intact. Each pairing gets fresh
    // progress keys, even when the same household and member name are reused.
    private volatile String prefix="";
    synchronized boolean select(String scope){
        String next=scope.isEmpty()?"":"shared:"+scope+":";
        if(next.equals(prefix))return false;
        prefix=next;
        return true;
    }
    String progressKey(String key){return prefix+key;}
    private String listKey(String key){return key.startsWith("list-pending")?progressKey(key):key;}
    String pref(String key){return store.getString(listKey(key),"");}
    void batch(java.util.Map<String,String> changes){
        SharedPreferences.Editor editor=store.edit();
        for(java.util.Map.Entry<String,String> e:changes.entrySet()){
            String k=listKey(e.getKey());
            if(e.getValue().isEmpty())editor.remove(k);
            else editor.putString(k,e.getValue());
        }
        editor.apply();
    }
    History(Context c){store=c.getApplicationContext().getSharedPreferences("yy_watch_v1",Context.MODE_PRIVATE);}
    private Entry read(String key){
        try{
            String record=store.getString(progressKey(key),null);if(record==null||record.length()>32768)return null;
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
    synchronized void save(Library.Show show,Library.Episode ep,int position,int duration,boolean complete){
        if(show==null||ep==null||position<0||(!complete&&position<1000))return;
        duration=Math.max(0,duration);
        if(complete){if(duration==0)duration=Math.max(1,position);position=duration;}
        else if(duration>0)position=Math.min(position,duration-1);
        write(show,ep,position,duration,System.currentTimeMillis(),0);
    }
    private void write(Library.Show show,Library.Episode ep,int position,int duration,long time,long rev){
        try{
            ByteArrayOutputStream b=new ByteArrayOutputStream();
            DataOutputStream out=new DataOutputStream(b);
            out.writeUTF(ep.path);out.writeUTF(ep.title);
            out.writeInt(position);out.writeInt(duration);out.writeLong(time);out.flush();
            String encoded=Base64.encodeToString(b.toByteArray(),Base64.NO_WRAP);
            SharedPreferences.Editor edit=store.edit().putString(progressKey("s"+show.path),encoded);
            if(rev>0)edit.putString(progressKey("rev:"+show.path),""+rev);
            if(!ep.path.startsWith("@"))edit.putString(progressKey("e"+ep.path),encoded);
            if(rev>0||ep.hasPath(pendingPath(show)))
                edit.remove(listKey(pendingPathKey(show))).remove(listKey(pendingTitleKey(show)));
            for(String path:ep.versions)if(!path.equals(ep.path))edit.remove(progressKey("e"+path));
            edit.apply();
        }catch(IOException ignored){}
    }
    long revision(Library.Show show){
        if(prefix.isEmpty())return 0;
        try{return Long.parseLong(store.getString(progressKey("rev:"+show.path),"0"));}
        catch(NumberFormatException invalid){return 0;}
    }
    // Only advance the base of a local write. An acknowledged, rounded-down
    // checkpoint must not replace a more recent local (possibly offline) seek.
    synchronized void acknowledged(String scope,Library.Show show,long rev){
        if(!scope.isEmpty()&&prefix.equals("shared:"+scope+":")&&rev>revision(show))
            store.edit().putString(progressKey("rev:"+show.path),""+rev).apply();
    }
    synchronized boolean receive(Library.Show show,FamilyWatch.Item item,long time){
        if(prefix.isEmpty()||item.rev<=revision(show)||!item.show.equals(FamilyWatch.hash(show.path)))return false;
        // Until a listing is available, retain only a non-playable hash as the
        // shelf marker. Never infer a file name from the episode number.
        Entry old=get(show);
        Library.Episode ep=new Library.Episode("跨端进度","@"+item.episode);
        if(show.movie&&item.episode.equals(item.show))ep=new Library.Episode(show.title,show.path);
        else if(old!=null&&item.episode.equals(FamilyWatch.hash(old.path)))ep=new Library.Episode(old.title,old.path);
        write(show,ep,item.position*1000,item.duration*1000,time,item.rev);
        return true;
    }
    synchronized void resolve(Library.Show show,List<Library.Episode> entries){
        if(prefix.isEmpty()||show==null||entries==null)return;
        Entry marker=get(show);
        if(marker==null||!marker.path.startsWith("@"))return;
        String id=marker.path.substring(1);
        for(Library.Episode ep:entries)for(int i=0;i<ep.versions.size();i++)
            if(id.equals(FamilyWatch.hash(ep.versions.get(i)))){
                write(show,ep.withVersion(i),marker.position,marker.duration,marker.time,0);
                return;
            }
    }
    @Override synchronized int preferred(Library.Show show,List<Library.Episode> entries){
        resolve(show,entries);
        return super.preferred(show,entries);
    }
    synchronized void clear(){store.edit().clear().apply();}
    int resume(Library.Episode ep){
        Entry e=episode(ep);
        if(e==null||e.ended()||e.position<3000)return 0;
        return e.position;
    }
    static int next(List<Library.Episode> entries,int index){
        return entries!=null&&index>=0&&index+1<entries.size()?index+1:-1;
    }
}
