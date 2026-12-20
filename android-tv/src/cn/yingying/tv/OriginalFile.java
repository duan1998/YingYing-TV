package cn.yingying.tv;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.regex.Pattern;
import java.util.concurrent.*;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLException;

/** One authorized original. Opening/closing is local; reads belong to a media worker.
 * A block is never returned to the player before its complete byte interval is verified. */
final class OriginalFile implements Closeable {
    private static final int BLOCK=2*1024*1024;
    private static final String ORIGIN="d.pcs.baidu.com";
    private static final Pattern CREDENTIAL=Pattern.compile(
        "(?i)(?:^|[?&;])(?:access_token|refresh_token|client_secret|app_secret|bduss|authorization)(?:=|$)");
    private final URL authorized;
    private final long size;
    private final boolean json;
    private final SegmentCdn.Resolver resolver;
    private final Set<Slice> streams=new HashSet<>();
    private volatile boolean closed;
    private String entity;
    // Short-lived, file-scoped final HTTPS destination. It is never written to
    // disk, added to diagnostics or shared with the player or another episode.
    private static final class Route {
        final URL target;
        final long started=System.nanoTime();
        Route(URL target){this.target=target;}
    }
    private volatile Route route;
    private synchronized void acceptRoute(URL target){
        if(!closed&&!ORIGIN.equalsIgnoreCase(target.getHost()))route=new Route(target);
    }
    private synchronized void forget(Route old){if(route==old)route=null;}

