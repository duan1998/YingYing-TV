using System;
using System.IO;
using System.Linq;
using System.Text;
using System.Net;
using System.Net.Http;
using System.Diagnostics;
using System.Collections.Generic;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Text.RegularExpressions;
using System.Windows;
using System.Windows.Markup;
using System.Windows.Controls;
using System.Windows.Documents;
using System.Windows.Media;
using System.Windows.Media.Imaging;

using Json = System.Collections.Generic.Dictionary<string, object>;

internal sealed class CheckError : Exception
{
    internal readonly int Code;
    public CheckError(string message) : base(message) {}
    public CheckError(string message,int code) : base(message) {Code=code;}
}

// The only outbound requests are to the documented Baidu endpoints below.
// No web listener or browser credential import. Persistence belongs to LoginStore.
internal sealed class Probe : IDisposable
{
    internal static readonly string Episode = ReadPath();
    internal static readonly string Folder = Episode.Substring(0, Episode.LastIndexOf('/'));
    private static string ReadPath()
    {
        string p = Environment.GetEnvironmentVariable("YYTV_SAMPLE_PATH");
        if (String.IsNullOrWhiteSpace(p)) return "/莹莹卫视/示例剧 (2025)/示例剧 S01E01.mp4";
        string[] parts = p.Split('/');
        if (parts.Length < 4 || !p.StartsWith("/莹莹卫视/", StringComparison.Ordinal) ||
            parts.Skip(1).Any(v => v.Length == 0 || v == "." || v == ".." || v.Contains("\\") || v.Any(Char.IsControl)))
            throw new ArgumentException("YYTV_SAMPLE_PATH 需要填写莹莹卫视目录内的视频完整路径。");
        return p;
    }
    internal const string Verify = "https://openapi.baidu.com/device";
    const string OAuth = "https://openapi.baidu.com/oauth/2.0/";
    const string FileApi = "https://pan.baidu.com/rest/2.0/xpan/file";
    readonly HttpClient http;
    readonly CancellationToken cancel;
    readonly Func<TimeSpan,CancellationToken,Task> delayAsync;
    internal const int TranscodeRetries = 3;
    internal Probe(CancellationToken token, HttpMessageHandler handler = null,
                   Func<TimeSpan,CancellationToken,Task> delay = null)
    {
        cancel = token;
        delayAsync = delay ?? new Func<TimeSpan,CancellationToken,Task>(Task.Delay);
        http = new HttpClient(handler ?? new HttpClientHandler {
            UseCookies = false, AllowAutoRedirect = false, UseDefaultCredentials = false,
            AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Deflate
        });
        http.Timeout = TimeSpan.FromSeconds(22);
        http.MaxResponseContentBufferSize = 4 * 1024 * 1024;
    }
    public void Dispose() { http.Dispose(); }
    static string Enc(string s) { return Uri.EscapeDataString(s); }
    internal static string Get(Json json, string field)
    {
        object value;
        return json != null && json.TryGetValue(field, out value) ? Convert.ToString(value) : "";
    }
    internal static int Int(Json json, string field, int fallback)
    {
        int n;
        return Int32.TryParse(Get(json,field), out n) ? n : fallback;
    }
    internal static Json Parse(string raw)
    {
        try { return new JavaScriptSerializer { MaxJsonLength=4194304 }.DeserializeObject(raw) as Json; }
        catch (Exception) { return null; }
    }
    static int ErrorNumber(Json json)
    {
        int n=Int(json,"errno",0);
        return n!=0 ? n : Int(json,"error_code",0);
    }
    static void Ensure(Json json, string stage)
    {
        if (json == null) throw new CheckError(stage+"没有返回可识别的百度接口数据。");
        int n=ErrorNumber(json);
        string err = Get(json,"error");
        if (n==0 && !String.IsNullOrEmpty(err))
        {
            switch(err) {
                case "invalid_client": throw new CheckError("百度未识别应用凭证。请核对同一应用的 AppKey 和 SecretKey。");
                case "expired_token": case "invalid_grant": throw new CheckError("本次设备码已过期或不可用，请重新扫码。");
                case "access_denied": case "authorization_declined": throw new CheckError("本次授权未获同意，已停止。");
                case "invalid_scope": throw new CheckError("应用没有所需的网盘授权范围。");
                case "invalid_request": throw new CheckError("百度未接受"+stage+"的请求参数。");
                default: throw new CheckError("百度没有完成"+stage+"。请检查应用状态。");
            }
        }
        if (n==0) return;
        string hint;
        switch(n) {
            case 133: hint="百度要求按官方流程观看广告。本次验证到此停止。"; break;
            case 31066: case -9: case -3: hint="找不到文件或目录，请核对路径。"; break;
            case -7: hint="文件或目录名称有误，或未获访问权限。"; break;
            case -6: case 110: case 31045: case 20016: case 20017: hint="授权凭证无效、过期或范围不符，请重新授权。"; break;
            case 111: hint="另有异步任务正在执行，请稍后再试。"; break;
            case 20011: hint="可授权用户数已达上限。"; break;
            case 20012: hint="达到调用额度，请稍后再试。"; break;
            case 20013: hint="该应用未获得此接口的调用权限。"; break;
            case 20020: hint="该路径不在应用获准访问的目录内。"; break;
            case 31024: hint="没有访问权限，请检查目录授权。"; break;
            case 31301: case 31304: hint="文件不是音视频，或格式不支持播放。"; break;
            case 31326: hint="百度拒绝了播放请求，请核对官方接口要求和请求头。"; break;
            case 31338: hint="视频码率过高，百度暂不支持流畅播放。"; break;
            case 31339: hint="百度判定媒体文件不符合要求，请检查文件。"; break;
            case 31341: hint="百度仍在转码，已达到本轮重试上限。可稍后再试。"; break;
            case 31346: hint="百度转码失败，请确认原文件可正常播放。"; break;
            case 31347: hint="视频过长，百度暂不支持在线播放。"; break;
            default: hint="百度返回业务错误，未确认能播放。"; break;
        }
        throw new CheckError(stage+"返回 "+n+"。"+hint,n);
    }
    async Task<byte[]> Send(string url, HttpContent content=null, bool stream=false)
    {
        cancel.ThrowIfCancellationRequested();
        try {
            return await Request(url,content,stream);
        }
        catch(HttpRequestException) {
            if (content!=null || !url.StartsWith(FileApi+"?",StringComparison.Ordinal)) throw;
        }
        // Repeat a read once after a dropped connection, never an OAuth exchange.
        await delayAsync(TimeSpan.FromSeconds(1),cancel);
        return await Request(url,null,stream);
    }
    async Task<byte[]> Request(string url, HttpContent content, bool stream)
    {
        using (var req = new HttpRequestMessage(content==null ? HttpMethod.Get : HttpMethod.Post,url))
        {
            req.Content = content;
            req.Headers.TryAddWithoutValidation("User-Agent",stream?"xpanvideo;netdisk;client":"pan.baidu.com");
            using (var resp=await http.SendAsync(req,HttpCompletionOption.ResponseContentRead,cancel))
            {
                byte[] body=await resp.Content.ReadAsByteArrayAsync();
                if (!resp.IsSuccessStatusCode && Parse(Encoding.UTF8.GetString(body))==null)
                    throw new CheckError("百度接口返回 HTTP "+(int)resp.StatusCode+"，未获得有效数据。");
                return body;
            }
        }
    }
    static string Decode(byte[] bytes) { return Encoding.UTF8.GetString(bytes).TrimStart('\uFEFF'); }
    internal async Task<Json> Begin(string id)
    {
        Json d=Parse(Decode(await Send(OAuth+"device/code?response_type=device_code&client_id="+Enc(id)+"&scope=basic%2Cnetdisk")));
        Ensure(d,"申请设备码");
        if (Get(d,"device_code").Length<5 || !Regex.IsMatch(Get(d,"user_code"),@"\A[\w-]{4,24}\z"))
            throw new CheckError("百度没有返回有效设备码。");
        return d;
    }
    internal static bool IsQr(string s)
    {
        Uri u;
        return Uri.TryCreate(s,UriKind.Absolute,out u) && u.Scheme=="https" && u.Host=="openapi.baidu.com"
            && u.IsDefaultPort && u.UserInfo=="" && u.AbsolutePath.StartsWith("/device/qrcode/",StringComparison.Ordinal);
    }
    internal async Task<byte[]> Qr(Json device)
    {
        string url=Get(device,"qrcode_url");
        if (!IsQr(url)) return null;
        return await Send(url);
    }
    internal async Task<RememberedLogin> Exchange(string id,string secret,Json d,Action<int> seconds)
    {
        int delay=Math.Max(6,Int(d,"interval",5)+1);
        int expires=Math.Min(300,Int(d,"expires_in",Int(d,"expire_in",180)));
        var clock=Stopwatch.StartNew();
        while(clock.Elapsed.TotalSeconds+delay < expires)
        {
            seconds(expires-(int)clock.Elapsed.TotalSeconds);
            await delayAsync(TimeSpan.FromSeconds(delay),cancel);
            var form=new Dictionary<string,string>{
                {"grant_type","device_token"},{"code",Get(d,"device_code")},{"client_id",id},{"client_secret",secret}
            };
            // Keep client_secret out of query strings.
            Json obj=Parse(Decode(await Send(OAuth+"token",new FormUrlEncodedContent(form))));
            string error=Get(obj,"error");
            if(error=="authorization_pending") continue;
            if(error=="slow_down"){delay+=5; continue;}
            Ensure(obj,"设备授权");
            return Grant(id,secret,obj);
        }
        throw new CheckError("等待授权已超时。请重新获取二维码。");
    }
    static RememberedLogin Grant(string id,string secret,Json obj)
    {
        string token=Get(obj,"access_token");
        if(String.IsNullOrWhiteSpace(token)) throw new CheckError("未获得网盘访问凭证。");
        string scope=Get(obj,"scope");
        if(scope!="" && !Regex.IsMatch(scope,@"(^|[,\s+])netdisk($|[,\s+])"))
            throw new CheckError("本次授权不包含网盘权限。");
        int ttl=Int(obj,"expires_in",0);
        return new RememberedLogin {Client=id,Secret=secret,Access=token,
            Refresh=Get(obj,"refresh_token"),ExpiresUtc=ttl>0 ? DateTime.UtcNow.AddSeconds(ttl).Ticks : 0};
    }
    internal async Task<RememberedLogin> Renew(RememberedLogin state)
    {
        var form=new Dictionary<string,string>{{"client_id",state.Client},{"client_secret",state.Secret},
            {"refresh_token",state.Refresh}};
        var body=new StringContent(new JavaScriptSerializer().Serialize(form),Encoding.UTF8,"application/json");
        Json reply=Parse(Decode(await Send("https://pan.baidu.com/xpan/oauth/refreshtoken",body)));
        Ensure(reply,"更新授权");
        object value;
        if(reply.TryGetValue("data",out value) && value is Json) {
            reply=(Json)value;
            Ensure(reply,"更新授权");
        }
        var fresh=Grant(state.Client,state.Secret,reply);
        if(fresh.Refresh==state.Refresh) fresh.Refresh=null;
        return fresh;
    }
    internal async Task FileCheck(string token)
    {
        string raw=Decode(await Send(FileApi+"?method=videolist&access_token="+Enc(token)+"&parent_path="+Enc(Folder)+"&recursion=0&order=name&desc=0&page=1&num=100"));
        Json obj=Parse(raw);
        Ensure(obj,"读取剧集目录");
        if (!obj.ContainsKey("info") && !obj.ContainsKey("list"))
            throw new CheckError("网盘没有返回预期的视频列表，尚未请求播放。");
        if (!MediaChecks.HasEpisode(raw,Episode))
            throw new CheckError("未在指定目录中唯一匹配到所选视频。请检查文件名和新应用的目录授权，暂时不用搬动片库。");
    }
    // Only return raw signed links to the in-memory playback path. Reports use PlaylistSummary.
    internal async Task<string> GetPlaylistText(string token, Action<int,int> onWait)
    {
        string url=FileApi+"?method=streaming&access_token="+Enc(token)+"&path="+Enc(Episode)+"&type=M3U8_AUTO_1080";
        for(int round=0; ;round++){
            cancel.ThrowIfCancellationRequested();
            string raw=Decode(await Send(url,null,true));
            cancel.ThrowIfCancellationRequested();
            if(MediaChecks.Playlist(raw)!=null) return raw;
            Json reply=Parse(raw);
            if(ErrorNumber(reply)!=31341 || round>=TranscodeRetries){
                Ensure(reply,"请求 1080P 清单");
                throw new CheckError("没有收到有效的 HLS 播放清单。");
            }
            int seconds=10 << round;
            if(onWait!=null) onWait(round+1,seconds);
            await delayAsync(TimeSpan.FromSeconds(seconds),cancel);
        }
    }
    internal static string PlaylistSummary(string raw)
    {
        string summary=MediaChecks.Playlist(raw);
        if(summary==null) throw new CheckError("没有收到有效的 HLS 播放清单。");
        bool isMedia=false, ended=false;
        using(var reader=new StringReader(raw)){
            string line;
            while((line=reader.ReadLine())!=null){
                string tag=line.Trim();
                if(tag.StartsWith("#EXTINF:",StringComparison.Ordinal)) isMedia=true;
                if(tag=="#EXT-X-ENDLIST") ended=true;
            }
        }
        if(isMedia && !ended) summary+="。已生成部分分片，百度尚未完成整集转码";
        return summary;
    }
    internal async Task<string> StreamCheck(string token)
    {
        return PlaylistSummary(await GetPlaylistText(token,null));
    }
}

