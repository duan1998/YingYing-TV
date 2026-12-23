package cn.yingying.tv;

import android.annotation.TargetApi;
import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.security.KeyPairGeneratorSpec;
import android.security.keystore.KeyGenParameterSpec;
import android.security.keystore.KeyProperties;
import android.util.Base64;
import cn.yingying.wire.Lan;
import java.io.*;
import java.math.BigInteger;
import java.net.*;
import java.security.*;
import java.security.cert.CertificateException;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.Date;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.KeyGenerator;
import javax.crypto.spec.GCMParameterSpec;
import javax.net.ssl.*;
import javax.security.auth.x500.X500Principal;
import org.json.JSONArray;
import org.json.JSONObject;

/** One pinned household. Only the status accessors and local unlink run on the UI thread. */
final class FamilyCloud implements FamilyWatch.Transport {
    static final class Failure extends Exception {
        final int status;
        Failure(String message){this(0,message);}
        Failure(int status,String message){super(message);this.status=status;}
    }

    private static final int MAX_JSON=64*1024;
    private static final String TOKEN="[A-Za-z0-9._~-]{20,160}={0,2}";
    // Also protect an activity recreated while a request from the old activity is in flight.
    private static final Object LOCK=new Object();
    private static volatile long generation;
    private final Context app;
    private final SharedPreferences prefs;
    private final SharedPreferences faults;
    private final Endpoint endpoint;
    private final int version;

    FamilyCloud(Context context){
        app=context.getApplicationContext();
        prefs=app.getSharedPreferences("yy_family_cloud_v1",Context.MODE_PRIVATE);
        faults=app.getSharedPreferences("yy_family_faults_v1",Context.MODE_PRIVATE);
        Endpoint server=null;
        int code=0;
        if(Build.VERSION.SDK_INT>=21)try(InputStream in=app.getAssets().open("yy-family.json")){
            code=app.getPackageManager().getPackageInfo(app.getPackageName(),0).versionCode;
            server=new Endpoint(readJson(in));
        }catch(Exception unavailable){server=null;}
        endpoint=server;
        version=code;
        synchronized(LOCK){FamilyFaults.bind(faults,binding());}
    }
    boolean available(){return endpoint!=null;}
    String household(){return available()?endpoint.id:"";}
    String binding(){
        synchronized(LOCK){
            return available()&&household().equals(prefs.getString("household",""))&&prefs.contains("record")
                ?prefs.getString("binding",""):"";
        }
    }
    String member(){
        synchronized(LOCK){return binding().isEmpty()?"":prefs.getString("member","");}
    }
    public String watchScope(){
        synchronized(LOCK){
            String id=binding(),profile=prefs.getString("profile","0");
            return id.isEmpty()||!profile.matches("[1-9][0-9]{0,18}")?"":id+"."+profile;
        }
    }
    public JSONObject watch(String scope,FamilyWatch.Item update,long base)throws Failure{
        final long started;
        synchronized(LOCK){
            if(scope.isEmpty()||!scope.equals(watchScope()))throw new Failure("亲情码已变更");
            started=generation;
        }
        try{
            JSONObject reply=post("poll",FamilyWatch.request(update,base),started);
            synchronized(LOCK){
                current(started);
                if(!scope.equals(watchScope())||!scope.endsWith("."+FamilyWatch.number(reply,"profile",1)))
                    throw new Failure("亲情码已变更");
            }
            return reply;
        }catch(Exception e){throw failure(e);}
    }
    void unlink(){
        synchronized(LOCK){
            generation++;
            FamilyFaults.bind(faults,"");
            prefs.edit().clear().apply();
        }
    }
    boolean autoReports(String device,boolean enable){
        synchronized(LOCK){
            if(device.isEmpty()||!device.equals(binding()))return false;
            generation++; // Cancel a poll that has prepared but not yet sent an older decision.
            return FamilyFaults.change(device,enable);
        }
    }

