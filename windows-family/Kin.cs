using System;
using System.IO;
using System.Net;
using System.Linq;
using System.Collections.Generic;
using System.Text;
using System.Text.RegularExpressions;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Threading.Tasks;
using System.Web.Script.Serialization;

internal sealed class Kin {
    internal sealed class Endpoint {
        public string @base {get;set;}
        public string certificate {get;set;}
        internal Uri Root(){
            Uri origin;
            if(!Uri.TryCreate(@base,UriKind.Absolute,out origin)||origin.HostNameType!=UriHostNameType.IPv4||
                !Regex.IsMatch(@base,@"\Ahttps://[0-9.]+:[0-9]{1,5}/yy-family\z"))throw new InvalidDataException();
            using(var pin=new X509Certificate2(Convert.FromBase64String(certificate)))
                if(!Valid(pin))throw new InvalidDataException();
            return new Uri(@base+"/v1/");
        }
        internal bool Valid(X509Certificate leaf){
            if(leaf==null||!Convert.FromBase64String(certificate).SequenceEqual(leaf.GetRawCertData()))return false;
            using(var cert=new X509Certificate2(leaf)){
                var now=DateTime.UtcNow;
                return cert.NotBefore.ToUniversalTime()<=now&&now<=cert.NotAfter.ToUniversalTime();
            }
        }
    }
    internal sealed class Identity {
        public string token {get;set;}
        public string member {get;set;}
        public long profile {get;set;}
        public string origin {get;set;}
    }
    internal sealed class Mark {
        public string show {get;set;}
        public string episode {get;set;}
        public long rev {get;set;}
        public int position {get;set;}
        public int duration {get;set;}
        public int Resume {get{return position>=duration||position<3?0:position;}}
        internal bool Valid(){
            return rev>0&&duration>0&&duration<=604800&&position>0&&position<=duration&&
                Regex.IsMatch(show??"",@"\A[a-f0-9]{64}\z")&&Regex.IsMatch(episode??"",@"\A[a-f0-9]{64}\z");
        }
    }
    sealed class Response {
        public long profile {get;set;}
        public List<Mark> items {get;set;}
        public bool accepted {get;set;}
        public Mark item {get;set;}
    }
    sealed class Ping { public long profile {get;set;} }
    DateTime lastSeen;
    Task reading;
    static string PathTo(string name){return Path.Combine(Path.GetDirectoryName(LoginStore.DefaultPath),name);}
    static JavaScriptSerializer Codec(){return new JavaScriptSerializer{MaxJsonLength=65536,RecursionLimit=8};}
    static void Store(string name,string data){
        byte[] salt=Encoding.UTF8.GetBytes("YYTV/kin/"+name);
        string dest=PathTo(name),temp=dest+"."+Guid.NewGuid().ToString("N");
        Directory.CreateDirectory(Path.GetDirectoryName(dest));
        try{
            File.WriteAllBytes(temp,ProtectedData.Protect(Encoding.UTF8.GetBytes(data),salt,DataProtectionScope.CurrentUser));
            if(File.Exists(dest))File.Replace(temp,dest,null);else File.Move(temp,dest);
        }finally{if(File.Exists(temp))File.Delete(temp);}
    }
    static T Load<T>(string name){
        string file=PathTo(name);
        if(new FileInfo(file).Length>65536)throw new InvalidDataException();
        var raw=ProtectedData.Unprotect(File.ReadAllBytes(file),Encoding.UTF8.GetBytes("YYTV/kin/"+name),DataProtectionScope.CurrentUser);
        return Codec().Deserialize<T>(Encoding.UTF8.GetString(raw));
    }
    internal static void Install(string json){
        var config=Codec().Deserialize<Endpoint>(json);config.Root();
        Store("family-service.bin",Codec().Serialize(config));
    }
    internal static bool Configured(){return Load<Endpoint>("family-service.bin").Root()!=null;}
    internal static string Id(string path){
        using(var h=SHA256.Create())return BitConverter.ToString(h.ComputeHash(Encoding.UTF8.GetBytes(path))).Replace("-","").ToLowerInvariant();
    }
    static string Scope(Endpoint ep){return Id(ep.@base+"\n"+ep.certificate);}
    readonly Endpoint endpoint;
    readonly Identity identity;
    readonly Dictionary<string,Mark> marks=new Dictionary<string,Mark>();
    internal bool Online {get;private set;}
    internal DateTime LastRead {get;private set;}
    internal bool Revoked {get;private set;}
    bool stopped;
    Task pending=Task.FromResult(false);
    internal Task Pending {get{return pending;}}
    internal string Name {get{return identity.member;}}
    internal string LocalFile {get{return "resume-"+Id(identity.origin+"/"+identity.profile)+".bin";}}
    Kin(Endpoint ep,Identity cred){
        if(cred.profile<=0||!Regex.IsMatch(cred.token??"",@"\A[A-Za-z0-9_-]{43}\z")||String.IsNullOrWhiteSpace(cred.member)||
           cred.member.Length>40||cred.origin!=Scope(ep))throw new InvalidDataException();
        endpoint=ep;identity=cred;
    }
    internal static Kin Restore(){
        if(!File.Exists(PathTo("kin-device.bin")))return null;
        return new Kin(Load<Endpoint>("family-service.bin"),Load<Identity>("kin-device.bin"));
    }
    internal void Forget(){File.Delete(PathTo("kin-device.bin"));stopped=true;marks.Clear();}
    internal static async Task<Kin> Pair(string digits){
        if(!Regex.IsMatch(digits,@"\A[0-9]{8}\z"))throw new InvalidDataException();
        var ep=Load<Endpoint>("family-service.bin");
        var id=await Task.Run(()=>Post<Identity>(ep,null,new {code=digits,version=100001,watch=true,kinOnly=true}));
        id.origin=Scope(ep);
        var result=new Kin(ep,id);
        Store("kin-device.bin",Codec().Serialize(id));
        return result;
    }
    static T Post<T>(Endpoint ep,string token,object data){
        var req=WebRequest.CreateHttp(new Uri(ep.Root(),token==null?"pair":"poll"));
        req.AllowAutoRedirect=false;req.UseDefaultCredentials=false;req.Proxy=null;req.KeepAlive=false;
        req.Timeout=5000;req.ReadWriteTimeout=5000;
        req.ServerCertificateValidationCallback=(s,c,ch,err)=>ep.Valid(c);
        req.Method="POST";req.ContentType="application/json";
        if(token!=null)req.Headers[HttpRequestHeader.Authorization]="Bearer "+token;
        byte[] b=Encoding.UTF8.GetBytes(Codec().Serialize(data));req.ContentLength=b.Length;
        try{
            using(var body=req.GetRequestStream())body.Write(b,0,b.Length);
            using(var reply=(HttpWebResponse)req.GetResponse())
            using(var input=reply.GetResponseStream())
            using(var buffer=new MemoryStream()){
                if(reply.StatusCode!=HttpStatusCode.OK)throw new InvalidDataException();
                int n;var a=new byte[4096];
                while((n=input.Read(a,0,a.Length))>0){
                    if(buffer.Length+n>65536)throw new InvalidDataException();
                    buffer.Write(a,0,n);
                }
                return Codec().Deserialize<T>(Encoding.UTF8.GetString(buffer.ToArray()));
            }
        }catch(WebException ex){
            using(var r=ex.Response as HttpWebResponse){
                if(r!=null&&(int)r.StatusCode==401)throw new UnauthorizedAccessException();
                if(r!=null&&(int)r.StatusCode==403)throw new CheckError("亲情码无效、已过期，或该码仅用于普通配对。");
                if(r!=null&&(int)r.StatusCode==409)throw new CheckError("亲情码的设备名额已满。");
            }
            throw;
        }
    }
    internal Mark Get(string show){
        Mark result;return !stopped&&marks.TryGetValue(Id(show),out result)?result:null;
    }
    internal Task Read(){
        if(reading==null||reading.IsCompleted)reading=ReadLatest();
        return reading;
    }
    async Task ReadLatest(){
        if(stopped||Revoked)return;
        await pending;
        if(stopped||Revoked)return;
        try{
            if(DateTime.UtcNow-lastSeen>TimeSpan.FromSeconds(75)){
                var ping=await Task.Run(()=>Post<Ping>(endpoint,identity.token,new {version=100001}));
                if(ping.profile!=identity.profile)throw new InvalidDataException();
                lastSeen=DateTime.UtcNow;
            }
            var r=await Task.Run(()=>Post<Response>(endpoint,identity.token,new {watch="read"}));
            if(stopped)return;
            if(r.profile!=identity.profile||r.items==null||r.items.Count>120||r.items.Any(m=>m==null||!m.Valid()))throw new InvalidDataException();
            marks.Clear();foreach(var m in r.items)marks[m.show]=m;
            Online=true;LastRead=DateTime.UtcNow;
        }catch(UnauthorizedAccessException){Online=false;Revoked=true;marks.Clear();}
         catch{Online=false;}
    }
    // A recording session keeps its own revision. A stale player cannot overwrite a newer one.
    internal Action<int,int> Writer(string show,string episode){
        if(!Online||Revoked||stopped)return null;
        var old=Get(show);long revision=old==null?0:old.rev;
        bool conflict=false;int last=-1;
        string titleId=Id(show),episodeId=Id(episode);
        return (pos,duration)=>{
            if(stopped||Revoked||conflict||duration<=0||duration>604800||pos<1||pos>duration||pos==last)return;
            last=pos;
            pending=Enqueue(pending,async ()=>{
                if(stopped||Revoked||conflict)return;
                try{
                    var payload=new {watch="put",show=titleId,episode=episodeId,position=pos,duration=duration,@base=revision};
                    var r=await Task.Run(()=>Post<Response>(endpoint,identity.token,payload));
                    if(stopped)return;
                    if(r.profile!=identity.profile||r.item==null||!r.item.Valid()||r.item.show!=titleId)throw new InvalidDataException();
                    marks[titleId]=r.item;Online=true;
                    if(!r.accepted){conflict=true;return;}
                    revision=r.item.rev;
                }catch(UnauthorizedAccessException){Revoked=true;Online=false;marks.Clear();}
                 catch{Online=false;last=-1;}
            });
        };
    }
    static async Task Enqueue(Task previous,Func<Task> next){await previous;await next();}
    internal static void Test(){
        var a=new Mark{show=Id("/莹莹卫视/测试"),episode=Id("/莹莹卫视/测试/第1集.mp4"),rev=1,duration=1800,position=225};
        if(!a.Valid()||a.Resume!=225||a.show==a.episode||Id("abc")!="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad")throw new Exception("progress id");
        a.position=1800;if(a.Resume!=0)throw new Exception("completion");
        a.position=1801;if(a.Valid())throw new Exception("invalid progress");
    }
}
