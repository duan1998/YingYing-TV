using System;
using System.Collections.Generic;
using System.Globalization;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Http;
using System.Net.Http.Headers;
using System.Text;
using System.Text.RegularExpressions;
using System.Threading;
using System.Threading.Tasks;
using System.Web.Script.Serialization;
using System.Windows.Media.Imaging;
using Json = System.Collections.Generic.Dictionary<string,object>;

// One instance per signed-in library. Only display fields and vetted raster data
// reach the view. The original Entry remains the sole source of playback paths.
internal sealed class TabletCatalog {
    const int Tags=0,Poster=1,Backdrop=2,Logo=3;
    static readonly string[] Roles={"yingying.json","poster","backdrop","logo.png"};
    static readonly string[] Ext={"jpg","jpeg","png","webp"};
    static readonly string[] TextFields={"title","year","genre","summary","rating","cast","director","initials"};
    static readonly Regex Category=new Regex(@"\A(?:电影|影片|电影库|电视剧|电视剧集|剧集|连续剧|影视剧|影视|电视|动漫|动画|番剧|动画片|综艺|纪录片|短剧|美剧|日剧|韩剧|港剧|台剧|国产剧|国产|欧美剧|日韩剧|英剧|国漫|MOVIES?|TV(?: SHOWS?)?|SERIES|ANIME)\z",RegexOptions.IgnoreCase|RegexOptions.CultureInvariant);
    static readonly Regex AnimeFolder=new Regex(@"(?i)/\s*(?:动漫|动画|动画片|番剧|国漫|ANIME)\s*/");
    static readonly Regex MovieFolder=new Regex(@"(?i)/\s*(?:电影|影片|电影库|MOVIES?)\s*/");
    static readonly Regex Year=new Regex(@"\s*[（(]\s*([0-9]{4})\s*[）)]\s*\z");
    static readonly Regex Tag=new Regex(@"\A[\u3400-\u9fffA-Za-z0-9]{1,12}\z");
    static readonly SemaphoreSlim Workers=new SemaphoreSlim(2,2);
    readonly Dictionary<string,Json> bundled=new Dictionary<string,Json>(StringComparer.Ordinal);
    readonly Dictionary<string,string> genres=new Dictionary<string,string>(StringComparer.Ordinal);
    readonly Dictionary<string,Snapshot> remote=new Dictionary<string,Snapshot>(StringComparer.Ordinal);
    readonly HashSet<string> busy=new HashSet<string>(StringComparer.Ordinal);
    readonly object gate=new object();
    readonly Func<HttpMessageHandler> mock;