    private static void current(long started)throws Failure{
        if(generation!=started||Thread.currentThread().isInterrupted())throw new Failure("本次操作已取消");
    }
    private String scope(String id,String name)throws Exception{
        return Lan.digest((household()+"\n"+id+"\n"+name).getBytes("UTF-8"));
    }
    private String token(long started)throws Failure{
        String id,name,record;
        synchronized(LOCK){
            current(started);
            id=binding();name=member();record=prefs.getString("record","");
            if(id.isEmpty())throw new Failure("请先连接家庭服务");
        }
        try{
            String value=Keys.open(record,scope(id,name));
            if(value.matches(TOKEN))return value;
        }catch(Exception unreadable){/* Never reveal credential data or platform errors. */}
        throw new Failure("电视无法读取配对凭据，请重试或解除后重新配对");
    }
    void pair(String digits)throws Failure{
        if(!available())throw new Failure("此版本未配置家庭服务，或电视系统版本过低");
        if(digits==null||!digits.matches("[0-9]{8}"))throw new Failure("请输入 8 位数字配对码");
        long started;
        synchronized(LOCK){started=++generation;}
        try{
            // Exercise the TV's key store before consuming the single-use code.
            String id=UUID.randomUUID().toString().replace("-","");
            String proof=scope(id,"");
            if(!id.equals(Keys.open(Keys.seal(app,id,proof),proof)))throw new IOException();
            JSONObject reply=post("pair",new JSONObject().put("code",digits).put("version",version).put("watch",true),started);
            long profile=reply.has("profile")?FamilyWatch.number(reply,"profile",0):0;
            if(!(reply.opt("member") instanceof String)||!(reply.opt("token") instanceof String))
                throw new Failure("家庭服务返回了无效的配对信息");
            String name=reply.getString("member").trim(),value=reply.getString("token");
            if(!value.matches(TOKEN)||name.isEmpty()||name.length()>80||name.matches("(?s).*\\p{Cntrl}.*"))
                throw new Failure("家庭服务返回了无效的配对信息");
            String record=Keys.seal(app,value,scope(id,name));
            synchronized(LOCK){
                current(started);
                if(!prefs.edit().putString("household",household()).putString("member",name)
                    .putString("binding",id).putString("record",record).putString("profile",""+profile).commit()){
                    unlink();
                    throw new Failure("配对凭据保存失败，请检查电视存储空间");
                }
                FamilyFaults.bind(faults,id);
                generation++;
            }
        }catch(Failure e){throw e;}
        catch(Exception unavailable){throw new Failure("无法安全保存配对凭据，请检查电视系统和存储空间");}
    }
    JSONObject poll()throws Failure{
        long started=generation;
        try{
            String device=binding();
            JSONObject request=FamilyFaults.request(device,version,Build.VERSION.SDK_INT);
            JSONObject result;
            try{result=post("poll",request,started);}
            catch(Failure rejected){
                // A server may have rolled back since its previous capability advertisement.
                if(!request.has("auto")||(rejected.status!=400&&rejected.status!=422))throw rejected;
                request=new JSONObject().put("version",version);
                result=post("poll",request,started);
            }
            if(!result.has("member"))throw new Failure("家庭服务状态不完整");
            synchronized(LOCK){
                current(started);
                if(device.equals(binding())&&member().equals(result.opt("member"))){
                    // 1.0.25 could pair for an upgrade, but did not yet store the profile.
                    if(result.has("profile")){
                        long profile=FamilyWatch.number(result,"profile",0);
                        if(profile>0&&watchScope().isEmpty())
                            prefs.edit().putString("profile",""+profile).apply();
                        else if(!watchScope().isEmpty()&&!watchScope().endsWith("."+profile)){
                            unlink();
                            throw new Failure("亲情码已变更，请重新配对");
                        }
                    }
                    FamilyFaults.received(device,request,result);
                }
            }
            return result;
        }catch(Exception e){throw failure(e);}
    }
    void ack(int id)throws Failure{
        long started=generation;
        if(id<=0)throw new Failure("无效的家庭请求");
        try{post("ack",new JSONObject().put("id",id),started);}
        catch(Exception e){throw failure(e);}
    }
    void report(JSONObject diagnostics)throws Failure{
        long started=generation;
        // Rebuild the outbound payload. Never send arbitrary caller-provided JSON, logs or paths.
        try{
            JSONObject report=new JSONObject();
            for(String field:new String[]{"requestId","sdk","width","height","errors"})
                report.put(field,diagnostics.getInt(field));
            JSONArray events=diagnostics.getJSONArray("events"),safe=new JSONArray();
            if(events.length()>24)throw new Failure("诊断事件过多");
            for(int i=0;i<events.length();i++){
                JSONObject source=events.getJSONObject(i);
                String event=source.getString("event");
                if(!LogWire.EVENT.matcher(event).matches())throw new Failure("诊断事件无效");
                JSONObject row=new JSONObject().put("event",event);
                for(String field:new String[]{"a","b","c","d"})row.put(field,source.getInt(field));
                safe.put(row);
            }
            post("report",report.put("events",safe),started);
        }catch(Failure e){throw e;}
        catch(Exception invalid){throw new Failure("本机诊断数据无效");}
    }