    OriginalFile(URL authorized,long size)throws IOException{
        this(authorized,size,InetAddress::getAllByName);
    }
    OriginalFile(URL authorized,long size,SegmentCdn.Resolver resolver)throws IOException{
        this(authorized,size,resolver,false);
    }
    static final class MetadataFailure extends IOException {
        final String category;
        private MetadataFailure(String category){this.category=category;}
    }
    static OriginalFile metadata(URL authorized,long size)throws IOException{
        if(size<=0||size>16384)throw new MetadataFailure("length");
        try{return new OriginalFile(authorized,size,InetAddress::getAllByName,true);}
        catch(IOException invalid){throw new MetadataFailure("other");}
    }
    private OriginalFile(URL authorized,long size,SegmentCdn.Resolver resolver,boolean json)throws IOException{
        if(authorized==null||size<=0||resolver==null||!"https".equals(authorized.getProtocol())||
            !ORIGIN.equalsIgnoreCase(authorized.getHost())||authorized.getUserInfo()!=null||authorized.getRef()!=null||
            (authorized.getPort()!=-1&&authorized.getPort()!=443)||
            !(ORIGIN+(authorized.getPort()==443?":443":"")).equalsIgnoreCase(authorized.getAuthority())||
            !authorized.getPath().startsWith("/")||authorized.getFile().matches("(?s).*[\\\\\\s\\p{Cntrl}].*"))
            throw new IOException("原文件入口无效");
        this.authorized=authorized;this.size=size;this.resolver=resolver;this.json=json;
    }
    // Verified, immutable byte ranges, local to this one authorized playback.
    private static final int MAX_CACHE=12*1024*1024, WINDOW=3, PREFIX=256*1024;
    private final LinkedList<Span> recent=new LinkedList<>();
    private int cacheBytes;
    private long received,reused,startedAt,firstAt;
    private final ExecutorService workers=Executors.newFixedThreadPool(WINDOW,run->{
        Thread t=new Thread(run,"yy-original-buffer");
        t.setDaemon(true);return t;
    });
    private static final class Span {
        final long first;
        final byte[] bytes;
        Span(long first,byte[] bytes){this.first=first;this.bytes=bytes;}
    }
    long size(){return size;}
    synchronized int downloadedKiB(){return (int)Math.min(Integer.MAX_VALUE,received/1024);}
    synchronized int reusedKiB(){return (int)Math.min(Integer.MAX_VALUE,reused/1024);}
    synchronized int firstBlockMs(){
        return firstAt==0?0:(int)Math.min(Integer.MAX_VALUE,Math.max(1,(firstAt-startedAt)/1000000L));
    }
    synchronized InputStream open(long first,long last)throws IOException{
        return open(first,last,false);
    }
    synchronized InputStream openBuffered(long first,long last)throws IOException{
        return open(first,last,true);
    }
    private Slice open(long first,long last,boolean buffered)throws IOException{
        if(closed||first<0||first>last||last>=size)throw new IOException("原文件范围无效");
        Slice stream=new Slice(first,last,buffered);
        streams.add(stream);
        return stream;
    }
    public void close(){
        Slice[] pending;
        synchronized(this){
            if(closed)return;
            closed=true;
            pending=streams.toArray(new Slice[0]);
            streams.clear();
            recent.clear();cacheBytes=0;route=null;
        }
        for(Slice stream:pending)stream.close();
        workers.shutdownNow();
    }
    private synchronized void remember(Part part,byte[] data)throws IOException{
        part.live();
        if(firstAt==0)firstAt=System.nanoTime();
        received+=data.length;
        // Do not retain duplicate or fully covered pieces when two readers raced.
        for(Iterator<Span> it=recent.iterator();it.hasNext();){
            Span s=it.next();
            if(s.first<=part.position && s.first+s.bytes.length>=part.position+data.length)return;
            if(s.first>=part.position && s.first+s.bytes.length<=part.position+data.length){
                cacheBytes-=s.bytes.length;
                it.remove();
            }
        }
        recent.addFirst(new Span(part.position,data));cacheBytes+=data.length;
        while(cacheBytes>MAX_CACHE||recent.size()>48)cacheBytes-=recent.removeLast().bytes.length;
    }
    // The caller holds the file lock. Stop before a later cache hit rather than
    // re-downloading the overlap when an extractor seeks backwards.
    private Part plan(long start,int requested){
        int n=requested;
        for(Iterator<Span> it=recent.iterator();it.hasNext();){
            Span s=it.next();
            if(s.first>start){
                n=(int)Math.min(n,s.first-start);
            }else if(start-s.first<s.bytes.length){
                int offset=(int)(start-s.first);
                it.remove();recent.addFirst(s);
                return new Part(start,Math.min(requested,s.bytes.length-offset),s.bytes,offset);
            }
        }
        return new Part(start,n,null,0);
    }
    private static void disconnect(HttpsURLConnection c){
        try{c.disconnect();}catch(RuntimeException ignored){}
    }
    private static IOException sanitized(Exception error){
        if(error instanceof MetadataFailure)return (MetadataFailure)error;
        if(error instanceof LocalHls.UnsafeRedirect)return new LocalHls.UnsafeRedirect();
        if(error instanceof SocketTimeoutException)return new SocketTimeoutException();
        if(error instanceof InterruptedIOException)return new InterruptedIOException();
        if(error instanceof UnknownHostException)return new UnknownHostException();
        if(error instanceof SSLException)return new SSLException("原文件 HTTPS 连接失败");
        if(error instanceof EOFException)return new EOFException();
        if(error instanceof ConnectException)return new ConnectException();
        return new IOException("原文件分段读取失败");
    }
    private URL destination(URL current,String location,int hop)throws IOException{
        URL next=LocalHls.redirect(current,location,hop);
        if(!"https".equals(next.getProtocol()))throw new IOException();
        // Only use the new Location. Do not rebuild a cross-host URL with the
        // authorized request's query, cookies, headers, referrer or any embedded grant.
        if(!ORIGIN.equalsIgnoreCase(next.getHost())){
            String raw=next.getFile();
            String decoded=URLDecoder.decode(raw,"UTF-8");
            if(CREDENTIAL.matcher(raw).find()||CREDENTIAL.matcher(decoded).find())throw new IOException();
            String query=authorized.getQuery();
            if(query!=null)for(String field:query.split("[&;]")){
                int eq=field.indexOf('=');
                if(eq<0||eq+1>=field.length()||!CREDENTIAL.matcher(URLDecoder.decode(field.substring(0,eq),"UTF-8")).matches())continue;
                String value=field.substring(eq+1);
                if(raw.contains(value)||decoded.contains(URLDecoder.decode(value,"UTF-8")))throw new IOException();
            }
        }
        return next;
    }
    private synchronized void checkEntity(String tag)throws IOException{
        if(tag==null||tag.length()<2||!tag.startsWith("\"")||!tag.endsWith("\""))return;
        if(tag.length()>1024||entity!=null&&!entity.equals(tag))throw new IOException();
        entity=tag;
    }

