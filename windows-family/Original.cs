using System;
using System.Collections.Generic;
using System.Diagnostics;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using Json=System.Collections.Generic.Dictionary<string,object>;

internal sealed partial class Probe {
    // Resolve only a selected video that still matches the directory listing.
    internal async Task<Uri> OriginalLink(LoginSession auth,string path,long id,long length){
        SafeMedia(path);
        if(id<=0||length<=0)throw new InvalidDataException();
        Uri origin=null;
        await auth.Read(this,async token=>{
            string url="https://pan.baidu.com/rest/2.0/xpan/multimedia?method=filemetas&fsids=%5B"+
                id.ToString(CultureInfo.InvariantCulture)+"%5D&dlink=1&extra=1&access_token="+Enc(token);
            Json reply=Parse(Decode(await Send(url).ConfigureAwait(false)));
            Ensure(reply,"读取网盘原文件");
            object raw;
            object[] rows=reply.TryGetValue("list",out raw)?raw as object[]:null;
            Json row=rows!=null&&rows.Length==1?rows[0] as Json:null;
            string dir=Get(row,"isdir"),link=Get(row,"dlink");
            if(Get(row,"path")!=path||Get(row,"fs_id")!=id.ToString(CultureInfo.InvariantCulture)||
               Get(row,"size")!=length.ToString(CultureInfo.InvariantCulture)||
               (dir!="0"&&dir!="False"&&dir!="")||String.IsNullOrEmpty(token)||
               link.Length>16384||!link.StartsWith("https://d.pcs.baidu.com/",StringComparison.OrdinalIgnoreCase)||
               Regex.IsMatch(link,@"[\s\\#\p{Cc}]")||!Uri.TryCreate(link,UriKind.Absolute,out origin)||
               origin.Host!="d.pcs.baidu.com"||origin.UserInfo!=""||!origin.IsDefaultPort)
                throw new CheckError("文件资料已变化，请刷新片库后重试。");
            origin=new Uri(link+(link.Contains("?")?"&":"?")+"access_token="+Enc(token));
            return "";
        },cancel).ConfigureAwait(false);
        return origin;
    }
}

// A seekable libVLC callback source. Only verified bytes cross the native boundary.
// No temporary video, proxy server, credentials in logs or URL passed to libVLC.
internal sealed class Original : IDisposable {
    const int Prefix=256*1024,Block=2*1024*1024,Window=3,MaxParts=6;
    readonly object gate=new object(), reader=new object();
    readonly HttpClient client;
    readonly List<Part> cache=new List<Part>();
    CancellationTokenSource reads=new CancellationTokenSource();
    Uri origin,route;
    long routeAt,position;
    string etag;
    bool closed,afterSeek;
    internal long Length {get;private set;}
    sealed class Part {
        internal long Start,End;
        internal Task<byte[]> Work;
        internal bool Includes(long offset){return offset>=Start&&offset<=End;}
    }
    Original(Uri entry,long length,HttpMessageHandler transport){
        origin=entry;Length=length;
        client=new HttpClient(transport??new HttpClientHandler{
            AllowAutoRedirect=false,UseDefaultCredentials=false,UseCookies=false,
            AutomaticDecompression=DecompressionMethods.None
        }){
            MaxResponseContentBufferSize=Block,Timeout=TimeSpan.FromSeconds(24)
        };
    }
    internal static Task<Original> Open(LoginSession login,Entry e,CancellationToken ct){
        return OpenCore(login,e,ct,null);
    }
    static async Task<Original> OpenCore(LoginSession login,Entry e,CancellationToken ct,Func<HttpMessageHandler> fixture){
        ct.ThrowIfCancellationRequested();
        if(login==null||e==null||e.Folder)throw new CheckError("请先选择要播放的视频。");
        string path=Probe.SafeMedia(e.Path);
        Original source=null;
        try{
            long id=e.FileId,length=e.FileSize;
            Uri link;
            using(var api=new Probe(ct,fixture==null?null:fixture())){
                if(id<=0||length<=0){
                    var rows=await api.Browse(login,path.Substring(0,path.LastIndexOf('/'))).ConfigureAwait(false);
                    var current=rows.SingleOrDefault(item=>!item.Folder&&item.Path==path);
                    if(current==null)throw new CheckError("未找到当前视频，请刷新片库。");
                    id=current.FileId;length=current.FileSize;
                }
                link=await api.OriginalLink(login,path,id,length).ConfigureAwait(false);
            }
            ct.ThrowIfCancellationRequested();
            source=new Original(link,length,fixture==null?null:fixture());
            // Validate byte serving before opening a player, without consuming
            // the prefix. The caller's short-lived setup token stops here.
            int count=(int)Math.Min(Prefix,length);
            var first=await source.Fetch(0,count,ct).ConfigureAwait(false);
            ct.ThrowIfCancellationRequested();
            source.cache.Add(new Part{Start=0,End=count-1,Work=Task.FromResult(first)});
            return source;
        }catch(CheckError){if(source!=null)source.Dispose();throw;}
        catch(Exception){
            if(source!=null)source.Dispose();
            ct.ThrowIfCancellationRequested();
            throw new CheckError("网盘原文件暂时不可用，请尝试其他画质。");
        }
    }

