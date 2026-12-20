package cn.yingying.tv;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;

/** A temporary single-episode source. Never accepts a URL from the player. */
final class LocalHls implements Closeable {
    // Preserve the working single-episode client's budget for each individual request.
    // A new request after a short timeout can restart the same CDN preparation delay.
    static final int CONNECT_MS=12000, READ_MS=18000;
    static final int STARTUP_SECONDS=(CONNECT_MS+READ_MS)/1000+5;
    private final String prefix="/"+UUID.randomUUID()+"/";
    private final ArrayList<URL> segments=new ArrayList<URL>();
    private final Set<Socket> clients=Collections.synchronizedSet(new HashSet<Socket>());
    private final Set<HttpsURLConnection> upstream=Collections.synchronizedSet(new HashSet<HttpsURLConnection>());
    private final ExecutorService pool=Executors.newFixedThreadPool(4);
    private final byte[] manifest;
    private final byte[][] bundled;
    private final SegmentCdn.Resolver resolver;
    // Keep the first two small segments in RAM for reopens by Android's media extractor.
    private final java.util.concurrent.atomic.AtomicReferenceArray<byte[]> startup=
        new java.util.concurrent.atomic.AtomicReferenceArray<byte[]>(2);
    private final ServerSocket listener;
    private volatile boolean closed;
    volatile String failure="";
    private int failedIndex=-1;
    private synchronized void failed(int index,String message){failedIndex=index;failure=message;}
    private synchronized void recovered(int index){
        if(failedIndex==index){failedIndex=-1;failure="";}
    }
    private static boolean retryable(int status){
        return status==408||status==500||status==502||status==503||status==504;
    }
    // Per-request counters only. No media identifiers, network addresses or provider messages.
    private static final class SegmentTrace {
        final int number;
        final long start=System.nanoTime();
        int attempt=1;
        boolean finished;
        SegmentTrace(int index){
            number=index+1;
            if(sample(0))TvTrace.note("SEG_START",number,0,0,attempt);
        }
        int elapsed(){return (int)Math.min(Integer.MAX_VALUE,(System.nanoTime()-start)/1000000L);}
        boolean sample(int ms){return number<=2||number%30==0||ms>=3000;}
        void http(int status){
            int ms=elapsed();
            if(status>=400||sample(ms))TvTrace.note("SEG_HTTP",number,status,ms,attempt);
        }
        void retry(int status){TvTrace.note("SEG_RETRY",number,status,elapsed(),attempt);}
        void fail(int status){
            if(!finished)TvTrace.note("SEG_FAIL",number,status,elapsed(),attempt);
            finished=true;
        }
        void close(int status){
            int ms=elapsed();
            if(!finished&&(status<0||sample(ms)))TvTrace.note("SEG_CLOSE",number,status,ms,attempt);
            finished=true;
        }
        void success(int status,long bytes){
            int ms=elapsed();
            if(!finished&&sample(ms))TvTrace.note("SEG_OK",number,status,ms,(int)Math.min(Integer.MAX_VALUE,bytes));
            finished=true;
        }
    }
    static final class UnsafeRedirect extends IOException {
        final int detail;
        UnsafeRedirect(){this(-8);}
        UnsafeRedirect(int detail){this.detail=detail;}
    }
    interface SegmentSource {byte[] get(int index,int count)throws IOException;}
    private volatile SegmentSource backup;
    private volatile long assistUntil;
    private volatile boolean adjusted;
    void backup(SegmentSource source){backup=source;}
    static URL redirect(URL current,String location,int hops)throws UnsafeRedirect {
        if(hops>4||SegmentCdn.edge(current))throw new UnsafeRedirect(-11);
        if(location==null||location.trim().length()==0)throw new UnsafeRedirect(-12);
        if(location.length()>16384||location.indexOf('\\')>=0||location.matches("(?s).*\\p{Cntrl}.*"))
            throw new UnsafeRedirect(-13);
        String target=location.trim();
        // Browser fragments never go over the wire. Preserve the exact signed query.
        int hash=target.indexOf('#');
        if(hash>=0)target=target.substring(0,hash);
        if(target.length()==0||target.startsWith("///"))throw new UnsafeRedirect(-13);
        URL next;
        try{
            next=new URL(current,target.replace(" ","%20"));
            String host=next.getHost();
            String authority=host+(next.getPort()==-1?"":":"+next.getPort());
            if(next.getUserInfo()!=null||!authority.equalsIgnoreCase(next.getAuthority())||
                host.length()>253||!host.matches("(?i)[a-z0-9-]+(?:\\.[a-z0-9-]+)*"))
                throw new UnsafeRedirect(-13);
            if(SegmentCdn.allowed(current,next,target,hops))return next;
            if(!("https".equals(next.getProtocol())&&(next.getPort()==-1||next.getPort()==443))&&
               !("http".equals(next.getProtocol())&&(next.getPort()==-1||next.getPort()==80)))
                throw new UnsafeRedirect(-14);
        }catch(MalformedURLException invalid){throw new UnsafeRedirect(-13);}
        try{return media(next);}catch(IOException untrusted){throw new UnsafeRedirect(-15);}
    }
    private byte[] assisted(int index)throws IOException{
        SegmentSource source=backup;
        if(closed||source==null)return null;
        byte[] block=source.get(index,segments.size());
        if(block==null||block.length<188||block.length>8388608||block.length%188!=0)throw new IOException();
        for(int pos=0;pos<block.length;pos+=188)if(block[pos]!=0x47)throw new IOException();
        if(index<startup.length()&&block.length<=1048576)startup.set(index,block);
        return block;
    }
    static String connectionFailure(Exception error){
        if(error instanceof UnsafeRedirect)return "网盘分片重定向异常，已停止连接。";
        if(error instanceof UnknownHostException)return "无法解析网盘分片域名，请检查设备的网络和 DNS。";
        if(error instanceof javax.net.ssl.SSLException)return "网盘分片 HTTPS 连接失败，请检查设备日期和网络。";
        if(error instanceof SocketTimeoutException)return "等待网盘分片超时，请稍后重试。";
        if(error instanceof NoRouteToHostException||error instanceof ConnectException)return "无法连接网盘分片服务器，请检查设备网络。";
        if(error instanceof SocketException||error instanceof EOFException)return "网盘分片连接提前断开。";
        return "未能读取网盘分片，请稍后重试。";
    }