    // Small JSON sidecars can be served as complete downloads. Body length and EOF are
    // verified below, before any bytes are returned to the caller for schema validation.
    private void checkMetadata(int status,boolean whole,String range,int length,String span,
            String bytes,String encoding,String type)throws MetadataFailure{
        if(status!=200&&status!=206)
            throw new MetadataFailure(status>=100&&status<=599?"http"+status:"other");
        if(status==200&&!whole||(status==206||span!=null)&&!("bytes "+range+"/"+size).equalsIgnoreCase(span))
            throw new MetadataFailure("range");
        if(bytes!=null&&!Integer.toString(length).equals(bytes.trim()))throw new MetadataFailure("length");
        if(encoding!=null&&!"identity".equalsIgnoreCase(encoding.trim()))throw new MetadataFailure("encoding");
        if(type!=null){
            String mime=type.split(";",2)[0].trim().toLowerCase(Locale.US);
            if(!mime.matches("(?:application/(?:json|x-json|[a-z0-9._-]+\\+json|octet-stream|download|x-download|force-download)|text/(?:json|x-json|plain)|binary/octet-stream)"))
                throw new MetadataFailure("type");
        }
    }

    private final class Part {
        final long position;
        final int length,offset;
        final byte[] cached;
        final FutureTask<byte[]> task;
        private volatile boolean cancelled;
        private HttpsURLConnection active; // guarded by OriginalFile.this
        Part(long position,int length,byte[] cached,int offset){
            this.position=position;this.length=length;this.cached=cached;this.offset=offset;
            task=cached!=null?null:new FutureTask<>(()->{
                live();
                byte[] bytes=new byte[length];
                fetch(bytes,length);
                remember(this,bytes);
                return bytes;
            });
        }
        byte[] await(boolean buffered)throws IOException{
            if(cached!=null)return cached;
            if(!buffered)task.run();
            try{return task.get();}
            catch(CancellationException cancelled){throw new InterruptedIOException();}
            catch(InterruptedException interrupted){
                Thread.currentThread().interrupt();
                throw new InterruptedIOException();
            }catch(ExecutionException failure){
                Throwable cause=failure.getCause();
                if(cause instanceof Error)throw (Error)cause;
                if(cause instanceof IOException)throw (IOException)cause;
                throw new IOException();
            }
        }
        private void live()throws IOException{
            if(closed||cancelled||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        }
        void cancel(){
            if(task==null)return;
            final HttpsURLConnection c;
            synchronized(OriginalFile.this){
                cancelled=true;
                c=active;active=null;
            }
            task.cancel(true);
            // Android's HTTPS implementation may wait for a blocking socket read.
            if(c!=null){
                Thread cleanup=new Thread("yy-original-close"){public void run(){disconnect(c);}};
                cleanup.setDaemon(true);cleanup.start();
            }
        }
        private void release(HttpsURLConnection c){
            synchronized(OriginalFile.this){
                if(active!=c)return;
                active=null;
            }
            disconnect(c);
        }
        private void fetch(byte[] block,int length)throws IOException{
            long end=position+(length-1L);
            String range=position+"-"+end;
            Route prior=route;
            if(prior!=null && System.nanoTime()-prior.started>=TimeUnit.SECONDS.toNanos(60)){
                forget(prior);prior=null;
            }
            URL target=prior==null?authorized:prior.target;
            for(int hop=0;;hop++){
                live();
                boolean edge=SegmentCdn.edge(target);
                if(edge)SegmentCdn.checkAddress(target,resolver);
                live();
                HttpsURLConnection c=(HttpsURLConnection)target.openConnection();
                synchronized(OriginalFile.this){
                    if(!closed&&!cancelled)active=c;
                }
                if(closed||cancelled){disconnect(c);throw new InterruptedIOException();}
                try{
                    c.setUseCaches(false);c.setInstanceFollowRedirects(false);
                    c.setConnectTimeout(edge?5000:12000);c.setReadTimeout(edge?12000:18000);
                    c.setRequestMethod("GET");
                    c.setRequestProperty("User-Agent","pan.baidu.com");
                    c.setRequestProperty("Accept-Encoding","identity");
                    boolean whole=json&&position==0&&length==size;
                    if(!whole)c.setRequestProperty("Range","bytes="+range);
                    live();
                    int status=c.getResponseCode();
                    if(prior!=null&&(status==401||status==403||status==404||status==410||
                            status==301||status==302||status==303||status==307||status==308)){
                        // Refresh at the original entry once. Never follow a new
                        // Location from a reused URL or relax a validation check.
                        forget(prior);prior=null;target=authorized;hop=-1;
                        continue;
                    }
                    if(status==301||status==302||status==303||status==307||status==308){
                        target=destination(target,c.getHeaderField("Location"),hop+1);
                        continue;
                    }
                    String span=c.getHeaderField("Content-Range"),bytes=c.getHeaderField("Content-Length");
                    String encoding=c.getHeaderField("Content-Encoding");
                    String type=c.getHeaderField("Content-Type");
                    if(json)checkMetadata(status,whole,range,length,span,bytes,encoding,type);
                    else if(status!=206||!("bytes "+range+"/"+size).equalsIgnoreCase(span)||
                        bytes!=null&&!Integer.toString(length).equals(bytes.trim())||
                        encoding!=null&&!"identity".equalsIgnoreCase(encoding.trim())||
                        type!=null&&type.toLowerCase(Locale.US).matches("(?:text/.*|multipart/.*|application/(?:json|xml).*)"))
                        throw new IOException();
                    checkEntity(c.getHeaderField("ETag"));
                    try(InputStream input=c.getInputStream()){
                        int used=0;
                        while(used<length){
                            live();
                            int n=input.read(block,used,length-used);
                            if(n<=0)throw new EOFException();
                            used+=n;
                        }
                        live();
                        if(input.read()!=-1){
                            if(json)throw new MetadataFailure("length");
                            throw new IOException();
                        }
                    }
                    if(prior==null)acceptRoute(target);
                    return;
                }finally{release(c);}
            }
        }
    }

