package cn.yingying.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import java.io.*;
import java.util.*;

/** A bounded application-only flight log. The transport has no playback or account commands. */
final class TvTrace {
    private static final String STATE="yy_diagnostics_v1";
    private static LogWire wire;
    private static SharedPreferences prefs;
    private static final LinkedList<String> history=new LinkedList<>();
    // Volatile in-memory state only. Never add this to history, preferences or log acknowledgements.
    private static List<String> follows;
    static synchronized void publishFollows(List<String> ids){
        follows=enabled&&visible&&ids!=null&&ids.size()<=LogWire.FOLLOW_LIMIT
            ?Collections.unmodifiableList(new ArrayList<>(ids)):null;
    }
    private static boolean installed,enabled,visible;
    private static String session;
    private static int next;
    private static long synced;
    private static LogWire.Endpoint endpoint;
    static synchronized void install(Context context){
        if(installed||Build.VERSION.SDK_INT<21)return;
        installed=true;
        // Family crash counts have their own consent and do not require the LAN log asset.
        installCrashHandler();
        byte[] config=new byte[32];
        try(DataInputStream file=new DataInputStream(context.getAssets().open("yy-diag.bin"))){
            file.readFully(config);if(file.read()!=-1)return;
            prefs=context.getSharedPreferences(STATE,Context.MODE_PRIVATE);
            enabled=prefs.getBoolean("enabled",false);
            session=LogWire.randomId(8);
            if(enabled){
                for(String row:prefs.getString("rows","").split("\n")){
                    if(LogWire.record(row)&&recent(row))history.add(row);
                }
            }
            wire=new LogWire(config);
        }catch(Exception disabled){wire=null;enabled=false;}
        finally{Arrays.fill(config,(byte)0);}
    }
    private static void installCrashHandler(){
        try{
            final Thread.UncaughtExceptionHandler previous=Thread.getDefaultUncaughtExceptionHandler();
            if(previous!=null)Thread.setDefaultUncaughtExceptionHandler((t,error)->{
                try{
                    FamilyFaults.note("CRASH");
                    int line=0;
                    for(StackTraceElement frame:error.getStackTrace())
                        if(frame.getClassName().startsWith("cn.yingying.")){line=frame.getLineNumber();break;}
                    synchronized(TvTrace.class){
                        append("CRASH|"+kind(error)+"|"+line+"|0|0");
                        if(enabled&&prefs!=null)prefs.edit().putString("rows",encode()).commit();
                    }
                }catch(Throwable ignored){}finally{previous.uncaughtException(t,error);}
            });
        }catch(RuntimeException denied){/* Never replace the system crash path on failure. */}
    }
    private static boolean recent(String row){
        long elapsed=System.currentTimeMillis()-Long.parseLong(row.substring(0,13));
        return elapsed>=-86400000L&&elapsed<7*86400000L;
    }
    private static String encode(){
        StringBuilder out=new StringBuilder();
        for(String row:history)out.append(row).append('\n');
        return out.toString();
    }
    static int kind(Throwable e){
        if(e instanceof LocalHls.UnsafeRedirect)return -8;
        if(e instanceof SessionFlow.Expired||e instanceof SessionFlow.ScanRequired)return -9;
        if(e instanceof MainActivity.Problem)return -10;
        return LogWire.errorKind(e);
    }
    static int elapsed(long start){
        return (int)Math.max(0,Math.min(Integer.MAX_VALUE,(System.nanoTime()-start)/1000000L));
    }
    // Opt-in remote support uses just this in-memory session, never the LAN
    // trace file, episode IDs, links, device identifiers, or redirect details.
    private static final ArrayDeque<org.json.JSONObject> sessionEvents=new ArrayDeque<>();
    private static int sessionErrors;
    static synchronized org.json.JSONObject snapshot(int width,int height){
        try{
            org.json.JSONArray events=new org.json.JSONArray();
            for(org.json.JSONObject e:sessionEvents)events.put(e);
            return new org.json.JSONObject().put("sdk",Build.VERSION.SDK_INT)
                .put("width",width).put("height",height).put("errors",sessionErrors).put("events",events);
        }catch(org.json.JSONException invalid){throw new IllegalStateException(invalid);}
    }
    static synchronized void note(String event,int a,int b,int c,int d){
        FamilyFaults.note(event);
        if(visible)switch(event){
            case "FETCH_FAIL":case "PLAYER_ERROR":case "STALL":case "SEG_FAIL":case "FALLBACK":
            case "FRAME":case "PREPARED":case "STOP":
                if(event.endsWith("_FAIL")||event.equals("PLAYER_ERROR")||event.equals("STALL"))sessionErrors++;
                try{
                    if(sessionEvents.size()==12)sessionEvents.removeFirst();
                    sessionEvents.addLast(new org.json.JSONObject().put("event",event)
                        .put("a",event.equals("SEG_FAIL")?0:a).put("b",b).put("c",c).put("d",d));
                }catch(org.json.JSONException ignored){}
        }
        append(event+"|"+a+"|"+b+"|"+c+"|"+d);
    }
    static synchronized void redirect(java.net.URL url,String target,int reason,int segment){
        if(!enabled||wire==null)return;
        try{append(RedirectInfo.describe(url,target,reason,segment));}catch(RuntimeException ignored){}
    }
    private static void append(String payload){
        if(!enabled||wire==null)return;
        try{
            String row=System.currentTimeMillis()+"|"+session+"|"+(++next)+"|"+payload;
            if(!LogWire.record(row))return;
            history.add(row);
            while(history.size()>LogWire.WINDOW||!history.isEmpty()&&!recent(history.getFirst()))history.removeFirst();
            prefs.edit().putString("rows",encode()).apply();
        }catch(RuntimeException ignored){}
    }
    static synchronized boolean available(){return wire!=null;}
    static synchronized boolean enabled(){return enabled&&wire!=null;}
    static synchronized String status(){
        if(wire==null)return "本安装包未配置电脑日志";
        if(!enabled)return "电脑日志已关闭";
        if(endpoint==null)return "本机已记录，局域网连接暂不可用";
        if(synced==0)return "已开启，等待电脑接收";
        return "上次同步到电脑  "+new java.text.SimpleDateFormat("MM-dd HH:mm:ss",Locale.CHINA).format(new Date(synced));
    }
    static synchronized void change(boolean value){
        if(wire==null)return;
        enabled=value;
        if(!value){
            close();history.clear();synced=0;
            prefs.edit().clear().putBoolean("enabled",false).apply();
        }else{
            prefs.edit().putBoolean("enabled",true).apply();
            if(visible)start();
        }
    }
    static synchronized void start(){
        visible=true;
        if(!enabled()||endpoint!=null)return;
        note("BOOT",25,Build.VERSION.SDK_INT,0,0);
        final LogWire active=wire;
        // All socket work is off the UI thread.
        new Thread(()->{
            synchronized(TvTrace.class){
                if(!visible||!enabled()||endpoint!=null)return;
                try{
                    endpoint=new LogWire.Endpoint(active,new LogWire.Records(){
                        public List<String> read(){
                            synchronized(TvTrace.class){
                                return enabled&&visible?new ArrayList<>(history):Collections.emptyList();
                            }
                        }
                        public void seen(String id){
                            synchronized(TvTrace.class){if(enabled&&visible)synced=System.currentTimeMillis();}
                        }
                        public List<String> follows(){
                            synchronized(TvTrace.class){return enabled&&visible?TvTrace.follows:null;}
                        }
                    },false);
                    new Thread(endpoint,"yy-playback-diagnostic").start();
                }catch(Exception unavailable){close();}
            }
        },"yy-diagnostic-start").start();
    }
    private static void close(){follows=null;if(endpoint!=null)endpoint.close();endpoint=null;}
    static synchronized void stop(){
        visible=false;sessionEvents.clear();sessionErrors=0;note("IDLE",0,0,0,0);close();
    }
    private TvTrace(){}
}
