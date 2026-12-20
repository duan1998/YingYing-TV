package cn.yingying.tv;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.os.SystemClock;
import java.io.*;
import java.net.*;
import java.util.Arrays;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

/** Device authorization and single-use renewal, only through Baidu's HTTPS APIs. */
final class Baidu {
    private static final String OAUTH="https://openapi.baidu.com/oauth/2.0/";
    private static final String RENEW="https://pan.baidu.com/xpan/oauth/refreshtoken";
    private static final String FILE="https://pan.baidu.com/rest/2.0/xpan/file?method=";
    private static String esc(String v) throws Exception {return URLEncoder.encode(v,"UTF-8").replace("+","%20");}
    private static void alive() throws InterruptedException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
    }
    private static byte[] fetch(String url,String post,boolean media) throws Exception{
        boolean renewal=RENEW.equals(url),sending=false;
        HttpsURLConnection c=null;
        try{
            alive();
            c=(HttpsURLConnection)new URL(url).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(18000);
            c.setRequestProperty("User-Agent",media?"xpanvideo;netdisk;client":"pan.baidu.com");
            c.setRequestProperty("Accept-Encoding","identity");
            c.setUseCaches(false);c.setInstanceFollowRedirects(false);
            if(post!=null){
                byte[] body=post.getBytes("UTF-8");
                c.setDoOutput(true);c.setRequestMethod("POST");
                c.setRequestProperty("Content-Type",renewal?"application/json":"application/x-www-form-urlencoded");
                c.setFixedLengthStreamingMode(body.length);
                try(OutputStream stream=c.getOutputStream()){
                    alive();
                    sending=true; // Even an exception during write may mean the server received it.
                    stream.write(body);
                }finally{Arrays.fill(body,(byte)0);}
            }
            int status=c.getResponseCode();
            if(status>=300&&status<400)throw new MainActivity.Problem("百度接口发生跳转，已停止。请检查登录网络。");
            InputStream input=status>=400?c.getErrorStream():c.getInputStream();
            if(input==null)throw new MainActivity.Problem("百度接口返回 HTTP "+status+"。");
            try{
                ByteArrayOutputStream b=new ByteArrayOutputStream();
                byte[] buf=new byte[8192];int n;
                while((n=input.read(buf))!=-1){
                    // Capture a rotated grant even if the user backed out of the loading panel.
                    if(!renewal)alive();
                    if(b.size()+n>4194304)throw new IOException();
                    b.write(buf,0,n);
                }
                return b.toByteArray();
            }finally{input.close();}
        }catch(IOException e){
            if(!renewal)throw e;
            if(!sending)throw new SessionFlow.NotSent();
            throw new IOException("Renewal response unavailable");
        }catch(InterruptedException e){
            if(renewal&&!sending)throw new SessionFlow.NotSent();
            throw e;
        }finally{if(c!=null)c.disconnect();}
    }
    private static String read(String url,String post,boolean media)throws Exception{
        byte[] response;
        try{response=fetch(url,post,media);}
        catch(IOException e){
            if(!url.startsWith(FILE))throw e;
            Thread.sleep(1100);response=fetch(url,null,media);
        }
        return new String(response,"UTF-8").replaceFirst("^\uFEFF","").trim();
    }
    private static int code(JSONObject j){
        int n=j.optInt("errno",0);return n==0?j.optInt("error_code",0):n;
    }
    private static void check(JSONObject j)throws Exception{
        int n=code(j);
        String err=j.optString("error","");
        if(n==0 && err.length()==0)return;
        if(AuthSession.expiredCode(n))throw new SessionFlow.Expired();
        if(AuthSession.scanCode(n))throw new SessionFlow.ScanRequired();
        if("invalid_client".equals(err))throw new MainActivity.Problem("百度未识别应用凭证。请核对同一应用的两项配置。内置配置需在电脑上更正后重新打包。");
        if("access_denied".equals(err)||"authorization_declined".equals(err))throw new MainActivity.Problem("授权已取消。");
        if("expired_token".equals(err)||"invalid_grant".equals(err))throw new MainActivity.Problem("设备码失效，请重新扫码。");
        String msg;
        switch(n){
            case 133:msg="需要观看广告，请在官方客户端中播放。";break;
            case 31066:case 31190:case -9:msg="未找到指定文件，请检查文件名。";break;
            case 20020:case 31024:case -7:msg="请检查应用对剧集目录的访问权限。";break;
            case 20012:case 31034:msg="请求频率或额度达到上限，请稍后重试。";break;
            case 20013:msg="此应用尚未获得接口权限。";break;
            case 31341:msg="百度仍在转码，稍后可重试。";break;
            case 31346:case 31304:msg="该文件转码失败或格式不受支持。";break;
            case 31338:case 31347:msg="码率或时长超出在线播放限制。";break;
            default:msg="请核对应用凭证、网盘授权及网络连接。";
        }
        throw new MainActivity.Problem((n==0?"百度未接受本次请求":"百度返回 "+n)+"，"+msg);
    }
    interface UI {
        void pairing(String code,Bitmap image);
        void progress(String stage);
    }
    private static AuthSession tokens(AuthSession previous,JSONObject reply)throws Exception{
        check(reply);
        JSONObject value=reply.optJSONObject("data");
        if(value==null)value=reply;else check(value);
        String scope=value.isNull("scope")?"":value.optString("scope","");
        if(scope.length()>0&&!Arrays.asList(scope.split("[,\\s+]+")).contains("netdisk"))
            throw new SessionFlow.ScanRequired();
        if(value.isNull("access_token"))throw new SessionFlow.ScanRequired();
        long seconds=value.optLong("expires_in",0L);
        if(seconds<=0)throw new SessionFlow.ScanRequired();
        String next=value.isNull("refresh_token")?"":value.getString("refresh_token");
        return previous.updated(value.getString("access_token"),next,seconds,System.currentTimeMillis());
    }
    static AuthSession renew(AuthSession old)throws Exception{
        // Never retry a refresh or forward it via a redirect; the token is single-use.
        JSONObject data=new JSONObject();
        data.put("client_id",old.key);
        data.put("client_secret",old.secret);
        data.put("refresh_token",old.refresh);
        return tokens(old,new JSONObject(read(RENEW,data.toString(),false)));
    }
    static AuthSession authorize(AuthSession keys,UI ui)throws Exception{
        String id=keys.key,secret=keys.secret;
        JSONObject d=new JSONObject(read(OAUTH+"device/code?response_type=device_code&client_id="+esc(id)+"&scope=basic%2Cnetdisk",null,false));
        check(d);
        String user=d.getString("user_code"),device=d.getString("device_code");
        if(!user.matches("[A-Za-z0-9_-]{4,24}")||device.length()<5)throw new IOException();
        int delay=Math.max(6,d.optInt("interval",5)+1);
        long until=SystemClock.elapsedRealtime()+1000L*Math.min(300,d.optInt("expires_in",d.optInt("expire_in",180)));
        Bitmap qr=null;
        String address=d.optString("qrcode_url","");
        if(address.startsWith("https://openapi.baidu.com/device/qrcode/")){
            try{
                byte[] png=fetch(address,null,false);
                BitmapFactory.Options opt=new BitmapFactory.Options();
                opt.inJustDecodeBounds=true;
                BitmapFactory.decodeByteArray(png,0,png.length,opt);
                if(opt.outWidth>0 && opt.outHeight>0 && opt.outWidth<=1600 && opt.outHeight<=1600)
                    qr=BitmapFactory.decodeByteArray(png,0,png.length);
            }catch(IOException ignored){}
        }
        alive();ui.pairing(user,qr);
        while(SystemClock.elapsedRealtime()+1000L*delay<until){
            Thread.sleep(delay*1000L);
            String body="grant_type=device_token&code="+esc(device)+"&client_id="+esc(id)+"&client_secret="+esc(secret);
            JSONObject j=new JSONObject(read(OAUTH+"token",body,false));
            String err=j.optString("error");
            if("authorization_pending".equals(err))continue;
            if("slow_down".equals(err)){delay+=5;continue;}
            return tokens(keys,j);
        }
        throw new MainActivity.Problem("等待授权超时，请重新扫码。");
    }
    static String space(String token)throws Exception{
        JSONObject q=new JSONObject(read("https://pan.baidu.com/api/quota?checkfree=1&checkexpire=1&access_token="+esc(token),null,false));
        check(q);
        long total=q.getLong("total"),used=q.getLong("used");
        if(total<=0||used<0)throw new IOException();
        double gb=1073741824d;
        return String.format(java.util.Locale.US,"剩余 %.1f / %.1f GB",Math.max(0L,total-used)/gb,total/gb);
    }
    static String pageUrl(String tk,String dir,int kind,int page,long cursor)throws Exception{
        if(!Library.ROOT.equals(dir)&&!Library.valid(dir))throw new MainActivity.Problem("超出莹莹卫视目录。");
        if(page<=0||page>200)throw new IOException();
        String token="&access_token="+esc(tk);
        if(kind==Library.LIST){
            return FILE+"list"+token+"&dir="+esc(dir)+"&order=time&desc=1&start="+
                ((page-1)*Library.LIMIT)+"&limit="+Library.LIMIT+"&folder=0";
        }
        return FILE+"videolist"+token+"&parent_path="+esc(dir)+"&recursion="+(kind==Library.TREE?"1":"0")+
            "&order=name&desc=0&page="+page+"&num="+Library.LIMIT+(cursor>0?"&cursor="+cursor:"");
    }
    static Library.Page listPage(String tk,String dir,int kind,int page,long cursor)throws Exception{
        String url=pageUrl(tk,dir,kind,page,cursor);
        JSONObject result=new JSONObject(read(url,null,false));
        int n=code(result);
        if(n==20020||n==20013||n==31024||n==-7)throw new Library.UnsupportedListing();
        check(result);
        JSONArray rows=result.optJSONArray(kind==Library.LIST?"list":"info");
        if(rows==null)rows=result.optJSONArray(kind==Library.LIST?"info":"list");
        if(rows==null)throw new MainActivity.Problem("百度没有返回可读取的片库列表，请稍后刷新。");
        Library.Page out=new Library.Page();
        out.more=result.optInt("has_more",result.optBoolean("has_more",false)?1:-1);
        if(Boolean.FALSE.equals(result.opt("has_more")))out.more=0;
        out.cursor=result.optLong("cursor",0L);
        for(int i=0;i<rows.length();i++){
            JSONObject row=rows.optJSONObject(i);
            if(row==null){out.count++;continue;}
            boolean folder=row.optInt("isdir",0)==1||row.optBoolean("isdir",false);
            out.add(row.optString("path",""),folder,row.optInt("category",kind==Library.LIST?0:1)==1);
        }
        return out;
    }
    // Resolve the exact selected file afresh. No share links or paths outside this library.
    static final class FileLink {
        final URL url;
        final long size;
        FileLink(URL url,long size){this.url=url;this.size=size;}
    }
    static JSONObject directoryPage(String tk,String dir,int page)throws Exception{
        alive();
        JSONObject response=new JSONObject(read(pageUrl(tk,dir,Library.LIST,page,0),null,false));
        check(response);
        return response;
    }
    static FileLink original(String tk,String path)throws Exception{
        if(!Library.valid(path))throw new IOException();
        String dir=path.substring(0,path.lastIndexOf('/'));
        long id=0,size=0;
        for(int page=1;page<=10&&id==0;page++){
            JSONObject response=directoryPage(tk,dir,page);
            JSONArray rows=response.getJSONArray("list");
            for(int i=0;i<rows.length();i++){
                JSONObject item=rows.optJSONObject(i);
                if(item==null||!path.equals(item.optString("path"))||item.optInt("isdir",0)!=0)continue;
                if(id!=0)throw new IOException();
                id=item.getLong("fs_id");size=item.getLong("size");
            }
            if(rows.length()<Library.LIMIT||response.optInt("has_more",-1)==0)break;
        }
        return fileLink(tk,path,id,size);
    }
    static FileLink fileLink(String tk,String path,long id,long size)throws Exception{
        if(!Library.valid(path)||id<=0||size<=0)throw new IOException();
        alive();
        String query="https://pan.baidu.com/rest/2.0/xpan/multimedia?method=filemetas&fsids=%5B"+id+
            "%5D&dlink=1&extra=1&access_token="+esc(tk);
        JSONObject result=new JSONObject(read(query,null,false));
        check(result);
        JSONArray items=result.getJSONArray("list");
        if(items.length()!=1)throw new IOException();
        JSONObject info=items.getJSONObject(0);
        if(info.getLong("fs_id")!=id||info.getLong("size")!=size||!path.equals(info.optString("path"))||
                info.optInt("isdir",0)!=0)throw new IOException();
        String link=info.getString("dlink");
        if(link.length()>16384||link.matches("(?s).*[\\s\\\\\\p{Cntrl}].*"))throw new IOException();
        URL endpoint=new URL(link);
        if(!"https".equals(endpoint.getProtocol())||!"d.pcs.baidu.com".equalsIgnoreCase(endpoint.getAuthority())||
                endpoint.getUserInfo()!=null||endpoint.getRef()!=null||endpoint.toURI().getHost()==null)throw new IOException();
        alive();
        return new FileLink(new URL(link+(link.contains("?")?"&":"?")+"access_token="+esc(tk)),size);
    }
    static String streamUrl(String tk,String path)throws Exception{
        return streamUrl(tk,path,1080);
    }
    static String streamUrl(String tk,String path,int quality)throws Exception{
        if(!Library.valid(path))throw new MainActivity.Problem("所选文件不在莹莹卫视片库内。");
        if(quality!=720&&quality!=1080)throw new MainActivity.Problem("请选择 720P 或 1080P。");
        return FILE+"streaming&access_token="+esc(tk)+"&path="+esc(path)+"&type=M3U8_AUTO_"+quality;
    }
    interface Stream {
        String get()throws Exception;
        void waitSeconds(int seconds)throws Exception;
    }
    static LocalHls playlist(String tk,String path,UI ui)throws Exception{
        return playlist(tk,path,ui,1080);
    }
    static final class AlternateQuality extends MainActivity.Problem{
        final boolean pending;
        final int available;
        AlternateQuality(String reason,boolean pending){this(reason,pending,0);}
        AlternateQuality(String reason,boolean pending,int available){
            super(reason);this.pending=pending;this.available=available;
        }
    }
    static final class Video {
        final LocalHls source;
        final int quality;
        Video(LocalHls source,int quality){this.source=source;this.quality=quality;}
    }
    // Only try another rendition of the exact same file, never a neighboring episode.
    static Video openVideo(String tk,String path,UI ui,int quality)throws Exception{
        if(quality==1080)return firstReady(stream(tk,path,1080),stream(tk,path,720),ui);
        return firstReady(null,stream(tk,path,quality),ui);
    }
    // Both renditions can be queued independently. Never abandon an in-progress
    // preferred job just because the second job was also submitted.
    static Video firstReady(Stream hd,Stream sd,UI ui)throws Exception{
        boolean high=hd!=null,low=sd!=null;
        int lastHD=0,lastSD=0,waited=0,lastChange=0;
        for(int n=0;;n++){
            alive();
            if(high)try{return new Video(loadPlaylist(hd,null,0),1080);}
                catch(AlternateQuality e){
                    high=e.pending;
                    if(e.available>lastHD){lastHD=e.available;lastChange=waited;}
                }
            alive();
            if(low)try{return new Video(loadPlaylist(sd,null,0),720);}
                catch(AlternateQuality e){
                    low=e.pending;
                    if(e.available>lastSD){lastSD=e.available;lastChange=waited;}
                }
            if(!high&&!low)throw new MainActivity.Problem(hd==null?"本集 720P 转码失败，请稍后重试。":"本集两档画质均转码失败，请稍后重试。");
            if(waited>=600||waited-lastChange>=150)
                throw new MainActivity.Problem("百度还在准备本集，暂时没有完整播放清单。稍后重试即可，无需重新授权。");
            int seconds=n==0?8:n==1?12:n==2?15:20;
            String levels=(high?progress(1080,lastHD):"")+(high&&low?"   ·   ":"")+(low?progress(720,lastSD):"");
            if(ui!=null)ui.progress("百度正在为本集转码\n"+levels+"\n"+seconds+" 秒后检查，"+(low&&high?"先就绪的画质将":"完成后将")+"自动播放。");
            (high?hd:sd).waitSeconds(seconds);
            waited+=seconds;
        }
    }
    private static String progress(int q,int parts){
        return q+"P "+(parts>0?"已准备 "+parts+" 段":"等待中");
    }
    static LocalHls playlist(String tk,String path,UI ui,int quality)throws Exception{
        return loadPlaylist(stream(tk,path,quality),ui);
    }
    private static Stream stream(String tk,String path,int quality)throws Exception{
        final String url=streamUrl(tk,path,quality);
        return new Stream(){
            public String get()throws Exception{return read(url,null,true);}
            public void waitSeconds(int seconds)throws Exception{Thread.sleep(1000L*seconds);}
        };
    }
    static LocalHls loadPlaylist(Stream stream,UI ui)throws Exception{
        return loadPlaylist(stream,ui,4);
    }
    static LocalHls loadPlaylist(Stream stream,UI ui,int maxWaits)throws Exception{
        int[] delays={10,20,40,60};
        for(int attempt=0;;attempt++){
            alive();
            String s=stream.get();
            alive();
            if(s.startsWith("#EXTM3U")){
                try{return new LocalHls(s);}
                catch(IOException e){throw new MainActivity.Problem("播放清单结构无法识别，请稍后重试。");}
                catch(MainActivity.Problem e){
                    // LocalHls reports this one condition only after validating every URI,
                    // segment and supported tag. Never retry unsupported playlists.
                  if(!(e instanceof LocalHls.Partial))throw e;
                  if(maxWaits==0)throw new AlternateQuality("当前画质仍在转码",true,((LocalHls.Partial)e).parts);
                }
            }else{
                JSONObject j=new JSONObject(s);
                if(maxWaits<delays.length&&(code(j)==31346||code(j)==31304))
                    throw new AlternateQuality("当前画质转码失败",false);
                if(code(j)!=31341){
                    check(j);throw new MainActivity.Problem("百度未返回有效的播放清单。");
                }
            }
            if(attempt>=maxWaits&&maxWaits<delays.length)throw new AlternateQuality("当前画质仍在转码",true);
            if(attempt>=delays.length)throw new MainActivity.Problem("百度仍未完成整集转码，请稍后再播放。无需重新扫码。");
            int seconds=delays[attempt];
            if(ui!=null)ui.progress("百度正在转码，"+seconds+" 秒后重试  ·  "+(attempt+1)+" / "+maxWaits);
            stream.waitSeconds(seconds);
        }
    }
}
