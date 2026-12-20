package cn.yingying.tv;

import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.*;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/** The requester provides a library item, never a URL. Only this process sees
 * the desktop grant, playlist and redirect locations. No file or log output. */
public final class DeskMedia {
    private DeskMedia(){}
    private static final int MAX_TS=8*1024*1024, MAX_LIST=4*1024*1024;
    private static final long TTL=TimeUnit.SECONDS.toNanos(120);
    private static final String ROOT="/莹莹卫视/";
    private static final String API="https://pan.baidu.com/rest/2.0/xpan/file?method=streaming";
    private static final Pattern VIDEO=Pattern.compile("(?i)\\.(?:mp4|m4v|mkv|avi|wmv|ts|mts|m2ts|webm|mov|flv|f4v|rmvb?|rm|mpg|mpeg|vob|3gp|asf|divx|ogv|mxf|mod)\\z");
    private static final Pattern BAD=Pattern.compile("(?i)(?:[\\x00-\\x1f\\x7f-\\x9f\\\\]|//|/(?:\\.{1,2})(?:/|$)|%(?:25|2e|2f|5c|00))");
    private static final Pattern UNSAFE=Pattern.compile("[\\\\\\s\\p{Cntrl}]");
    private static final Pattern HOST=Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+");
    private static final Pattern EXTINF=Pattern.compile("#EXTINF:[0-9]+(?:\\.[0-9]+)?,.*");
    private static final class ListCache {
        final String path;
        final int quality;
        final URL[] segments;
        final long created=System.nanoTime();
        ListCache(String path,int quality,URL[] segments){
            this.path=path;this.quality=quality;this.segments=segments;
        }
    }
    private static ListCache latest;
    private static final class Failure extends IOException {
        Failure(String message){super(message);}
    }
    private static void require(boolean value,String message)throws Failure{
        if(!value)throw new Failure(message);
    }
    private static boolean valid(String path){
        if(path==null||path.length()>4096||!path.startsWith(ROOT)||!VIDEO.matcher(path).find()
                ||BAD.matcher(path).find()||!StandardCharsets.UTF_8.newEncoder().canEncode(path))return false;
        String normal=Normalizer.normalize(path,Normalizer.Form.NFKC);
        if(BAD.matcher(normal).find())return false;
        for(String part:normal.substring(ROOT.length()).split("/",-1)){
            String s=part.trim();
            if(s.isEmpty()||s.equals(".")||s.equals(".."))return false;
        }
        return path.lastIndexOf('.')>path.lastIndexOf('/')+1;
    }
    private static String encode(String text)throws IOException{
        return URLEncoder.encode(text,"UTF-8").replace("+","%20");
    }
    private static URL media(URL base,String value)throws IOException{
        require(value!=null&&!value.isEmpty()&&value.length()<=32768&&!UNSAFE.matcher(value).find(),"media_address");
        URL url=new URL(base,value);
        String host=url.getHost().toLowerCase(Locale.ROOT);
        boolean allowed=host.equals("baidupcs.com")||host.endsWith(".baidupcs.com")||
            host.endsWith(".baidu.com")||host.endsWith(".baidubce.com")||host.endsWith(".bcebos.com");
        boolean plain="http".equals(url.getProtocol());
        int port=plain?80:443;
        require(allowed&&host.length()<=253&&HOST.matcher(host).matches()&&url.getUserInfo()==null&&url.getRef()==null
            &&(plain||"https".equals(url.getProtocol()))&&(url.getPort()==-1||url.getPort()==port)
            &&(host+(url.getPort()==-1?"":":"+port)).equalsIgnoreCase(url.getAuthority()),"media_address");
        // HTTP is never opened. Preserve the raw signed path/query, including its escaping.
        return plain?new URL("https",host,-1,url.getFile()):url;
    }
    private static int remaining(long deadline,int cap)throws IOException{
        long ms=TimeUnit.NANOSECONDS.toMillis(deadline-System.nanoTime());
        if(ms<=0||Thread.currentThread().isInterrupted())throw new Failure("request_timeout");
        return (int)Math.min(ms,cap);
    }
    private static HttpsURLConnection open(URL url,long deadline,boolean segment)throws IOException{
        int connect=remaining(deadline,12000),read=remaining(deadline,18000);
        HttpsURLConnection c=(HttpsURLConnection)url.openConnection();
        c.setConnectTimeout(connect);c.setReadTimeout(read);
        c.setUseCaches(false);c.setInstanceFollowRedirects(false);c.setRequestMethod("GET");
        c.setRequestProperty("User-Agent","xpanvideo;netdisk;client");
        c.setRequestProperty("Accept-Encoding","identity");
        if(segment)c.setRequestProperty("Range","bytes=0-"+(MAX_TS-1));
        return c;
    }
    private static byte[] body(HttpsURLConnection c,int limit,long deadline)throws IOException{
        long expected=c.getContentLengthLong();
        require(expected<=limit&&expected!=0,"response_size");
        byte[] buf=new byte[32768];
        try(InputStream in=c.getInputStream()){
            ByteArrayOutputStream out=new ByteArrayOutputStream(expected>0?(int)expected:32768);
            for(;;){
                remaining(deadline,18000);
                int n=in.read(buf,0,Math.min(buf.length,limit-out.size()+1));
                if(n<0)break;
                require(n>0&&out.size()+n<=limit,"response_size");
                out.write(buf,0,n);
            }
            require(out.size()>0&&(expected<0||out.size()==expected),"incomplete_body");
            return out.toByteArray();
        }
    }
    private static URL[] playlist(String path,int quality,int count,long deadline)throws IOException{
        String token=DeskToken.get();
        require(token!=null&&!token.trim().isEmpty()&&token.length()<=8192,"desktop_login");
        URL request=new URL(API+"&access_token="+encode(token)+"&path="+encode(path)+"&type=M3U8_AUTO_"+quality);
        HttpsURLConnection c=open(request,deadline,false);
        String text;
        try{
            require(c.getResponseCode()==200,"playlist_http");
            text=StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(body(c,MAX_LIST,deadline))).toString();
        }finally{c.disconnect();}
        URL[] urls=new URL[count];int index=0;
        boolean header=false,pending=false,ended=false;
        try(BufferedReader rows=new BufferedReader(new StringReader(text))){
            for(String row;(row=rows.readLine())!=null;){
                String line=row.trim();
                if(line.isEmpty())continue;
                if(!header){require(line.equals("#EXTM3U")||line.equals("\ufeff#EXTM3U"),"no_playlist");header=true;continue;}
                if(line.startsWith("#")){
                    require(!line.startsWith("#EXT-X-KEY")&&!line.startsWith("#EXT-X-SESSION-KEY")&&
                        !line.startsWith("#EXT-X-STREAM-INF")&&!line.startsWith("#EXT-X-BYTERANGE")&&
                        !line.startsWith("#EXT-X-MAP")&&!line.contains("URI="),"unsupported_playlist");
                    if(line.startsWith("#EXTINF:")){
                        require(!pending&&!ended&&EXTINF.matcher(line).matches(),"invalid_playlist");pending=true;
                    }else if(line.equals("#EXT-X-ENDLIST")){
                        require(!pending&&!ended,"invalid_playlist");ended=true;
                    }
                }else{
                    require(pending&&!ended&&index<count,"playlist_mismatch");
                    urls[index++]=media(null,line);
                    pending=false;
                }
            }
        }
        require(header&&ended&&!pending&&index==count,"playlist_mismatch");
        return urls;
    }
    private static byte[] segment(URL url,long deadline)throws IOException{
        for(int hop=0;hop<=4;hop++){
            HttpsURLConnection c=open(url,deadline,true);
            try{
                int status=c.getResponseCode();
                if(status==301||status==302||status==303||status==307||status==308){
                    require(!SegmentCdn.edge(url),"redirect_limit");
                    String location=c.getHeaderField("Location");
                    if(hop==0&&location!=null&&location.length()<=16384&&location.regionMatches(true,0,"https://",0,8)){
                        URL next=new URL(location);
                        if(SegmentCdn.allowed(url,next,location,1)){
                            SegmentCdn.checkAddress(next,InetAddress::getAllByName);
                            url=next;continue;
                        }
                    }
                    url=media(url,location);continue;
                }
                require(status==200||status==206,"segment_http");
                byte[] data=body(c,MAX_TS,deadline);
                String span=c.getHeaderField("Content-Range");
                if(status==206||span!=null)
                    require(("bytes 0-"+(data.length-1)+"/"+data.length).equalsIgnoreCase(span),"incomplete_segment");
                require(data.length>=3*188&&data.length%188==0,"invalid_ts");
                for(int i=0;i<data.length;i+=188){
                    require(data[i]==0x47&&(data[i+1]&0x80)==0&&(data[i+3]&0x30)!=0
                        &&(data[i+3]&0xc0)==0,"invalid_ts");
                }
                return data;
            }finally{c.disconnect();}
        }
        throw new Failure("redirect_limit");
    }
    public static synchronized byte[] read(String path,int quality,int index,int segmentCount)throws IOException{
        try{
            require(valid(path)&&(quality==720||quality==1080)&&segmentCount>=1&&segmentCount<=10000&&
                index>=0&&index<segmentCount,"invalid_request");
            long now=System.nanoTime(),deadline=now+TimeUnit.SECONDS.toNanos(18);
            if(latest==null||now-latest.created>=TTL||!latest.path.equals(path)||latest.quality!=quality||
                    latest.segments.length!=segmentCount){
                latest=null;
                latest=new ListCache(path,quality,playlist(path,quality,segmentCount,deadline));
            }
            return segment(latest.segments[index],deadline);
        }catch(Failure e){
            if(!"invalid_request".equals(e.getMessage()))latest=null;
            throw new IOException(e.getMessage());
        }catch(Exception ignored){
            latest=null;
            // Never attach the original exception, which may contain the signed request.
            throw new IOException("media_io");
        }
    }
}
