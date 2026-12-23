using System;
using System.IO;
using System.Collections.Generic;
using System.Linq;
using System.Security.Cryptography;
using System.Text;

// A private per-Windows-user journal. No playback data is sent to the drive.
internal sealed class LocalHistory {
    sealed class Mark {
        internal int Seconds;
        internal long When;
    }
    readonly Dictionary<string,Mark> entries=new Dictionary<string,Mark>();
    readonly string file;
    static readonly byte[] Purpose=Encoding.UTF8.GetBytes("YYTV-Desktop/history/v1");
    const int Limit=1024;
    internal bool Failed {get;private set;}
    internal LocalHistory(string path){
        file=path;
        if(path==null||!File.Exists(path))return;
        try{
            if(new FileInfo(path).Length>131072)throw new InvalidDataException();
            var data=ProtectedData.Unprotect(File.ReadAllBytes(path),Purpose,DataProtectionScope.CurrentUser);
            using(var r=new BinaryReader(new MemoryStream(data))){
                int n=r.ReadInt32();
                if(n<0||n>Limit)throw new InvalidDataException();
                for(int i=0;i<n;i++){
                    var id=r.ReadString();int t=r.ReadInt32();long when=r.ReadInt64();
                    if(id.Length!=64||t<0||t>604800||when<0)throw new InvalidDataException();
                    entries.Add(id,new Mark{Seconds=t,When=when});
                }
            }
        }catch{entries.Clear();Failed=true;}
    }
    internal static string Key(string path,string id){
        using(var sha=SHA256.Create())
            return BitConverter.ToString(sha.ComputeHash(Encoding.UTF8.GetBytes(path+"\n"+id))).Replace("-","");
    }
    Mark Find(Entry e){
        Mark m;
        return e!=null&&e.HistoryKey!=null&&entries.TryGetValue(e.HistoryKey,out m)?m:null;
    }
    internal int Resume(Entry e){
        var m=Find(e);return m==null?0:m.Seconds;
    }
    internal Entry Recent(IEnumerable<Entry> rows){
        return rows.Where(x=>!x.Folder&&Resume(x)>0).OrderByDescending(x=>Find(x).When).FirstOrDefault();
    }
    internal void Record(Entry e,int seconds,int duration){
        if(e==null||e.HistoryKey==null||e.Folder||seconds<0||duration<=0||seconds>duration||duration>604800)return;
        if(seconds<3&&seconds<duration)return;
        var latest=new Mark{Seconds=seconds==duration?0:seconds,When=DateTime.UtcNow.Ticks};
        entries[e.HistoryKey]=latest;
        if(entries.Count>Limit)entries.Remove(entries.OrderBy(k=>k.Value.When).First().Key);
        if(file==null||Failed)return;
        string tmp=file+"."+Guid.NewGuid().ToString("N")+".tmp";
        try{
            Directory.CreateDirectory(Path.GetDirectoryName(file));
            using(var ms=new MemoryStream()){
                using(var writer=new BinaryWriter(ms,Encoding.UTF8,true)){
                    writer.Write(entries.Count);
                    foreach(var item in entries){
                        writer.Write(item.Key);writer.Write(item.Value.Seconds);writer.Write(item.Value.When);
                    }
                }
                File.WriteAllBytes(tmp,ProtectedData.Protect(ms.ToArray(),Purpose,DataProtectionScope.CurrentUser));
            }
            if(File.Exists(file))File.Replace(tmp,file,null);else File.Move(tmp,file);
        }catch{Failed=true;}
        finally{try{if(File.Exists(tmp))File.Delete(tmp);}catch{}}
    }
    internal static void Test(){
        string file=Path.Combine(Path.GetTempPath(),"YYTV-resume-"+Guid.NewGuid().ToString("N")+".bin");
        try{
            var a=new Entry{HistoryKey=Key("one.mp4","1")};
            var b=new Entry{HistoryKey=Key("one.mp4","2")};
            var first=new LocalHistory(file);
            first.Record(a,95,2400);first.Record(b,0,0);
            var saved=new LocalHistory(file);
            if(saved.Failed||saved.Resume(a)!=95||saved.Resume(b)!=0||saved.Recent(new[]{b,a})!=a||new LocalHistory(null).Resume(a)!=0)
                throw new Exception("resume separation");
            saved.Record(a,2400,2400);
            var done=new LocalHistory(file);
            if(done.Failed||done.Resume(a)!=0||done.Recent(new[]{a})!=null)throw new Exception("completion");
        }finally{if(File.Exists(file))File.Delete(file);}
    }
}