    sealed class Snapshot {
        internal string Year="",Genre="";
        internal readonly string[] Revision=new string[4], Images=new string[4];
        internal long Updated;
        internal bool Complete;
    }
    static string Folder(Entry e) {
        return !String.IsNullOrEmpty(e.Path)?e.Path.Substring(e.Path.LastIndexOf('/')+1):e.Name??e.Display??"";
    }
    internal static bool IsCategory(Entry e) {
        return e!=null && e.Folder && Category.IsMatch(Folder(e).Trim());
    }
    static byte[] Resource(string file) {
        using(var input=typeof(TabletCatalog).Assembly.GetManifestResourceStream("art/"+file)){
            if(input==null)return null;
            using(var ms=new MemoryStream()){input.CopyTo(ms);return ms.ToArray();}
        }
    }
    static string TextAsset(string name) {
        var bytes=Resource(name);
        return bytes==null?"":Encoding.UTF8.GetString(bytes).TrimStart('\uFEFF');
    }
    static string Embedded(string file) {
        if(!Regex.IsMatch(file,@"(?i)\A[a-z0-9_.-]+\.(?:jpe?g|png|webp)\z"))return "";
        var raw=Resource(file);
        if(raw==null)return "";
        string mime=file.EndsWith(".png",StringComparison.OrdinalIgnoreCase)?"png":
                    file.EndsWith(".webp",StringComparison.OrdinalIgnoreCase)?"webp":"jpeg";
        return "data:image/"+mime+";base64,"+Convert.ToBase64String(raw);
    }
    internal TabletCatalog():this(null){}
    TabletCatalog(Func<HttpMessageHandler> handler) {
        mock=handler;
        foreach(string line in TextAsset("genres.tsv").Split('\n')){
            var row=line.TrimEnd('\r').Split('\t');
            if(row.Length!=3||line.StartsWith("#")||!Regex.IsMatch(row[1],@"\A[0-9]{4}\z"))continue;
            string key=row[0].Trim(),genre=row[2].Trim();
            genres[key+"\n"+row[1]]=genre;
            genres[key]=genres.ContainsKey(key)?"":genre;
        }
        string index=TextAsset("index.json");
        if(index.Length==0)return;
        var items=new JavaScriptSerializer().DeserializeObject(index) as object[];
        if(items==null)return;
        foreach(var item in items.OfType<Json>()){
            string folder=Probe.Get(item,"folder").Trim();
            if(folder.Length==0||folder.Contains("/")||folder.Contains("\\"))continue;
            var card=new Json();
            foreach(string field in TextFields)card[field]=Probe.Get(item,field).Trim();
            foreach(string field in new[]{"poster","backdrop","logo"})card[field]=Embedded(Probe.Get(item,field));
            bundled[folder]=card;
        }
    }
    internal Json Describe(Entry title) {
        if(title==null)throw new ArgumentNullException("title");
        string folder=Folder(title),path=title.Path??"";
        // A remote name may contain characters that Win32 forbids in paths.
        int dot=folder.LastIndexOf('.');
        string name=title.Folder||dot<1?folder:folder.Substring(0,dot);
        string year=Year.Match(name).Groups[1].Value;
        name=Year.Replace(name,"").Trim();
        Json source;
        if(!bundled.TryGetValue(folder,out source)){
            string compact=name.Replace(" ","");
            source=bundled.Values.FirstOrDefault(card=>
                String.Equals(((string)card["title"]).Replace(" ",""),compact,StringComparison.OrdinalIgnoreCase)&&
                (year.Length==0||year==(string)card["year"]));
        }
        var result=source==null?new Json():new Json(source);
        if(source==null){
            foreach(string field in TextFields)result[field]="";
            result["title"]=name.Length>0?name:folder;
            result["year"]=year;
            result["poster"]=result["backdrop"]=result["logo"]="";
        }
        result["folder"]=folder;
        Snapshot data;
        lock(gate)remote.TryGetValue(path,out data);
        if(data!=null){
            if(data.Year.Length>0&&((string)result["year"]==""||(string)result["year"]==data.Year)){
                result["year"]=data.Year;
                result["genre"]=data.Genre;
            }
            for(int i=Poster;i<=Logo;i++)if(data.Images[i]!=null)
                result[i==Logo?"logo":Roles[i]]=data.Images[i];
        }
        // Match MediaTags.java, including an unambiguous yearless correction.
        year=(string)result["year"];
        string genre;
        if(genres.TryGetValue(year==""?name:name+"\n"+year,out genre)&&genre!="")result["genre"]=genre;
        genre=(string)result["genre"];
        bool anime=AnimeFolder.IsMatch(path)||Regex.IsMatch(genre+" "+name,"动漫|动画|番剧|国漫");
        result["kind"]=anime?"动漫":MovieFolder.IsMatch(path)||genre.Contains("电影")||!title.Folder?"电影":"剧集";
        return result;
    }

