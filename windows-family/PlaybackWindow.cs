using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Windows;
using Microsoft.Web.WebView2.Core;
using Microsoft.Web.WebView2.Wpf;

// Only virtual URLs enter the renderer. It never sees OAuth credentials or signed CDN URLs.
internal sealed class LocalMedia : IDisposable
{
    internal const string Home="https://play.yytv.invalid";
    const string BaseUrl="https://pan.baidu.com/rest/2.0/xpan/file";
    static readonly string[] Hosts={"baidu.com","baidupcs.com","baidubce.com","bcebos.com","bdstatic.com","baiducdn.com","baidupcs.net","bdpan.com"};
    readonly Dictionary<string,Uri> links=new Dictionary<string,Uri>();
    readonly Dictionary<string,string> paths=new Dictionary<string,string>();
    readonly HttpClient media,edge;
    const int EdgeLimit=8*1024*1024;
    bool retryRange;
    readonly CancellationTokenSource stop=new CancellationTokenSource();
    string manifest;
    string localFolder;
    readonly Func<CancellationToken,Task<string>> update;
    DateTime lastRefresh=DateTime.MinValue;
    bool updating;
    internal LocalMedia(string raw, string demoFolder, Func<CancellationToken,Task<string>> renew)
    {
        localFolder=demoFolder;update=renew;
        manifest=demoFolder!=null? File.ReadAllText(Path.Combine(demoFolder,"sample.m3u8")):Rewrite(raw,new Uri(BaseUrl));
        media=Client(64*1024*1024,12);edge=Client(EdgeLimit,7);
    }
    static HttpClient Client(int bytes,int seconds){
        var client=new HttpClient(new HttpClientHandler {AllowAutoRedirect=false,UseCookies=false,UseDefaultCredentials=false,
            AutomaticDecompression=DecompressionMethods.None});
        client.MaxResponseContentBufferSize=bytes;
        client.Timeout=TimeSpan.FromSeconds(seconds);
        return client;
    }
    public void Dispose(){stop.Cancel();media.Dispose();edge.Dispose();links.Clear();paths.Clear();manifest=null;}
    static bool Domain(string host,string parent){
        return host.Equals(parent,StringComparison.OrdinalIgnoreCase)||host.EndsWith("."+parent,StringComparison.OrdinalIgnoreCase);
    }
    static bool CleanHost(Uri u){
        return u!=null&&u.IsAbsoluteUri&&u.HostNameType==UriHostNameType.Dns&&u.UserInfo==""&&u.Fragment==""&&
            u.Host.Length<=253&&u.OriginalString.Length<=16384&&u.OriginalString.IndexOf('\\')<0&&
            Regex.IsMatch(u.Host,@"\A[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?(?:\.[a-zA-Z0-9](?:[a-zA-Z0-9-]{0,61}[a-zA-Z0-9])?)+\z");
    }
    internal static Uri Trusted(Uri u)
    {
        if (!CleanHost(u)||!u.IsDefaultPort ||
            !(u.Scheme=="https" || u.Scheme=="http") ||
            !Hosts.Any(h=>Domain(u.IdnHost,h)))
            throw new CheckError("[HLS-HOST] 播放清单包含未受信任的地址。");
        return u.Scheme=="https"?u:new UriBuilder(u){Scheme="https",Port=-1}.Uri;
    }
    // Mirror Android SegmentCdn: this origin is never valid in a playlist.
    // Only one authenticated segment redirect can reach this exact HTTPS service.
    static bool IsEdge(Uri u){
        return CleanHost(u)&&u.Scheme=="https"&&u.Port==19001&&Domain(u.IdnHost,"antpcdn.com");
    }
    static Uri Redirect(Uri from,string location,int hop,bool segment){
        if(hop>4||IsEdge(from)||String.IsNullOrWhiteSpace(location)||location.Length>16384||
            location.StartsWith("///",StringComparison.Ordinal)||location.Contains("\\")||location.Any(Char.IsControl))
            throw new CheckError("[HLS-REDIRECT] 分片跳转无效或次数过多。");
        string raw=location.Split('#')[0].Trim();
        Uri next;
        if(raw.Length==0||!Uri.TryCreate(from,raw.Replace(" ","%20"),out next))
            throw new CheckError("[HLS-REDIRECT] 分片跳转格式异常。");
        if(segment&&hop==1&&IsEdge(next)&&from.Scheme=="https"&&from.IsDefaultPort&&
           raw.StartsWith("https://",StringComparison.OrdinalIgnoreCase)&&!raw.Any(Char.IsWhiteSpace)&&
           new[]{"baidupcs.com","baidu.com","baidubce.com","bcebos.com"}.Any(h=>Domain(from.Host,h))){
            foreach(string field in next.Query.TrimStart('?').Split('&',';')){
                string key=Uri.UnescapeDataString(field.Split('=')[0]);
                if(Regex.IsMatch(key,@"\A(?:access_token|refresh_token|client_secret)\z",RegexOptions.IgnoreCase|RegexOptions.CultureInvariant))
                    throw new CheckError("[HLS-REDIRECT] 分片跳转参数异常。");
            }
            return next;
        }
        return Trusted(next);
    }
    static bool PublicAddress(IPAddress ip){
        if(ip==null||IPAddress.IsLoopback(ip))return false;
        var b=ip.GetAddressBytes();
        if(b.Length==16)return (b[0]&224)==32&&!(b[0]==32&&b[1]==1&&b[2]==13&&b[3]==184);
        if(b.Length!=4)return false;
        int a=b[0],n=b[1];
        return !(a==0||a==10||a==127||a>=224||a==100&&n>=64&&n<=127||a==169&&n==254||
            a==172&&n>=16&&n<=31||a==192&&(n==168||n==0)||a==198&&(n==18||n==19||n==51&&b[2]==100)||
            a==203&&n==0&&b[2]==113);
    }
    static async Task CheckEdge(Uri uri,CancellationToken ct){
        var lookup=Dns.GetHostAddressesAsync(uri.DnsSafeHost);
        if(await Task.WhenAny(lookup,Task.Delay(4000,ct))!=lookup)throw new CheckError("[HLS-DNS] 分片域名解析超时。");
        IPAddress[] addresses=await lookup;
        if(addresses.Length==0||addresses.Any(ip=>!PublicAddress(ip)))
            throw new CheckError("[HLS-DNS] 分片服务地址不可用。");
    }
    string Reference(string raw,Uri source,bool nested)
    {
        Uri resolved;
        if(raw.Contains("\\")||!Uri.TryCreate(source,raw,out resolved))
            throw new CheckError("[HLS-URI] 无法解析分片地址。");
        var uri=Trusted(resolved);
        string path;
        if(paths.TryGetValue(uri.AbsoluteUri,out path))return path;
        if(links.Count>=30000)throw new CheckError("播放列表包含过多链接。");
        path="/segments/"+links.Count+(nested||uri.AbsolutePath.EndsWith(".m3u8")?".m3u8":".ts");
        links.Add(path,uri);paths.Add(uri.AbsoluteUri,path);
        return path;
    }
    string Rewrite(string raw,Uri source)
    {
        if (String.IsNullOrEmpty(raw)||!raw.TrimStart('\uFEFF',' ','\t','\r','\n').StartsWith("#EXTM3U",StringComparison.Ordinal))
            throw new CheckError("[HLS-MANIFEST] 媒体清单格式无法识别。");
        var result=new StringBuilder();
        bool nested=false;
        using(var reader=new StringReader(raw.TrimStart('\uFEFF',' ','\t','\r','\n'))){
            string line;
            while((line=reader.ReadLine())!=null){
                line=line.Trim();
                if(line.Length==0) continue;
                if(line[0]=='#'){
                    if(!line.StartsWith("#EXT",StringComparison.Ordinal))continue;
                    if(line.StartsWith("#EXT-X-STREAM-INF:"))nested=true;
                    if(line.StartsWith("#EXT-X-KEY:") && !line.Contains("METHOD=NONE"))
                        throw new CheckError("该清单需要受保护的播放支持，请使用官方客户端。");
                    if(line.StartsWith("#EXT-X-SESSION-KEY:"))throw new CheckError("该片源需要官方播放器支持。");
                    bool sub=line.StartsWith("#EXT-X-MEDIA:")||line.StartsWith("#EXT-X-I-FRAME-STREAM-INF:");
                    line=Regex.Replace(line,"URI=\"([^\"]+)\"",m=>"URI=\""+Reference(m.Groups[1].Value,source,sub)+"\"");
                    if(line.IndexOf("://",StringComparison.Ordinal)>=0)throw new CheckError("清单存在无法识别的外部地址。");
                }else{line=Reference(line,source,nested);nested=false;}
                result.AppendLine(line);
            }
        }
        return result.ToString();
    }
    static byte[] Resource(string name)
    {
        using(var s=typeof(LocalMedia).Assembly.GetManifestResourceStream(name))
        using(var ms=new MemoryStream()){s.CopyTo(ms);return ms.ToArray();}
    }
    internal sealed class Body
    {
        internal byte[] Bytes;
        internal string Type,ContentRange;
        internal Body(byte[] b,string type){Bytes=b;Type=type;}
        internal Body(string s,string type):this(Encoding.UTF8.GetBytes(s),type){}
    }
    static Body Slice(byte[] bytes,string range,string contentType){
        var body=new Body(bytes,contentType);
        if(String.IsNullOrEmpty(range))return body;
        var m=Regex.Match(range,@"\Abytes=([0-9]{1,9})-([0-9]{0,9})\z");
        if(!m.Success)throw new CheckError("[HLS-RANGE] 分片范围格式不支持。");
        int first=Int32.Parse(m.Groups[1].Value),last=bytes.Length-1;
        if(m.Groups[2].Length>0)last=Math.Min(last,Int32.Parse(m.Groups[2].Value));
        if(first>last)throw new CheckError("[HLS-RANGE] 分片读取范围超出长度。");
        body.Bytes=new byte[last-first+1];
        Buffer.BlockCopy(bytes,first,body.Bytes,0,body.Bytes.Length);
        body.ContentRange="bytes "+first+"-"+last+"/"+bytes.Length;
        return body;
    }
    static bool ValidTs(byte[] bytes){
        if(bytes.Length<188||bytes.Length>EdgeLimit||bytes.Length%188!=0)return false;
        for(int i=0;i<bytes.Length;i+=188)if(bytes[i]!=0x47)return false;
        return true;
    }
    internal async Task<Body> Read(string path,string range=null)
    {
        var ct=stop.Token;
        ct.ThrowIfCancellationRequested();
        const string playlist="application/vnd.apple.mpegurl";
        if(path=="/"||path=="/demo")return new Body(Resource("player.html"),"text/html; charset=utf-8");
        if(path=="/hls.js")return new Body(Resource("hls.min.js"),"application/javascript");
        if(path=="/index.m3u8"){
            // A partial VOD listing is refreshed at most once per minute, only on demand.
            if(lastRefresh==DateTime.MinValue)lastRefresh=DateTime.UtcNow;
            if(!updating && update!=null && manifest.Contains("#EXTINF:") && !manifest.Contains("#EXT-X-ENDLIST")
                 && (DateTime.UtcNow-lastRefresh).TotalSeconds>=60) {
                updating=true;lastRefresh=DateTime.UtcNow;
                try{
                    var fresh=await update(ct);ct.ThrowIfCancellationRequested();
                    manifest=Rewrite(fresh,new Uri(BaseUrl));
                }finally{updating=false;}
            }
            return new Body(manifest,playlist);
        }
        if(localFolder!=null){
            if(!Regex.IsMatch(path,@"\A/sample[0-9]+\.ts\z"))return null;
            return Slice(File.ReadAllBytes(Path.Combine(localFolder,path.Substring(1))),range,"video/mp2t");
        }
        Uri uri;
        if(!links.TryGetValue(path,out uri))return null;
        bool nested=path.EndsWith(".m3u8",StringComparison.Ordinal);
        bool alternate=!nested&&retryRange;
        try{return await Fetch(uri,range,nested,alternate,ct);}
        catch(Exception ex){
            ct.ThrowIfCancellationRequested();
            if(nested||!(ex is CheckError||ex is HttpRequestException||ex is OperationCanceledException||
                         ex is System.Net.Sockets.SocketException||ex is IOException))throw;
        }
        // Retry the original trusted segment only. A fresh range request
        // can be routed differently; never follow a rejected destination.
        Body retry=await Fetch(uri,range,false,!alternate,ct);
        retryRange=!alternate;
        return retry;
    }
    async Task<Body> Fetch(Uri uri,string range,bool nested,bool alternate,CancellationToken ct){
        for(int i=0;i<5;i++){
            bool cdn=IsEdge(uri);
            if(cdn)await CheckEdge(uri,ct);
            else uri=Trusted(uri);
            ct.ThrowIfCancellationRequested();
            using(var req=new HttpRequestMessage(HttpMethod.Get,uri)){
                req.Headers.TryAddWithoutValidation("User-Agent","xpanvideo;netdisk;client");
                req.Headers.TryAddWithoutValidation("Accept-Encoding","identity");
                if(alternate&&!cdn)req.Headers.Range=new System.Net.Http.Headers.RangeHeaderValue(0,EdgeLimit-1);
                using(var res=await (cdn?edge:media).SendAsync(req,HttpCompletionOption.ResponseContentRead,ct)) {
                    int status=(int)res.StatusCode;
                    if(status==301||status==302||status==303||status==307||status==308){
                        IEnumerable<string> destinations;
                        if(!res.Headers.TryGetValues("Location",out destinations))throw new CheckError("[HLS-REDIRECT] 未收到跳转目标。");
                        uri=Redirect(uri,destinations.FirstOrDefault(),i+1,!nested);continue;
                    }
                    if(status!=200 && status!=206)throw new CheckError("[HLS-HTTP-"+status+"] 视频分片请求失败。");
                    var b=await res.Content.ReadAsByteArrayAsync();ct.ThrowIfCancellationRequested();
                    if(status==206||res.Content.Headers.ContentRange!=null){
                        var span=res.Content.Headers.ContentRange;
                        if(span==null||span.Unit!="bytes"||span.From!=0||span.To!=b.Length-1||span.Length!=b.Length)
                            throw new CheckError("[HLS-PARTIAL] 分片传输不完整。");
                    }
                    if(nested)return new Body(Rewrite(Encoding.UTF8.GetString(b),uri),"application/vnd.apple.mpegurl");
                    if(cdn&&!ValidTs(b))throw new CheckError("[HLS-TS] 网盘边缘节点返回的分片不完整。");
                    if(b.Length<16 || b[0]=='{' || b[0]=='<')throw new CheckError("[HLS-DATA] 没有收到可播放的视频分片。");
                    return Slice(b,range,"video/mp2t");
                }
            }
        }
        throw new CheckError("[HLS-REDIRECT] 媒体地址的跳转次数超出上限。");
    }
    internal static void Test()
    {
        using(var map=new LocalMedia("#EXTM3U\n#EXTINF:5,\nhttps://media.baidupcs.com/file?private=sample\n#EXT-X-ENDLIST",null,null)){
            if(!map.manifest.Contains("/segments/0.ts")||map.manifest.Contains("private")||map.manifest.Contains("baidupcs"))throw new Exception("link isolation");
        }
        foreach(var url in new[]{"https://baidu.com.example.net/","http://127.0.0.1/test","https://u@pan.baidu.com/","file:///test",
            "https://c.antpcdn.com:19001/file","https://media.baidupcs.com:19001/file"}){
            try {Trusted(new Uri(url));throw new Exception("unsafe URL allowed");}catch(CheckError){}
        }
        var start=new Uri("https://media.baidupcs.com/file");
        string target="https://video.antpcdn.com:19001/file?k=a%2Bb%2F%3D";
        Uri cdn=Redirect(start,target,1,true);
        if(!IsEdge(cdn)||cdn.AbsoluteUri!=target)throw new Exception("signed segment redirect");
        foreach(Action invalid in new Action[]{
            ()=>Redirect(start,target,1,false),()=>Redirect(start,target,2,true),
            ()=>Redirect(start,target+"&%61ccess_token=sample",1,true),()=>Redirect(cdn,start.AbsoluteUri,2,true),
            ()=>Redirect(start,"https://video.antpcdn.com.example.net:19001/file",1,true),
            ()=>Redirect(start,"http://video.antpcdn.com:19001/file",1,true)
        }){
            try{invalid();throw new Exception("unexpected edge redirect");}catch(CheckError){}
        }
        foreach(string ip in new[]{"127.0.0.1","169.254.0.1",new IPAddress(new byte[]{10,0,0,1}).ToString(),new IPAddress(new byte[]{172,16,0,1}).ToString(),new IPAddress(new byte[]{192,168,1,1}).ToString(),"100.64.0.1","::1","fe80::1","::ffff:127.0.0.1"})
            if(PublicAddress(IPAddress.Parse(ip)))throw new Exception("private edge address");
        byte[] data=new byte[376];data[0]=data[188]=0x47;
        Body span=Slice(data,"bytes=188-","video/mp2t");
        if(!ValidTs(data)||span.ContentRange!="bytes 188-375/376"||span.Bytes.Length!=188||span.Bytes[0]!=0x47)throw new Exception("range slice");
        data[188]=0;if(ValidTs(data))throw new Exception("invalid TS packet");
    }
}

