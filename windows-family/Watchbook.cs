using System;
using System.IO;
using System.Collections.Generic;
using System.Text;
using System.Web.Script.Serialization;
using System.Security.Cryptography;
using System.Linq;

// This index is scoped to the current viewing profile. No local catalog or title is uploaded.
internal sealed class Watchbook {
    internal sealed class Flag {
        public string state {get;set;}
        public bool favorite {get;set;}
        public string episode {get;set;}
        public string last {get;set;}
        public string label {get;set;}
        public int position {get;set;}
        public int duration {get;set;}
        public long watched {get;set;}
        public long added {get;set;}
        public long updated {get;set;}
        public int count {get;set;}
        public int latest {get;set;}
        public int missing {get;set;}
        public bool fresh {get;set;}
        public int skip {get;set;}
        public bool noSkip {get;set;}
        public long rev {get;set;}
    }
    internal sealed class Data {
        public bool autoplay {get;set;}
        public int quality {get;set;}
        public Dictionary<string,Flag> flags {get;set;}
        public Data(){autoplay=true;quality=0;flags=new Dictionary<string,Flag>();}
    }
    readonly string file;
    readonly byte[] salt=Encoding.UTF8.GetBytes("YYTV.Desktop/Index/1");
    readonly JavaScriptSerializer codec=new JavaScriptSerializer {MaxJsonLength=8192000};
    internal bool Failed;
    internal Data data=new Data();
    internal Watchbook(string f){
        file=f;if(file==null||!File.Exists(file))return;
        try{
            if(new FileInfo(file).Length>8192000)throw new InvalidDataException();
            var raw=ProtectedData.Unprotect(File.ReadAllBytes(file),salt,DataProtectionScope.CurrentUser);
            var parsed=codec.Deserialize<Data>(Encoding.UTF8.GetString(raw));
            if(parsed==null||parsed.flags==null)throw new InvalidDataException();
            data=parsed;
        }catch{Failed=true;}
    }
    internal static long Now(){return (DateTime.UtcNow.Ticks-621355968000000000L)/10000;}
    internal Flag Info(string id){
        Flag item;
        if(!data.flags.TryGetValue(id,out item))data.flags[id]=item=new Flag{added=Now()};
        return item;
    }
    internal void Progress(string key,string eid,string label,int position,int duration){
        if(duration<=0||position<=0||position>duration)return;
        var e=Info(key);
        e.episode=eid;e.label=label;e.position=position;e.duration=duration;e.watched=Now();
        if(e.last==eid&&position==duration)e.fresh=false;
        Save();
    }
    internal void Index(string key,int count,int missing,string last){
        var e=Info(key);
        if(e.count>0&&count>e.count){e.fresh=true;e.updated=Now();}
        e.count=count;e.missing=missing;e.last=last;
        if(e.episode==last&&e.position>0&&e.position==e.duration)e.fresh=false;
        Save();
    }
    internal void Save(){
        if(file==null||Failed)return;
        string temp=file+"."+Guid.NewGuid().ToString("N");
        try{
            Directory.CreateDirectory(Path.GetDirectoryName(file));
            byte[] raw=Encoding.UTF8.GetBytes(codec.Serialize(data));
            File.WriteAllBytes(temp,ProtectedData.Protect(raw,salt,DataProtectionScope.CurrentUser));
            if(File.Exists(file))File.Replace(temp,file,null);else File.Move(temp,file);
        }catch{Failed=true;}
        finally{try{if(File.Exists(temp))File.Delete(temp);}catch{}}
    }
    internal static void Test(){
        string f=Path.Combine(Path.GetTempPath(),Guid.NewGuid().ToString("N")+".bin");
        try{
            var a=new Watchbook(f);
            a.Info("A").favorite=true;a.Info("A").state="watching";
            a.Progress("A","b","第 3 集",77,300);
            a.Index("A",10,0,"c");a.Index("A",11,2,"d");
            var b=new Watchbook(f);
            if(b.Failed||b.Info("A").position!=77||!b.Info("A").fresh||b.Info("A").missing!=2||!b.Info("A").favorite||new Watchbook(null).Info("A").favorite)throw new Exception("watchbook");
        }finally{if(File.Exists(f))File.Delete(f);}
    }
}
