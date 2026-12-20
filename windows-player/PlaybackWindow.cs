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
    readonly HttpClient media;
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
        media = new HttpClient(new HttpClientHandler {AllowAutoRedirect=false, UseCookies=false, UseDefaultCredentials=false,
            AutomaticDecompression=DecompressionMethods.GZip|DecompressionMethods.Deflate});
        media.MaxResponseContentBufferSize=64L*1024*1024;
        media.Timeout=TimeSpan.FromSeconds(32);
    }
    public void Dispose(){stop.Cancel();media.Dispose();links.Clear();paths.Clear();manifest=null;}
    internal static Uri Trusted(Uri u)
    {
        if (!u.IsAbsoluteUri || !u.IsDefaultPort || u.UserInfo!="" || u.HostNameType!=UriHostNameType.Dns ||
            !(u.Scheme=="https" || u.Scheme=="http") ||
            !Hosts.Any(h=>u.IdnHost.Equals(h,StringComparison.OrdinalIgnoreCase)||u.IdnHost.EndsWith("."+h,StringComparison.OrdinalIgnoreCase)))
            throw new CheckError("清单中的分片地址不在已确认的百度媒体域名范围内，已停止访问。");
        return u.Scheme=="https"?u:new UriBuilder(u){Scheme="https",Port=-1}.Uri;
    }
    string Reference(string raw,Uri source,bool nested)
    {
        var uri=Trusted(new Uri(source,raw));
        string path;
        if(paths.TryGetValue(uri.AbsoluteUri,out path))return path;
        if(links.Count>=30000)throw new CheckError("播放列表包含过多链接。");
        path="/segments/"+links.Count+(nested||uri.AbsolutePath.EndsWith(".m3u8")?".m3u8":".ts");
        links.Add(path,uri);paths.Add(uri.AbsoluteUri,path);
        return path;
    }
    string Rewrite(string raw,Uri source)
    {
        if (String.IsNullOrEmpty(raw)||!raw.TrimStart('\uFEFF').StartsWith("#EXTM3U",StringComparison.Ordinal))
            throw new CheckError("媒体清单格式无法识别。");
        var result=new StringBuilder();
        bool nested=false;
        using(var reader=new StringReader(raw.TrimStart('\uFEFF'))){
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
        internal string Type;
        internal Body(byte[] b,string type){Bytes=b;Type=type;}
        internal Body(string s,string type):this(Encoding.UTF8.GetBytes(s),type){}
    }
    internal async Task<Body> Read(string path)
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
            return new Body(File.ReadAllBytes(Path.Combine(localFolder,path.Substring(1))),"video/mp2t");
        }
        Uri uri;
        if(!links.TryGetValue(path,out uri))return null;
        for(int i=0;i<5;i++){
            using(var req=new HttpRequestMessage(HttpMethod.Get,Trusted(uri))){
                req.Headers.TryAddWithoutValidation("User-Agent","xpanvideo;netdisk;client");
                using(var res=await media.SendAsync(req,HttpCompletionOption.ResponseContentRead,ct)) {
                    int status=(int)res.StatusCode;
                    if(status>=300&&status<400&&res.Headers.Location!=null){
                        uri=Trusted(new Uri(uri,res.Headers.Location));continue;
                    }
                    if(status!=200 && status!=206)throw new CheckError("视频分片返回 HTTP "+status+"，请刷新清单。");
                    var b=await res.Content.ReadAsByteArrayAsync();ct.ThrowIfCancellationRequested();
                    if(path.EndsWith(".m3u8"))return new Body(Rewrite(Encoding.UTF8.GetString(b),uri),playlist);
                    if(b.Length<16 || b[0]=='{' || b[0]=='<')throw new CheckError("没有收到可播放的视频分片。");
                    return new Body(b,"video/mp2t");
                }
            }
        }
        throw new CheckError("媒体地址的跳转次数超出上限。");
    }
    internal static void Test()
    {
        using(var map=new LocalMedia("#EXTM3U\n#EXTINF:5,\nhttps://media.baidupcs.com/file?private=sample\n#EXT-X-ENDLIST",null,null)){
            if(!map.manifest.Contains("/segments/0.ts")||map.manifest.Contains("private")||map.manifest.Contains("baidupcs"))throw new Exception("link isolation");
        }
        foreach(var url in new[]{"https://baidu.com.example.net/","http://127.0.0.1/test","https://u@pan.baidu.com/","file:///test"}){
            try {Trusted(new Uri(url));throw new Exception("unsafe URL allowed");}catch(CheckError){}
        }
    }
}

