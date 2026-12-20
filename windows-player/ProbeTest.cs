using System;
using System.Collections.Generic;
using System.Text;
using System.Net;
using System.Net.Http;
using System.Threading;
using System.Threading.Tasks;

internal static class ProbeTest
{
    internal sealed class Offline : HttpMessageHandler
    {
        public int test;
        public int calls;
        public readonly Queue<string> streamReplies = new Queue<string>();
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            calls++;
            string q=request.RequestUri.Query, h=request.RequestUri.Host, path=request.RequestUri.AbsolutePath;
            if(request.RequestUri.Scheme!="https") throw new Exception("Unencrypted request");
            string output;
            if(h=="openapi.baidu.com" && path=="/oauth/2.0/device/code" && q.Contains("response_type=device_code"))
                output=@"{""device_code"":""offline"", ""user_code"":""localtest"", ""interval"":5, ""expires_in"":60}";
            else if(h=="openapi.baidu.com" && path=="/oauth/2.0/token"){
                string data=await request.Content.ReadAsStringAsync();
                if(request.Method!=HttpMethod.Post || !String.IsNullOrEmpty(q) || !data.Contains("code=offline") ||
                    !data.Contains("grant_type=device_token") || !data.Contains("client_secret=fixture"))
                    throw new Exception("Unexpected OAuth request");
                output=@"{""access_token"":""simulated"",""scope"":""basic netdisk"",""expires_in"":3600,""refresh_token"":""simulated-one""}";
            }
            else if(h=="pan.baidu.com" && path=="/rest/2.0/xpan/file" && q.Contains("access_token=simulated")){
                if(test==5){test=0;throw new HttpRequestException("Offline disconnect test");}
                if(q.Contains("method=videolist") && Uri.UnescapeDataString(q).Contains("parent_path="+Probe.Folder+"&recursion=0"))
                    output= test==1 ? @"{""errno"":0, ""info"":[]}" : @"{""errno"":0, ""info"":[{""path"":"""+Probe.Episode+@""",""isdir"":0}]}";
                else if(q.Contains("method=streaming") && Uri.UnescapeDataString(q).Contains("path="+Probe.Episode+"&type=M3U8_AUTO_1080")){
                    if(streamReplies.Count>0)output=streamReplies.Dequeue();
                    else if(test==2)output=@"{""errno"":133,""adToken"":""do_not_display""}";
                    else if(test==3)output=@"{""errno"":20013}";
                    else if(test==4)output="<html>not a stream</html>";
                    else output="#EXTM3U\n#EXTINF:6,\npart.ts?private=secret\n#EXT-X-ENDLIST\n";
                }else throw new Exception("Wrong file request");
            }else throw new Exception("Unexpected endpoint");
            return new HttpResponseMessage(HttpStatusCode.OK){Content=new StringContent(output,Encoding.UTF8)};
        }
    }
    static async Task MustFail(Func<Task> task,string expected)
    {
        try{await task();}
        catch(CheckError e){
            if(e.Message.Contains("do_not_display") || e.Message.Contains("simulated") || e.Message.Contains("fixture") ||
               e.Message.Contains("secret") || e.Message.Contains("https://"))throw new Exception("Unsafe error output");
            if(e.Message.Contains(expected))return;
            throw new Exception("Unexpected error message");
        }
        throw new Exception("Unexpected acceptance");
    }
    static async Task CheckTranscoding()
    {
        const string busy=@"{""errno"":31341,""errmsg"":""do_not_display"",""request_id"":""simulated""}";
        const string busyString=@"{""errno"":""31341""}";
        const string partial="#EXTM3U\n#EXTINF:6,\npart.ts?private=secret\n";
        const string complete=partial+"#EXT-X-ENDLIST\n";
        const string master="#EXTM3U\n#EXT-X-STREAM-INF:BANDWIDTH=1000,RESOLUTION=1920x1080\nmain.m3u8?private=secret\n";
        var mock=new Offline();
        var waits=new List<int>();
        Func<TimeSpan,CancellationToken,Task> delay=(span,ct)=>{
            ct.ThrowIfCancellationRequested();
            waits.Add((int)span.TotalSeconds);
            return Task.FromResult(false);
        };
        int notices=0;
        Action<int,int> onWait=(round,seconds)=>{
            notices++;
            if(round!=notices || round!=waits.Count+1 || seconds!=(10 << (round-1)))
                throw new Exception("Bad retry notification");
        };
        using(var api=new Probe(CancellationToken.None,mock,delay)){
            mock.streamReplies.Enqueue(busy);
            mock.streamReplies.Enqueue(busyString);
            mock.streamReplies.Enqueue(partial);
            string raw=await api.GetPlaylistText("simulated",onWait);
            if(raw!=partial || mock.calls!=3 || notices!=2 || String.Join(",",waits)!="10,20")
                throw new Exception("Transcoding retry failed");
            string summary=Probe.PlaylistSummary(raw);
            if(!summary.Contains("尚未完成") || summary.Contains("secret") ||
               Probe.PlaylistSummary(complete).Contains("尚未完成") ||
               Probe.PlaylistSummary(master).Contains("尚未完成") ||
               Probe.PlaylistSummary(master).Contains("secret"))
                throw new Exception("Bad media vs. master summary");
            notices=0; waits.Clear(); mock.calls=0;
            for(int i=0;i<4;i++)mock.streamReplies.Enqueue(busy);
            await MustFail(()=>api.GetPlaylistText("simulated",onWait),"31341");
            if(mock.calls!=4 || notices!=3 || String.Join(",",waits)!="10,20,40")
                throw new Exception("Unbounded transcode retry");
            notices=0; waits.Clear(); mock.calls=0;
            foreach(int code in new[]{133,20012,20013,20020,31045,31346}){
                mock.streamReplies.Enqueue("{\"errno\":"+code+",\"errmsg\":\"do_not_display\"}");
                await MustFail(()=>api.GetPlaylistText("simulated",onWait),code.ToString());
            }
            if(mock.calls!=6 || notices!=0 || waits.Count!=0)
                throw new Exception("Unexpected retry for a non-transcode code");
        }
        mock=new Offline();
        using(var cts=new CancellationTokenSource())
        using(var api=new Probe(cts.Token,mock,delay)){
            mock.streamReplies.Enqueue(busyString);
            bool cancelled=false;
            try {await api.GetPlaylistText("simulated",(round,seconds)=>cts.Cancel());}
            catch(OperationCanceledException){cancelled=true;}
            if(!cancelled || mock.calls!=1) throw new Exception("Cancellation did not stop retries");
        }
    }
    // No live requests or user storage. The stub enforces the single-use refresh protocol
    // separately from the form-encoded device grant and the read-only file endpoints.
    sealed class RefreshServer : HttpMessageHandler
    {
        internal int renewals;
        internal int requests;
        internal int remainingErrors;
        internal int errorCode;
        internal string access="simulated";
        internal string rotating="simulated-one";
        internal string reply=@"{""errno"":0,""data"":{""access_token"":""simulated-new"",""refresh_token"":""simulated-two"",""scope"":""basic,netdisk"",""expires_in"":3600}}";
        internal bool dropReply;
        internal bool rejected;
        internal Func<bool> canRotate;
        internal readonly TaskCompletionSource<bool> entered=new TaskCompletionSource<bool>();
        internal TaskCompletionSource<bool> release;
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage req,CancellationToken ct)
        {
            var uri=req.RequestUri;
            if(uri.Scheme!="https" || uri.Host!="pan.baidu.com" || !uri.IsDefaultPort)
                throw new Exception("Unexpected API host");
            string output;
            if(uri.AbsolutePath=="/xpan/oauth/refreshtoken"){
                Interlocked.Increment(ref renewals);
                var form=req.Content==null ? null : Probe.Parse(await req.Content.ReadAsStringAsync());
                if(req.Method!=HttpMethod.Post || uri.Query!="" || form==null || form.Count!=3 ||
                   req.Content.Headers.ContentType==null || req.Content.Headers.ContentType.MediaType!="application/json" ||
                   Probe.Get(form,"client_id")!="test" || Probe.Get(form,"client_secret")!="fixture" ||
                   String.IsNullOrEmpty(rotating) || Probe.Get(form,"refresh_token")!=rotating ||
                   (canRotate!=null && !canRotate())){
                    rejected=true;
                    throw new Exception("Unexpected renewal request");
                }
                rotating=null;
                entered.TrySetResult(true);
                if(release!=null)await release.Task;
                ct.ThrowIfCancellationRequested();
                if(dropReply)throw new HttpRequestException("do_not_display");
                output=reply;
                var json=Probe.Parse(reply);
                object nested;
                if(json!=null && json.TryGetValue("data",out nested))json=nested as Dictionary<string,object>;
                access=Probe.Get(json,"access_token");
                rotating=Probe.Get(json,"refresh_token");
            }else if(uri.AbsolutePath=="/rest/2.0/xpan/file" && req.Method==HttpMethod.Get &&
                     uri.Query.Contains("method=streaming") && uri.Query.Contains("&access_token="+access+"&")){
                requests++;
                if(remainingErrors>0){
                    remainingErrors--;
                    output="{\"errno\":"+errorCode+",\"errmsg\":\"do_not_display\"}";
                }else output="#EXTM3U\n#EXTINF:6,\nchunk.ts?private=secret\n#EXT-X-ENDLIST\n";
            }else throw new Exception("Unexpected session request");
            return new HttpResponseMessage(HttpStatusCode.OK){Content=new StringContent(output,Encoding.UTF8,"application/json")};
        }
    }
    static RememberedLogin Sample(bool expired)
    {
        return new RememberedLogin{Client="test",Secret="fixture",Access="simulated",Refresh="simulated-one",
            ExpiresUtc=DateTime.UtcNow.AddMinutes(expired?-5:60).Ticks};
    }
    static bool KeysOnly(RememberedLogin s)
    {
        return s!=null && s.Client=="test" && s.Secret=="fixture" && String.IsNullOrEmpty(s.Access) &&
               String.IsNullOrEmpty(s.Refresh) && s.ExpiresUtc==0;
    }
    static async Task CheckRotation()
    {
        var ct=CancellationToken.None;
        var saves=new List<RememberedLogin>();
        var mock=new RefreshServer{release=new TaskCompletionSource<bool>()};
        mock.canRotate=()=>saves.Count>0 && KeysOnly(saves[saves.Count-1]);
        var session=new LoginSession(Sample(true),s=>{saves.Add(s);return true;});
        using(var api=new Probe(ct,mock)){
            // Hold the first grant in flight while the next read enters the same session.
            var first=session.Read(api,api.StreamCheck,ct);
            if(await Task.WhenAny(mock.entered.Task,first,Task.Delay(3000))!=mock.entered.Task)
                throw new Exception("Expired access was not renewed first");
            var second=session.Read(api,api.StreamCheck,ct);
            bool waiting=!second.IsCompleted && mock.renewals==1 && mock.requests==0;
            mock.release.SetResult(true);
            await Task.WhenAll(first,second);
            if(!waiting || mock.rejected || mock.renewals!=1 || mock.requests!=2 || saves.Count!=2 ||
               !KeysOnly(saves[0]) || saves[1].Access!="simulated-new" || saves[1].Refresh!="simulated-two" ||
               saves[1].ExpiresUtc<=DateTime.UtcNow.Ticks || !session.CanPlay)
                throw new Exception("Concurrent reads reused an expired grant");
            // The next expiry must submit the rotated grant, and retry the failed read only once.
            mock.errorCode=20016;
            mock.remainingErrors=1;
            mock.reply=@"{""errno"":0,""access_token"":""simulated-next"",""refresh_token"":""simulated-three"",""expires_in"":3600}";
            await session.Read(api,api.StreamCheck,ct);
            if(mock.rejected || mock.renewals!=2 || mock.requests!=4 || saves.Count!=4 ||
               !KeysOnly(saves[2]) || saves[3].Access!="simulated-next" || saves[3].Refresh!="simulated-three")
                throw new Exception("Unexpected rotation on server expiry");
        }
    }
    static async Task CheckRejectedGrants()
    {
        var ct=CancellationToken.None;
        foreach(int code in new[]{20016,20017,-6,110,31045,20013,20012}){
            var mock=new RefreshServer{errorCode=code,remainingErrors=2};
            var saved=Sample(false);
            var session=new LoginSession(saved,s=>{saved=s;return true;});
            using(var api=new Probe(ct,mock)){
                await MustFail(()=>session.Read(api,api.StreamCheck,ct),code.ToString());
                int count=code==20016 ? 1 : 0;
                bool keep=code==20013 || code==20012;
                if(mock.rejected || mock.renewals!=count || mock.requests!=count+1 ||
                   session.CanPlay!=keep || KeysOnly(saved)==keep)
                    throw new Exception("Unexpected handling of rejected access");
            }
        }
        foreach(bool disconnect in new[]{true,false}){
            var mock=new RefreshServer{dropReply=disconnect,reply=@"{""errno"":20017,""errmsg"":""do_not_display""}"};
            var saved=Sample(true);
            var session=new LoginSession(saved,s=>{saved=s;return true;});
            mock.canRotate=()=>KeysOnly(saved);
            using(var api=new Probe(ct,mock)){
                await MustFail(()=>session.Read(api,api.StreamCheck,ct),"扫码");
                await MustFail(()=>session.Read(api,api.StreamCheck,ct),"扫码");
                if(mock.rejected || mock.renewals!=1 || mock.requests!=0 || session.CanPlay || !KeysOnly(saved))
                    throw new Exception("A failed renewal was reused");
            }
        }
        var conflict=new RefreshServer();
        using(var api=new Probe(ct,conflict)){
            var session=new LoginSession(Sample(true),s=>false);
            await MustFail(()=>session.Read(api,api.StreamCheck,ct),"更新");
            if(conflict.renewals!=0 || conflict.requests!=0)throw new Exception("Renewal sent after snapshot conflict");
        }
        foreach(string replacement in new[]{"","simulated-one"}){
            var mock=new RefreshServer{reply="{\"access_token\":\"simulated-new\",\"refresh_token\":\""+replacement+"\"}"};
            using(var api=new Probe(ct,mock)){
                var next=await api.Renew(Sample(true));
                if(next.Access!="simulated-new" || !String.IsNullOrEmpty(next.Refresh) || next.ExpiresUtc!=0)
                    throw new Exception("A spent grant was retained");
            }
        }
    }
    public static async Task Run()
    {
        if(!Probe.IsQr("https://openapi.baidu.com/device/qrcode/1/2") ||
           Probe.IsQr("https://openapi.baidu.com.example.com/device/qrcode/1/2") ||
           Probe.IsQr("http://openapi.baidu.com/device/qrcode/1/2"))throw new Exception("QR validation");
        var mock=new Offline();
        using(var api=new Probe(CancellationToken.None,mock,(span,ct)=>Task.FromResult(false))){
            var d=await api.Begin("test");
            var received=await api.Exchange("test","fixture",d,sec=>{});
            if(received.Client!="test" || received.Secret!="fixture" || received.Refresh!="simulated-one" ||
               received.Access!="simulated" || received.ExpiresUtc<=DateTime.UtcNow.Ticks)
                throw new Exception("Missing device grant fields");
            string t=received.Access;
            await api.FileCheck(t);
            string result=await api.StreamCheck(t);
            if(!result.Contains("1 个分片") || result.Contains("secret"))throw new Exception("Bad playback result");
            mock.test=1;await MustFail(()=>api.FileCheck(t),"匹配");
            mock.test=2;await MustFail(()=>api.StreamCheck(t),"133");
            mock.test=3;await MustFail(()=>api.StreamCheck(t),"20013");
            mock.test=4;await MustFail(()=>api.StreamCheck(t),"数据");
            mock.test=5;await api.FileCheck(t);
            if(mock.calls!=10)throw new Exception("Unexpected request count");
        }
        await CheckTranscoding();
        await CheckRotation();
        await CheckRejectedGrants();
    }
}