internal sealed class PlaybackWindow : Window
{
    readonly WebView2 view=new WebView2();
    readonly LocalMedia local;
    readonly bool demo;
    internal bool SilentCheck;
    bool closed,rendered;
    string failure,segmentFailure;
    Action<string> onFailure;
    readonly System.Windows.Threading.DispatcherTimer startup=new System.Windows.Threading.DispatcherTimer();
    bool fallbackSent;
    string filmTitle;
    WindowState beforeFullscreen;
    readonly Action<bool,string> result;
    Action<int,int> progress;
    int resumeAt,position,duration;
    bool hasPosition,switching,canPrevious,canNext,autoplay;
    int skipIntro;
    internal bool Restart;
    object markers;
    internal void SetMarkers(EpisodeMarkers m){
        if(closed||demo||m==null)return;
        markers=m.Public;
        if(view.CoreWebView2!=null)view.CoreWebView2.PostWebMessageAsJson(
            new System.Web.Script.Serialization.JavaScriptSerializer().Serialize(new {markerUpdate=markers}));
    }
    Action<int> switchEpisode;
    // Only presentation settings carry over to the next player in this process.
    // The in-private browser never receives a local path, session or profile.
    static int speed=100,volume=65,fit;
    static bool muted;
    static long sleepUntil;

