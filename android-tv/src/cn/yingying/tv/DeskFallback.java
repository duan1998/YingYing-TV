package cn.yingying.tv;

import android.content.Context;
import android.content.SharedPreferences;
import java.io.*;
import java.net.*;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.util.Arrays;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.net.ssl.*;

/** Optional LAN transport. Only the TV requests data and only a pinned desktop receives the path. */
final class DeskFallback {
    private static final int PORT=37943, MAX=8*1024*1024;
    private static final long WAIT=3400000000L, TOTAL=22500000000L;
    private static final Pattern INVALID=Pattern.compile("/\\.{1,2}(?:/|$)|//|[\\x00-\\x1f\\x7f\\\\]");
    private static final String DOWN="电脑协助暂不可用";
    private static SharedPreferences prefs;
    private static byte[] pin,key;
    private static String allowedDesktop;
    private static boolean installed,on,visible;
    private static Server server;

    static synchronized void install(Context context){
        if(installed)return;
        installed=true;
        byte[] config=new byte[64];
        try(DataInputStream in=new DataInputStream(context.getAssets().open("yy-relay.bin"))){
            in.readFully(config);
            if(in.read()!=-1)return;
            // An explicit local address remains mandatory in addition to TLS and the shared key.
            try(BufferedReader r=new BufferedReader(new InputStreamReader(
                    context.getAssets().open("yy-relay-host.txt"),"US-ASCII"))){
                String ip=r.readLine();
                if(ip==null||ip.length()>15||r.readLine()!=null)return;
                allowedDesktop=cn.yingying.wire.Lan.address(ip);
                if(!InetAddress.getByName(allowedDesktop).isSiteLocalAddress())return;
            }
            prefs=context.getSharedPreferences("yy_desk_v1",Context.MODE_PRIVATE);
            on=prefs.getBoolean("enabled",false);
            pin=Arrays.copyOfRange(config,0,32);
            key=Arrays.copyOfRange(config,32,64);
        }catch(Exception absent){pin=key=null;on=false;}
        finally{Arrays.fill(config,(byte)0);}
    }
    static synchronized boolean available(){return pin!=null&&key!=null;}
    static synchronized boolean enabled(){return on&&available();}
    static synchronized String status(){
        if(!available())return "本安装包未配置电脑协助";
        if(!on)return "电脑协助已关闭";
        if(server==null)return "电脑协助已开启，应用在前台时连接";
        return server.connected?"已连接家庭电脑":server.status;
    }
    static synchronized void change(boolean value){
        if(!available())return;
        on=value;
        if(!on)shutdown();
        prefs.edit().putBoolean("enabled",value).apply();
        if(on&&visible)start();
    }
    static synchronized void start(){
        visible=true;
        if(enabled()&&server==null){
            server=new Server();
            server.start();
        }
    }
    static synchronized void stop(){visible=false;shutdown();}
    private static void shutdown(){
        Server old=server;
        server=null;
        if(old!=null)old.halt();
    }
    private static void validate(String path,int quality,int index,int count)throws IOException{
        if(path==null||path.length()>4096||!path.startsWith("/莹莹卫视/")||path.endsWith("/")||
            INVALID.matcher(path).find()||(quality!=720&&quality!=1080)||index<0||index>=count||count>10000)
            throw new IOException("分片请求无效");
    }
    private static int timeout(long deadline)throws IOException{
        long nanos=deadline-System.nanoTime();
        if(nanos<=0)throw new SocketTimeoutException("电脑响应超时");
        return (int)Math.max(1,nanos/1000000L);
    }
    private static void dispose(Closeable resource){
        if(resource!=null)try{resource.close();}catch(IOException ignored){}
    }