    // Read only the tablet's schema. Extra fields (including any URLs)
    // never become card fields, resource names, paths or outbound requests.
    static void Labels(string folder,byte[] bytes,Snapshot data) {
        if(bytes.Length<1||bytes.Length>16384)throw new InvalidDataException();
        string raw=new UTF8Encoding(false,true).GetString(bytes).TrimStart('\uFEFF');
        var row=new JavaScriptSerializer{MaxJsonLength=16384,RecursionLimit=3}.DeserializeObject(raw) as Json;
        if(row==null||!Object.Equals(row["schema"],1))throw new InvalidDataException();
        string title=row["title"] as string,year=row["year"] as string,kind=row["kind"] as string;
        var labels=row["tags"] as object[];
        Match suffix=Year.Match(folder);
        if(String.IsNullOrEmpty(title)||title.Length>128||year==null||!Regex.IsMatch(year,@"\A[0-9]{4}\z")||
           (suffix.Success&&year!=suffix.Groups[1].Value)||title!=Year.Replace(folder,"").Trim()||
           (kind!="电影"&&kind!="动漫"&&kind!="剧集")||labels==null||labels.Length>12)throw new InvalidDataException();
        var parts=new List<string>{kind};
        foreach(var item in labels){
            string tag=item as string;
            if(tag==null||!Tag.IsMatch(tag)||((tag=="电影"||tag=="动漫"||tag=="剧集")&&tag!=kind))throw new InvalidDataException();
            if(!parts.Contains(tag))parts.Add(tag);
        }
        data.Year=year;data.Genre=String.Join(" · ",parts);
    }

    sealed class Sidecar {
        internal int Slot,Rank,Size;
        internal string Path,Revision;
        internal long Id;
        internal static long Number(Json item,string key){
            long value;
            return Int64.TryParse(Probe.Get(item,key),NumberStyles.None,CultureInfo.InvariantCulture,out value)?value:-1;
        }
        internal bool Matches(Json row){
            string flag=Probe.Get(row,"isdir");
            return (flag==""||flag=="0"||flag=="False")&&Number(row,"fs_id")==Id&&
                Number(row,"size")==Size&&Probe.Get(row,"path")==Path;
        }
    }
    // Process direct children only. Stop once all four highest-priority
    // resources are found, even when there are thousands of episodes.
    sealed class Listing {
        internal readonly Sidecar[] Files=new Sidecar[4];
        internal readonly bool[] Invalid=new bool[4];
        internal bool Page(string directory,Json reply){
            var rows=reply["list"] as object[];
            if(rows==null)throw new InvalidDataException();
            string prefix=directory+"/";
            foreach(var row in rows.OfType<Json>()){
                string path=Probe.Get(row,"path");
                if(path==""&&row.ContainsKey("server_filename"))path=prefix+Probe.Get(row,"server_filename");
                if(!path.StartsWith(prefix,StringComparison.Ordinal)||!Probe.Inside(path)||path.LastIndexOf('/')!=directory.Length)continue;
                string name=path.Substring(prefix.Length);
                int slot=-1,rank=0;
                if(name==Roles[Tags]||name==Roles[Logo]){
                    slot=name==Roles[Tags]?Tags:Logo;
                    if(Invalid[slot]||Files[slot]!=null){Invalid[slot]=true;Files[slot]=null;continue;}
                }else{
                    var pieces=name.ToLowerInvariant().Split('.');
                    if(pieces.Length!=2||(pieces[0]!="poster"&&pieces[0]!="backdrop"))continue;
                    slot=pieces[0]=="poster"?Poster:Backdrop;
                    rank=Array.IndexOf(Ext,pieces[1]);
                    if(rank<0||(Files[slot]!=null&&Files[slot].Rank<=rank))continue;
                }
                long id=Sidecar.Number(row,"fs_id"),size=Sidecar.Number(row,"size");
                string flag=Probe.Get(row,"isdir");
                if((flag!=""&&flag!="0"&&flag!="False")||id<=0||size<=0||size>(slot==Tags?16384:slot==Logo?2*1024*1024:6*1024*1024)){
                    if(Files[slot]==null)Invalid[slot]=true;
                    continue;
                }
                string stamp=String.Join("\n",Probe.Get(row,"fs_id"),Probe.Get(row,"size"),
                    Probe.Get(row,row.ContainsKey("server_mtime")?"server_mtime":"mtime"),Probe.Get(row,"md5"));
                Files[slot]=new Sidecar{Path=path,Id=id,Size=(int)size,Slot=slot,Rank=rank,Revision=LocalHistory.Key(path,stamp)};
                Invalid[slot]=false;
            }
            if(Files.All(x=>x!=null&&x.Rank==0))return false;
            string more=Probe.Get(reply,"has_more");
            bool next=more=="1"||more=="True"||(more==""&&rows.Length>=200);
            if(next&&rows.Length==0)throw new InvalidDataException();
            return next;
        }
    }

