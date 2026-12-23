using System;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Security.Cryptography;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using Json = System.Collections.Generic.Dictionary<string,object>;

// A canonical, non-executable document. No timing is inferred from the title.
internal sealed class EpisodeMarkers {
    internal const string Folder="YYTV-首尾";
    const string N="(0|[1-9][0-9]{0,7})";
    static readonly Regex Wire=new Regex("\\A\\{\"v\":1,\"key\":\"([a-f0-9]{24})\",\"durationMs\":"+N+
        "(?:,\"intro\":\\["+N+","+N+"\\])?(?:,\"credits\":\\["+N+","+N+"\\])?\\}\\z",RegexOptions.CultureInvariant);
    internal int Length,Head,To,Tail,End;
    internal object Public {get{return new {length=Length,start=Head,to=To,tail=Tail,end=End};}}
    internal static string Key(long id,long size){
        if(id<1||size<1)throw new InvalidDataException();
        using(var sha=SHA256.Create()){
            string s="yycut1/"+id.ToString(CultureInfo.InvariantCulture)+"/"+size.ToString(CultureInfo.InvariantCulture);
            return BitConverter.ToString(sha.ComputeHash(Encoding.UTF8.GetBytes(s)),0,12).Replace("-","").ToLowerInvariant();
        }
    }
    internal static EpisodeMarkers Parse(string text,string key,int mask){
        if(text==null||text.Length>512||mask<1||mask>3)return null;
        var m=Wire.Match(text);
        if(!m.Success||m.Groups[1].Value!=key||((m.Groups[3].Success?1:0)|(m.Groups[5].Success?2:0))!=mask)return null;
        Func<int,int> n=i=>m.Groups[i].Success?Int32.Parse(m.Groups[i].Value,CultureInfo.InvariantCulture):0;
        var c=new EpisodeMarkers{Length=n(2),Head=n(3),To=n(4),Tail=n(5),End=n(6)};
        if(c.Length<600000||c.Length>14400000)return null;
        if((mask&1)!=0&&(c.Head>245000||c.To>320000||c.To>c.Length*4/10||c.To-c.Head<11000||c.To-c.Head>185000))return null;
        if((mask&2)!=0&&(c.Tail<c.Length-320000||c.Tail<c.Length*6/10||c.End>c.Length||c.End-c.Tail<17000||c.End-c.Tail>227000))return null;
        return c;
    }
    static long Number(Json f,string field){
        long value;return Int64.TryParse(Probe.Get(f,field),NumberStyles.None,CultureInfo.InvariantCulture,out value)?value:-1;
    }
    static bool File(Json f,string path){
        string d=Probe.Get(f,"isdir");
        return Probe.Get(f,"path")==path&&(d=="0"||d=="False"||d=="")&&
            !new[]{"islink","is_symlink"}.Any(k=>!new[]{"","0","False"}.Contains(Probe.Get(f,k)));
    }
    internal static async Task<EpisodeMarkers> Load(LoginSession login,Entry video,CancellationToken stop){
        if(login==null||video==null||video.Folder||!Probe.Inside(video.Path)||video.FileId<1||video.FileSize<1)return null;
        try{
            var key=Key(video.FileId,video.FileSize);
            var parent=video.Path.Substring(0,video.Path.LastIndexOf('/'));
            if(parent==Probe.Root)return null;
            string folder=parent+"/"+Folder;
            var names=Enumerable.Range(1,3).Select(i=>folder+"/v1-"+key+"-"+i+".json").ToArray();
            var all=new Json[3];
            using(var budget=CancellationTokenSource.CreateLinkedTokenSource(stop))
            using(var api=new Probe(budget.Token)){
                budget.CancelAfter(TimeSpan.FromSeconds(12));
                for(int at=0;;){
                    if(at>=2000)return null;
                    var page=await api.TabletList(login,folder,at).ConfigureAwait(false);
                    var rows=page["list"] as object[];
                    if(rows==null||rows.Length>200)return null;
                    foreach(var f in rows.OfType<Json>()){
                        int i=Array.IndexOf(names,Probe.Get(f,"path"));
                        if(i<0)continue;
                        if(all[i]!=null||!File(f,names[i]))return null;
                        all[i]=f;
                    }
                    at+=rows.Length;
                    var more=Probe.Get(page,"has_more");
                    if(more=="0"||more=="False"||more==""&&rows.Length<200)break;
                    if(rows.Length==0)return null;
                }
                if(all[2]!=null&&(all[0]!=null||all[1]!=null))return null;
                EpisodeMarkers result=null;
                for(int i=0;i<all.Length;i++){
                    if(all[i]==null)continue;
                    long id=Number(all[i],"fs_id"),size=Number(all[i],"size");
                    if(id<=0||size<50||size>512)return null;
                    string path=names[i];
                    byte[] bytes=await api.TabletRead(login,id,(int)size,true,row=>File(row,path)&&
                        Number(row,"fs_id")==id&&Number(row,"size")==size).ConfigureAwait(false);
                    var p=Parse(Encoding.UTF8.GetString(bytes),key,i+1);
                    if(p==null)return null;
                    if(result==null)result=p;
                    else{
                        if(Math.Abs(result.Length-p.Length)>500||p.To!=0||result.End!=0)return null;
                        result.Tail=p.Tail;result.End=p.End;result.Length=p.Length;
                    }
                }
                return result;
            }
        }catch{return null;} // Timing is optional and never a reason to fail over a working stream.
    }
    internal static void Test(){
        var key=Key(10000000000000003L,2099001000L);
        var raw="{\"v\":1,\"key\":\""+key+"\",\"durationMs\":2700000,\"intro\":[34000,92000],\"credits\":[2600000,2680000]}";
        var c=Parse(raw,key,3);
        if(key!="4094b733536af60c45e41df0"||c==null||c.Head!=34000||c.End!=2680000||
            Parse(raw,key,1)!=null||Parse(raw,key+"a",3)!=null||Parse(raw+" ",key,3)!=null||
            Parse(raw.Replace("2680000","2800000"),key,3)!=null||Parse(raw.Replace("92000","2000"),key,3)!=null)
            throw new Exception("marker identity");
        var a=new EpisodeGate(0,false,0);a.Marks=c;
        if(a.Step(33000,c.Length,1,0)!=0||a.Step(34100,c.Length,1,10)!=92000||
            a.Step(92000,c.Length,1,20)!=0||!a.Undo||a.Keep()!=34000||a.Step(34100,c.Length,1,50)!=0||
            a.Step(2597000,c.Length,1,10000)!=0||a.Warning!=3||a.Step(2600000,c.Length,1,13000)!=2680000||
            a.Step(2681000,c.Length,1,20000)!=0)throw new Exception("marker transitions");
        var b=new EpisodeGate(0,true,0);b.Marks=c;
        if(b.Step(34100,c.Length,1,10)!=0||b.Step(2600000,c.Length,1,10000)!=0)throw new Exception("marker restart");
        var f=new EpisodeGate(0,false,0);f.Marks=c;
        if(f.Step(34100,c.Length+3000,1,10)!=0||f.Step(2599000,c.Length+3000,1,10000)!=0||f.Warning!=0)
            throw new Exception("marker duration");
    }
}

