package cn.yingying.tv;

import android.content.SharedPreferences;
import org.json.JSONObject;

/** One opted-in pairing. Never copy event details, trace rows or throwable data into this store. */
final class FamilyFaults {
    private static final String[] TYPES={"FETCH_FAIL","SEG_FAIL","PLAYER_ERROR","STALL","CRASH","ART_ERROR"};
    private static final String CONSENT="consent",PENDING="pending";
    private static SharedPreferences store;
    private static String device="";
    private static boolean on,supported;

    static synchronized void bind(SharedPreferences storage,String id){
        store=storage;device=id;on=false;supported=false;
        try{
            on=!id.isEmpty()&&id.equals(store.getString(CONSENT,""));
            if(!on)store.edit().clear().apply();
        }catch(RuntimeException unavailable){store=null;}
    }
    static synchronized boolean enabled(String id){
        return on&&device.equals(id);
    }
    static synchronized boolean change(String id,boolean value){
        if(store==null||id.isEmpty()||!id.equals(device))return false;
        if(value==on)return true;
        on=false;
        try{
            SharedPreferences.Editor edit=store.edit().clear();
            if(value)edit.putString(CONSENT,id);
            if(edit.commit()){on=value;return true;}
            store.edit().clear().apply();
        }catch(RuntimeException unavailable){/* Fail closed, without interrupting playback. */}
        return false;
    }
    private static int count(String type){
        try{return Math.max(0,Math.min(9999,Integer.parseInt(store.getString(type,"0"))));}
        catch(NumberFormatException invalid){return 0;}
    }
    static synchronized void note(String event){
        if(!on)return;
        try{
            for(String type:TYPES)if(type.equals(event)){
                int n=count(type);
                if(n<9999){
                    SharedPreferences.Editor edit=store.edit().putString(type,String.valueOf(n+1));
                    // Never attempt a network operation in the uncaught exception handler.
                    if("CRASH".equals(type))edit.commit();else edit.apply();
                }
                return;
            }
        }catch(RuntimeException unavailable){/* Best effort. */}
    }
    // Freeze the batch and its nonce before sending. New events use the live counters.
    private static JSONObject batch(int version,int sdk)throws Exception{
        String saved=store.getString(PENDING,"");
        JSONObject counts=new JSONObject();
        if(!saved.isEmpty()){
            JSONObject b=new JSONObject(saved);
            String nonce=b.getString("nonce");
            if(!nonce.matches("[0-9a-f]{32}"))return null;
            JSONObject stored=b.getJSONObject("counts");
            for(String type:TYPES){
                int n=stored.optInt(type,0);
                if(n>0&&n<=9999)counts.put(type,n);
            }
            if(counts.length()==0)return null;
            return new JSONObject().put("nonce",nonce).put("sdk",b.getInt("sdk"))
                .put("version",b.getInt("version")).put("counts",counts);
        }
        for(String type:TYPES){
            int n=count(type);
            if(n>0)counts.put(type,n);
        }
        if(counts.length()==0)return null;
        JSONObject frozen=new JSONObject().put("nonce",LogWire.randomId(16)).put("sdk",sdk)
            .put("version",version).put("counts",counts);
        SharedPreferences.Editor edit=store.edit().putString(PENDING,frozen.toString());
        for(String type:TYPES)edit.remove(type);
        return edit.commit()?frozen:null;
    }
    static synchronized JSONObject request(String id,int version,int sdk)throws org.json.JSONException{
        JSONObject payload=new JSONObject().put("version",version);
        if(!supported||id.isEmpty()||!id.equals(device))return payload;
        payload.put("auto",on);
        if(on)try{
            JSONObject frozen=batch(version,sdk);
            if(frozen!=null)payload.put("fault",frozen);
        }catch(Exception unavailable){/* An inaccessible queue must not break the normal poll. */}
        return payload;
    }
    static synchronized void received(String id,JSONObject sent,JSONObject result){
        if(id.isEmpty()||!id.equals(device))return;
        supported=Boolean.TRUE.equals(result.opt("supportsFaults"));
        JSONObject sentBatch=sent.optJSONObject("fault");
        if(!on||sentBatch==null)return;
        try{
            String nonce=sentBatch.getString("nonce");
            if(nonce.equals(result.opt("accepted"))&&
                    nonce.equals(new JSONObject(store.getString(PENDING,"")).opt("nonce")))
                store.edit().remove(PENDING).apply();
        }catch(Exception ignored){/* Retrying the same nonce is safe. */}
    }
    private FamilyFaults(){}
}
