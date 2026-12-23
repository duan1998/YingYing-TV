package cn.yingying.tv;

import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Pure host test with an in-memory transport. No household configuration, files or network. */
public final class FamilyWatchTest {
    static int assertions;
    static void check(boolean ok){
        if(!ok)throw new AssertionError("watch #"+(assertions+1));
        assertions++;
    }
    static final Library.Show show=new Library.Show("示例","/莹莹卫视/示例 (2025)",false);
    static final Library.Episode one=new Library.Episode("第 1 集",show.path+"/第1集.mp4"),
        two=new Library.Episode("第 2 集",show.path+"/第2集.mp4");
    static final List<Library.Episode> eps=Arrays.asList(one,two);
    static final String sid="9a5dbad6b3ab5ed3c6ed069229e0e6c9591b369da3bc96daa4aa02490cf3b83a";
    static final String eid="4c8b97538f3d04e2001d4318945854242688645f1fc72f055714e0dde0a63e95";
    static JSONObject item(String episode,int pos,long rev)throws Exception{
        return new JSONObject().put("show",sid).put("episode",episode).put("position",pos)
            .put("duration",100).put("rev",rev);
    }
    static final class Fake implements FamilyWatch.Transport {
        volatile String scope="";
        volatile boolean offline;
        int attempts;
        long lastBase=-1;
        JSONObject row;
        public String watchScope(){return scope;}
        public JSONObject watch(String key,FamilyWatch.Item update,long base)throws Exception{
            if(scope.isEmpty()||!key.equals(scope))throw new AssertionError("stale binding");
            if(offline)throw new java.io.IOException();
            JSONObject reply=new JSONObject().put("profile",1);
            if(update==null)return reply.put("items",row==null?new JSONArray():new JSONArray().put(row));
            attempts++;lastBase=base;
            long latest=row==null?0:row.getLong("rev");
            if(base==latest)row=item(update.episode,update.position,latest+1);
            return reply.put("accepted",base==latest).put("item",row);
        }
    }
    static void drain(FamilyWatch watch)throws Exception{
        CountDownLatch done=new CountDownLatch(1);watch.after(done::countDown);
        if(!done.await(4,TimeUnit.SECONDS))throw new AssertionError("watch queue stalled");
    }
    static boolean pull(FamilyWatch watch){
        FamilyWatch.Read r=watch.read();r.await();return r.merge(Collections.singletonList(show));
    }
    public static void main(String[] args)throws Exception{
        check(sid.equals(FamilyWatch.hash(show.path))&&eid.equals(FamilyWatch.hash(one.path)));
        JSONObject request=FamilyWatch.request(FamilyWatch.Item.parse(item(eid,11,2)),2);
        check(request.length()==6&&request.getLong("base")==2&&request.getString("watch").equals("put"));
        check(!request.toString().contains(show.title)&&!request.has("rev")&&!request.has("profile"));
        check(FamilyWatch.request(null,0).length()==1);
        for(JSONObject bad:new JSONObject[]{item("X",5,1),item(eid,0,1),item(eid,101,1),
             item(eid,5,0),item(eid,5,1).put("duration",604801),item(eid,5,1).put("position",2.1),
             item(eid,5,1).put("rev","3")}){
            try{FamilyWatch.Item.parse(bad);throw new AssertionError("invalid record");}
            catch(IllegalArgumentException expected){assertions++;}
        }
        HistoryTest.Memory storage=new HistoryTest.Memory();
        History h=new History(storage);
        Fake server=new Fake();
        FamilyWatch watch=new FamilyWatch(server,h);
        h.save(show,one,11000,100000,false);
        h.attempt(show,two);
        watch.begin(show,one,false,0);watch.checkpoint(10000,100000,false,true,10000);
        drain(watch);check(watch.read()==null&&server.attempts==0);
        server.scope="paired.1";
        check(watch.select()&&h.get(show)==null&&h.pendingPath(show).isEmpty());
        check(!pull(watch)&&server.attempts==0);
        server.row=item(eid,40,7);
        check(pull(watch)&&h.get(show).position==40000);
        check(h.preferred(show,Collections.singletonList(two))==-1);
        check(h.preferred(show,Arrays.asList(two,one))==1&&h.resume(one)==40000);
        check(h.get(show).title.equals(one.title)&&h.revision(show)==7);
        watch.begin(show,one,false,100);
        watch.checkpoint(42000,100000,false,false,5100);
        watch.checkpoint(43000,0,false,true,6100);
        drain(watch);check(server.attempts==0);
        h.save(show,one,55250,100000,false);
        watch.checkpoint(55250,100000,false,false,15100);
        drain(watch);check(server.attempts==1&&server.lastBase==7&&h.revision(show)==8);
        check(!pull(watch)&&h.resume(one)==55250);
        watch.checkpoint(56000,100000,false,true,16100);
        watch.checkpoint(56000,100000,false,true,16101);
        drain(watch);check(server.attempts==2&&server.lastBase==8);
        // A second device advances. Refuse stale writes, including automatic retries.
        server.row=item(FamilyWatch.hash(two.path),80,10);
        watch.checkpoint(58000,100000,false,true,18100);
        drain(watch);check(server.attempts==3&&server.lastBase==9);
        watch.begin(show,one,true,19000);
        watch.checkpoint(99000,100000,true,true,20100);
        drain(watch);check(server.attempts==3&&h.revision(show)==9);
        watch.end();server.offline=true;
        check(pull(watch)&&h.preferred(show,eps)==1&&h.resume(two)==80000);
        watch.begin(show,two,false,22000);
        h.save(show,two,89000,100000,false);
        watch.checkpoint(89000,100000,false,true,23000);
        drain(watch);
        History restarted=new History(storage);
        FamilyWatch reopened=new FamilyWatch(server,restarted);
        server.offline=false;
        check(!pull(reopened)&&restarted.resume(two)==89000&&server.attempts==3);
        reopened.begin(show,two,false,30000);
        reopened.checkpoint(99000,100000,true,true,30100);
        drain(reopened);check(server.lastBase==10&&server.row.getInt("position")==100);
        FamilyWatch.Read old=reopened.read();old.await();
        server.scope="new.2";
        check(reopened.select()&&!old.merge(Collections.singletonList(show))&&restarted.get(show)==null);
        server.scope="";
        check(reopened.select()&&restarted.resume(one)==11000&&restarted.preferred(show,eps)==1);
        check(reopened.read()==null&&server.attempts==4);
        System.out.println("PASS "+assertions+" watch assertions: private IDs, binding isolation, CAS, offline, resume and restart");
    }
}