    static int Read24(byte[] b,int i){return b[i]+(b[i+1]<<8)+(b[i+2]<<16);}
    static string Artwork(byte[] bytes,int role) {
        bool logo=role==Logo;
        if(bytes.Length<26)throw new InvalidDataException();
        // WebView2 supports static WebP on PCs without a system WIC WebP codec.
        if(!logo&&bytes.Length>=30&&Encoding.ASCII.GetString(bytes,0,4)=="RIFF"&&
            Encoding.ASCII.GetString(bytes,8,4)=="WEBP"&&BitConverter.ToUInt32(bytes,4)==bytes.Length-8){
            int w,h;
            switch(Encoding.ASCII.GetString(bytes,12,4)){
                case "VP8X":
                    if((bytes[20]&2)!=0)throw new InvalidDataException();
                    w=1+Read24(bytes,24);h=1+Read24(bytes,27);break;
                case "VP8 ":
                    w=BitConverter.ToUInt16(bytes,26)&16383;h=BitConverter.ToUInt16(bytes,28)&16383;break;
                case "VP8L":
                    if(bytes[20]!=47)throw new InvalidDataException();
                    w=1+(BitConverter.ToUInt16(bytes,21)&16383);
                    h=1+((Read24(bytes,22)>>6)&16383);break;
                default:throw new InvalidDataException();
            }
            if(w<10||h<10||w>8192||h>8192||(long)w*h>32000000)throw new InvalidDataException();
            return "data:image/webp;base64,"+Convert.ToBase64String(bytes);
        }
        bool png=bytes[0]==137&&bytes[1]==80&&bytes[2]==78&&bytes[3]==71;
        bool jpeg=bytes[0]==255&&bytes[1]==216&&bytes[2]==255;
        if(!(png||jpeg)||(logo&&!png))throw new InvalidDataException();
        using(var input=new MemoryStream(bytes,false))
        using(var output=new MemoryStream()){
            var decoder=BitmapDecoder.Create(input,BitmapCreateOptions.DelayCreation|BitmapCreateOptions.IgnoreColorProfile,BitmapCacheOption.None);
            if(decoder.Frames.Count!=1)throw new InvalidDataException();
            var frame=decoder.Frames[0];
            int width=frame.PixelWidth,height=frame.PixelHeight;
            if(width<10||height<10||width>8192||height>8192||
               (long)width*height>(logo?8388608:32000000))throw new InvalidDataException();
            if(logo&&bytes[25]!=4&&bytes[25]!=6&&
               (frame.Palette==null||!frame.Palette.Colors.Any(c=>c.A<255)))throw new InvalidDataException();
            int limit=role==Backdrop?1600:role==Poster?800:900;
            input.Position=0;
            var picture=new BitmapImage();
            picture.BeginInit();picture.CacheOption=BitmapCacheOption.OnLoad;
            picture.CreateOptions=BitmapCreateOptions.IgnoreColorProfile;picture.StreamSource=input;
            if(width>limit||height>limit){
                if(width>height)picture.DecodePixelWidth=limit;else picture.DecodePixelHeight=limit;
            }
            picture.EndInit();picture.Freeze();
            BitmapEncoder encoder=logo?(BitmapEncoder)new PngBitmapEncoder():new JpegBitmapEncoder{QualityLevel=88};
            encoder.Frames.Add(BitmapFrame.Create(picture,null,null,null));
            encoder.Save(output);
            if(output.Length>1536*1024)throw new InvalidDataException();
            return "data:image/"+(logo?"png":"jpeg")+";base64,"+Convert.ToBase64String(output.ToArray());
        }
    }