    /** Each reader consumes verified parts in file order even if network replies
     * arrive out of order. Never wait for the network while holding the file lock. */
    private final class Slice extends InputStream {
        private final long last;
        private final boolean buffered;
        private final ArrayDeque<Part> queue=new ArrayDeque<>();
        private final byte[] single=new byte[1];
        private long next;
        private int consumed;
        private boolean prefix,cancelled;
        Slice(long first,long last,boolean buffered){
            this.last=last;this.buffered=buffered;next=first;
            // A player may read just the header before jumping to a tail index.
            // A request for the tail itself can fetch the entire index concurrently.
            prefix=last-first>=BLOCK && (!buffered||first==0||size-first>WINDOW*(long)BLOCK);
        }
        private void live()throws IOException{
            if(closed||cancelled||Thread.currentThread().isInterrupted())throw new InterruptedIOException();
        }
        private Part current()throws IOException{
            synchronized(OriginalFile.this){
                live();
                if(startedAt==0)startedAt=System.nanoTime();
                int slots=buffered&&!prefix?WINDOW:1;
                while(next<=last&&queue.size()<slots&&(queue.isEmpty()||queue.peekFirst().cached==null)){
                    Part p=plan(next,(int)Math.min(prefix?PREFIX:BLOCK,last-next+1));
                    queue.addLast(p);
                    next+=p.length;
                    if(buffered&&p.task!=null)workers.execute(p.task);
                }
                return queue.peekFirst();
            }
        }
        @Override public synchronized int read()throws IOException{
            return read(single,0,1)<0?-1:single[0]&255;
        }
        @Override public synchronized int read(byte[] dest,int start,int count)throws IOException{
            if(dest==null)throw new NullPointerException();
            if(start<0||count<0||start>dest.length-count)throw new IndexOutOfBoundsException();
            if(count==0)return 0;
            try{
                Part p=current();
                if(p==null)return -1;
                byte[] data=p.await(buffered);
                synchronized(OriginalFile.this){
                    live();
                    int n=Math.min(count,p.length-consumed);
                    System.arraycopy(data,p.offset+consumed,dest,start,n);
                    if(p.cached!=null)reused+=n;
                    consumed+=n;
                    if(consumed==p.length){
                        queue.removeFirst();consumed=0;prefix=false;
                        if(queue.isEmpty()&&next>last)streams.remove(this);
                    }
                    return n;
                }
            }catch(IOException|RuntimeException error){
                close();
                if(json&&!(error instanceof MetadataFailure))
                    throw new MetadataFailure(error instanceof EOFException?"length":"other");
                throw sanitized(error);
            }
        }
        @Override public void close(){
            Part[] pending;
            synchronized(OriginalFile.this){
                if(cancelled)return;
                cancelled=true;
                streams.remove(this);
                pending=queue.toArray(new Part[0]);
                queue.clear();
            }
            for(Part p:pending)p.cancel();
        }
    }
}