    internal void SetFallback(Action<string> onFailure){if(!demo)this.onFailure=onFailure;}

    internal void SetQueue(bool previous,bool next,bool autoplay,int skipIntroSeconds,Action<int> switchEpisode)
    {
        if(demo)return;
        this.switchEpisode=switchEpisode;
        canPrevious=previous&&switchEpisode!=null;
        canNext=next&&switchEpisode!=null;
        this.autoplay=autoplay&&canNext;
        skipIntro=Math.Max(0,Math.Min(3600,skipIntroSeconds));
    }

    internal void SetResume(int seconds,Action<int,int> onProgress)
    {
        if(demo)return;
        resumeAt=Math.Max(0,seconds);
        progress=onProgress;
    }

    void SavePosition()
    {
        if(demo||!rendered||!hasPosition||progress==null)return;
        try { progress(position,duration); }
        catch(Exception) { /* An unavailable local history must not block playback or closing. */ }
    }

    void ChangeEpisode(int direction)
    {
        if(demo||switching||switchEpisode==null||!(direction==-1?canPrevious:canNext))return;
        switching=true;
        // WebView messages arrive in posting order. A forced save (including
        // duration/duration on end) has already run before this message.
        var change=switchEpisode;
        Dispatcher.BeginInvoke(new Action(delegate{
            if(closed)return;
            try{change(direction);}
            catch(Exception){
                switching=false;
                if(!closed)view.CoreWebView2.PostWebMessageAsJson("{\"switchFailed\":true}");
            }
        }));
    }