    static void Keep(Snapshot next,Snapshot old,int i) {
        if(old==null)return;
        next.Revision[i]=old.Revision[i];
        if(i==Tags){next.Year=old.Year;next.Genre=old.Genre;}
        else next.Images[i]=old.Images[i];
    }
    async Task<Snapshot> Fetch(Probe api,LoginSession auth,string path,Snapshot old,CancellationToken ct){
        var listing=new Listing();
        for(int page=0;;page++){
            if(page>=50)throw new InvalidDataException();
            ct.ThrowIfCancellationRequested();
            if(!listing.Page(path,await api.TabletList(auth,path,page*200).ConfigureAwait(false)))break;
        }
        var next=new Snapshot{Complete=true};
        // Each sidecar writes its own index. Publish only once, after both pairs
        // finish, and cap at two downloads per title / four for this window.
        Func<int,Task> part=async i=>{
            ct.ThrowIfCancellationRequested();
            var file=listing.Files[i];
            if(listing.Invalid[i]||(file!=null&&old!=null&&file.Revision==old.Revision[i])){
                Keep(next,old,i);return;
            }
            if(file==null)return;
            try{
                byte[] raw=await api.TabletRead(auth,file.Id,file.Size,i==Tags,file.Matches).ConfigureAwait(false);
                ct.ThrowIfCancellationRequested();
                if(i==Tags)Labels(path.Substring(path.LastIndexOf('/')+1),raw,next);
                else next.Images[i]=Artwork(raw,i);
                next.Revision[i]=file.Revision;
            }catch(Exception){
                ct.ThrowIfCancellationRequested();
                // A malformed label or a single CDN failure must not hide other artwork.
                next.Complete=false;
                Keep(next,old,i);
            }
        };
        await Task.WhenAll(part(Poster),part(Backdrop)).ConfigureAwait(false);
        await Task.WhenAll(part(Tags),part(Logo)).ConfigureAwait(false);
        return next;
    }

    internal async Task Enrich(LoginSession auth,Entry title,CancellationToken ct){
        ct.ThrowIfCancellationRequested();
        if(auth==null||!auth.CanPlay||title==null||!title.Folder||!Probe.Inside(title.Path)||title.Path==Probe.Root)return;
        string path=title.Path;
        Snapshot old;
        lock(gate){
            if(remote.TryGetValue(path,out old)&&DateTime.UtcNow.Ticks-old.Updated<TimeSpan.FromSeconds(old.Complete?60:8).Ticks)return;
            if(!busy.Add(path))return;
        }
        try{
            await Workers.WaitAsync(ct).ConfigureAwait(false);
            try{
                using(var api=new Probe(ct,mock==null?null:mock())){
                    var next=await Fetch(api,auth,path,old,ct).ConfigureAwait(false);
                    ct.ThrowIfCancellationRequested();
                    next.Updated=DateTime.UtcNow.Ticks;
                    lock(gate)remote[path]=next;
                }
            }finally{Workers.Release();}
        }catch(Exception){
            ct.ThrowIfCancellationRequested();
            // Do not surface a web exception or signed URL to the frontend.
        }finally{lock(gate)busy.Remove(path);}
    }