    private HttpsURLConnection connect(String action,long started)throws Exception{
        if(!available())throw new Failure("此安装包未配置家庭服务");
        current(started);
        boolean apk="apk".equals(action);
        String auth="pair".equals(action)?null:token(started);
        HttpsURLConnection c=(HttpsURLConnection)new URL(endpoint.base+"/v1/"+action).openConnection();
        c.setSSLSocketFactory(endpoint.factory());
        c.setInstanceFollowRedirects(false);
        c.setUseCaches(false);
        c.setConnectTimeout(8000);
        c.setReadTimeout(apk?20000:12000);
        c.setRequestProperty("User-Agent","YYTV-Family/1");
        c.setRequestProperty("Accept-Encoding","identity");
        c.setRequestProperty("Cache-Control","no-store");
        if(auth!=null)c.setRequestProperty("Authorization","Bearer "+auth);
        current(started);
        return c;
    }
    private int response(HttpsURLConnection c,long started,boolean pairing)throws Exception{
        int status=c.getResponseCode();
        synchronized(LOCK){
            current(started);
            if(status==401&&!pairing){
                unlink();
                throw new Failure(status,"家庭授权已失效，请重新配对");
            }
        }
        if(status==429)throw new Failure(status,"操作过于频繁，请稍后再试");
        if(status>=300&&status<400)throw new Failure(status,"家庭服务地址发生跳转，已停止连接");
        if(status==409&&pairing)throw new Failure(status,"家庭设备数量已达上限，请联系管理员");
        if(status>=400&&status<500&&pairing)throw new Failure(status,"配对码无效或已过期，请获取新码");
        if(status==404||status==409||status==410)throw new Failure(status,"家庭请求或版本已变更，请刷新后重试");
        if(status!=200&&status!=204)throw new Failure(status,"家庭服务暂时不可用，请稍后再试");
        return status;
    }
    private static Failure failure(Exception e){
        if(e instanceof Failure)return (Failure)e;
        if(e instanceof SSLException||e instanceof CertificateException)
            return new Failure("无法验证家庭服务证书，请检查电视日期和服务配置");
        if(e instanceof SocketTimeoutException)return new Failure("家庭服务连接超时，请稍后重试");
        if(e instanceof org.json.JSONException)return new Failure("家庭服务返回了无效数据");
        return new Failure("家庭服务连接中断，请检查网络后重试");
    }
    private JSONObject post(String action,JSONObject data,long started)throws Failure{
        HttpsURLConnection c=null;
        try{
            byte[] body=data.toString().getBytes("UTF-8");
            if(body.length>4096)throw new Failure("发送内容过大");
            c=connect(action,started);
            if("poll".equals(action)&&data.has("watch")){c.setConnectTimeout(2400);c.setReadTimeout(3000);}
            c.setRequestMethod("POST");c.setDoOutput(true);
            c.setRequestProperty("Content-Type","application/json; charset=utf-8");
            c.setFixedLengthStreamingMode(body.length);
            try(OutputStream out=c.getOutputStream()){current(started);out.write(body);}
            int status=response(c,started,"pair".equals(action));
            JSONObject result=new JSONObject();
            if(status!=204)try(InputStream in=c.getInputStream()){result=readJson(in);}
            current(started);
            if(result.has("error")||status!=204&&("report".equals(action)||"ack".equals(action)||result.has("ok"))&&!result.optBoolean("ok"))
                throw new Failure("家庭服务未接受本次操作");
            return result;
        }catch(Exception e){throw failure(e);}
        finally{if(c!=null)c.disconnect();}
    }
    private static JSONObject readJson(InputStream in)throws Exception{
        byte[] block=new byte[4096];
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        long start=System.nanoTime();
        for(int n;(n=in.read(block))!=-1;){
            if(n<=0||bytes.size()+n>MAX_JSON)throw new Failure("家庭服务数据异常");
            if(System.nanoTime()-start>25000000000L)throw new SocketTimeoutException();
            bytes.write(block,0,n);
        }
        return new JSONObject(bytes.toString("UTF-8"));
    }