internal sealed class PlaybackWindow : Window
{
    readonly WebView2 view=new WebView2();
    readonly LocalMedia local;
    readonly bool demo;
    bool closed,rendered;
    string failure;
    readonly Action<bool,string> result;
    internal PlaybackWindow(string raw,string folder,Func<CancellationToken,Task<string>> renew,Action<bool,string> callback)
    {
        demo=folder!=null;result=callback;
        local=new LocalMedia(raw,folder,renew);
        Title=demo?"莹莹卫视 · 离线解码自测":"莹莹卫视 · 网盘视频试播";
        Width=930;Height=660; MinWidth=544;MinHeight=384;
        WindowStartupLocation=WindowStartupLocation.CenterScreen;
        Content=view;
        Loaded+=Init;
        Closed+=delegate {
            closed=true;
            local.Dispose();view.Dispose();
            if(!rendered&&failure==null)result(false,"已关闭播放窗口，尚未验证连续出画。");
        };
    }
    void Fail(string reason)
    {
        if(closed)return;
        failure=reason;result(false,reason);
    }
    async void Init(object sender,RoutedEventArgs e)
    {
        try{
            string profile=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"YingYingTV-Community","Player");
            var environment=await CoreWebView2Environment.CreateAsync(null,profile);
            if(closed)return;
            var opts=environment.CreateCoreWebView2ControllerOptions();
            opts.IsInPrivateModeEnabled=true;
            await view.EnsureCoreWebView2Async(environment,opts);
            if(closed)return;
            var c=view.CoreWebView2;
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
                WindowStyle=c.ContainsFullScreenElement?WindowStyle.None:WindowStyle.SingleBorderWindow;
                WindowState=c.ContainsFullScreenElement?WindowState.Maximized:WindowState.Normal;
            };
            c.Navigate(LocalMedia.Home+(demo?"/demo":"/"));
        }catch(Exception){if(!closed){Fail("未能启动 Edge WebView2，请检查电脑播放环境。");Close();}}
    }
    async void Serve(object sender,CoreWebView2WebResourceRequestedEventArgs a)
    {
        var deferral=a.GetDeferral();
        try{
            var uri=new Uri(a.Request.Uri);
            LocalMedia.Body b=null;
            if(uri.GetLeftPart(UriPartial.Authority)==LocalMedia.Home&&a.Request.Method=="GET")
                b=await local.Read(uri.AbsolutePath);
            if(closed)return;
            if(b==null){a.Response=view.CoreWebView2.Environment.CreateWebResourceResponse(null,404,"Not Found","");return;}
            string headers="Content-Type: "+b.Type+"\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"+
                "Content-Security-Policy: default-src 'none'; script-src 'self' 'unsafe-inline'; style-src 'unsafe-inline'; connect-src 'self'; media-src 'self' blob:; base-uri 'none'; form-action 'none'\r\n";
            a.Response=view.CoreWebView2.Environment.CreateWebResourceResponse(new MemoryStream(b.Bytes,false),200,"OK",headers);
        }catch(Exception ex){
            if(!closed){
                a.Response=view.CoreWebView2.Environment.CreateWebResourceResponse(null,502,"Unavailable","");
                if(ex is CheckError)Fail(ex.Message);
            }
        }finally{deferral.Complete();}
    }
    void Message(object sender,CoreWebView2WebMessageReceivedEventArgs e)
    {
        if(closed || !(e.Source==LocalMedia.Home+"/"||e.Source==LocalMedia.Home+"/demo"))return;
        string msg=e.TryGetWebMessageAsString();
        if(msg.StartsWith("error|")){
            if(failure==null)Fail(msg=="error|network"?"分片请求失败，可重新播放。":"未能解码出画，请检查媒体格式或播放环境。");return;
        }
        var m=Regex.Match(msg,@"^frame\|([1-9]\d{0,4})\|([1-9]\d{0,4})\|([1-9]\d{0,5})\|([01])\|(\d{1,4})$");
        if(!m.Success||Int32.Parse(m.Groups[3].Value)<3||rendered)return;
        rendered=true;failure=null;
        result(true,"视频实际宽高 "+m.Groups[1].Value+" × "+m.Groups[2].Value+"，已连续出画。"+
            (m.Groups[4].Value=="1"?"检测到音轨。":"未确认音轨。")+
            "清单独立字幕轨 "+m.Groups[5].Value+" 条，画面内字幕和听感需人工确认。");
    }
}