    internal static void Test(){
        var catalog=new TabletCatalog();
        Entry drama=Probe.Item(Probe.Root,Probe.Root+"/示例剧 (2026)",true);
        var card=catalog.Describe(drama);
        if((string)card["title"]!="示例剧"||(string)card["kind"]!="剧集"||
           card["title"]==null)throw new Exception("fallback metadata");
        card["title"]="changed";
        if((string)catalog.Describe(drama)["title"]!="示例剧"||
           (string)catalog.Describe(Probe.Item(Probe.Root+"/动漫",Probe.Root+"/动漫/示例.mp4",false))["kind"]!="动漫"||
           !IsCategory(Probe.Item(Probe.Root,Probe.Root+"/动画片",true)))throw new Exception("classification");
        var data=new Snapshot();
        Labels("测试 (2024)",Encoding.UTF8.GetBytes(@"{""schema"":1,""title"":""测试"",""kind"":""动漫"",""year"":""2024"",""tags"":[""国漫"",""国漫""]}"),data);
        if(data.Genre!="动漫 · 国漫")throw new Exception("metadata");
        string url="https://d.pcs.baidu.com/example";
        foreach(string link in new[]{"https://d.pcs.baidu.com.example.org/","https://u@cdn.baidu.com/","http://cdn.baidu.com:8888/","https://x.baidu.com/?%61ccess_token=bad","https://x.baidu.com/example?x=thetestkey"}){
            try{Probe.TabletRedirect(new Uri(url),link,"thetestkey");}
            catch(InvalidDataException){continue;}
            throw new Exception("unsafe redirect");
        }
        if(Probe.TabletRedirect(new Uri(url),"http://cdn.baidupcs.com/file?q=1","thetestkey").Scheme!="https")
            throw new Exception("cleartext redirect");
#if TABLET_CATALOG_QA
        Task.Run((Func<Task>)TestApi).GetAwaiter().GetResult();
#endif
    }

#if TABLET_CATALOG_QA
    const string Sample="样例 (2025)";
    // Offline protocol fixture. It cannot initiate any network connections.
    sealed class Fixture:HttpMessageHandler {
        internal int Lists,Links,Bodies;
        readonly string[] names={"yingying.json","poster.jpg","backdrop.jpg","logo.png"};
        readonly byte[][] files={
            Encoding.UTF8.GetBytes(@"{""schema"":1,""title"":""样例"",""kind"":""动漫"",""year"":""2025"",""tags"":[""冒险""],""url"":""https://invalid.invalid/""}"),
            Resource("p001.jpg"),Resource("b001.jpg"),LogoBytes()
        };
        static byte[] LogoBytes(){
            var src=System.Windows.Media.Imaging.BitmapSource.Create(20,10,96,96,System.Windows.Media.PixelFormats.Bgra32,null,new byte[800],80);
            var encoder=new PngBitmapEncoder();encoder.Frames.Add(BitmapFrame.Create(src));
            using(var ms=new MemoryStream()){encoder.Save(ms);return ms.ToArray();}
        }
        Json Row(int id){
            return new Json{{"fs_id",id+100},{"size",files[id].Length},{"path",Probe.Root+"/"+Sample+"/"+names[id]},
                {"isdir",0},{"server_mtime",12345},{"dlink","https://d.pcs.baidu.com/"+id}};
        }
        static HttpResponseMessage Reply(object[] rows){
            return new HttpResponseMessage(HttpStatusCode.OK){Content=new StringContent(new JavaScriptSerializer().Serialize(new Json{{"list",rows}}))};
        }
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request,CancellationToken ct){
            var u=request.RequestUri;
            if(u.Host=="pan.baidu.com"&&u.Query.Contains("method=list")){
                Lists++;return Task.FromResult(Reply(new object[]{Row(0),Row(1),Row(2),Row(3)}));
            }
            if(u.Host=="pan.baidu.com"&&u.Query.Contains("method=filemetas")){
                Links++;int id=Int32.Parse(Regex.Match(Uri.UnescapeDataString(u.Query),@"\[(\d+)\]").Groups[1].Value)-100;
                return Task.FromResult(Reply(new object[]{Row(id)}));
            }
            if(u.Host=="d.pcs.baidu.com"&&u.Query.Contains("access_token=fake_test_grant"))
                return Task.FromResult(new HttpResponseMessage(HttpStatusCode.Found){Headers={Location=new Uri("https://edge.baidupcs.com"+u.AbsolutePath)}});
            if(u.Host!="edge.baidupcs.com"||u.Query!="")throw new Exception("forbidden destination");
            Bodies++;int i=Int32.Parse(u.AbsolutePath.Substring(1));var bytes=files[i];
            if((request.Headers.Range==null)!=(i==0))throw new Exception("range");
            var content=new ByteArrayContent(bytes);
            if(i!=0)content.Headers.ContentRange=new ContentRangeHeaderValue(0,bytes.Length-1,bytes.Length);
            return Task.FromResult(new HttpResponseMessage(i==0?HttpStatusCode.OK:HttpStatusCode.PartialContent){Content=content});
        }
    }
    static async Task TestApi(){
        var fixture=new Fixture();
        var catalog=new TabletCatalog(()=>fixture);
        var session=new LoginSession(new RememberedLogin{Access="fake_test_grant"},s=>false);
        var entry=Probe.Item(Probe.Root,Probe.Root+"/"+Sample,true);
        await catalog.Enrich(session,entry,CancellationToken.None);
        await catalog.Enrich(session,entry,CancellationToken.None);
        var card=catalog.Describe(entry);
        if(fixture.Lists!=1||fixture.Links!=4||fixture.Bodies!=4)throw new Exception("API fixture "+fixture.Lists+" "+fixture.Links+" "+fixture.Bodies);
        if((string)card["kind"]!="动漫"||(string)card["genre"]!="动漫 · 冒险")throw new Exception("tag fixture");
        foreach(string key in new[]{"poster","backdrop","logo"})
            if(!((string)card[key]).StartsWith(key=="logo"?"data:image/png;base64,":"data:image/jpeg;base64,"))throw new Exception("art fixture "+key);
        if(card.Values.Any(v=>!(v is string)||v.ToString().Contains("fake_test_grant")||v.ToString().Contains("https://")))throw new Exception("leak");
        foreach(var bad in new[]{"[]",@"{""schema"":1,""title"":""a"",""year"":""2024"",""kind"":""动漫"",""tags"":[""电影""]}",
            @"{""schema"":1,""title"":""a"",""year"":""2024"",""kind"":""动漫"",""tags"":[""https://secret""]}",
            @"{""schema"":1,""title"":""a"",""year"":""2023"",""kind"":""电影"",""tags"":[]}"}){
            try{Labels("a (2024)",Encoding.UTF8.GetBytes(bad),new Snapshot());}catch(Exception){continue;}
            throw new Exception("invalid metadata accepted");
        }
    }
