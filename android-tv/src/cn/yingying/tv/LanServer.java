package cn.yingying.tv;
import java.io.*;
import java.net.*;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import org.json.JSONObject;
import cn.yingying.wire.Lan;

final class LanServer implements Closeable {
    static class Notice extends Exception {Notice(String message){super(message);}}
    interface Endpoint {
        String approve(String address,String model)throws Exception;
        boolean accepts(String token)throws Exception;
        JSONObject command(String op,String id,int value)throws Exception;
        void install(InputStream stream,int length)throws Exception;
    }
    private final Endpoint api;
    final String code;
    private final String fingerprint;
    private final SSLServerSocket listener;
    private DatagramSocket discovery;
    private final Set<SSLSocket> sessions=Collections.synchronizedSet(new HashSet<SSLSocket>());
    private final ExecutorService pool=Executors.newFixedThreadPool(5);
    private volatile boolean closed;
    LanServer(KeyManager[] keys,X509Certificate identity,Endpoint api)throws Exception{
        this(keys,identity,api,false);
    }
    LanServer(KeyManager[] keys,X509Certificate identity,Endpoint api,boolean loopback)throws Exception{
        this.api=api;
        fingerprint=Lan.pin(identity);
        code=Lan.display(fingerprint);
        SSLContext tls=SSLContext.getInstance("TLS");
        tls.init(keys,null,new java.security.SecureRandom());
        listener=(SSLServerSocket)tls.getServerSocketFactory().createServerSocket();
        try{
            listener.setUseClientMode(false);
            listener.setReuseAddress(true);listener.setEnabledProtocols(new String[]{"TLSv1.2"});
            listener.bind(new InetSocketAddress(loopback?"127.0.0.1":"0.0.0.0",Lan.PORT),8);
        }catch(Exception e){listener.close();throw e;}
        try{
            discovery=new DatagramSocket(Lan.PORT,InetAddress.getByName(loopback?"127.0.0.1":"0.0.0.0"));
            new Thread("yy-advertise"){public void run(){
                while(!closed)try{Lan.advertise(discovery);}catch(IOException stopped){break;}
            }}.start();
        }catch(IOException unavailable){discovery=null;}
        new Thread("yy-companion"){public void run(){
            while(!closed)try{
                final SSLSocket client=(SSLSocket)listener.accept();
                if(closed||!Lan.local(client.getInetAddress())||sessions.size()>=12){client.close();continue;}
                sessions.add(client);
                try{pool.execute(new Runnable(){public void run(){serve(client);}});}
                catch(RejectedExecutionException e){sessions.remove(client);client.close();}
            }catch(IOException stopped){break;}
        }}.start();
    }
    // Exercise the actual listener, platform TLS provider, private key and framing before showing a code.
    void selfCheck()throws Exception{
        try(Lan.Channel client=new Lan.Channel("127.0.0.1",fingerprint,"",4500)){
            Lan.write(client.out,new JSONObject().put("op","local-check"));
            JSONObject response=new JSONObject(Lan.read(client.in,256));
            if(!response.optBoolean("ok")||!response.optBoolean("checked"))throw new IOException();
        }
    }
    private void serve(SSLSocket s){
        boolean connected=false;
        try{
            s.setUseClientMode(false);
            s.setSoTimeout(6500);s.startHandshake();
            connected=true;
            DataInputStream in=new DataInputStream(s.getInputStream());
            DataOutputStream out=new DataOutputStream(s.getOutputStream());
            JSONObject response;
            try{
                JSONObject request=new JSONObject(Lan.read(in,2048));
                String op=request.getString("op");
                if(closed)return;
                if("local-check".equals(op)&&s.getInetAddress().isLoopbackAddress()){
                    response=new JSONObject().put("checked",true);
                }else if("pair".equals(op)){
                    String model=request.optString("model","Android").replaceAll("[^a-zA-Z0-9 ._-]","").trim();
                    if(model.isEmpty()||model.length()>32)model="Android";
                    String token=api.approve(s.getInetAddress().getHostAddress(),model);
                    response=new JSONObject().put("token",token);
                }else{
                    String token=request.optString("token","");
                    if(!token.matches("[a-f0-9]{64}")||!api.accepts(token))throw new Notice("未授权，请在电视端重新配对");
                    int n=request.optInt("n",0);
                    if("update".equals(op)){
                        if(n<4096||n>Lan.MAX_UPDATE)throw new Notice("升级包大小不正确");
                        s.setSoTimeout(15000);
                        Lan.write(out,new JSONObject().put("ok",true));
                        api.install(in,n);response=new JSONObject();
                    }else response=api.command(op,request.optString("id",""),n);
                }
                response.put("ok",true);
            }catch(Notice message){response=new JSONObject().put("ok",false).put("error",message.getMessage());}
            catch(Exception e){response=new JSONObject().put("ok",false).put("error","操作未完成，请检查电视网络和当前页面");}
            Lan.write(out,response);
        }catch(Exception failure){
            if(!closed&&!connected)TvTrace.note("PAIR_ERROR",TvTrace.kind(failure),0,0,0);
        }
        finally{sessions.remove(s);try{s.close();}catch(IOException ignored){}}
    }
    public void close(){
        closed=true;
        if(discovery!=null)discovery.close();
        try{listener.close();}catch(IOException ignored){}
        pool.shutdownNow();
        for(SSLSocket s:sessions.toArray(new SSLSocket[0]))try{s.close();}catch(IOException ignored){}
    }
}