    private static URL media(URL url) throws IOException {
        String host=url.getHost().toLowerCase(Locale.US);
        if(!("baidupcs.com".equals(host)||host.endsWith(".baidupcs.com")||host.endsWith(".baidu.com")
            ||host.endsWith(".bcebos.com")||host.endsWith(".baidubce.com"))
            ||!host.matches("[a-z0-9.-]+")||host.contains("..")||url.getUserInfo()!=null||url.getRef()!=null
            ||url.toString().contains("\\")||url.toString().matches(".*[\\s\\p{Cntrl}].*")) throw new IOException();
        if("http".equals(url.getProtocol())&&(url.getPort()==-1||url.getPort()==80))
            return new URL("https",host,-1,url.getFile());
        if(!"https".equals(url.getProtocol())||(url.getPort()!=-1&&url.getPort()!=443)) throw new IOException();
        return url;
    }

    static final class Partial extends MainActivity.Problem{
        final int parts;
        Partial(int parts){super("已取得部分分片，整集转码可能尚未完成。请稍后重试。");this.parts=parts;}
    }
    LocalHls(String text) throws Exception {this(text,null);}
    LocalHls(String text,byte[][] demo) throws Exception {
        this(text,demo,InetAddress::getAllByName);
    }
    LocalHls(String text,byte[][] demo,SegmentCdn.Resolver resolver) throws Exception {
        this.resolver=resolver;
        bundled=demo;
        StringBuilder clean=new StringBuilder();
        boolean pending=false, end=false;
        for(String row:text.split("\n")){
            String line=row.trim();
            if(line.length()==0) continue;
            if(clean.length()==0 && !line.equals("#EXTM3U"))throw new IOException();
            if(line.startsWith("#")){
                if(line.startsWith("#EXT-X-KEY")||line.startsWith("#EXT-X-SESSION-KEY"))
                    throw new MainActivity.Problem("该播放清单要求专用解密能力，请使用百度官方播放器。");
                if(line.startsWith("#EXT-X-STREAM-INF")||line.contains("URI=")||line.startsWith("#EXT-X-BYTERANGE"))
                    throw new MainActivity.Problem("当前清单含多码率、外部轨道或分段范围，请尝试切换画质。");
                if(line.startsWith("#EXTINF:")){
                    if(pending||end||!line.matches("#EXTINF:[0-9]+(\\.[0-9]+)?,.*"))throw new IOException();
                    pending=true;
                    line=line.substring(0,line.indexOf(',')+1);
                }else if(line.equals("#EXT-X-ENDLIST")) end=true;
                else if(!line.matches("#EXTM3U|#EXT-X-(VERSION|MEDIA-SEQUENCE|TARGETDURATION|DISCONTINUITY-SEQUENCE):[0-9]+|#EXT-X-(DISCONTINUITY|INDEPENDENT-SEGMENTS)|#EXT-X-PLAYLIST-TYPE:(VOD|EVENT)"))continue;
                clean.append(line).append('\n');
            }else{
                if(!pending||end||segments.size()>=10000)throw new IOException();
                URL url=null;
                if(demo!=null){
                    int index=segments.size();
                    if(index>=demo.length||!line.equals("demo"+index+".ts")||demo[index]==null||demo[index].length==0)
                        throw new IOException();
                }else{
                    try{url=media(new URL(line));}catch(IOException e){
                        throw new MainActivity.Problem("清单含相对地址或未确认的分片域名，已停止。");
                    }
                }
                clean.append(prefix).append(segments.size()).append(".ts\n");
                segments.add(url);pending=false;
            }
        }
        if(segments.isEmpty()||pending||(demo!=null&&segments.size()!=demo.length))throw new IOException();
        if(!end)throw new Partial(segments.size());
        manifest=clean.toString().getBytes("UTF-8");
        listener=new ServerSocket(0,6,InetAddress.getByName("127.0.0.1"));
        new Thread("local-hls"){
            public void run(){
                while(!closed)try{
                    final Socket s=listener.accept();
                    if(closed||!s.getInetAddress().isLoopbackAddress()||clients.size()>=10){s.close();continue;}
                    clients.add(s);
                    try{pool.execute(new Runnable(){public void run(){handle(s);}});}
                    catch(RejectedExecutionException e){s.close();}
                }catch(IOException e){break;}
            }
        }.start();
    }
    String location(){return "http://127.0.0.1:"+listener.getLocalPort()+prefix+"episode.m3u8";}
    int count(){return segments.size();}
    private static String line(InputStream in) throws IOException{
        StringBuilder b=new StringBuilder();
        while(b.length()<4096){
            int n=in.read();if(n<0)throw new EOFException();
            if(n=='\n')return b.toString().trim();
            b.append((char)n);
        }
        throw new IOException();
    }
    private static void send(OutputStream out,String headers) throws IOException{
        out.write((headers+"\r\nConnection: close\r\nCache-Control: no-store\r\n\r\n").getBytes("US-ASCII"));
    }
    private static void localBytes(OutputStream out,byte[] data,String type,boolean head,String range,SegmentTrace trace)throws IOException{
        int first=0,last=data.length-1;
        String header="HTTP/1.1 200 OK";
        if(range!=null){
            int dash=range.indexOf('-');
            long start=Long.parseLong(range.substring(6,dash));
            long end=range.endsWith("-")?last:Long.parseLong(range.substring(dash+1));
            if(start>last||end<start){
                if(trace!=null)trace.fail(416);
                send(out,"HTTP/1.1 416 Range Not Satisfiable\r\nContent-Range: bytes */"+data.length);
                return;
            }
            first=(int)start;last=(int)Math.min(end,last);
            header="HTTP/1.1 206 Partial Content\r\nContent-Range: bytes "+first+"-"+last+"/"+data.length;
        }
        send(out,header+"\r\nContent-Type: "+type+"\r\nAccept-Ranges: bytes\r\nContent-Length: "+(last-first+1));
        if(!head)out.write(data,first,last-first+1);
        if(trace!=null)trace.success(range==null?200:206,head?0:last-first+1);
    }
    // After sending headers we can only close a broken response, never append a retry.
    // Only reads belong to the upstream. The player can cancel a write on seek or exit.
    void relaySegment(int index,InputStream data,OutputStream out,int size)throws IOException{
        relaySegment(index,data,out,size,200,new SegmentTrace(index));
    }
    private void relaySegment(int index,InputStream data,OutputStream out,int size,int status,SegmentTrace trace)throws IOException{
        byte[] buf=new byte[32768];
        long bytes=0;
        while(!closed){
            int n;
            try{n=data.read(buf);}
            catch(IOException interrupted){
                if(!closed){
                    failed(index,"视频分片读取中断，请重新取流。");
                    trace.fail(TvTrace.kind(interrupted));
                }else trace.close(0);
                throw interrupted;
            }
            if(n<0)break;
            try{out.write(buf,0,n);}
            catch(IOException cancelled){trace.close(closed?0:TvTrace.kind(cancelled));throw cancelled;}
            bytes+=n;
        }
        if(closed){trace.close(0);return;}
        if(bytes==0||(size>=0&&bytes!=size)){
            failed(index,"视频分片读取中断，请重新取流。");
            trace.fail(TvTrace.kind(new EOFException()));
        }else{recovered(index);trace.success(status,bytes);}
    }
    private static final class EdgePart {
        final byte[] data;
        final String partial;
        EdgePart(byte[] data,String partial){this.data=data;this.partial=partial;}
    }
    // Fetch this one hop separately. Never copy the original query, cookies or auth headers.
    // Verify the response before writing to Android, so a failed edge can return to the origin.
    private EdgePart edgePart(URL url,String range,SegmentTrace trace)throws IOException{
        SegmentCdn.checkAddress(url,resolver);
        if(closed)throw new InterruptedIOException();
        HttpsURLConnection c=(HttpsURLConnection)url.openConnection();
        upstream.add(c);
        try{
            if(closed)throw new InterruptedIOException();
            c.setInstanceFollowRedirects(false);c.setUseCaches(false);
            c.setConnectTimeout(4000);c.setReadTimeout(6500);
            c.setRequestProperty("User-Agent","xpanvideo;netdisk;client");
            c.setRequestProperty("Accept-Encoding","identity");
            if(range!=null)c.setRequestProperty("Range",range);
            int status=c.getResponseCode();
            trace.http(status);
            if(status!=200&&status!=206)throw new IOException();
            int size=c.getContentLength();
            if(size==0||size>8388608)throw new IOException();
            byte[] bytes=readBounded(c.getInputStream(),1);
            if(size>=0&&bytes.length!=size)throw new EOFException();
            String span=c.getHeaderField("Content-Range");
            if(status==206||span!=null){
                if(span==null||!span.matches("bytes [0-9]{1,8}-[0-9]{1,8}/[0-9]{1,8}"))throw new IOException();
                int dash=span.indexOf('-'),slash=span.indexOf('/');
                int start=Integer.parseInt(span.substring(6,dash)),end=Integer.parseInt(span.substring(dash+1,slash));
                int total=Integer.parseInt(span.substring(slash+1));
                if(end>=total||total>8388608||total%188!=0||end-start+1!=bytes.length)throw new IOException();
                if(start!=0||bytes.length!=total){
                    if(status!=206||range==null)throw new IOException();
                    int sep=range.indexOf('-');
                    long last=range.endsWith("-")?total-1:Long.parseLong(range.substring(sep+1));
                    if(start!=Long.parseLong(range.substring(6,sep))||end!=Math.min(last,total-1))throw new IOException();
                    for(int i=(188-start%188)%188;i<bytes.length;i+=188)if(bytes[i]!=0x47)throw new IOException();
                    return new EdgePart(bytes,span);
                }
            }
            if(bytes.length%188!=0)throw new IOException();
            for(int i=0;i<bytes.length;i+=188)if(bytes[i]!=0x47)throw new IOException();
            return new EdgePart(bytes,null);
        }finally{upstream.remove(c);c.disconnect();}
    }
    private void handle(Socket socket){
        HttpsURLConnection conn=null;
        boolean awaitingUpstream=false;
        SegmentTrace trace=null;
        int index=-1;
        try{
            socket.setSoTimeout(6000);
            InputStream in=new BufferedInputStream(socket.getInputStream());
            OutputStream out=socket.getOutputStream();
            String[] req=line(in).split(" ");
            if(req.length!=3||(!req[0].equals("GET")&&!req[0].equals("HEAD"))||!req[1].startsWith(prefix))return;
            boolean head=req[0].equals("HEAD");
            String file=req[1].substring(prefix.length()),range=null;
            for(int n=0;;n++){
                if(n>48)return;
                String h=line(in);
                if(h.length()==0)break;
                if(h.regionMatches(true,0,"Range:",0,6)){
                    range=h.substring(6).trim();
                    if(!range.matches("bytes=[0-9]{1,14}-[0-9]{0,14}"))return;
                }
            }
            if(file.equals("episode.m3u8")){
                localBytes(out,manifest,"application/vnd.apple.mpegurl",head,range,null);
                return;
            }
            if(!file.matches("[0-9]{1,5}\\.ts"))return;
            index=Integer.parseInt(file.substring(0,file.length()-3));
            if(index>=segments.size())return;
            trace=new SegmentTrace(index);
            if(bundled!=null){
                localBytes(out,bundled[index],"video/mp2t",head,range,trace);
                return;
            }
            byte[] saved=index<startup.length()?startup.get(index):null;
            if(saved!=null){localBytes(out,saved,"video/mp2t",head,range,trace);return;}
            URL original=segments.get(index),u=original;
            boolean triedBackup=false;
            if(backup!=null&&System.nanoTime()-assistUntil<0&&assistUntil!=0){
                byte[] block=null;
                triedBackup=true;
                try{block=assisted(index);}catch(IOException unavailable){assistUntil=0;}
                if(closed)return;
                if(block!=null){
                    recovered(index);localBytes(out,block,"video/mp2t",head,range,trace);return;
                }
            }
            boolean alternate=adjusted;
            boolean switched=false;
            int retries=0,redirects=0;
            awaitingUpstream=true;
            try{
            while(!closed){
                trace.attempt=1+retries+redirects;
                conn=(HttpsURLConnection)u.openConnection();
                upstream.add(conn);
                if(closed)return;
                conn.setConnectTimeout(switched&&backup!=null?4000:CONNECT_MS);
                conn.setReadTimeout(switched&&backup!=null?6000:READ_MS);
                conn.setUseCaches(false);conn.setInstanceFollowRedirects(false);
                conn.setRequestProperty("User-Agent","xpanvideo;netdisk;client");
                conn.setRequestProperty("Accept-Encoding","identity");
                if(retries>0)conn.setRequestProperty("Connection","close");
                if(alternate){
                    if(range==null||range.equals("bytes=0-"))conn.setRequestProperty("Range","bytes=0-8388607");
                    // For other ranges request a complete segment, then slice locally.
                }else if(range!=null)conn.setRequestProperty("Range",range);
                int status,errorKind=0;
                try{status=conn.getResponseCode();}
                catch(javax.net.ssl.SSLException secure){throw secure;}
                catch(IOException transientError){
                    if(retries>=2||closed||switched&&backup!=null)throw transientError;
                    errorKind=TvTrace.kind(transientError);
                    status=-1;
                }
                if(status>0)trace.http(status);
                else if(errorKind==0)errorKind=TvTrace.kind(new IOException());
                if((status==-1||retryable(status))&&retries<2&&!closed&&!(switched&&backup!=null)){
                    trace.retry(status>0?status:errorKind);
                    upstream.remove(conn);conn.disconnect();conn=null;
                    Thread.sleep(++retries==1?300:900);
                    continue;
                }
                if(status==301||status==302||status==303||status==307||status==308){
                    String target=conn.getHeaderField("Location");
                    upstream.remove(conn);conn.disconnect();conn=null;
                    try{u=redirect(u,target,++redirects);}
                    catch(UnsafeRedirect rejected){
                        TvTrace.redirect(u,target,rejected.detail,index+1);
                        trace.retry(rejected.detail);
                        // Never fetch a rejected destination, even from the desktop.
                        // One new request to the original trusted URI, then an independent grant.
                        if(!switched&&redirects<=4){
                            alternate=!alternate;switched=true;u=original;continue;
                        }
                        switched=true;
                        throw rejected;
                    }
                    if(SegmentCdn.edge(u)){
                        trace.attempt++;
                        EdgePart part;
                        try{part=edgePart(u,range,trace);}
                        catch(IOException unavailable){
                            if(closed)return;
                            trace.retry(TvTrace.kind(unavailable));
                            if(switched)throw unavailable;
                            switched=true;alternate=!alternate;u=original;
                            continue;
                        }
                        if(closed)return;
                        awaitingUpstream=false;recovered(index);
                        if(part.partial==null){
                            if(index<startup.length()&&part.data.length<=1048576)startup.set(index,part.data);
                            localBytes(out,part.data,"video/mp2t",head,range,trace);
                        }else{
                            send(out,"HTTP/1.1 206 Partial Content\r\nContent-Type: video/mp2t\r\nAccept-Ranges: bytes\r\nContent-Range: "+
                                part.partial+"\r\nContent-Length: "+part.data.length);
                            if(!head)out.write(part.data);
                            trace.success(206,head?0:part.data.length);
                        }
                        return;
                    }
                    continue;
                }
                if(status!=200&&status!=206){
                    if(switched&&backup!=null&&!triedBackup)throw new IOException();
                    awaitingUpstream=false;
                    trace.fail(status>0?status:errorKind);
                    failed(index,"视频分片返回 HTTP "+status+"。请重试获取清单。");
                    send(out,"HTTP/1.1 502 Bad Gateway");return;
                }
                String headers="HTTP/1.1 "+(status==206?"206 Partial Content":"200 OK")+"\r\nContent-Type: video/mp2t";
                int size=conn.getContentLength();
                // Buffer small startup responses before committing HTTP headers. A broken
                // upstream can then be retried without ever splicing two responses.
                if(alternate){
                    String span=conn.getHeaderField("Content-Range");
                    if(status==206&&(size<=0||!("bytes 0-"+(size-1)+"/"+size).equals(span)))throw new IOException();
                    if(size<0&&status==200){
                        byte[] block=readBounded(conn.getInputStream());
                        if(closed)return;
                        adjusted=true;
                        if(index<startup.length()&&block.length<=1048576)startup.set(index,block);
                        awaitingUpstream=false;recovered(index);
                        localBytes(out,block,"video/mp2t",head,range,trace);return;
                    }
                    if(size<188||size>8388608)throw new IOException();
                    byte[] block=new byte[size];
                    try(DataInputStream data=new DataInputStream(conn.getInputStream())){data.readFully(block);}
                    if(closed)return;
                    adjusted=true;
                    if(index<startup.length()&&size<=1048576)startup.set(index,block);
                    awaitingUpstream=false;recovered(index);
                    localBytes(out,block,"video/mp2t",head,range,trace);return;
                }
                if(!head&&index<startup.length()&&size>=188&&size<=1048576){
                    byte[] startupBytes=new byte[size];
                    try(DataInputStream data=new DataInputStream(conn.getInputStream())){
                        data.readFully(startupBytes);
                    }catch(javax.net.ssl.SSLException tls){throw tls;}
                    catch(IOException interrupted){
                        if(closed||retries>=2)throw interrupted;
                        trace.retry(TvTrace.kind(interrupted));
                        upstream.remove(conn);conn.disconnect();conn=null;
                        Thread.sleep(++retries==1?300:900);continue;
                    }
                    if(closed)return;
                    awaitingUpstream=false;
                    recovered(index);
                    if(status==200){
                        startup.set(index,startupBytes);
                        localBytes(out,startupBytes,"video/mp2t",false,range,trace);return;
                    }
                    String span=conn.getHeaderField("Content-Range");
                    if(("bytes 0-"+(size-1)+"/"+size).equals(span))startup.set(index,startupBytes);
                    if(span!=null&&span.matches("bytes [0-9]+-[0-9]+/[0-9]+"))headers+="\r\nContent-Range: "+span;
                    send(out,headers+"\r\nAccept-Ranges: bytes\r\nContent-Length: "+size);
                    out.write(startupBytes);trace.success(status,size);return;
                }
                if(size>=0)headers+="\r\nContent-Length: "+size;
                String cr=conn.getHeaderField("Content-Range");
                if(cr!=null&&cr.matches("bytes [0-9]+-[0-9]+/[0-9]+"))headers+="\r\nContent-Range: "+cr;
                try(InputStream data=head?null:conn.getInputStream()){
                    awaitingUpstream=false;
                    send(out,headers);
                    if(!head)relaySegment(index,data,out,size,status,trace);
                    else trace.success(status,0);
                }
                return;
            }
            }catch(IOException failedRetry){
                // A rejected redirect may be followed by a 403 or a broken response.
                // Never stitch two responses or retry a write cancelled by the player.
                if(!awaitingUpstream||closed||!switched||backup==null||triedBackup)throw failedRetry;
                if(conn!=null){upstream.remove(conn);conn.disconnect();conn=null;}
                byte[] block;
                try{block=assisted(index);}catch(IOException unavailable){throw failedRetry;}
                if(block==null)throw failedRetry;
                if(closed)return;
                assistUntil=System.nanoTime()+TimeUnit.MINUTES.toNanos(2);
                awaitingUpstream=false;recovered(index);
                localBytes(out,block,"video/mp2t",head,range,trace);
            }
        }catch(Exception e){
            if(trace!=null&&!trace.finished){
                if(closed)trace.close(0);
                else if(awaitingUpstream)trace.fail(TvTrace.kind(e));
                else trace.close(TvTrace.kind(e));
            }
            if(awaitingUpstream&&!closed){
                failed(index,"分片 "+(index+1)+"  ·  "+connectionFailure(e));
                try{send(socket.getOutputStream(),"HTTP/1.1 502 Bad Gateway\r\nContent-Length: 0");}catch(IOException ignored){}
            }
        }
        finally{
            if(trace!=null&&!trace.finished)trace.close(0);
            if(conn!=null){upstream.remove(conn);conn.disconnect();}
            clients.remove(socket);try{socket.close();}catch(IOException ignored){}
        }
    }
    private static byte[] readBounded(InputStream source)throws IOException{
        return readBounded(source,188);
    }
    private static byte[] readBounded(InputStream source,int minimum)throws IOException{
        try(InputStream in=source){
            byte[] buf=new byte[32768];
            ByteArrayOutputStream block=new ByteArrayOutputStream();
            for(int n;(n=in.read(buf))!=-1;){
                if(block.size()+n>8388608)throw new IOException();
                block.write(buf,0,n);
            }
            if(block.size()<minimum)throw new EOFException();
            return block.toByteArray();
        }
    }
    public void close(){
        closed=true;
        try{listener.close();}catch(IOException ignored){}
        pool.shutdownNow();
        for(Socket s:clients.toArray(new Socket[0]))try{s.close();}catch(IOException ignored){}
        final HttpsURLConnection[] active=upstream.toArray(new HttpsURLConnection[0]);
        new Thread(){public void run(){for(HttpsURLConnection c:active)c.disconnect();}}.start();
    }
}
