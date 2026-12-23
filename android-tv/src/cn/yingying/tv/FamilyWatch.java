package cn.yingying.tv;

import cn.yingying.wire.Lan;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;
import org.json.JSONArray;
import org.json.JSONObject;

/** Only real playback creates writes. No local history or failed write is replayed on pairing. */
final class FamilyWatch {
    interface Transport {
        String watchScope();
        JSONObject watch(String scope,Item update,long base)throws Exception;
    }
    private static final ExecutorService IO=Executors.newSingleThreadExecutor(r->{
        Thread t=new Thread(r,"yy-watch");t.setDaemon(true);return t;
    });
    private final Transport cloud;
    private final History history;
    private volatile String scope="";
    private volatile long generation;
    private Play active;
    private final Map<String,Item> conflicts=new HashMap<>(); // worker thread only

    FamilyWatch(Transport cloud,History history){
        this.cloud=cloud;this.history=history;
        select();
    }
    synchronized boolean select(){
        String next=cloud.watchScope();
        if(scope.equals(next))return false;
        cancel();
        scope=next;
        return history.select(next);
    }
    synchronized void cancel(){
        generation++;
        active=null;
        IO.execute(conflicts::clear);
    }
    static String hash(String path){
        try{return Lan.digest(path.getBytes(StandardCharsets.UTF_8));}
        catch(java.security.GeneralSecurityException e){throw new IllegalStateException(e);}
    }
    static long number(JSONObject data,String key,long min)throws Exception{
        Object v=data.get(key);
        if(!(v instanceof Integer||v instanceof Long)||((Number)v).longValue()<min)
            throw new IllegalArgumentException();
        return ((Number)v).longValue();
    }
    static final class Item {
        final String show,episode;
        final int position,duration;
        final long rev;
        Item(String show,String episode,long pos,long dur,long rev){
            if(!show.matches("[0-9a-f]{64}")||!episode.matches("[0-9a-f]{64}")||
               pos<1||dur>604800||pos>dur||rev<0)throw new IllegalArgumentException();
            this.show=show;this.episode=episode;this.position=(int)pos;this.duration=(int)dur;this.rev=rev;
        }
        static Item parse(JSONObject row)throws Exception{
            return new Item(row.getString("show"),row.getString("episode"),number(row,"position",1),
                number(row,"duration",1),number(row,"rev",1));
        }
    }
    static JSONObject request(Item row,long base)throws Exception{
        if(row==null)return new JSONObject().put("watch","read");
        if(base<0)throw new IllegalArgumentException();
        return new JSONObject().put("watch","put").put("show",row.show).put("episode",row.episode)
            .put("position",row.position).put("duration",row.duration).put("base",base);
    }
    static Map<String,Item> parse(JSONObject response)throws Exception{
        JSONArray items=response.getJSONArray("items");
        if(items.length()>120)throw new IllegalArgumentException();
        Map<String,Item> records=new LinkedHashMap<>();
        for(int i=0;i<items.length();i++){
            Item row=Item.parse(items.getJSONObject(i));
            if(records.put(row.show,row)!=null)throw new IllegalArgumentException();
        }
        return records;
    }
    private boolean current(long stamp){
        return stamp==generation&&!scope.isEmpty()&&scope.equals(cloud.watchScope());
    }
    final class Read {
        final long stamp=generation;
        final String key=scope;
        private final CountDownLatch done=new CountDownLatch(1);
        private volatile Map<String,Item> result;
        // Called on the existing media loader, after its network work, never on the UI thread.
        void await(){
            try{done.await(1200,TimeUnit.MILLISECONDS);}
            catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
        }
        private void load(){
            try{
                if(!current(stamp))return;
                Map<String,Item> rows;
                try{rows=parse(cloud.watch(key,null,0));}
                catch(Exception offline){rows=new LinkedHashMap<>();}
                if(!current(stamp))return;
                for(Item row:conflicts.values()){
                    Item fresh=rows.get(row.show);
                    if(fresh==null||row.rev>fresh.rev)rows.put(row.show,row);
                }
                result=rows;
            }finally{done.countDown();}
        }
        boolean merge(List<Library.Show> shows){
            Map<String,Item> rows=result;
            if(shows==null||rows==null||rows.isEmpty()||!current(stamp))return false;
            Map<String,Library.Show> known=new HashMap<>();
            for(Library.Show show:shows)known.put(hash(show.path),show);
            boolean changed=false;
            long time=System.currentTimeMillis();
            for(Item row:rows.values()){
                Library.Show show=known.get(row.show);
                if(show!=null)changed|=history.receive(show,row,time--);
            }
            return changed;
        }
    }
    Read read(){
        if(scope.isEmpty())return null;
        Read job=new Read();
        IO.execute(job::load);
        return job;
    }
    void after(Runnable callback){IO.execute(callback);}

    // A running player owns one base revision. A read never silently rebases
    // it, even during a quality change or stream recovery.
    private final class Play {
        final long stamp=generation;
        final String key=scope;
        final Library.Show title;
        final String show,episode;
        long base,lastTick;
        int lastPosition;
        volatile boolean rejected;
        Play(Library.Show title,Library.Episode ep){
            this.title=title;show=hash(title.path);episode=hash(ep.path);
            base=history.revision(title);
        }
        void write(Item update){
            if(rejected||!current(stamp))return;
            try{
                JSONObject response=cloud.watch(key,update,base);
                if(!current(stamp))return;
                if(!Boolean.TRUE.equals(response.opt("accepted"))){
                    rejected=true;
                    JSONObject actual=response.optJSONObject("item");
                    if(actual!=null){
                        Item row=Item.parse(actual);
                        if(row.show.equals(show)&&row.rev>base)conflicts.put(show,row);
                    }
                    return;
                }
                Item row=Item.parse(response.getJSONObject("item"));
                if(!row.show.equals(show)||!row.episode.equals(episode)||row.rev<=base||
                   row.position!=update.position||row.duration!=update.duration){rejected=true;return;}
                synchronized(FamilyWatch.this){
                    if(!current(stamp))return;
                    base=row.rev;
                    conflicts.remove(show);
                    history.acknowledged(key,title,base);
                }
            }catch(Exception offline){/* Next real checkpoint can only use the original base. */}
        }
    }
    void begin(Library.Show show,Library.Episode ep,boolean recovery,long now){
        if(scope.isEmpty()||!Library.valid(show.path)||!Library.valid(ep.path)||
            !(show.movie?show.path.equals(ep.path):ep.path.startsWith(show.path+"/"))){
            active=null;return;
        }
        if(recovery&&active!=null&&active.show.equals(hash(show.path))&&active.episode.equals(hash(ep.path)))return;
        active=new Play(show,ep);
        active.lastTick=now;
    }
    void end(){active=null;}
    void checkpoint(int ms,int durationMs,boolean complete,boolean flush,long now){
        final Play session=active;
        if(session==null||session.rejected||!current(session.stamp)||durationMs<1000||durationMs>604800000)return;
        int duration=durationMs/1000;
        int position=complete?duration:Math.min(ms/1000,duration-1);
        if(position<1||position==session.lastPosition||(!complete&&!flush&&now-session.lastTick<15000))return;
        session.lastTick=now;
        session.lastPosition=position;
        Item update=new Item(session.show,session.episode,position,duration,0);
        IO.execute(()->session.write(update));
    }
}