    void download(Activity owner,JSONObject release)throws Failure{
        long started=generation;
        File temp=null;
        HttpsURLConnection c=null;
        try{
            long size=release.getLong("size"),code=release.getLong("code");
            String hash=release.getString("sha256");
            if(code<=version||code>Integer.MAX_VALUE||size<4096||size>Lan.MAX_UPDATE||!hash.matches("[a-fA-F0-9]{64}"))
                throw new Failure("升级信息无效或已是最新版本");
            c=connect("apk",started);
            if(response(c,started,false)!=200||c.getContentLength()!=size)
                throw new Failure("升级包大小不符，请重新检查更新");
            temp=File.createTempFile("family-",".part",app.getCacheDir());
            MessageDigest digest=MessageDigest.getInstance("SHA-256");
            try(InputStream in=c.getInputStream();FileOutputStream out=new FileOutputStream(temp)){
                long begin=System.nanoTime();
                byte[] block=new byte[32768];
                for(int left=(int)size;left>0;){
                    current(started);
                    if(System.nanoTime()-begin>300000000000L)throw new SocketTimeoutException();
                    int n=in.read(block,0,Math.min(block.length,left));
                    if(n<=0)throw new Failure("升级包下载不完整，请重试");
                    digest.update(block,0,n);out.write(block,0,n);left-=n;
                }
                if(in.read()!=-1||!hash.equalsIgnoreCase(Lan.hex(digest.digest())))
                    throw new Failure("升级包校验失败，请重新检查更新");
            }
            try(InputStream verified=new FileInputStream(temp)){
                current(started);
                if(owner.isFinishing()||owner.isDestroyed())throw new Failure("电视页面已关闭，请重新检查更新");
                TvUpgrade.receiveCloud(owner,verified,(int)size);
            }
        }catch(LanServer.Notice notice){throw new Failure(notice.getMessage());}
        catch(Exception e){throw failure(e);}
        finally{
            if(c!=null)c.disconnect();
            if(temp!=null)temp.delete();
        }
    }