    // One relay worker owns all I/O. No queueing, TLS or close runs on the UI thread.
    static byte[] read(String path,int quality,int index,int segmentCount)throws IOException{
        long begin=System.nanoTime();
        validate(path,quality,index,segmentCount);
        Server s;
        synchronized(DeskFallback.class){s=server;}
        if(s==null)throw new IOException(DOWN);
        Job request=new Job(path,quality,index,segmentCount,begin+TOTAL);
        try{
            synchronized(s){
                while(!s.stopped&&!s.connected){
                    long remaining=begin+WAIT-System.nanoTime();
                    if(remaining<=0)throw new IOException(DOWN);
                    TimeUnit.NANOSECONDS.timedWait(s,remaining);
                }
                if(s.stopped||!s.pending.offer(request))throw new IOException(DOWN);
            }
            if(!request.done.await(request.deadline-System.nanoTime(),TimeUnit.NANOSECONDS)){
                s.cancel(request);throw new SocketTimeoutException("电脑响应超时");
            }
            if(request.data==null||s.stopped)throw new IOException(DOWN);
            return request.data;
        }catch(InterruptedException interrupted){
            s.cancel(request);Thread.currentThread().interrupt();throw new InterruptedIOException(DOWN);
        }
    }
    private static final class Job {
        final String path;
        final int quality,index,count;
        final long deadline;
        final CountDownLatch done=new CountDownLatch(1);
        volatile boolean cancelled;
        byte[] data;
        Job(String path,int quality,int index,int count,long deadline){
            this.path=path;this.quality=quality;this.index=index;this.count=count;this.deadline=deadline;
        }
    }
    private static final class Server extends Thread {
        final ArrayBlockingQueue<Job> pending=new ArrayBlockingQueue<>(8);
        volatile String status="等待家庭电脑连接";
        volatile boolean stopped,connected;
        private volatile ServerSocket listener;
        private volatile Socket peer;
        private volatile Job current;
        Server(){super("yy-desk-relay");setDaemon(true);}
        private synchronized void disconnect(){
            connected=false;
            Job j;
            while((j=pending.poll())!=null)j.done.countDown();
            notifyAll();
        }
        synchronized void halt(){
            stopped=true;
            disconnect();
            Job active=current;
            if(active!=null)active.done.countDown();
            interrupt();
            final ServerSocket old=listener;
            final Socket socket=peer;
            new Thread(()->{dispose(old);dispose(socket);},"yy-desk-stop").start();
        }
        synchronized void cancel(Job request){
            request.cancelled=true;
            pending.remove(request);
            if(current==request){
                final Socket socket=peer;
                new Thread(()->dispose(socket),"yy-desk-cancel").start();
            }
        }
        public void run(){
            while(!stopped){
                try(ServerSocket accepting=new ServerSocket()){
                    listener=accepting;
                    if(stopped)break;
                    accepting.setReuseAddress(true);
                    accepting.bind(new InetSocketAddress(PORT),2);
                    status="等待家庭电脑连接";
                    while(!stopped){
                        try(Socket raw=accepting.accept()){
                            if(stopped)break;
                            if(!allowedDesktop.equals(raw.getInetAddress().getHostAddress()))continue;
                            peer=raw;
                            if(stopped)break;
                            try(Link link=connect(raw,pin,key)){
                                synchronized(this){
                                    if(stopped)break;
                                    connected=true;notifyAll();
                                }
                                serve(link);
                            }catch(Exception lost){
                                status=connected?"电脑连接已断开，等待重连":"电脑身份验证未完成，请检查两端版本和时间";
                            }finally{disconnect();peer=null;}
                        }
                    }
                }catch(IOException unavailable){
                    status="电脑协助连接暂不可用，正在重试";
                    if(!stopped)try{Thread.sleep(1800);}catch(InterruptedException ignored){}
                }finally{listener=null;}
            }
        }
        private void serve(Link link)throws Exception{
            while(!stopped){
                Job j=pending.poll(3,TimeUnit.SECONDS);
                if(stopped){if(j!=null)j.done.countDown();return;}
                if(j==null){link.ping();continue;}
                current=j;
                try{
                    if(stopped||j.cancelled||j.deadline-System.nanoTime()<=0)continue;
                    j.data=link.request(j.path,j.quality,j.index,j.count,j.deadline);
                }catch(NotReady unavailable){/* One unavailable segment does not invalidate the session. */}
                finally{current=null;j.done.countDown();}
            }
        }
    }