    // Reads are serialized, but neither a seek nor disposal ever waits on
    // this lock. All blocking I/O runs on the pool, never the UI dispatcher.
    internal int Read(byte[] buffer,int count){
        if(buffer==null||count<0||count>buffer.Length)return -1;
        lock(reader){
            try{
                Part part;
                CancellationToken token;
                long offset;
                lock(gate){
                    if(closed)return -1;
                    if(position==Length||count==0)return 0;
                    token=reads.Token;
                    offset=position;
                    part=GetPart(offset,token,afterSeek?Prefix:Block);
                    afterSeek=false;
                    // The demuxer often seeks to a tail index after the header.
                    if(part.End-part.Start+1>Prefix||offset>part.End-count){
                        long next=part.End+1;
                        for(int n=1;n<Window&&next<Length;n++)next=GetPart(next,token).End+1;
                    }
                }
                part.Work.Wait(token);
                var bytes=part.Work.GetAwaiter().GetResult();
                lock(gate){
                    if(closed||token!=reads.Token||position!=offset||bytes==null)return -1;
                    int index=(int)(offset-part.Start);
                    int copied=Math.Min(count,bytes.Length-index);
                    Buffer.BlockCopy(bytes,index,buffer,0,copied);
                    position+=copied;
                    return copied;
                }
            }catch(Exception){return -1;}
        }
    }
    // Caller holds gate. Cache only the requested prefix and up to 12 MiB of
    // bounded blocks. A failed prefetch is retried once it becomes foreground.
    Part GetPart(long start,CancellationToken token,int maximum=Block){
        int count=(int)Math.Min(maximum,Length-start);
        for(int i=cache.Count-1;i>=0;i--){
            var hit=cache[i];
            if(hit.Work.IsCompleted&&hit.Work.Status==TaskStatus.RanToCompletion&&hit.Work.Result==null){
                cache.RemoveAt(i);continue;
            }
            if(hit.Includes(start)){
                cache.RemoveAt(i);cache.Add(hit);return hit;
            }
            if(hit.Start>start&&hit.Start-start<count)count=(int)(hit.Start-start);
        }
        var part=new Part{Start=start,End=start+count-1};
        part.Work=Task.Run(async delegate{
            try{return await Fetch(start,count,token).ConfigureAwait(false);}
            catch(Exception){return null;}
        });
        if(cache.Count>=MaxParts)cache.RemoveAt(0);
        cache.Add(part);
        return part;
    }
    internal bool Seek(long offset){
        CancellationTokenSource previous;
        lock(gate){
            if(closed||offset<0||offset>Length)return false;
            if(position==offset)return true;
            position=offset;afterSeek=true;
            previous=reads;reads=new CancellationTokenSource();
            cache.RemoveAll(p=>!p.Work.IsCompleted);
        }
        Cancel(previous);
        return true;
    }
    static void Cancel(CancellationTokenSource source){
        try{source.Cancel();}catch(AggregateException){}
        finally{source.Dispose();}
    }
    public void Dispose(){
        CancellationTokenSource previous;
        lock(gate){
            if(closed)return;
            closed=true;previous=reads;
            cache.Clear();origin=null;route=null;etag=null;
        }
        Cancel(previous);
        client.Dispose();
    }