internal class PlayerCheck
{
    Window w;
    CancellationTokenSource cts;
    bool done;
    bool closing;
    string overview;
    LoginStore store;
    LoginSession session;
    bool persistent,storeProblem;
    PlaybackWindow player;
    T Get<T>(string name) where T:class {return (T)w.FindName(name);}
    Button Btn(string n){return Get<Button>(n);}
    TextBlock Txt(string n){return Get<TextBlock>(n);}
    PasswordBox Field(string n){return Get<PasswordBox>(n);}
    CheckBox Remember {get{return Get<CheckBox>("remember");}}
    void Visible(string n,bool show){Get<UIElement>(n).Visibility=show?Visibility.Visible:Visibility.Collapsed;}
    void StorageNote()
    {
        string message=storeProblem ? "本机记录无法读取或更新。可重开程序再试，当前更改未保存。" :
            session==null ? "只在当前 Windows 账户下加密保存。可随时清除本机授权。" :
            !persistent ? "本次仅在当前窗口中使用，退出后不保留。" :
            !session.HasAccess ? "应用信息已加密保存在此电脑。扫码时请核对授权范围。" :
            session.HasRefresh ? "已加密保存在此电脑，授权到期时会自动续期。" :
            "此电脑已记住授权。百度没有返回续期凭证，到期后只需扫码。";
        Txt("storage").Text=message;
        Txt("storage").Foreground=storeProblem?Brushes.DarkRed:Brushes.DarkSlateGray;
    }
    bool Save(RememberedLogin state)
    {
        if(!persistent)return true;
        if(storeProblem||closing)return false;
        try{store.Save(state);return true;}
        catch{storeProblem=true;StorageNote();return false;}
    }
    void Forget()
    {
        if(cts!=null)return;
        if((persistent||storeProblem)&&MessageBox.Show(w,"清除此电脑保存的应用信息和授权？下次使用要重新填写并扫码。百度账户里的授权不会被撤销。",
            "清除本机授权",MessageBoxButton.YesNo,MessageBoxImage.Question,MessageBoxResult.No)!=MessageBoxResult.Yes)return;
        if(persistent||storeProblem){
            try{if(store==null)store=new LoginStore();store.Forget();}
            catch{Status(0,"清除失败，请关闭其他试播窗口后重试。",true);return;}
        }
        session=null;persistent=false;storeProblem=false;
        Field("client").Clear();Field("secret").Clear();
        Remember.IsEnabled=true;Remember.IsChecked=true;
        Reset();
    }
    void Status(int progress,string message,bool failed=false)
    {
        Get<ProgressBar>("meter").Value=progress;
        for(int i=1;i<=4;i++) Txt("step"+i).Foreground= i<=progress ? Brushes.Teal : Brushes.SlateGray;
        Txt("status").Foreground=failed? Brushes.DarkRed:Brushes.DarkSlateGray;
        Txt("status").Text=message;
    }
    void ClearDevice()
    {
        Visible("device",false);
        Txt("code").Text="";
        Get<Image>("qr").Source=null;
        Visible("qrFallback",true);
    }
    void Reset()
    {
        if(cts!=null) cts.Cancel();
        overview=null;
        ClosePlayback();
        Visible("again",false);
        ClearDevice();
        Visible("pending",false);Visible("setup",true);done=false;
        Btn("start").IsEnabled=true;Btn("reset").IsEnabled=true;
        Btn("reset").Content="取消本次试播";
        Visible("entry",session==null);Visible("saved",session!=null);
        Visible("forget",session!=null||storeProblem);
        bool canPlay=session!=null&&session.CanPlay;
        if(session!=null){
            Txt("savedTitle").Text=canPlay ? "可以直接播放" : "应用信息已就绪";
            Txt("savedInfo").Text=canPlay ? "使用当前授权读取所选视频。到期时会尝试自动续期。" :
                "请用百度网盘扫码确认「莹莹卫视」的授权范围。无需再填 AppKey 和 SecretKey。";
        }
        Btn("start").Content=canPlay ? "直接播放所选视频" : "扫码授权并试播所选视频";
        Btn("forget").Content=(persistent||storeProblem)?"清除本机授权和应用信息":"清除本次会话";
        StorageNote();
        Status(0,"播放时默认静音。只读取目标剧集，不修改网盘文件。");
        if(session==null) Field("client").Focus();else Btn("start").Focus();
    }
    static void Open(string url)
    {
        try { Process.Start(new ProcessStartInfo(url) {UseShellExecute=true}); }
        catch { MessageBox.Show("未能打开默认浏览器。请直接访问 "+url); }
    }
    internal PlayerCheck(bool test)
    {
        using (var x=typeof(PlayerCheck).Assembly.GetManifestResourceStream("PlayerCheck.xaml"))
            w=(Window)XamlReader.Load(x);
        if(!test){
            try{
                store=new LoginStore();
                var saved=store.Load();
                if(saved!=null){persistent=true;session=new LoginSession(saved,Save);}
            }catch{
                storeProblem=true;Remember.IsChecked=false;Remember.IsEnabled=false;
            }
        }
        Btn("forget").Click+=delegate {Forget();};
        Btn("console").Click+=delegate { Open("https://pan.baidu.com/union/console/applist"); };
        Btn("verify").Click+=delegate { Open(Probe.Verify); };
        Btn("start").Click+=async delegate { await Run(); };
        Btn("again").Click+=async delegate { if(session!=null) await Run(); };
        Btn("sample").Click+=delegate {
            try{
                if(player!=null){player.Activate();return;}
                var sample=new PlaybackWindow(null,DemoFolder(),null,(ok,msg)=>{
                    Status(0,"本机测试片 · "+msg,!ok);
                });
                player=sample;
                sample.Closed+=delegate {if(player==sample)player=null;};
                sample.Show();
            } catch {Status(0,"找不到本地测试片。请保留 sample 文件夹。",true);}
        };
        Btn("reset").Click+=delegate {
            if(done) Reset();
            else if(cts!=null){Btn("reset").IsEnabled=false; cts.Cancel();}
        };
        w.Closed+=delegate {closing=true;session=null;ClosePlayback();if(cts!=null)cts.Cancel(); Field("secret").Clear(); Field("client").Clear(); };
        Reset();
    }
    void ClosePlayback()
    {
        var previous=player;player=null;
        if(previous!=null)previous.Close();
    }
    static string DemoFolder(){return Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"sample");}
    void Report(int n,string title,string message)
    {
        if(closing)return;
        string status=n==4?"仅验证电脑端播放，电视端 仍需单独实测。":
            n==3?"已取得在线播放清单，仍需确认解码出画。":"未取得有效播放清单。未修改片库。";
        try{
            string report=DateTime.Now.ToString("yyyy-MM-dd HH:mm:ss")+"  莹莹卫视 · 电脑端试播\r\n"+
                "通过步骤 "+n+"/4（授权、文件、播放列表、实际出画）\r\n"+title+"\r\n"+(overview??"")+"\r\n"+message+"\r\n"+status+"\r\n";
            File.WriteAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"最近一次试播.txt"),report,new UTF8Encoding(true));
        }catch{ status+=" 本地报告未写入。"; }
        Status(n,status,n<3);
    }
    void Finish(int n,string message)
    {
        if(closing)return;
        ClearDevice();done=true;
        string headline=n==4?"电脑端已连续出画":n==3?"已取得播放列表":"验证停在第 "+(n+1)+" 步";
        Txt("waitTitle").Text=headline;
        Txt("hint").Text=message;
        Visible("again",session!=null);
        Btn("again").Content=session!=null&&!session.CanPlay ? "重新扫码 · 不用重填应用信息" :
            player==null?"使用当前授权重试":"刷新清单并重新播放";
        Btn("reset").Content="返回首页";
        StorageNote();
        Btn("reset").IsEnabled=true;
        Report(n,headline,message);
    }
    void WaitForTranscode(int i,int seconds)
    {
        if(closing)return;
        Txt("waitTitle").Text="百度正在转码";
        Txt("hint").Text=seconds+" 秒后重试（"+i+"/"+Probe.TranscodeRetries+"），无需重新扫码。";
    }
    async Task<string> Reload(CancellationToken ct)
    {
        var login=session;
        using(var p=new Probe(ct)){return await login.Read(p,t=>p.GetPlaylistText(t,null),ct);}
    }
    async Task Run()
    {
        if(cts!=null)return;
        string id=session==null?Field("client").Password.Trim():session.Client;
        string secret=session==null?Field("secret").Password.Trim():session.Secret;
        if(session==null&&(!Regex.IsMatch(id,@"^[a-zA-Z0-9_-]{12,128}$")||Regex.IsMatch(id,@"^\d+$")||
           !Regex.IsMatch(secret,@"^[a-zA-Z0-9_-]{12,128}$")||id==secret)) {
            Status(0,"请粘贴不同的 AppKey 和 SecretKey。AppKey 不是数字 AppID。",true);return;
        }
        ClosePlayback();done=false;overview=null;Visible("again",false);
        Btn("reset").Content="取消本次试播";
        int stage=0;
        Btn("start").IsEnabled=false;
        Visible("setup",false);Visible("pending",true);
        Btn("reset").IsEnabled=true;
        Txt("waitTitle").Text="连接百度开放平台";
        bool scan=session==null||!session.CanPlay;
        Txt("hint").Text=scan?"正在申请一次性设备码…":"正在使用已保存的授权…";
        Status(0,scan?"请在百度官方页面确认应用名称与授权范围。":"授权到期时会自动续期。");
        cts=new CancellationTokenSource();
        var ct=cts.Token;
        try {
            using(var api=new Probe(ct)){
                if(scan){
                var d=await api.Begin(id);
                ct.ThrowIfCancellationRequested();
                if(session==null){
                    persistent=Remember.IsChecked==true;
                    var keys=new RememberedLogin {Client=id,Secret=secret};
                    session=new LoginSession(keys,Save);
                    Save(keys);
                }
                StorageNote();
                Field("client").Clear();Field("secret").Clear();
                Txt("code").Text=Probe.Get(d,"user_code");
                Txt("waitTitle").Text="等待你在百度确认授权";
                Txt("hint").Text="请勿把验证码或二维码分享给其他人。";
                Visible("device",true);
                try {
                    byte[] image=await api.Qr(d);
                    if(image!=null){
                        var qr=new BitmapImage();
                        using(var ms=new MemoryStream(image)){
                            qr.BeginInit();qr.CacheOption=BitmapCacheOption.OnLoad;
                            qr.DecodePixelWidth=320;qr.StreamSource=ms;qr.EndInit();qr.Freeze();
                        }
                        Get<Image>("qr").Source=qr;Visible("qrFallback",false);
                    }
                }catch(Exception){ct.ThrowIfCancellationRequested();}
                var received=await api.Exchange(id,secret,d,sec=>Txt("hint").Text="等待还剩约 "+sec+" 秒。确认后自动静音试播。");
                ct.ThrowIfCancellationRequested();
                session.Accept(received);
                StorageNote();
                d=null;
                }
                secret=null;id=null;
                ct.ThrowIfCancellationRequested();
                stage=1;ClearDevice();Status(1,"正在确认授权与文件名。");
                Txt("waitTitle").Text=session.Expired?"正在自动续期":"核对所选视频";Txt("hint").Text=Probe.Folder;
                await session.Read(api,async t=>{await api.FileCheck(t);return "";},ct);
                ct.ThrowIfCancellationRequested();
                stage=2;Status(2,"已匹配所选视频，正在请求播放列表。");
                StorageNote();
                Txt("waitTitle").Text="正在检查 1080P 播放权限";
                string raw=await session.Read(api,t=>api.GetPlaylistText(t,WaitForTranscode),ct);
                ct.ThrowIfCancellationRequested();
                stage=3;
                overview=Probe.PlaylistSummary(raw);
                Finish(3,overview+"。正在准备播放器…");
                PlaybackWindow next=null;
                next=new PlaybackWindow(raw,null,Reload,(ok,msg)=>{
                    if(!closing&&next==player)Finish(ok?4:3,msg);
                });
                player=next;
                next.Closed+=delegate {if(player==next)player=null;};
                next.Show();
            }
        } catch (OperationCanceledException) {
            if(ct.IsCancellationRequested){if(!closing)Reset();}else Finish(stage,"百度接口响应超时。可稍后重试。");
        } catch (CheckError e){Finish(stage,e.Message);}
        catch(HttpRequestException){Finish(stage,"与百度的网络连接中断，不能据此判断应用权限。请稍后重试。");}
        catch(Exception){Finish(stage,stage==3?"播放窗口没有正常启动。请保留完整的 程序目录。":"请求未完成。请检查电脑网络与百度接口的连接。");}
        finally {id=null;secret=null;cts.Dispose();cts=null;}
    }

    [STAThread]
    public static int Main(string[] args)
    {
        ServicePointManager.SecurityProtocol=SecurityProtocolType.Tls12;
        try {
            var app=new Application();
            if(args.Length==1 && args[0]=="--playback-test"){
                int rc=2;
                var timeout=new System.Windows.Threading.DispatcherTimer { Interval=TimeSpan.FromSeconds(32) };
                var preview=new PlaybackWindow(null,DemoFolder(),null,(ok,msg)=>{
                    string note="本地测试片（非网盘视频） "+msg;
                    File.WriteAllText(Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"离线出画验证.txt"),note,new UTF8Encoding(true));
                    rc=ok&&msg.Contains("640 × 360")?0:3;
                    app.Dispatcher.BeginInvoke(new Action(()=>app.Shutdown(rc)));
                });
                preview.ShowActivated=false;preview.ShowInTaskbar=false;
                timeout.Tick+=delegate{timeout.Stop();app.Shutdown(2);};
                timeout.Start();
                return app.Run(preview);
            }
            bool test=args.Length>0 && args[0]=="--check";
            var view=new PlayerCheck(test);
            if (test){
                LoginStore.Test();
                MediaChecks.Test();
                LocalMedia.Test();
                Task.Run((Func<Task>)ProbeTest.Run).GetAwaiter().GetResult();
                var win=view.w;
                if(args.Length==3 && args[2]=="saved"){
                    view.persistent=true;
                    view.session=new LoginSession(new RememberedLogin{Client="fake",Secret="fake",Access="fake",Refresh="fake"},view.Save);
                    view.Reset();
                    if(view.Btn("start").Content.ToString()!="直接播放所选视频" || view.Get<UIElement>("entry").Visibility==Visibility.Visible)
                        throw new Exception("Invalid signed-in screen");
                }
                if(args.Length>=2){
                    var body=(FrameworkElement)win.Content;
                    win.Content=null;
                    var page=new Border{Child=body,Background=win.Background,Resources=win.Resources};
                    TextElement.SetFontFamily(page,win.FontFamily);
                    TextElement.SetFontSize(page,win.FontSize);
                    TextElement.SetForeground(page,win.Foreground);
                    page.Measure(new Size(550,646));page.Arrange(new Rect(0,0,550,646));page.UpdateLayout();
                    var bit=new RenderTargetBitmap(550,646,96,96,PixelFormats.Pbgra32);
                    bit.Render(page);
                    var png=new PngBitmapEncoder();png.Frames.Add(BitmapFrame.Create(bit));
                    using (var output=new FileStream(args[1], FileMode.CreateNew))png.Save(output);
                }
                return 0;
            }
            return app.Run(view.w);
        }catch(Exception e){
            if(args.Length>0) Console.Error.WriteLine(e);
            else MessageBox.Show("播放验证窗口启动失败。请检查 .NET Framework 4.8 环境。");
            return 1;
        }
    }
}