internal sealed class EpisodeGate {
    internal EpisodeMarkers Marks;
    internal bool Undo;
    internal int Warning;
    readonly int manual,resume;
    bool headDone,keep,awaiting;
    long undoUntil;
    int replay;
    internal EpisodeGate(int seconds,bool restart,int resumeSeconds){
        manual=seconds>0&&seconds<=480?seconds*1000:0;
        resume=Math.Min(14400,Math.Max(0,resumeSeconds))*1000;
        headDone=restart;
    }
    internal void Seek(long target){
        headDone=true;Undo=awaiting=false;Warning=0;
        if(Marks!=null&&Marks.Tail>0&&target>=Marks.Tail)keep=true;
    }
    internal int Keep(){
        if(Undo){Undo=awaiting=false;return replay;}
        if(Warning>0){keep=true;Warning=0;}
        return -1;
    }
    internal long Step(long pos,long dur,double rate,long now){
        if(dur<=0||pos<0||pos>=dur)return 0;
        var m=Marks!=null&&Math.Abs(dur-Marks.Length)<=2500?Marks:null;
        int from=manual>0||m==null?0:m.Head,to=manual>0?manual:m==null?0:m.To;
        if(!headDone&&to>0&&pos>=from){
            headDone=true;
            if((resume==0||resume<from)&&pos<=from+3000&&pos<to&&to<dur-1000){
                awaiting=true;replay=from;return to;
            }
        }
        if(awaiting&&pos>=to-1800){
            awaiting=false;
            if(pos<=to+16000){Undo=true;undoUntil=now+6000;}
        }
        if(now>=undoUntil)Undo=false;
        if(m==null||m.Tail==0||keep){Warning=0;return 0;}
        long left=m.Tail-pos;
        if(left>rate*5000){Warning=0;return 0;}
        if(left>0){Warning=(int)Math.Ceiling(left/(rate*1000));return 0;}
        keep=true;bool notified=Warning>0;Warning=0;
        if(!notified||m.End<=pos+500)return 0;
        return m.End<dur-1000?m.End:dur;
    }
}