    static readonly Regex HostName=new Regex(@"\A[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+\z",RegexOptions.CultureInvariant);
    static readonly Regex Grant=new Regex(@"(?i)(?:^|[?&;])(?:access_token|refresh_token|client_secret|app_secret|bduss|authorization)(?:=|$)");
    static bool Edge(Uri u){
        return u.Port==19001&&(u.Host=="antpcdn.com"||u.Host.EndsWith(".antpcdn.com",StringComparison.Ordinal));
    }
    static bool Public(IPAddress ip){
        if(ip==null||IPAddress.IsLoopback(ip))return false;
        var b=ip.GetAddressBytes();
        if(b.Length==16)return (b[0]&224)==32;
        return b.Length==4&&b[0]!=0&&b[0]!=10&&b[0]!=127&&b[0]<224&&
           !(b[0]==169&&b[1]==254)&&!(b[0]==172&&b[1]>=16&&b[1]<=31)&&!(b[0]==192&&b[1]==168)&&
           !(b[0]==100&&b[1]>=64&&b[1]<=127)&&!(b[0]==198&&(b[1]==18||b[1]==19));
    }
    static Uri Redirect(Uri entry,Uri from,string location,int hop){
        Uri to;
        if(hop>4||Edge(from)||String.IsNullOrWhiteSpace(location)||location.Length>16384||
           Regex.IsMatch(location,@"[\\#\p{Cc}]")||!Uri.TryCreate(from,location,out to)||
           !String.IsNullOrEmpty(to.UserInfo)||!String.IsNullOrEmpty(to.Fragment)||
           !HostName.IsMatch(to.Host)||to.Scheme!="https")throw new InvalidDataException();
        if(Edge(to)){
            if(hop!=1||from!=entry||!location.StartsWith("https://",StringComparison.OrdinalIgnoreCase)||
               location.Any(Char.IsWhiteSpace))throw new InvalidDataException();
        }else{
            string h=to.Host;
            if(!to.IsDefaultPort||!(h=="baidupcs.com"||h.EndsWith(".baidupcs.com",StringComparison.Ordinal)||
               h.EndsWith(".baidu.com",StringComparison.Ordinal)||h.EndsWith(".baidubce.com",StringComparison.Ordinal)||
               h.EndsWith(".bcebos.com",StringComparison.Ordinal)))throw new InvalidDataException();
        }
        // Accept only the provider's new Location. Never copy the origin's
        // query onto a CDN request or pass a grant echoed in a redirect.
        string decoded=Uri.UnescapeDataString(to.PathAndQuery);
        if(Grant.IsMatch(decoded)||Grant.IsMatch(to.PathAndQuery))throw new InvalidDataException();
        foreach(string field in entry.Query.TrimStart('?').Split('&',';')){
            int p=field.IndexOf('=');
            if(p<=0||p+1>=field.Length||!Grant.IsMatch(Uri.UnescapeDataString(field.Substring(0,p))))continue;
            string encoded=field.Substring(p+1);
            if(to.PathAndQuery.Contains(encoded)||decoded.Contains(Uri.UnescapeDataString(encoded)))throw new InvalidDataException();
        }
        return to;
    }
    async Task<byte[]> Fetch(long first,int count,CancellationToken ct){
        Uri entry,prior;
        lock(gate){
            if(closed)throw new ObjectDisposedException("Original");
            entry=origin;
            prior=Stopwatch.GetTimestamp()-routeAt<Stopwatch.Frequency*60L?route:null;
        }
        for(int attempt=0;;attempt++){
            ct.ThrowIfCancellationRequested();
            try{
                using(var timeout=CancellationTokenSource.CreateLinkedTokenSource(ct)){
                    timeout.CancelAfter(28000);
                    return await RequestBlock(entry,prior,first,count,timeout.Token).ConfigureAwait(false);
                }
            }catch(Exception error){
                ct.ThrowIfCancellationRequested();
                bool transient=error is HttpRequestException||error is TaskCanceledException||error is EndOfStreamException;
                if(attempt>0||(!transient&&prior==null))throw;
                if(prior!=null){lock(gate)if(route==prior)route=null;}
                prior=null;
            }
            await Task.Delay(250,ct).ConfigureAwait(false);
        }
    }
    async Task<byte[]> RequestBlock(Uri entry,Uri prior,long first,int count,CancellationToken ct){
        Uri url=prior??entry;
        long last=first+count-1;
        for(int hop=1;;hop++){
            ct.ThrowIfCancellationRequested();
            if(Edge(url)){
                var lookup=Dns.GetHostAddressesAsync(url.Host);
                if(await Task.WhenAny(lookup,Task.Delay(5000,ct)).ConfigureAwait(false)!=lookup)
                    throw new InvalidDataException();
                var addresses=await lookup.ConfigureAwait(false);
                if(addresses.Length==0||!addresses.All(Public))throw new InvalidDataException();
            }
            using(var request=new HttpRequestMessage(HttpMethod.Get,url)){
                request.Headers.TryAddWithoutValidation("User-Agent","pan.baidu.com");
                request.Headers.TryAddWithoutValidation("Accept-Encoding","identity");
                request.Headers.Range=new RangeHeaderValue(first,last);
                using(var response=await client.SendAsync(request,HttpCompletionOption.ResponseContentRead,ct).ConfigureAwait(false)){
                    int status=(int)response.StatusCode;
                    if(status==301||status==302||status==303||status==307||status==308){
                        if(prior!=null||response.Headers.Location==null)throw new InvalidDataException();
                        url=Redirect(entry,url,response.Headers.Location.OriginalString,hop);
                        continue;
                    }
                    if(status==408||status==500||status==502||status==503||status==504)throw new HttpRequestException();
                    if(status!=206||response.Content==null)throw new InvalidDataException();
                    var h=response.Content.Headers;
                    var span=h.ContentRange;
                    if(span==null||span.Unit!="bytes"||span.From!=first||span.To!=last||span.Length!=Length||
                       (h.ContentLength.HasValue&&h.ContentLength.Value!=count)||
                       h.ContentEncoding.Any(s=>!s.Equals("identity",StringComparison.OrdinalIgnoreCase))||
                       (h.ContentType!=null&&Regex.IsMatch(h.ContentType.MediaType,@"(?i)\A(?:text/|multipart/|application/(?:json|xml))")))
                        throw new InvalidDataException();
                    var bytes=await response.Content.ReadAsByteArrayAsync().ConfigureAwait(false);
                    if(bytes.Length!=count)throw new EndOfStreamException();
                    lock(gate){
                        ct.ThrowIfCancellationRequested();
                        if(closed)throw new ObjectDisposedException("Original");
                        var tag=response.Headers.ETag;
                        if(tag!=null&&!tag.IsWeak&&tag.Tag!="*"){
                            if(tag.Tag.Length>1024||(etag!=null&&etag!=tag.Tag))throw new InvalidDataException();
                            etag=tag.Tag;
                        }
                        if(prior==null&&url.Host!=entry.Host){
                            route=url;routeAt=Stopwatch.GetTimestamp();
                        }
                    }
                    return bytes;
                }
            }
        }
    }