    // Keep titles out of URLs and script source, including unusual filenames.
    internal void SetFilmTitle(string title)
    {
        filmTitle=String.IsNullOrWhiteSpace(title)?(demo?"本地样片":"正在播放"):title.Trim();
        Title=filmTitle+"  ·  莹莹卫视";
    }

    internal PlaybackWindow(string raw,string folder,Func<CancellationToken,Task<string>> renew,Action<bool,string> callback)
    {
        demo=folder!=null;result=callback;
        local=new LocalMedia(raw,folder,renew);
        SetFilmTitle(null);
        Width=Math.Min(1160,SystemParameters.WorkArea.Width);
        Height=Math.Min(Width*9/16+40,SystemParameters.WorkArea.Height);
        MinWidth=544;MinHeight=384;
        Background=System.Windows.Media.Brushes.Black;
        WindowStartupLocation=WindowStartupLocation.CenterScreen;
        Content=view;
        startup.Interval=TimeSpan.FromSeconds(demo?20:50);
        startup.Tick+=delegate{Fail(segmentFailure??"[HLS-TIMEOUT] 播放器启动超时，请检查网络和解码环境。");};
        Loaded+=Init;
        Closed+=delegate {
            closed=true;
            startup.Stop();onFailure=null;
            SavePosition();
            progress=null;
            local.Dispose();view.Dispose();
            switchEpisode=null;
            if(!rendered&&!switching&&failure==null)result(false,"已关闭播放窗口。");
        };
    }
    void Fail(string reason)
    {
        startup.Stop();
        if(closed||switching||failure!=null)return;
        failure=reason;result(false,reason);
        if(onFailure==null||fallbackSent)return;
        fallbackSent=true;
        Dispatcher.BeginInvoke(new Action(delegate{
            if(closed||failure==null||switching||onFailure==null)return;
            SavePosition();hasPosition=false;
            try{onFailure(reason);}catch(Exception){/* The original retry remains available. */}
        }));
    }
    async void Init(object sender,RoutedEventArgs e)
    {
        try{
            startup.Start();
            string profile=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"YYTV","Player");
            var engine=new CoreWebView2EnvironmentOptions("--autoplay-policy=no-user-gesture-required");
            var environment=await CoreWebView2Environment.CreateAsync(null,profile,engine);
            if(closed)return;
            var opts=environment.CreateCoreWebView2ControllerOptions();
            opts.IsInPrivateModeEnabled=true;
            await view.EnsureCoreWebView2Async(environment,opts);
            if(closed)return;
            var c=view.CoreWebView2;
            if(demo||SilentCheck)c.IsMuted=true;
            c.ProcessFailed+=(s,a)=>{
                if(a.ProcessFailedKind==CoreWebView2ProcessFailedKind.RenderProcessExited||
                   a.ProcessFailedKind==CoreWebView2ProcessFailedKind.BrowserProcessExited)
                    Fail("[HLS-WEBVIEW] 播放进程意外退出。");
            };
            c.NavigationCompleted+=(s,a)=>{if(!a.IsSuccess)Fail("[HLS-PAGE] 播放界面未能载入。");};
            c.Settings.AreDevToolsEnabled=false;
            c.Settings.AreDefaultContextMenusEnabled=false;
            c.Settings.AreHostObjectsAllowed=false;
            c.Settings.IsStatusBarEnabled=false;
            c.Settings.IsPasswordAutosaveEnabled=false;
            c.Settings.IsGeneralAutofillEnabled=false;
            c.Settings.IsWebMessageEnabled=true;
            c.NewWindowRequested+=(s,a)=>a.Handled=true;
            c.DownloadStarting+=(s,a)=>a.Cancel=true;
            c.PermissionRequested+=(s,a)=>a.State=CoreWebView2PermissionState.Deny;
            c.NavigationStarting+=(s,a)=>{a.Cancel=a.Uri!=LocalMedia.Home+"/"&&a.Uri!=LocalMedia.Home+"/demo";};
            c.AddWebResourceRequestedFilter("*",CoreWebView2WebResourceContext.All);
            c.WebResourceRequested+=Serve;
            c.WebMessageReceived+=Message;
            c.ContainsFullScreenElementChanged+=delegate{
                if(closed)return;
                if(c.ContainsFullScreenElement){
                    beforeFullscreen=WindowState;
                    WindowStyle=WindowStyle.None;
                    WindowState=WindowState.Maximized;
                }else{
                    WindowStyle=WindowStyle.SingleBorderWindow;
                    WindowState=beforeFullscreen;
                }
            };
            c.Navigate(LocalMedia.Home+(demo?"/demo":"/"));
        }catch(Exception){if(!closed){Fail("[HLS-WEBVIEW] 未能启动 Edge WebView2，请检查电脑播放环境。");if(onFailure==null)Close();}}
    }
    async void Serve(object sender,CoreWebView2WebResourceRequestedEventArgs a)
    {
        var deferral=a.GetDeferral();
        try{
            var uri=new Uri(a.Request.Uri);
            LocalMedia.Body b=null;
            if(uri.GetLeftPart(UriPartial.Authority)==LocalMedia.Home&&a.Request.Method=="GET"){
                var requestHeaders=a.Request.Headers;
                b=await local.Read(uri.AbsolutePath,requestHeaders.Contains("Range")?requestHeaders.GetHeader("Range"):null);
            }
            if(closed)return;
            if(b==null){a.Response=view.CoreWebView2.Environment.CreateWebResourceResponse(null,404,"Not Found","");return;}
            string headers="Content-Type: "+b.Type+"\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"+
                "Content-Security-Policy: default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; media-src 'self' blob:; base-uri 'none'; form-action 'none'\r\n";
            bool partial=b.ContentRange!=null;
            if(partial)headers+="Accept-Ranges: bytes\r\nContent-Range: "+b.ContentRange+"\r\nContent-Length: "+b.Bytes.Length+"\r\n";
            a.Response=view.CoreWebView2.Environment.CreateWebResourceResponse(new MemoryStream(b.Bytes,false),
                partial?206:200,partial?"Partial Content":"OK",headers);
        }catch(Exception ex){
            if(!closed){
                a.Response=view.CoreWebView2.Environment.CreateWebResourceResponse(null,502,"Unavailable","");
                // hls.js can recover some of these. Only hand off on a fatal event or watchdog.
                segmentFailure=SafeFailure(ex);
            }
        }finally{deferral.Complete();}
    }
    static string SafeFailure(Exception ex){
        if(ex is CheckError&&Regex.IsMatch(ex.Message,@"\A\[HLS-[A-Z0-9-]+\] [\u4e00-\u9fff，。]+\z"))return ex.Message;
        if(ex is OperationCanceledException)return "[HLS-TIMEOUT] 视频分片请求超时。";
        for(var e=ex;e!=null;e=e.InnerException){
            var web=e as WebException;
            if(e is System.Security.Authentication.AuthenticationException||web!=null&&
                (web.Status==WebExceptionStatus.SecureChannelFailure||web.Status==WebExceptionStatus.TrustFailure))
                return "[HLS-TLS] 无法验证音视频服务连接，请检查系统时间。";
            if(e is System.Net.Sockets.SocketException||web!=null&&web.Status==WebExceptionStatus.NameResolutionFailure)
                return "[HLS-CONNECT] 无法连接视频分片服务。";
        }
        return "[HLS-FETCH] 视频分片读取失败。";
    }
    void Message(object sender,CoreWebView2WebMessageReceivedEventArgs e)
    {
        if(closed || e.Source!=LocalMedia.Home+(demo?"/demo":"/"))return;
        string msg;
        try{msg=e.TryGetWebMessageAsString();}catch(ArgumentException){return;}
        if(String.IsNullOrEmpty(msg)||msg.Length>128)return;
        if(msg=="retry"){
            failure=segmentFailure=null;startup.Stop();startup.Start();return;
        }
        if(msg=="gesture"){startup.Stop();if(SilentCheck)Fail("[HLS-INPUT] 需要点击确认播放。");return;}
        if(msg=="title"){
            view.CoreWebView2.PostWebMessageAsString(filmTitle);
            if(!demo){
                if(sleepUntil<=DateTimeOffset.UtcNow.ToUnixTimeMilliseconds())sleepUntil=0;
                var settings=new {resume=resumeAt,previous=canPrevious,next=canNext,autoplay=autoplay,
                    intro=skipIntro,restart=Restart,markers=markers,speed=speed,volume=volume,muted=muted,fit=fit,sleepUntil=sleepUntil};
                view.CoreWebView2.PostWebMessageAsJson(new System.Web.Script.Serialization.JavaScriptSerializer().Serialize(settings));
            }
            return;
        }
        if(!demo&&msg.StartsWith("controls|",StringComparison.Ordinal)){
            var ctl=Regex.Match(msg,@"\Acontrols\|(50|75|100|125|150|175|200|250|300)\|([0-9]{1,3})\|([01])\|([012])\|([0-9]{1,13})\z");
            if(!ctl.Success)return;
            long deadline=Int64.Parse(ctl.Groups[5].Value);
            if(deadline>DateTimeOffset.UtcNow.ToUnixTimeMilliseconds()+121*60000L)return;
            speed=Int32.Parse(ctl.Groups[1].Value);
            volume=Math.Min(100,Int32.Parse(ctl.Groups[2].Value));
            muted=ctl.Groups[3].Value=="1";fit=Int32.Parse(ctl.Groups[4].Value);
            sleepUntil=deadline;
            return;
        }
        if(msg=="switch|-1"||msg=="switch|1"){ChangeEpisode(msg=="switch|-1"?-1:1);return;}
        if(!demo && rendered && progress!=null){
            var p=Regex.Match(msg,@"\A(position|save)\|([0-9]{1,8})\|([0-9]{1,8})\z");
            if(p.Success){
                int seconds=Int32.Parse(p.Groups[2].Value);
                int total=Int32.Parse(p.Groups[3].Value);
                if(total>0 && seconds>total)return;
                position=seconds;duration=total;hasPosition=true;
                resumeAt=total>0 && seconds==total?0:seconds;
                if(p.Groups[1].Value=="save"){SavePosition();hasPosition=false;}
                return;
            }
        }
        if(msg.StartsWith("error|")){
            switch(msg){
                case "error|network":Fail(segmentFailure??"[HLS-NETWORK] 分片请求失败。");break;
                case "error|manifest":Fail(segmentFailure??"[HLS-MANIFEST] 视频清单无法解析。");break;
                case "error|timeout":Fail(segmentFailure??"[HLS-TIMEOUT] 等待视频画面超时。");break;
                case "error|audio":Fail("[HLS-AUDIO] 音轨未能解码，请尝试其他画质或兼容播放。");break;
                case "error|support":Fail("[HLS-UNSUPPORTED] 当前系统缺少网页播放组件。");break;
                case "error|codec":Fail("[HLS-CODEC] 当前播放组件不支持本片音视频编码。");break;
                case "error|script":Fail("[HLS-UI] 播放界面加载异常，请重新打开。");break;
                default:Fail("[HLS-MEDIA] 无法解码视频分片。");break;
            }
            return;
        }
        var m=Regex.Match(msg,@"^frame\|([1-9]\d{0,4})\|([1-9]\d{0,4})\|([1-9]\d{0,5})\|([01])\|(\d{1,4})$");
        if(!m.Success||Int32.Parse(m.Groups[3].Value)<3)return;
        if((demo||SilentCheck)&&m.Groups[4].Value!="1"){Fail("[HLS-AUDIO] 本地样片没有解码出音频。");return;}
        startup.Stop();segmentFailure=null;
        if(rendered&&failure==null)return;
        rendered=true;failure=null;
        result(true,filmTitle+"  ·  "+m.Groups[1].Value+" × "+m.Groups[2].Value+
            (m.Groups[4].Value=="1"?"  ·  音频已解码":"")+
            (m.Groups[5].Value=="0"?"":"  ·  "+m.Groups[5].Value+" 条字幕"));
    }
}