    /** Require the exact configured leaf and leave HTTPS hostname verification enabled. */
    private static final class Endpoint implements X509TrustManager {
        final String base,id;
        private final X509Certificate leaf;
        private SSLSocketFactory sockets;
        Endpoint(JSONObject config)throws Exception{
            base=config.getString("base");
            if(!base.matches("https://(?:[0-9]{1,3}(?:\\.[0-9]{1,3}){3}|\\[[0-9a-fA-F:]+\\]):[0-9]{1,5}(?:/[a-zA-Z0-9_-]+)*"))
                throw new IOException();
            URL url=new URL(base);
            if(url.getPort()<1||url.getPort()>65535)throw new IOException();
            byte[] der=Base64.decode(config.getString("certificate"),Base64.DEFAULT);
            leaf=(X509Certificate)CertificateFactory.getInstance("X.509").generateCertificate(new ByteArrayInputStream(der));
            if(!Arrays.equals(der,leaf.getEncoded()))throw new CertificateException();
            id=Lan.digest((base+"\n"+Lan.pin(leaf)).getBytes("UTF-8"));
        }
        synchronized SSLSocketFactory factory()throws Exception{
            leaf.checkValidity();
            if(sockets==null){
                SSLContext tls=SSLContext.getInstance("TLS");
                tls.init(null,new TrustManager[]{this},null);
                sockets=tls.getSocketFactory();
            }
            return sockets;
        }
        public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[]{leaf};}
        public void checkClientTrusted(X509Certificate[] chain,String auth)throws CertificateException{throw new CertificateException();}
        public void checkServerTrusted(X509Certificate[] chain,String auth)throws CertificateException{
            if(chain==null||chain.length==0||!leaf.equals(chain[0]))throw new CertificateException();
            leaf.checkValidity();
        }
    }

    /** Only ciphertext goes in preferences. A fresh binding and its household are authenticated together. */
    private static final class Keys {
        private static final String STORE="AndroidKeyStore",AES="yy.family.aes.v1",RSA="yy.family.rsa.v1";
        private static KeyStore store()throws Exception{
            KeyStore store=KeyStore.getInstance(STORE);store.load(null);return store;
        }
        static synchronized String seal(Context app,String token,String scope)throws Exception{
            KeyStore store=store();
            if(Build.VERSION.SDK_INT>=23)return Modern.seal(store,token,scope);
            if(!store.containsAlias(RSA)){
                KeyPairGenerator generator=KeyPairGenerator.getInstance("RSA",STORE);
                generator.initialize(new KeyPairGeneratorSpec.Builder(app).setAlias(RSA).setKeySize(2048)
                    .setSubject(new X500Principal("CN=YYTV Family")).setSerialNumber(BigInteger.ONE)
                    .setStartDate(new Date(1577836800000L)).setEndDate(new Date(4102444800000L)).build());
                generator.generateKeyPair();
            }
            Cipher cipher=Cipher.getInstance("RSA/ECB/PKCS1Padding");
            cipher.init(Cipher.ENCRYPT_MODE,store.getCertificate(RSA).getPublicKey());
            return "r."+encode(cipher.doFinal((scope+token).getBytes("UTF-8")));
        }
        static String open(String record,String scope)throws Exception{
            String[] fields=record.split("\\.",-1);
            KeyStore store=store();
            if(fields.length==3&&"a".equals(fields[0])&&Build.VERSION.SDK_INT>=23)
                return Modern.open(store,fields,scope);
            if(fields.length!=2||!"r".equals(fields[0]))throw new IOException();
            Cipher cipher=Cipher.getInstance("RSA/ECB/PKCS1Padding");
            cipher.init(Cipher.DECRYPT_MODE,store.getKey(RSA,null));
            String plain=new String(cipher.doFinal(Base64.decode(fields[1],Base64.NO_WRAP)),"UTF-8");
            if(!plain.startsWith(scope))throw new IOException();
            return plain.substring(scope.length());
        }
        static String encode(byte[] b){return Base64.encodeToString(b,Base64.NO_WRAP);}

        @TargetApi(23)
        private static final class Modern {
            static String seal(KeyStore store,String token,String scope)throws Exception{
                if(!store.containsAlias(AES)){
                    KeyGenerator generator=KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES,STORE);
                    generator.init(new KeyGenParameterSpec.Builder(AES,KeyProperties.PURPOSE_ENCRYPT|KeyProperties.PURPOSE_DECRYPT)
                        .setKeySize(256).setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                        .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE).build());
                    generator.generateKey();
                }
                Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.ENCRYPT_MODE,store.getKey(AES,null));
                cipher.updateAAD(scope.getBytes("UTF-8"));
                return "a."+encode(cipher.getIV())+"."+encode(cipher.doFinal(token.getBytes("UTF-8")));
            }
            static String open(KeyStore store,String[] fields,String scope)throws Exception{
                Cipher cipher=Cipher.getInstance("AES/GCM/NoPadding");
                cipher.init(Cipher.DECRYPT_MODE,store.getKey(AES,null),new GCMParameterSpec(128,Base64.decode(fields[1],Base64.NO_WRAP)));
                cipher.updateAAD(scope.getBytes("UTF-8"));
                return new String(cipher.doFinal(Base64.decode(fields[2],Base64.NO_WRAP)),"UTF-8");
            }
        }
    }
}