    // In-memory transport exercises the same authorization and range code,
    // including a position past the signed 32-bit boundary, without network I/O.
    sealed class Fixture:HttpMessageHandler {
        internal const long Total=4294967821L,Number=9100000000000001L;
        internal const string FileName="/莹莹卫视/测试 S01E01.mkv";
        internal bool BadRange,BadPath,Wait;
        internal readonly TaskCompletionSource<bool> Waiting=new TaskCompletionSource<bool>();
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request,CancellationToken ct){
            Uri uri=request.RequestUri;
            if(uri.Host=="pan.baidu.com"&&uri.Query.Contains("method=filemetas")){
                Json item=new Json{{"path",BadPath?FileName+".tmp":FileName},{"size",Total},{"fs_id",Number},{"isdir",0},
                    {"dlink","https://d.pcs.baidu.com/file?unit=fixture"}};
                var body=new System.Web.Script.Serialization.JavaScriptSerializer().Serialize(new Json{{"list",new[]{item}}});
                return new HttpResponseMessage(HttpStatusCode.OK){Content=new StringContent(body)};
            }
            if(uri.Host=="d.pcs.baidu.com"&&uri.Query.Contains("access_token="+"unit_test_access")){
                return new HttpResponseMessage(HttpStatusCode.Found){Headers={Location=new Uri("https://sample.baidupcs.com/file")}};
            }
            if(uri.Host!="sample.baidupcs.com"||uri.Query!=""||request.Headers.Range==null)throw new InvalidDataException();
            var range=request.Headers.Range.Ranges.Single();
            long first=range.From.Value,last=range.To.Value;
            if(Wait&&first>0){Waiting.TrySetResult(true);await Task.Delay(Timeout.Infinite,ct).ConfigureAwait(false);}
            byte[] bytes=new byte[(int)(last-first+1)];
            for(int i=0;i<bytes.Length;i++)bytes[i]=(byte)((first+i)%251);
            var payload=new ByteArrayContent(bytes);
            payload.Headers.ContentRange=new ContentRangeHeaderValue(first,last,Total+(BadRange?1:0));
            return new HttpResponseMessage(HttpStatusCode.PartialContent){Content=payload};
        }
    }
    internal static void Test(){
        Task.Run((Func<Task>)CheckSource).GetAwaiter().GetResult();
    }
    static async Task CheckSource(){
        var entries=new List<Entry>();
        var listing=new Json{{"list",new[]{new Json{{"fs_id",Fixture.Number},{"size",Fixture.Total},
            {"path",Fixture.FileName},{"isdir",0}}}}};
        Probe.ParsePage(Probe.Root,new System.Web.Script.Serialization.JavaScriptSerializer().Serialize(listing),entries,new HashSet<string>());
        var entry=entries.Single();
        if(entry.FileId!=Fixture.Number||entry.FileSize!=Fixture.Total)throw new Exception("file identity");
        var login=new LoginSession(new RememberedLogin{Access="unit_test_access"},s=>false);
        var buffer=new byte[10];
        using(var source=await OpenCore(login,entry,CancellationToken.None,()=>new Fixture())){
            if(source.Length!=Fixture.Total||source.Read(buffer,buffer.Length)!=10||buffer[9]!=9||
                source.Seek(-1)||source.Seek(Fixture.Total+1)||!source.Seek(Fixture.Total-3)||
                source.Read(buffer,10)!=3||buffer[2]!=(byte)((Fixture.Total-1)%251)||
                source.Read(buffer,10)!=0||!source.Seek(3)||source.Read(buffer,10)!=10||buffer[0]!=3)
                throw new Exception("original byte range");
            if(!source.Seek(Prefix-4)||source.Read(buffer,10)!=4||buffer[3]!=(Prefix-1)%251||
               source.Read(buffer,10)!=10||buffer[0]!=Prefix%251||
               !source.Seek(Prefix+Block-2)||source.Read(buffer,10)!=2||buffer[1]!=(Prefix+Block-1)%251||
               source.Read(buffer,10)!=10||buffer[9]!=(Prefix+Block+9)%251)
                throw new Exception("original block boundary");
            foreach(int pos in new[]{5,Prefix+38,Prefix*2,Prefix-64,Prefix+Block+200}){
                if(!source.Seek(pos)||source.Read(buffer,10)!=10||buffer[8]!=(pos+8)%251)
                    throw new Exception("original repeated seek");
            }
        }
        for(int i=0;i<2;i++){
            try{using(await OpenCore(login,entry,CancellationToken.None,()=>new Fixture{BadPath=i==0,BadRange=i==1})){}}
            catch(CheckError){continue;}
            throw new Exception("invalid metadata or content range");
        }
        Uri origin=new Uri("https://d.pcs.baidu.com/example?access_token="+Uri.EscapeDataString("unit_test_access"));
        foreach(var link in new[]{"http://host.baidupcs.com/a","https://host.baidu.com.invalid/a",
                "https://example@host.baidu.com/a","https://a.antpcdn.com:19001/?x=unit_test_access",
                "https://x.baidu.com/?%61ccess_token=abc","https://127.0.0.1/a"}){
            try{Redirect(origin,origin,link,1);}catch(InvalidDataException){continue;}
            throw new Exception("unsafe original redirect");
        }
        var fixture=new Fixture{Wait=true};int calls=0;
        using(var active=await OpenCore(login,entry,CancellationToken.None,()=>++calls==1?new Fixture():fixture)){
            active.Seek(Fixture.Total-20);
            var read=Task.Run(()=>active.Read(buffer,buffer.Length));
            if(await Task.WhenAny(fixture.Waiting.Task,Task.Delay(3000))!=fixture.Waiting.Task)
                throw new Exception("read not started");
            active.Dispose();
            if(await Task.WhenAny(read,Task.Delay(3000))!=read||await read!=-1||active.Seek(0))
                throw new Exception("original cancellation");
        }
    }
}
