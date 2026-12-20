package cn.yingying.tv;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicReference;

/** One temporary, seekable file for the device's media player. Both source offsets are inclusive. */
final class OriginalStream implements Closeable {
    interface Source { InputStream open(long first,long last)throws IOException; }
    private static final int LIMIT=6;
    private final long size;
    private final String route,type,url;
    private final Source source;
    private final ServerSocket listener;
    private final Set<Client> clients=new HashSet<>();
    private final ExecutorService workers=Executors.newFixedThreadPool(LIMIT,r->daemon(r,"yy-file-read"));
    private final ExecutorService disconnects=Executors.newFixedThreadPool(LIMIT,r->daemon(r,"yy-file-peer"));
    private volatile boolean closed;
    volatile String failure="";
    private long failedOffset=-1;

    OriginalStream(long size,String ext,Source source)throws IOException{
        if(size<0||source==null||ext==null||!ext.matches("[A-Za-z0-9]{1,12}"))throw new IOException();
        this.size=size;
        this.source=source;
        ext=ext.toLowerCase(Locale.US);
        type=mime(ext);
        route="/"+UUID.randomUUID()+"/video."+ext;
        listener=new ServerSocket(0,LIMIT,InetAddress.getByName("127.0.0.1"));
        url="http://127.0.0.1:"+listener.getLocalPort()+route;
        daemon(this::accept,"yy-file-listen").start();
    }
    String location(){return url;}
    private static Thread daemon(Runnable r,String name){
        Thread t=new Thread(r,name);t.setDaemon(true);return t;
    }
    private static String mime(String ext){
        switch(ext){
            case "mp4":case "m4v":return "video/mp4";
            case "mkv":return "video/x-matroska";
            case "webm":return "video/webm";
            case "mov":return "video/quicktime";
            case "avi":return "video/x-msvideo";
            case "ts":case "mts":case "m2ts":return "video/mp2t";
            case "mpg":case "mpeg":case "vob":return "video/mpeg";
            case "wmv":return "video/x-ms-wmv";
            case "3gp":return "video/3gpp";
            case "flv":case "f4v":return "video/x-flv";
            case "ogv":return "video/ogg";
            default:return "application/octet-stream";
        }
    }
    private static void dispose(Closeable c){
        if(c!=null)try{c.close();}catch(Exception ignored){}
    }
    private void accept(){
        while(!closed){
            Socket s;
            try{s=listener.accept();}catch(IOException stopped){close();return;}
            synchronized(clients){
                // On a rapid seek the new connection can arrive just before the
                // cancelled one unwinds. Briefly wait without adding a worker.
                if(!closed&&clients.size()>=LIMIT){
                    try{clients.wait(250);}catch(InterruptedException stop){Thread.currentThread().interrupt();}
                }
                if(closed||!s.getInetAddress().isLoopbackAddress()||clients.size()>=LIMIT){dispose(s);continue;}
                Client client=new Client(s);
                clients.add(client);
                workers.execute(client);
            }
        }
    }
    private synchronized void failed(long offset){
        if(!closed){failedOffset=offset;failure="原文件读取中断，请检查网络后重试。";}
    }
    private synchronized void recovered(long offset){
        if(failedOffset==offset){failedOffset=-1;failure="";}
    }
    private static String line(InputStream in)throws IOException{
        StringBuilder text=new StringBuilder();
        while(text.length()<4096){
            int b=in.read();
            if(b<0)throw new EOFException();
            if(b=='\n')return text.toString();
            if(b=='\r'&&in.read()=='\n')return text.toString();
            if(b<32&&b!='\t'||b==127)throw new IOException();
            text.append((char)b);
        }
        throw new IOException();
    }
    private static void headers(OutputStream out,String status,long length,String extra)throws IOException{
        String text="HTTP/1.1 "+status+"\r\nConnection: close\r\nCache-Control: private, no-store\r\n"+
            "Accept-Ranges: bytes\r\nContent-Length: "+length+"\r\n"+extra+"\r\n";
        out.write(text.getBytes("US-ASCII"));
    }
    private long[] range(String value){
        if(size==0||!value.matches("(?i)bytes=[0-9]*-[0-9]*"))return null;
        int dash=value.indexOf('-');
        try{
            if(dash==6){
                long suffix=Long.parseLong(value.substring(7));
                return suffix>0?new long[]{Math.max(0,size-suffix),size-1}:null;
            }
            long first=Long.parseLong(value.substring(6,dash));
            long last=dash+1==value.length()?size-1:Math.min(size-1,Long.parseLong(value.substring(dash+1)));
            return first<=last?new long[]{first,last}:null;
        }catch(NumberFormatException invalid){return null;}
    }
    private final class Client implements Runnable {
        final Socket socket;
        volatile boolean abandoned;
        final AtomicReference<InputStream> upstream=new AtomicReference<>();
        Client(Socket s){socket=s;}
        void release(){dispose(upstream.getAndSet(null));}
        private void watchDisconnect(InputStream in)throws IOException{
            // The player uses one request per socket. A seek can reset or close
            // it while read() is waiting for the next remote block. Do not keep
            // downloading the old position until the next write happens to fail.
            socket.setSoTimeout(0);
            try{
                disconnects.execute(()->{
                    try{if(in.read()!=-1)return;}catch(IOException disconnected){}
                    if(!closed&&!socket.isClosed()){
                        abandoned=true;
                        release();
                    }
                });
            }catch(RejectedExecutionException stopped){throw new InterruptedIOException();}
        }
        public void run(){
            try{
                socket.setSoTimeout(5000);
                handle(new BufferedInputStream(socket.getInputStream()),socket.getOutputStream());
            }catch(IOException cancelled){/* Local player disconnected or sent a malformed request. */}
            finally{
                dispose(socket);release();
                synchronized(clients){clients.remove(this);clients.notifyAll();}
            }
        }
        private void handle(InputStream in,OutputStream out)throws IOException{
            String[] request=line(in).split(" ");
            if(request.length!=3||!("HTTP/1.1".equals(request[2])||"HTTP/1.0".equals(request[2]))){
                headers(out,"400 Bad Request",0,"");return;
            }
            String range=null;
            int total=0;
            for(int i=0;;i++){
                String h=line(in);
                if(h.isEmpty())break;
                if(i>=64||(total+=h.length())>16384){headers(out,"431 Request Header Fields Too Large",0,"");return;}
                int colon=h.indexOf(':');
                if(colon<1){headers(out,"400 Bad Request",0,"");return;}
                if("Range".equalsIgnoreCase(h.substring(0,colon).trim()))
                    range=range==null?h.substring(colon+1).trim():"";
            }
            if(!route.equals(request[1])){headers(out,"404 Not Found",0,"");return;}
            boolean head="HEAD".equals(request[0]);
            if(!head&&!"GET".equals(request[0])){headers(out,"405 Method Not Allowed",0,"Allow: GET, HEAD\r\n");return;}
            long first=0,last=size-1;
            String extra="Content-Type: "+type+"\r\n";
            if(range!=null){
                long[] bounds=range(range);
                if(bounds==null){
                    headers(out,"416 Range Not Satisfiable",0,"Content-Range: bytes */"+size+"\r\n");return;
                }
                first=bounds[0];last=bounds[1];
                extra+="Content-Range: bytes "+first+"-"+last+"/"+size+"\r\n";
            }
            long remaining=last-first+1;
            String status=range==null?"200 OK":"206 Partial Content";
            if(head||remaining==0){headers(out,status,remaining,extra);return;}
            if(closed)return;
            InputStream data;
            try{
                data=source.open(first,last);
                if(data==null)throw new IOException();
            }catch(IOException|RuntimeException unavailable){
                if(!closed){failed(first);headers(out,"502 Bad Gateway",0,"");}
                return;
            }
            upstream.set(data);
            if(closed)return;
            headers(out,status,remaining,extra);
            if(remaining>256*1024)watchDisconnect(in);
            byte[] buffer=new byte[32768];
            while(!closed&&!abandoned&&remaining>0){
                int n;
                try{
                    n=data.read(buffer,0,(int)Math.min(buffer.length,remaining));
                    if(n<=0)throw new EOFException();
                }catch(IOException|RuntimeException interrupted){if(!abandoned)failed(first);return;}
                // A seek can close this socket mid-write. This is not a source error.
                out.write(buffer,0,n);
                remaining-=n;
            }
            if(!closed&&remaining==0)recovered(first);
        }
    }
    @Override public void close(){
        Client[] active;
        synchronized(clients){
            if(closed)return;
            closed=true;
            active=clients.toArray(new Client[0]);
            clients.clear();
        }
        dispose(listener);
        workers.shutdownNow();
        disconnects.shutdownNow();
        for(Client c:active){
            dispose(c.socket);
            // A remote stream's close may block on network I/O. Keep it off the UI thread.
            if(c.upstream.get()!=null)daemon(c::release,"yy-file-stop").start();
        }
    }
}