#endif

}

// Share the existing authorization/refresh gate with browsing and playback.
// No download credentials are saved in the catalog or sent to the web view.
internal sealed partial class Probe {
    internal async Task<Json> TabletList(LoginSession auth,string folder,int start) {
        if(!Inside(folder)||folder==Root||start<0||start>=10000)throw new InvalidDataException();
        Json result=null;
        await auth.ReadArtwork(this,async key=>{
            string url=FileApi+"?method=list&access_token="+Enc(key)+"&dir="+Enc(folder)+
                "&order=time&desc=1&start="+start.ToString(CultureInfo.InvariantCulture)+"&limit=200&folder=0";
            result=Parse(Decode(await Send(url).ConfigureAwait(false)));
            Ensure(result,"读取片库资料");
            return "";
        },cancel).ConfigureAwait(false);
        return result;
    }
    internal async Task<byte[]> TabletRead(LoginSession auth,long id,int size,bool metadata,Func<Json,bool> matches) {
        if(id<=0||size<1||size>(metadata?16384:6*1024*1024))throw new InvalidDataException();
        Uri origin=null;
        string credential=null;
        await auth.ReadArtwork(this,async key=>{
            string query="https://pan.baidu.com/rest/2.0/xpan/multimedia?method=filemetas&fsids=%5B"+
                id.ToString(CultureInfo.InvariantCulture)+"%5D&dlink=1&extra=1&access_token="+Enc(key);
            Json result=Parse(Decode(await Send(query).ConfigureAwait(false)));
            Ensure(result,"读取网盘资料");
            var rows=result["list"] as object[];
            if(rows==null||rows.Length!=1||!(rows[0] is Json)||!matches((Json)rows[0]))throw new InvalidDataException();
            string url=Get((Json)rows[0],"dlink");
            if(url.Length>16384||!url.StartsWith("https://d.pcs.baidu.com/",StringComparison.OrdinalIgnoreCase)||
               Regex.IsMatch(url,@"[\s\\#\p{Cc}]")||!Uri.TryCreate(url,UriKind.Absolute,out origin)||
               origin.Host!="d.pcs.baidu.com"||origin.UserInfo!=""||!origin.IsDefaultPort||key.Length==0)throw new InvalidDataException();
            credential=key;
            origin=new Uri(url+(url.Contains("?")?"&":"?")+"access_token="+Enc(key));
            return "";
        },cancel).ConfigureAwait(false);
        // Release the session gate before any content download.
        using(var timeout=CancellationTokenSource.CreateLinkedTokenSource(cancel)){
            timeout.CancelAfter(TimeSpan.FromSeconds(28));
            return await TabletBytes(origin,credential,size,metadata,timeout.Token).ConfigureAwait(false);
        }
    }
    internal static Uri TabletRedirect(Uri from,string location,string key){
        Uri target;
        if(String.IsNullOrWhiteSpace(location)||location.Length>16384||Regex.IsMatch(location,@"[\\#\p{Cc}]")||
           !Uri.TryCreate(from,location,out target)||target.UserInfo!=""||target.Fragment!=""||
           (target.Scheme!="https"&&target.Scheme!="http")||!target.IsDefaultPort)throw new InvalidDataException();
        string host=target.Host;
        if(!Regex.IsMatch(host,@"\A[a-z0-9-]+(?:\.[a-z0-9-]+)+\z")||
           !(host=="baidupcs.com"||host.EndsWith(".baidupcs.com",StringComparison.Ordinal)||
             host.EndsWith(".baidu.com",StringComparison.Ordinal)||host.EndsWith(".baidubce.com",StringComparison.Ordinal)||
             host.EndsWith(".bcebos.com",StringComparison.Ordinal)))throw new InvalidDataException();
        string decoded=Uri.UnescapeDataString(target.PathAndQuery);
        if(decoded.Contains(key)||Regex.IsMatch(decoded,@"(?i)(?:^|[?&;])(?:access_token|refresh_token|client_secret|app_secret|bduss|authorization)(?:=|$)"))
            throw new InvalidDataException();
        // As in LocalHls.media, upgrade a Baidu HTTP Location before any I/O.
        return target.Scheme=="https"?target:new UriBuilder(target){Scheme="https",Port=-1}.Uri;
    }
    async Task<byte[]> TabletBytes(Uri target,string key,int size,bool metadata,CancellationToken ct){
        for(int hop=0;hop<=4;hop++){
            ct.ThrowIfCancellationRequested();
            using(var req=new HttpRequestMessage(HttpMethod.Get,target)){
                req.Headers.TryAddWithoutValidation("User-Agent","pan.baidu.com");
                req.Headers.TryAddWithoutValidation("Accept-Encoding","identity");
                if(!metadata)req.Headers.Range=new RangeHeaderValue(0,size-1);
                using(var response=await http.SendAsync(req,HttpCompletionOption.ResponseHeadersRead,ct).ConfigureAwait(false)){
                    int status=(int)response.StatusCode;
                    if(status==301||status==302||status==303||status==307||status==308){
                        target=TabletRedirect(target,response.Headers.Location.OriginalString,key);
                        continue;
                    }
                    var h=response.Content.Headers;
                    var span=h.ContentRange;
                    if((status!=206&&!(metadata&&status==200))||
                       ((status==206||span!=null)&&(span==null||span.Unit!="bytes"||span.From!=0||span.To!=size-1||span.Length!=size))||
                       (h.ContentLength.HasValue&&h.ContentLength.Value!=size)||
                       h.ContentEncoding.Any(v=>!v.Equals("identity",StringComparison.OrdinalIgnoreCase)))throw new InvalidDataException();
                    if(h.ContentType!=null){
                        string type=h.ContentType.MediaType.ToLowerInvariant();
                        bool binary=Regex.IsMatch(type,@"\A(?:application/(?:octet-stream|download|x-download|force-download)|binary/octet-stream)\z");
                        if(!binary&&!(metadata?Regex.IsMatch(type,@"\A(?:application/(?:json|x-json|[a-z0-9._-]+\+json)|text/(?:json|x-json|plain))\z"):
                            Regex.IsMatch(type,@"\Aimage/(?:jpeg|jpg|png|webp)\z")))throw new InvalidDataException();
                    }
                    using(var input=await response.Content.ReadAsStreamAsync().ConfigureAwait(false))
                    using(ct.Register(input.Dispose)){
                        var bytes=new byte[size];
                        for(int pos=0;pos<size;){
                            int n=await input.ReadAsync(bytes,pos,size-pos,ct).ConfigureAwait(false);
                            if(n==0)throw new EndOfStreamException();
                            pos+=n;
                        }
                        if(await input.ReadAsync(new byte[1],0,1,ct).ConfigureAwait(false)!=0)throw new InvalidDataException();
                        return bytes;
                    }
                }
            }
        }
        throw new InvalidDataException();
    }
}