    private static final class NotReady extends IOException {}
    static final class Link implements Closeable {
        private final Socket raw;
        private final SSLSocket secure;
        private final DataInputStream input;
        private final DataOutputStream output;
        private Link(Socket raw,SSLSocket secure,byte[] key)throws IOException{
            this.raw=raw;this.secure=secure;
            input=new DataInputStream(secure.getInputStream());
            output=new DataOutputStream(new BufferedOutputStream(secure.getOutputStream()));
            output.write(key);output.flush();
        }
        synchronized void ping()throws IOException{output.writeInt(0);output.flush();}
        synchronized byte[] read(String path,int quality,int index,int count)throws IOException{
            return request(path,quality,index,count,System.nanoTime()+TOTAL);
        }
        private synchronized byte[] request(String path,int quality,int index,int count,long deadline)throws IOException{
            validate(path,quality,index,count);
            try{
                secure.setSoTimeout(timeout(deadline));
                output.writeInt(1);output.writeUTF(path);output.writeInt(quality);
                output.writeInt(index);output.writeInt(count);output.flush();
                secure.setSoTimeout(timeout(deadline));
                int n=input.readInt();
                if(n==-1)throw new NotReady();
                if(n<=0||n>MAX)throw new IOException();
                byte[] bytes=new byte[n];
                for(int offset=0;offset<n;){
                    secure.setSoTimeout(timeout(deadline));
                    int received=input.read(bytes,offset,n-offset);
                    if(received<=0)throw new EOFException();
                    offset+=received;
                }
                return bytes;
            }catch(NotReady e){throw e;}
            catch(IOException failure){close();throw new IOException(DOWN);}
        }
        public void close(){dispose(raw);dispose(secure);}
    }
    /** Also used by the desktop integration test with its own loopback socket and test credentials. */
    static Link connect(Socket raw,final byte[] expected,byte[] pairing)throws IOException{
        SSLSocket socket=null;
        try{
            if(expected==null||expected.length!=32||pairing==null||pairing.length!=32)throw new IOException();
            raw.setSoTimeout(5500);
            SSLContext tls=SSLContext.getInstance("TLS");
            tls.init(null,new TrustManager[]{new X509TrustManager(){
                public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
                public void checkClientTrusted(X509Certificate[] chain,String type)throws CertificateException{
                    throw new CertificateException();
                }
                public void checkServerTrusted(X509Certificate[] chain,String type)throws CertificateException{
                    if(chain==null||chain.length==0)throw new CertificateException();
                    verify(chain[0],expected);
                }
            }},new SecureRandom());
            socket=(SSLSocket)tls.getSocketFactory().createSocket(raw,raw.getInetAddress().getHostAddress(),raw.getPort(),true);
            socket.setUseClientMode(true);
            socket.setEnabledProtocols(new String[]{"TLSv1.2"});
            socket.setSoTimeout(5500);
            socket.startHandshake();
            verify((X509Certificate)socket.getSession().getPeerCertificates()[0],expected);
            return new Link(raw,socket,pairing);
        }catch(Exception failed){
            dispose(raw);dispose(socket);throw new IOException("无法验证家庭电脑");
        }
    }
    private static void verify(X509Certificate leaf,byte[] expected)throws CertificateException{
        try{
            leaf.checkValidity();
            byte[] actual=MessageDigest.getInstance("SHA-256").digest(leaf.getEncoded());
            if(!MessageDigest.isEqual(expected,actual))throw new CertificateException();
        }catch(Exception refused){throw new CertificateException();}
    }
    private DeskFallback(){}
}
