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
internal sealed partial class Probe : IDisposable
{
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
    internal async Task<string> GetPlaylistText(string token, string episodePath, Action<int,int> onWait,int quality=1080)
    {
        string url=FileApi+"?method=streaming&access_token="+Enc(token)+"&path="+Enc(SafeMedia(episodePath))+"&type=M3U8_AUTO_"+(quality==720?"720":"1080");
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
}
