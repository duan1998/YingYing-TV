package cn.yingying.tv;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.security.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.TimeUnit;
import javax.net.ssl.*;

/** Outbound TCP only. The TV initiates TLS over this connection and pins the PC certificate. */
public final class DeskLink {
    private static final int PORT=37943, CONNECT_MS=2500, AUTH_MS=8000, IDLE_MS=45000;
    private static final Path PAUSE=Paths.get("paused"), STATE=Paths.get("relay-status.txt");
    private static final String TARGET=System.getenv("YYTV_TV_HOST");
    private static InetAddress privateAddress(String value)throws IOException{
        if(value==null||!value.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))throw new IOException();
        for(String octet:value.split("\\."))if(Integer.parseInt(octet)>255)throw new IOException();
        InetAddress addr=InetAddress.getByName(value);
        if(!(addr instanceof Inet4Address)||!addr.isSiteLocalAddress()||!addr.getHostAddress().equals(value))throw new IOException();
        return addr;
    }
    private static boolean paused(){return !Files.notExists(PAUSE,LinkOption.NOFOLLOW_LINKS);}

    private static void status(String state,int segment,String kind){
        try{
            String now=new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.ROOT).format(new Date());
            String line=now+"  "+state+(segment<0?"":"  分片序号 "+segment)+(kind.isEmpty()?"":"  "+kind)+"\r\n";
            Files.write(STATE,line.getBytes(StandardCharsets.UTF_8),StandardOpenOption.CREATE,
                StandardOpenOption.TRUNCATE_EXISTING,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
        }catch(Exception ignored){}
    }
    private static String category(Exception ex){
        if(ex instanceof SocketTimeoutException)return "超时";
        if(ex instanceof SSLException)return "加密连接失败";
        if(ex instanceof GeneralSecurityException)return "配对验证失败";
        if(ex instanceof ConnectException||ex instanceof NoRouteToHostException)return "未连接";
        if(ex instanceof EOFException||ex instanceof SocketException)return "连接中断";
        if(ex instanceof IOException)return "读写失败";
        return "处理失败";
    }
    private static byte[] load(String name,int limit)throws IOException{
        Path file=Paths.get(name);
        if(!Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS))throw new IOException();
        long size=Files.size(file);
        if(size<=0||size>limit)throw new IOException();
        byte[] value=new byte[(int)size];
        try(DataInputStream in=new DataInputStream(Files.newInputStream(file,LinkOption.NOFOLLOW_LINKS))){
            in.readFully(value);
            if(in.read()!=-1)throw new IOException();
            return value;
        }
    }
    private static SSLContext context()throws Exception{
        byte[] raw=load("relay.pass",4096);
        char[] password=null;
        try{
            int n=raw.length;
            if(n>0&&raw[n-1]=='\n')n--;
            if(n>0&&raw[n-1]=='\r')n--;
            if(n==0)throw new IOException();
            password=new char[n];
            for(int i=0;i<n;i++){
                if(raw[i]<32||raw[i]>126)throw new IOException();
                password[i]=(char)raw[i];
            }
            KeyStore store=KeyStore.getInstance("JKS");
            try(InputStream in=Files.newInputStream(Paths.get("relay.jks"),LinkOption.NOFOLLOW_LINKS)){
                store.load(in,password);
            }
            if(store.size()!=1)throw new GeneralSecurityException();
            String name=store.aliases().nextElement();
            if(!store.isKeyEntry(name)||!"RSA".equals(store.getCertificate(name).getPublicKey().getAlgorithm()))
                throw new GeneralSecurityException();
            KeyManagerFactory factory=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
            factory.init(store,password);
            SSLContext result=SSLContext.getInstance("TLSv1.2");
            result.init(factory.getKeyManagers(),null,new SecureRandom());
            return result;
        }finally{
            Arrays.fill(raw,(byte)0);
            if(password!=null)Arrays.fill(password,'\0');
        }
    }
    private static InetAddress wireless()throws IOException{
        Enumeration<NetworkInterface> all=NetworkInterface.getNetworkInterfaces();
        while(all!=null&&all.hasMoreElements()){
            NetworkInterface nic=all.nextElement();
            if(!nic.isUp()||nic.isLoopback()||nic.isVirtual())continue;
            InetAddress expected=privateAddress(System.getenv("YYTV_PC_HOST"));
            for(InterfaceAddress item:nic.getInterfaceAddresses()){
                InetAddress ip=item.getAddress();
                if(expected.equals(ip))return ip;
            }
        }
        return null;
    }

    // SO_TIMEOUT limits reads only. Closing the underlying TCP socket also frees a blocked TLS write.
    private static final class Watch extends Thread {
        final Socket transport;
        volatile long deadline;
        volatile boolean timeout;
        Watch(Socket transport){
            super("relay-timeout");setDaemon(true);this.transport=transport;arm(AUTH_MS);
        }
        void arm(int ms){deadline=System.nanoTime()+TimeUnit.MILLISECONDS.toNanos(ms);}
        public void run(){
            try{
                while(!transport.isClosed()){
                    Thread.sleep(250);
                    timeout=System.nanoTime()-deadline>=0;
                    if(timeout||paused()){transport.close();return;}
                }
            }catch(InterruptedException stopped){Thread.currentThread().interrupt();}
            catch(Exception ignored){try{transport.close();}catch(IOException closed){}}
        }
    }
    /** Tests supply an already connected socket. No file, status or network discovery is needed. */
    static void serve(SSLSocket socket,byte[] key)throws Exception{
        serve(socket,key,null);
    }
    private static void serve(SSLSocket socket,byte[] key,Watch watch)throws Exception{
        if(key==null||key.length!=32)throw new GeneralSecurityException();
        socket.setUseClientMode(false);
        socket.setEnabledProtocols(new String[]{"TLSv1.2"});
        socket.setSoTimeout(AUTH_MS);
        socket.startHandshake();
        DataInputStream in=new DataInputStream(new BufferedInputStream(socket.getInputStream()));
        DataOutputStream out=new DataOutputStream(new BufferedOutputStream(socket.getOutputStream()));
        byte[] provided=new byte[32];
        try{
            in.readFully(provided);
            if(!MessageDigest.isEqual(key,provided))throw new GeneralSecurityException();
        }finally{Arrays.fill(provided,(byte)0);}
        if(watch!=null)status("已连接",-1,"");
        for(;;){
            if(watch!=null)watch.arm(IDLE_MS+1000);
            socket.setSoTimeout(IDLE_MS);
            int operation=in.readInt();
            if(operation==0)continue;
            if(operation!=1)throw new IOException();
            if(watch!=null)watch.arm(AUTH_MS);
            socket.setSoTimeout(AUTH_MS);
            String path=in.readUTF();
            int quality=in.readInt(),index=in.readInt(),count=in.readInt();
            if(watch!=null){
                if(paused()||watch.transport.isClosed())return;
                watch.arm(60000);
                status("读取中",index,"");
            }
            byte[] bytes=null;
            String error="";
            try{
                if(path.isEmpty()||path.length()>4096||(quality!=720&&quality!=1080)||index<0||index>=count)
                    throw new IOException();
                bytes=DeskMedia.read(path,quality,index,count);
                if(bytes==null||bytes.length==0)throw new IOException();
            }catch(Exception ex){bytes=null;error=category(ex);}
            if(watch!=null){
                if(paused()||watch.transport.isClosed())return;
                watch.arm(15000);
            }
            out.writeInt(bytes==null?-1:bytes.length);
            if(bytes!=null)out.write(bytes);
            out.flush();
            if(watch!=null)status(bytes==null?"读取失败":"已发送",index,error);
        }
    }
    private static void connect(SSLContext tls,byte[] key)throws Exception{
        InetAddress local=wireless();
        if(local==null){status("等待指定局域网连接",-1,"");return;}
        try(Socket raw=new Socket(Proxy.NO_PROXY)){
            raw.bind(new InetSocketAddress(local,0));
            if(paused())return;
            InetAddress tv=privateAddress(TARGET);
            raw.connect(new InetSocketAddress(tv,PORT),CONNECT_MS);
            raw.setTcpNoDelay(true);
            raw.setKeepAlive(true);
            Watch watch=new Watch(raw);
            watch.start();
            try(SSLSocket socket=(SSLSocket)tls.getSocketFactory().createSocket(raw,TARGET,PORT,true)){
                serve(socket,key,watch);
            }catch(Exception closed){
                if(watch.timeout)throw new SocketTimeoutException();
                throw closed;
            }finally{watch.interrupt();}
        }
    }
    private static void run()throws Exception{
        byte[] key=null;
        try{
            key=load("relay.key",32);
            if(key.length!=32)throw new IOException();
            SSLContext tls=context();
            status("等待电视",-1,"");
            while(!Thread.currentThread().isInterrupted()){
                if(paused()){
                    status("已暂停",-1,"");
                    while(paused())Thread.sleep(250);
                }
                try{connect(tls,key);}
                catch(Exception ex){if(!paused())status("等待电视",-1,category(ex));}
                for(int i=0;i<12&&!paused();i++)Thread.sleep(250);
            }
        }finally{if(key!=null)Arrays.fill(key,(byte)0);}
    }
    public static void main(String[] args){
        if(args.length==1&&"--check".equals(args[0])){
            // Only inspect this PC. No request for account details, no connection or service.
            try{
                if(wireless()==null)System.exit(11);
                if(context()==null)System.exit(12);
                if(Files.size(Paths.get("relay.key"))!=32)System.exit(13);
            }catch(Exception notReady){System.exit(14);}
            return;
        }
        try{
            if(args.length==1&&"--disable".equals(args[0])){
                try{Files.createFile(PAUSE);}catch(FileAlreadyExistsException exists){}
                status("已暂停",-1,"");return;
            }
            if(args.length==1&&"--enable".equals(args[0])){
                if(Files.isRegularFile(PAUSE,LinkOption.NOFOLLOW_LINKS))Files.deleteIfExists(PAUSE);
            }else if(args.length!=0)return;
            if(paused()){status("已暂停",-1,"");return;}
            try(FileChannel channel=FileChannel.open(Paths.get("relay.lock"),StandardOpenOption.CREATE,
                    StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);
                FileLock lock=channel.tryLock()){
                if(lock!=null)run();
            }
        }catch(Exception stopped){status("未启动",-1,"本机配置或文件不可用");}
    }
    private DeskLink(){}
}
