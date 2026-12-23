using System;
using System.Threading;
using System.Threading.Tasks;
using System.Text.RegularExpressions;

// Prefer complete on-demand playlists. Never stitch short transcode previews together.
internal sealed partial class Probe {
    internal async Task<Tuple<int,string>> ReadyStream(LoginSession auth,string path,int quality,Action<string> display,CancellationToken ct){
        int waited=0,changed=0,hd=0,sd=0;
        bool high=quality!=720,low=true;
        for(int round=0;;round++){
            foreach(int q in new[]{1080,720}){
                if(q==1080?!high:!low)continue;
                string raw=null;
                try{
                    raw=await auth.Read(this,t=>SendStream(t,path,q),ct);
                }catch(CheckError ex){
                    if(ex.Code==31341)continue;
                    if(ex.Code!=31304&&ex.Code!=31346&&ex.Code!=31338)throw;
                    if(q==1080)high=false;else low=false;
                    continue;
                }
                ct.ThrowIfCancellationRequested();
                if(!raw.Contains("#EXTINF:")||Regex.IsMatch(raw,@"(?m)^#EXT-X-ENDLIST\s*$"))
                    return Tuple.Create(q,raw);
                int chunks=Regex.Matches(raw,"#EXTINF:").Count;
                if(chunks>(q==1080?hd:sd)){changed=waited;if(q==1080)hd=chunks;else sd=chunks;}
            }
            if(!high&&!low)throw new CheckError("网盘没有提供可播放的转码，请在设置中选择原画后重试。");
            if(waited-changed>=150||waited>=600)throw new CheckError("网盘还没完成整集转码，稍后重试即可。");
            int delay=round==0?8:round==1?12:round==2?15:20;
            display("网盘正在转码，"+delay+" 秒后自动重试。按 Esc 取消");
            await delayAsync(TimeSpan.FromSeconds(delay),ct);waited+=delay;
        }
    }
    async Task<string> SendStream(string token,string path,int q){
        string url=FileApi+"?method=streaming&access_token="+Enc(token)+"&path="+Enc(SafeMedia(path))+"&type=M3U8_AUTO_"+q;
        string raw=Decode(await Send(url,null,true));
        if(MediaChecks.Playlist(raw)!=null)return raw;
        Ensure(Parse(raw),"请求 "+q+"P 播放清单");
        throw new CheckError("没有收到有效的播放清单。");
    }
}
