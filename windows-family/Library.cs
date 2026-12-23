using System;
using System.Collections.Generic;
using System.Globalization;
using System.Linq;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using Json=System.Collections.Generic.Dictionary<string,object>;

internal sealed class Entry {
    public string Name {get;set;}
    public string Display {get;set;}
    public string Path {get;set;}
    public bool Folder {get;set;}
    public string SortKey {get;set;}
    internal string HistoryKey;
    internal long FileId,FileSize;
    public override string ToString(){return Display;}
}
internal sealed partial class Probe {
    internal const string Root = "/莹莹卫视";
    static readonly Regex Movie = new Regex(@"\.(mp4|mkv|m4v|mov|webm|avi|3gp|ts|mpeg|mpg|wmv|flv|m2ts)$",RegexOptions.IgnoreCase);
    static readonly Regex EpisodeNumber = new Regex(@"(?:S(\d{1,3})\s*E|第\s*|(?:^|[ ._-])EP?)(\d{1,5})(?:集|话)?(?=\D|$)",RegexOptions.IgnoreCase);
    internal static bool Inside(string path) {
        return path!=null && path.Length<=2048 && (path==Root||path.StartsWith(Root+"/",StringComparison.Ordinal))
           && !path.Any(x=>x=='\\'||Char.IsControl(x)) && !path.Substring(1).Split('/').Any(x=>x==""||x=="."||x=="..");
    }
    internal static string SafeMedia(string path) {
        if(!Inside(path)||!Movie.IsMatch(path))throw new CheckError("请选择莹莹卫视目录中的视频。");
        return path;
    }
    internal static Entry Item(string parent,string path,bool folder) {
        if(!Inside(parent)||!Inside(path)||path.LastIndexOf('/')!=parent.Length||!path.StartsWith(parent+"/",StringComparison.Ordinal))return null;
        var name=path.Substring(parent.Length+1);
        if(name[0]=='.'||(folder&&name==EpisodeMarkers.Folder)||(!folder&&!Movie.IsMatch(name)))return null;
        var label=folder?name:Movie.Replace(name,"");
        var n=EpisodeNumber.Match(label);
        if(!folder&&n.Success&&parent!=Root){
            int season=n.Groups[1].Success?Int32.Parse(n.Groups[1].Value):0;
            label=(season>1?("S"+season+" · "):"")+"第 "+Int32.Parse(n.Groups[2].Value)+" 集";
        }
        string sort=Regex.Replace(name,@"\d+",x=>x.Value.PadLeft(10,'0'));
        return new Entry{Name=name,Display=label,Folder=folder,Path=path,SortKey=sort};
    }
    internal static int ParsePage(string parent,string json,List<Entry> rows,HashSet<string> seen) {
        var data=Parse(json);Ensure(data,"读取片库");
        object tmp;
        if(!data.TryGetValue("list",out tmp)&&!data.TryGetValue("info",out tmp))throw new CheckError("网盘没有返回片库列表。");
        var items=tmp as object[];
        if(items==null)throw new CheckError("网盘返回的片库格式暂不支持。");
        foreach(var raw in items) {
            var item=raw as Json;
            if(item==null)continue;
            string path=Get(item,"path");
            if(path.Length==0)path=parent+"/"+Get(item,"server_filename");
            var e=Item(parent,path,Int(item,"isdir",0)==1);
            if(e!=null&&!e.Folder){
                e.HistoryKey=LocalHistory.Key(path,Get(item,"fs_id"));
                Int64.TryParse(Get(item,"fs_id"),NumberStyles.None,CultureInfo.InvariantCulture,out e.FileId);
                Int64.TryParse(Get(item,"size"),NumberStyles.None,CultureInfo.InvariantCulture,out e.FileSize);
            }
            if(e!=null && seen.Add(path))rows.Add(e);
        }
        return items.Length;
    }
    internal async Task<List<Entry>> Browse(LoginSession session,string directory) {
        if(!Inside(directory))throw new CheckError("无法打开片库外的目录。");
        var entries=new List<Entry>();var seen=new HashSet<string>(StringComparer.Ordinal);
        string previous=null;
        for(int start=0;start<20000;start+=100){
            cancel.ThrowIfCancellationRequested();
            string suffix="&dir="+Enc(directory)+"&order=name&desc=0&start="+start+"&limit=100&folder=0";
            string raw=await session.Read(this,async t=>{
               string json=Decode(await Send(FileApi+"?method=list&access_token="+Enc(t)+suffix));
               Ensure(Parse(json),"读取片库");return json;
            },cancel);
            if(raw==previous)throw new CheckError("网盘重复返回了上一页，请刷新片库。");
            previous=raw;
            if(ParsePage(directory,raw,entries,seen)<100){
                foreach(var group in entries.GroupBy(e=>e.Display).Where(g=>g.Count()>1))
                    foreach(var e in group)e.Display=e.Name;
                return entries.OrderByDescending(e=>e.Folder).ThenBy(e=>e.SortKey,StringComparer.CurrentCultureIgnoreCase).ToList();
            }
        }
        throw new CheckError("目录过大，请分季整理。");
    }
    internal static void TestLibrary(){
        string dir=Root+"/示例 (2025)";
        if(Item(Root,dir,true)==null||Item(dir,Root+"/其他/示例.mp4",false)!=null||Item(dir,dir+"/poster.jpg",false)!=null||Inside(Root+"/../file")||Inside(Root+"2/file"))throw new Exception("path");
        var rows=new List<Entry>();var seen=new HashSet<string>();
        var raw="{\"errno\":0,\"list\":[{\"server_filename\":\"示例 S01E171.mp4\",\"isdir\":0},{\"server_filename\":\"logo.png\",\"isdir\":0}]}";
        ParsePage(dir,raw,rows,seen);ParsePage(dir,raw,rows,seen);
        if(rows.Count!=1||rows[0].Display!="第 171 集"||SafeMedia(rows[0].Path)!=dir+"/示例 S01E171.mp4")throw new Exception("episode");
    }
}
