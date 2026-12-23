using System;
using System.IO;
using Microsoft.Web.WebView2.Wpf;
using Microsoft.Web.WebView2.Core;
using System.Web.Script.Serialization;
using System.IO.Compression;
using System.Collections.Generic;
using System.Linq;
using System.Threading;
using System.Threading.Tasks;
using System.Net;
using System.Text;
using System.Text.RegularExpressions;
using System.Diagnostics;
using System.Security.Cryptography;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Input;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Media.Imaging;
using System.Reflection;

[assembly:AssemblyTitle("莹莹卫视 · Windows 家庭版")]
[assembly:AssemblyVersion("1.0.0.2")]
[assembly:AssemblyProduct("莹莹卫视")]

internal class Tablet {
    readonly Window w;
    readonly LoginStore store=new LoginStore();
    static LoginStore AppStore(){return new LoginStore(Path.Combine(Path.GetDirectoryName(LoginStore.DefaultPath),"family-app.bin"));}
    static string Demo(){return Path.Combine(AppDomain.CurrentDomain.BaseDirectory,"sample");}
    static int InstallConfig(string folder){
        var doc=Probe.Parse(File.ReadAllText(Path.Combine(folder,"yy-app.json"),Encoding.UTF8));
        var id=Probe.Get(doc,"app_key");var secret=Probe.Get(doc,"secret_key");
        if(doc==null||doc.Count!=2||String.IsNullOrEmpty(id)||String.IsNullOrEmpty(secret)||id==secret||
           !Regex.IsMatch(id,@"\A[A-Za-z0-9_-]{12,128}\z")||!Regex.IsMatch(secret,@"\A[A-Za-z0-9_-]{12,128}\z"))return 5;
        var cfg=AppStore();var prior=cfg.Load();
        if(prior!=null&&(prior.Client!=id||prior.Secret!=secret))return 6;
        var endpoint=Path.Combine(folder,"yy-family.json");
        if(File.Exists(endpoint))Kin.Install(File.ReadAllText(endpoint,Encoding.UTF8));
        if(prior!=null)return prior.Client==id&&prior.Secret==secret?0:6;
        cfg.Save(new RememberedLogin {Client=id,Secret=secret});
        var check=cfg.Load();
        return check.Client==id && check.Secret==secret && String.IsNullOrEmpty(check.Access) && String.IsNullOrEmpty(check.Refresh)?0:7;
    }

    const string Origin="https://shelf.yytv.invalid";
    readonly WebView2 shelf=new WebView2();
    readonly JavaScriptSerializer json=new JavaScriptSerializer{MaxJsonLength=52000000,RecursionLimit=12};
    readonly Dictionary<string,Entry> titles=new Dictionary<string,Entry>();
    readonly Dictionary<string,List<Entry>> queues=new Dictionary<string,List<Entry>>();
    TabletCatalog catalog=new TabletCatalog();
    Kin kin;
    LoginSession login;
    LocalHistory history=new LocalHistory(null);
    Watchbook book=new Watchbook(null);
    Window player;
    bool streamCheck;
    bool closing,done,booted,saveError,persistent;
    readonly bool check;
    readonly string capture;
    CancellationTokenSource work;
    CancellationTokenSource art=new CancellationTokenSource();
    string focus;
    static byte[] Resource(string name){
        using(var input=typeof(Tablet).Assembly.GetManifestResourceStream(name))
        using(var buffer=new MemoryStream()){input.CopyTo(buffer);return buffer.ToArray();}
    }
    static string Key(Entry e){return Kin.Id(e.Path);}
    bool Signed {get{return login!=null&&login.CanPlay;}}
    void Send(object message){
        if(!closing&&shelf.CoreWebView2!=null)shelf.CoreWebView2.PostWebMessageAsJson(json.Serialize(message));
    }
    void Note(string text){Send(new {type="notice",text});}
    void Busy(string text){Send(new {type="busy",text});}
    void Account(){
        Send(new {type="account",signed=Signed,member=kin==null?"":kin.Name,online=kin!=null&&kin.Online,revoked=kin!=null&&kin.Revoked,quality=book.data.quality,autoplay=book.data.autoplay,persistent});
    }
    void InitStore(){
        string dir=Path.GetDirectoryName(LoginStore.DefaultPath);
        string file=kin==null?"resume.bin":kin.LocalFile;
        history=new LocalHistory(persistent?Path.Combine(dir,file):null);
        book=new Watchbook(persistent?Path.Combine(dir,"shelf-"+file):null);
    }
    bool Save(RememberedLogin state){
        if(!persistent)return true;
        if(closing||saveError)return false;
        try{store.Save(state);return true;}catch{saveError=true;w.Dispatcher.BeginInvoke(new Action(()=>Note("本机无法保存授权，关闭后需要重新扫码。")));return false;}
    }
    void StopPlayer(){var p=player;player=null;if(p!=null)p.Close();}
    Tablet(bool test,string file){
        check=test;capture=file;
        w=new Window{Title="莹莹卫视 · 家庭版",Content=shelf,Width=Math.Min(1280,SystemParameters.WorkArea.Width),
            Height=Math.Min(765,SystemParameters.WorkArea.Height),MinWidth=790,MinHeight=525,
            Background=Brushes.Black,WindowStartupLocation=WindowStartupLocation.CenterScreen};
        shelf.DefaultBackgroundColor=System.Drawing.Color.FromArgb(9,9,10);
        w.Loaded+=Start;
        w.Closing+=async (s,e)=>{
            if(done)return;
            if(closing){e.Cancel=true;return;}
            closing=true;art.Cancel();if(work!=null)work.Cancel();StopPlayer();
            if(kin!=null&&!kin.Pending.IsCompleted){
                e.Cancel=true;w.IsEnabled=false;
                await Task.WhenAny(kin.Pending,Task.Delay(3500));done=true;
                await w.Dispatcher.BeginInvoke(new Action(w.Close)).Task;
            }
        };
        w.Closed+=delegate{shelf.Dispose();};
        if(test){w.WindowStartupLocation=WindowStartupLocation.Manual;w.Left=-8000;w.Top=-8000;w.ShowActivated=false;w.ShowInTaskbar=false;}
    }
    async void Start(object sender,RoutedEventArgs args){
        try{
            string folder=Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),"YYTV","Shelf");
            var env=await CoreWebView2Environment.CreateAsync(null,folder);
            if(closing)return;
            var opts=env.CreateCoreWebView2ControllerOptions();opts.IsInPrivateModeEnabled=true;
            await shelf.EnsureCoreWebView2Async(env,opts);if(closing)return;
            var c=shelf.CoreWebView2;
            c.Settings.AreDevToolsEnabled=false;c.Settings.AreDefaultContextMenusEnabled=false;
            c.Settings.AreHostObjectsAllowed=false;c.Settings.IsStatusBarEnabled=false;c.Settings.IsZoomControlEnabled=false;
            c.Settings.IsPasswordAutosaveEnabled=false;c.Settings.IsGeneralAutofillEnabled=false;c.Settings.IsWebMessageEnabled=true;
            c.NewWindowRequested+=(s,e)=>e.Handled=true;
            c.PermissionRequested+=(s,e)=>e.State=CoreWebView2PermissionState.Deny;
            c.DownloadStarting+=(s,e)=>e.Cancel=true;
            c.NavigationStarting+=(s,e)=>e.Cancel=e.Uri!=Origin+"/";
            c.AddWebResourceRequestedFilter("*",CoreWebView2WebResourceContext.All);
            c.WebResourceRequested+=(s,e)=>{
                var req=e.Request;
                string path=req.Uri==Origin+"/"?"tablet.html":req.Uri==Origin+"/tablet.js"?"tablet.js":req.Uri==Origin+"/tablet.css"?"tablet.css":"";
                if(path==""||req.Method!="GET"){e.Response=env.CreateWebResourceResponse(null,404,"Not Found","");return;}
                string mime=path.EndsWith("html")?"text/html":path.EndsWith("css")?"text/css":"application/javascript";
                string h="Content-Type: "+mime+"; charset=utf-8\r\nCache-Control: no-store\r\nX-Content-Type-Options: nosniff\r\n"+
                 "Content-Security-Policy: default-src 'none'; script-src 'self'; style-src 'self' 'unsafe-inline'; img-src data:; base-uri 'none'; form-action 'none'; frame-ancestors 'none'\r\n";
                e.Response=env.CreateWebResourceResponse(new MemoryStream(Resource(path),false),200,"OK",h);
            };
            c.WebMessageReceived+=Message;
            c.Navigate(Origin+"/");
        }catch{if(check)Application.Current.Shutdown(6);else if(!closing){MessageBox.Show(w,"启动片库失败，请检查 WebView2 运行环境。");w.Close();}}
    }
    void Reset(){
        art.Cancel();art=new CancellationTokenSource();catalog=new TabletCatalog();
        titles.Clear();queues.Clear();focus=null;
    }
    static List<Entry> PreviewRows(){
        var rows=new JavaScriptSerializer().Deserialize<List<Dictionary<string,object>>>(Encoding.UTF8.GetString(Resource("art/index.json")).TrimStart('\uFEFF'));
        return rows.Select(o=>Probe.Item(Probe.Root,Probe.Root+"/"+Probe.Get(o,"folder"),true)).Where(t=>t!=null).ToList();
    }
    void Publish(List<Entry> list,bool preview){
        var items=new List<object>();
        foreach(var row in list){
            var key=Key(row);titles[key]=row;
            items.Add(new {id=key,name=row.Display,mark=Mark(key)});
        }
        Account();Send(new {type="list",items,preview});
        var local=catalog;var token=art.Token;
        foreach(var pair in titles)Send(new {type="art",id=pair.Key,info=local.Describe(pair.Value)});
        if(!check&&!preview&&Signed)Enrich(local,login,list,token);
    }
    async void Enrich(TabletCatalog source,LoginSession auth,List<Entry> list,CancellationToken ct){
        try{
            // Keep the order of the shelf but give artwork-free cards the first download slots.
            var pending=new Queue<Entry>(list.OrderBy(e=>String.IsNullOrEmpty(Probe.Get(source.Describe(e),"poster"))?0:1));
            Func<Task> worker=async ()=>{
                while(!ct.IsCancellationRequested&&pending.Count>0){
                    while(player!=null||work!=null)await Task.Delay(350,ct);
                    if(pending.Count==0)return;
                    var e=pending.Dequeue();
                    try{
                        await source.Enrich(auth,e,ct);
                        if(ct.IsCancellationRequested||source!=catalog||closing)return;
                        Send(new {type="art",id=Key(e),info=source.Describe(e)});
                    }catch{if(ct.IsCancellationRequested)return;}
                }
            };
            await Task.WhenAll(worker(),worker());
            if(ct.IsCancellationRequested||closing||source!=catalog)return;
            // Refresh tracked series in the background; first visit only establishes the baseline.
            foreach(var title in list){
                var id=Key(title);var f=book.Info(id);
                while(player!=null||work!=null)await Task.Delay(350,ct);
                if(!title.Folder||f.count==0||f.state=="dropped"||f.state=="done"||queues.ContainsKey(id))continue;
                if(ct.IsCancellationRequested||closing||source!=catalog)return;
                try{
                    using(var api=new Probe(ct)){
                        var rows=await Episodes(api,title,ct);
                        if(!ct.IsCancellationRequested&&source==catalog&&!queues.ContainsKey(id))Index(id,rows);
                    }
                }catch{if(ct.IsCancellationRequested)return;}
            }
        }catch{}
    }
    object Mark(string id){
        var show=titles[id];var f=book.Info(id);var m=kin==null||!kin.Online?null:kin.Get(show.Path);
        var ep=m==null?f.episode:m.episode;
        string label=f.episode==ep?f.label:null;
        List<Entry> list;
        if(ep!=null&&queues.TryGetValue(id,out list)){
            var hit=list.Find(e=>Key(e)==ep);
            if(hit!=null)label=hit.Display;
        }
        int pos=m==null?f.position:m.position,dur=m==null?f.duration:m.duration;
        bool caughtUp=ep!=null&&ep==f.last&&dur>0&&pos>=dur;
        return new {f.state,f.favorite,episode=ep,label,position=pos,duration=dur,caughtUp,
                    f.watched,f.added,f.updated,f.count,f.missing,fresh=f.fresh&&!caughtUp,f.skip,f.noSkip,rev=m==null?0:m.rev};
    }
    void SendMark(string id){if(titles.ContainsKey(id))Send(new {type="mark",id,mark=Mark(id)});}
    async Task Sync(){
        var target=kin;if(target==null)return;
        await target.Read();
        if(closing||target!=kin)return;
        Account();
        if(Signed)foreach(var id in titles.Keys)SendMark(id);
    }
    async Task<List<Entry>> WalkRoot(Probe api,string parent,int depth,CancellationToken ct){
        var result=new List<Entry>();
        foreach(var e in await api.Browse(login,parent)){
            ct.ThrowIfCancellationRequested();
            if(depth<2&&e.Folder&&TabletCatalog.IsCategory(e))result.AddRange(await WalkRoot(api,e.Path,depth+1,ct));
            else result.Add(e);
        }
        return result;
    }
    async Task Load(Probe api,CancellationToken ct){
        if(!Signed){Reset();Publish(PreviewRows(),true);return;}
        Busy("正在读取网盘片库…");
        var entries=await WalkRoot(api,Probe.Root,0,ct);
        ct.ThrowIfCancellationRequested();Reset();Publish(entries,false);book.Save();
        await Sync();
    }
    async Task Login(Probe api,CancellationToken ct,bool remember){
        if(Signed)return;
        var config=AppStore().Load();
        if(config==null)throw new CheckError("缺少家庭应用配置，请重新安装家庭版。");
        var a=await api.Begin(config.Client);ct.ThrowIfCancellationRequested();
        string src="";
        try{var b=await api.Qr(a);if(b!=null)src="data:image/png;base64,"+Convert.ToBase64String(b);}catch{ct.ThrowIfCancellationRequested();}
        Send(new {type="qr",src,code=Probe.Get(a,"user_code")});
        var received=await api.Exchange(config.Client,config.Secret,a,seconds=>Send(new {type="expires",seconds}));
        ct.ThrowIfCancellationRequested();persistent=remember;
        login=new LoginSession(received,Save);Save(received);InitStore();Reset();
        Send(new {type="logged"});Account();await Load(api,ct);
    }
    async Task<List<Entry>> Episodes(Probe api,Entry title,CancellationToken ct){
        if(!title.Folder)return new List<Entry>{title};
        var pending=new Queue<string>();pending.Enqueue(title.Path);
        var result=new List<Entry>();int requests=0;
        while(pending.Count!=0){
            ct.ThrowIfCancellationRequested();
            if(++requests>60)throw new CheckError("作品子目录超过 60 个，请按季整理后重试。");
            string dir=pending.Dequeue();
            var rows=await api.Browse(login,dir);
            foreach(var e in rows){
                if(e.Folder)pending.Enqueue(e.Path);
                else{
                    if(dir!=title.Path)e.Display=dir.Substring(title.Path.Length+1)+" · "+e.Display;
                    result.Add(e);
                }
            }
        }
        return result;
    }
    void Index(string id,List<Entry> rows){
        queues[id]=rows;
        var numbered=rows.Select(x=>Regex.Match(x.Display,@"^(.*)第 (\d{1,4}) 集$")).Where(m=>m.Success);
        int missing=0;
        foreach(var g in numbered.GroupBy(m=>m.Groups[1].Value)){
            var nums=g.Select(m=>int.Parse(m.Groups[2].Value)).Distinct().ToList();
            if(nums.Count>1)missing+=Math.Max(0,nums.Max()-nums.Min()+1-nums.Count);
        }
        string last=rows.Count==0?"":Key(rows.Last());
        book.Index(id,rows.Count,missing,last);SendMark(id);
    }
    int Resume(string id,Entry e){
        var m=kin==null||!kin.Online?null:kin.Get(titles[id].Path);
        return m!=null&&m.episode==Key(e)?m.Resume:history.Resume(e);
    }
    int Preferred(string id,List<Entry> list){
        var m=kin==null||!kin.Online?null:kin.Get(titles[id].Path);
        var f=book.Info(id);var eid=m==null?f.episode:m.episode;
        int n=list.FindIndex(e=>Key(e)==eid);
        if(n<0){int index=list.IndexOf(history.Recent(list));return Math.Max(0,index);}
        bool ended=m!=null?m.position==m.duration:f.duration>0&&f.position>=f.duration;
        return ended&&n+1<list.Count?n+1:n;
    }
    void Detail(string id,int selected){
        var list=queues[id];int n=selected<0?Preferred(id,list):selected;
        Send(new {type="episodes",id,index=n,items=list.Select(e=>new {id=Key(e),label=e.Display,name=e.Name,seconds=Resume(id,e)}).ToArray()});
    }
    async Task Open(Probe api,CancellationToken ct,string id,bool play,int selected,bool restart){
        if(!Signed||!titles.ContainsKey(id))return;
        var title=titles[id];
        Busy(play?"正在准备播放…":"正在读取选集…");
        var list=queues.ContainsKey(id)?queues[id]:await Episodes(api,title,ct);
        ct.ThrowIfCancellationRequested();
        if(list.Count==0)throw new CheckError("没有找到可播放的视频。");
        Index(id,list);focus=id;
        if(play)StopPlayer();
        await Sync();ct.ThrowIfCancellationRequested();
        int n=selected<0?Preferred(id,list):selected;
        if(n<0||n>=list.Count)return;
        if(!play){Detail(id,n);return;}
        await StartEpisode(api,ct,id,n,restart,book.data.quality);
    }
    async Task StartEpisode(Probe api,CancellationToken ct,string id,int n,bool restart,int quality){
        var list=queues[id];var title=titles[id];var e=list[n];var auth=login;
        var profile=book;var journal=history;
        int resume=restart?0:Resume(id,e);
        var mode=profile.Info(id);
        bool detect=title.Folder&&!check&&!mode.noSkip;
        int manual=restart||mode.noSkip?0:mode.skip;
        var metadata=detect?EpisodeMarkers.Load(auth,e,ct):Task.FromResult<EpisodeMarkers>(null);
        var push=kin==null?null:kin.Writer(title.Path,e.Path);
        Action<int,int> save=(pos,length)=>{
            if(check)return;
            journal.Record(e,pos,length);profile.Progress(id,Key(e),e.Display,pos,length);
            if(push!=null)push(pos,length);
        };
        Window view=null;
        Action<int> jump=delta=>{
            if(view==player&&!closing&&work==null&&Math.Abs(delta)<=1)
                Run((p,c)=>Open(p,c,id,true,n+delta,delta==0));
        };
        Action<string> failed=reason=>{
            if(view!=player||closing||work!=null)return;
            StopPlayer();
            if(check)Console.Error.WriteLine("failed quality="+quality+" "+reason);
            if(quality==720){Problem("播放失败",reason);return;}
            int nextQ=quality==0?1080:720;
            Run(async (p,c)=>{
                Busy("正在切换到 "+nextQ+"P…");
                if(kin!=null)await Sync();
                c.ThrowIfCancellationRequested();
                await StartEpisode(p,c,id,n,restart,nextQ);
            });
        };
        string name=title.Folder?title.Display+"  ·  "+e.Display:e.Display;
        if(quality==0){
            Busy("正在打开原画…");
            Original stream=null;
            try{
                using(var start=CancellationTokenSource.CreateLinkedTokenSource(ct)){
                    start.CancelAfter(TimeSpan.FromSeconds(16));stream=await Original.Open(auth,e,start.Token);
                }
                ct.ThrowIfCancellationRequested();
                view=new NativeFilm(stream,null,name,resume,n>0,n+1<list.Count,profile.data.autoplay,jump,save,failed,
                    streamCheck?(Action<bool,string>)((ok,msg)=>{if(ok)Proved("original "+msg);else failed(msg);}):null);
                ((NativeFilm)view).Gate=new EpisodeGate(manual,restart,resume);
            }catch(Exception ex){
                if(stream!=null)stream.Dispose();
                ct.ThrowIfCancellationRequested();
                var issue=ex as CheckError;
                if(check)Console.Error.WriteLine("original source failure "+ex.GetType().Name+" code="+(issue==null?0:issue.Code));
                if(issue!=null&&new[]{-6,110,133,20016,20017,20012,31045}.Contains(issue.Code))throw;
                quality=1080;
            }
        }
        if(view==null){
            Busy("准备 "+quality+"P 播放…");
            var hls=await api.ReadyStream(auth,e.Path,quality,Busy,ct);
            quality=hls.Item1;ct.ThrowIfCancellationRequested();
            if(streamCheck)Console.Error.WriteLine("manifest="+quality);
            var browser=new PlaybackWindow(hls.Item2,null,null,(ok,msg)=>{
                if(ok&&streamCheck&&msg.Contains("音频已解码"))Proved("HLS "+quality+" video+audio");
            });
            browser.SilentCheck=streamCheck;
            browser.SetFilmTitle(name+"  ·  "+quality+"P");
            browser.SetResume(resume,save);
            browser.SetQueue(n>0,n+1<list.Count,profile.data.autoplay,manual,jump);
            browser.Restart=restart;
            browser.SetFallback(failed);
            view=browser;
        }
        Send(new {type="playing",id,index=n});
        Launch(view,id);
        AttachMarkers(view,metadata);
    }
    async void AttachMarkers(Window view,Task<EpisodeMarkers> result){
        try{
            var m=await result;
            if(m==null||view!=player||closing)return;
            var native=view as NativeFilm;
            if(native!=null)native.Gate.Marks=m;
            else ((PlaybackWindow)view).SetMarkers(m);
        }catch{/* A missing optional timing document cannot interrupt playback. */}
    }
    void Problem(string title,string hint){
        if(streamCheck){Console.Error.WriteLine(title);Application.Current.Shutdown(24);return;}
        if(!closing)Send(new {type="problem",title,text=hint});
    }
    void Proved(string detail){
        Console.Error.WriteLine("PASS app-click "+detail);
        w.Dispatcher.BeginInvoke(new Action(()=>Application.Current.Shutdown(0)));
    }
    void Launch(Window view,string id){
        if(streamCheck){view.ShowActivated=false;view.ShowInTaskbar=false;view.WindowStartupLocation=WindowStartupLocation.Manual;view.Left=-9000;view.Top=-9000;}
        player=view;view.Owner=w;
        view.Closed+=async delegate{
            if(view==player)player=null;
            if(closing)return;
            if(kin!=null)await kin.Pending;
            if(closing||player!=null||id==null||focus!=id||!queues.ContainsKey(id))return;
            SendMark(id);Send(new {type="stopped",id,index=Preferred(id,queues[id])});
            Account();shelf.Focus();
        };
        view.Show();
    }

    async void Run(Func<Probe,CancellationToken,Task> action){
        if(closing||work!=null){if(!closing)Note("正在处理，请稍候。");return;}
        var source=work=new CancellationTokenSource();
        try{using(var api=new Probe(source.Token))await action(api,source.Token);}
        catch(OperationCanceledException){if(!closing){if(source.IsCancellationRequested)Note("已取消。");else Problem("连接超时","请检查网络后重试。");}}
        catch(CheckError ex){if(!closing){if(streamCheck)Console.Error.WriteLine("Baidu error "+ex.Code);Problem("暂时无法完成",ex.Message);}}
        catch(Exception ex){
            if(check){Console.Error.WriteLine(ex.GetType().Name);Application.Current.Shutdown(9);}
            else if(!closing)Problem("操作没有完成","请检查网络或重新刷新。");
        }finally{work=null;source.Dispose();if(!closing)Busy("");}
    }
    async Task Boot(Probe api,CancellationToken ct){
        if(streamCheck){
            var state=store.Load();
            if(state==null||String.IsNullOrEmpty(state.Access)){Application.Current.Shutdown(21);return;}
            login=new LoginSession(state,unused=>false);
            if(login.Expired){Application.Current.Shutdown(22);return;}
            var entries=await WalkRoot(api,Probe.Root,0,ct);
            var first=entries.FirstOrDefault();
            if(first==null){Application.Current.Shutdown(23);return;}
            Console.Error.WriteLine("selected=available");
            Publish(new List<Entry>{first},false);
            return;
        }
        if(check){Publish(PreviewRows(),true);return;}
        try{kin=Kin.Restore();}catch{Note("无法恢复家庭关联，请重新输入亲情码。");}
        try{
            var saved=store.Load();
            if(saved!=null){login=new LoginSession(saved,Save);persistent=true;InitStore();}
        }catch{Note("读取本机登录失败，请重新授权。");}
        Account();
        if(Signed){
            try{await Load(api,ct);}
            catch{if(!closing){Publish(new List<Entry>(),false);Note("片库读取失败，请刷新或在账号中重新授权。");}}
        }else {Publish(PreviewRows(),true);await Sync();}
        var timer=new System.Windows.Threading.DispatcherTimer{Interval=TimeSpan.FromSeconds(35)};
        timer.Tick+=async delegate{
            if(closing){timer.Stop();return;}
            if(work!=null||kin==null||player!=null)return;
            try{await Sync();}catch{}
        };timer.Start();
    }
    void Message(object sender,CoreWebView2WebMessageReceivedEventArgs evt){
        if(closing||evt.Source!=Origin+"/")return;
        try{
            string raw=evt.WebMessageAsJson;if(raw==null||raw.Length>2048)return;
            var msg=Probe.Parse(raw);if(msg==null)return;
            string op=Probe.Get(msg,"action"),id=Probe.Get(msg,"id"),value=Probe.Get(msg,"value");
            int n=Probe.Int(msg,"index",-1);
            if(op=="ready"){if(!booted){booted=true;Run(Boot);}return;}
            if(streamCheck){
                if(op=="shown")w.Dispatcher.BeginInvoke(new Action(()=>{if(!closing)shelf.CoreWebView2.ExecuteScriptAsync("document.getElementById('play').click()");}));
                else if(op=="play"&&titles.ContainsKey(id))Run((p,c)=>Open(p,c,id,true,n,true));
                return;
            }
            if(check){
                if(op=="shown")Capture();
                return;
            }
            if(op=="cancel"){if(work!=null)work.Cancel();return;}
            if(op=="verify"){if(!Signed&&work!=null)Process.Start(new ProcessStartInfo(Probe.Verify){UseShellExecute=true});return;}
            if(op=="fullscreen"){
                if(w.WindowStyle==WindowStyle.None){w.WindowStyle=WindowStyle.SingleBorderWindow;w.WindowState=WindowState.Normal;}
                else{w.WindowStyle=WindowStyle.None;w.WindowState=WindowState.Maximized;}
                return;
            }
            if(player!=null){player.Activate();return;}
            if(work!=null){Note("正在处理，请稍候。");return;}
            if(op=="sample"){
                var p=new PlaybackWindow(null,Demo(),null,(ok,s)=>{if(!ok)Note(s);});Launch(p,null);return;
            }
            if(op=="signin"){Run((api,c)=>Login(api,c,value=="yes"));return;}
            if(op=="logout"){
                if(Signed&&MessageBox.Show(w,"退出这台电脑的百度网盘？本机的亲情码关联和进度会保留。","莹莹卫视",MessageBoxButton.YesNo,MessageBoxImage.Question,MessageBoxResult.No)==MessageBoxResult.Yes){
                    art.Cancel();store.Forget();login=null;saveError=false;persistent=false;InitStore();Reset();Publish(PreviewRows(),true);
                }return;
            }
            if(op=="join"&&kin==null&&Regex.IsMatch(value,@"\A[0-9]{8}\z")){
                Run(async (api,c)=>{
                    Busy("正在加入家庭…");kin=await Kin.Pair(value);InitStore();await Sync();
                    Send(new {type="joined"});
                    if(Signed)await Load(api,c);
                });return;
            }
            if(op=="unlink"&&kin!=null){
                if(MessageBox.Show(w,"解除家庭关联并恢复本机独立进度？不会清除网盘登录。","莹莹卫视",MessageBoxButton.YesNo,MessageBoxImage.Question,MessageBoxResult.No)==MessageBoxResult.Yes){
                    kin.Forget();kin=null;InitStore();Account();Send(new {type="joined"});if(Signed)Run(Load);
                }return;
            }
            if(op=="quality"||op=="autoplay"){
                if(op=="quality")book.data.quality=value=="720"?720:value=="1080"?1080:0;
                else book.data.autoplay=value=="yes";
                book.Save();Account();return;
            }
            if(op=="sync"){Run(async (a,c)=>{await Sync();Note(kin!=null&&kin.Online?"进度已更新。":"暂时无法同步。");});return;}
            if(!Signed)return;
            if(op=="refresh"){Run(Load);return;}
            if(!titles.ContainsKey(id))return;
            if(op=="open"||op=="play"){Run((api,c)=>Open(api,c,id,op=="play",n,value=="restart"));return;}
            var info=book.Info(id);
            if(op=="favorite")info.favorite=!info.favorite;
            else if(op=="state"&&new[]{"wish","watching","done","dropped",""}.Contains(value))info.state=value;
            else if(op=="skip"&&n>=0&&n<=480){
                info.skip=n;info.noSkip=value=="off";
            }
            else return;
            book.Save();SendMark(id);if(book.Failed)Note("本机追剧记录暂时无法保存。");
        }catch{Note("操作未完成，请重试。");}
    }
    bool captured;
    async void Capture(){
        if(captured)return;captured=true;
        try{
            await Task.Delay(550);
            string result=await shelf.CoreWebView2.ExecuteScriptAsync(
              "document.querySelectorAll('#rail .poster').length===0 && !document.querySelector('#empty').hidden && document.querySelector('#overlay').hidden && document.querySelector('#cloudLabel').textContent.length>0");
            if(result!="true"){Application.Current.Shutdown(8);return;}
            if(!String.IsNullOrEmpty(capture))using(var f=File.Create(capture))await shelf.CoreWebView2.CapturePreviewAsync(CoreWebView2CapturePreviewImageFormat.Png,f);
            Application.Current.Shutdown(0);
        }catch{Application.Current.Shutdown(7);}
    }
    [STAThread] public static int Main(string[] args){
        try{
            ServicePointManager.SecurityProtocol=SecurityProtocolType.Tls12;
            if(args.Length==2&&args[0]=="--configure-family")return InstallConfig(args[1]);
            if(args.Length==1&&args[0]=="--config-check"){
                var v=AppStore().Load();
                return Kin.Configured()&&v!=null&&!String.IsNullOrWhiteSpace(v.Client)&&!String.IsNullOrWhiteSpace(v.Secret)&&String.IsNullOrEmpty(v.Refresh)&&String.IsNullOrEmpty(v.Access)?0:8;
            }
            if(args.Length==1&&args[0]=="--check"){
                LoginStore.Test();LocalMedia.Test();MediaChecks.Test();Probe.TestLibrary();LocalHistory.Test();Kin.Test();Watchbook.Test();TabletCatalog.Test();Original.Test();EpisodeMarkers.Test();
                if(PreviewRows().Count!=0)throw new Exception("art index");
                return 0;
            }
            var app=new Application();
            bool test=args.Length>0;
            if(test){
                var timer=new System.Windows.Threading.DispatcherTimer{Interval=TimeSpan.FromSeconds(args[0]=="--stream-check"?80:30)};
                timer.Tick+=delegate{timer.Stop();app.Shutdown(2);};timer.Start();
                if(args[0]=="--native-test"){
                    var native=new NativeFilm(null,File.ReadAllBytes(Path.Combine(Demo(),"tracks.mkv")),"原画自检",0,false,false,false,null,null,null,(ok,msg)=>{
                        Console.Error.WriteLine(msg);
                        app.Dispatcher.BeginInvoke(new Action(()=>app.Shutdown(ok?0:12)));
                    });
                    return app.Run(native);
                }
                if(args[0]=="--playback-test"){
                    var sample=new PlaybackWindow(null,Demo(),null,(ok,s)=>{
                        int code=ok&&s.Contains("640 × 360")?0:3;
                        app.Dispatcher.BeginInvoke(new Action(()=>app.Shutdown(code)));
                    });
                    sample.WindowStartupLocation=WindowStartupLocation.Manual;sample.Left=-8000;sample.Top=-8000;sample.ShowActivated=false;sample.ShowInTaskbar=false;return app.Run(sample);
                }
                if(args[0]!="--ui-check"&&args[0]!="--stream-check")return 64;
            }
            var large=new Tablet(test,args.Length>1?args[1]:null);
            large.streamCheck=test&&args[0]=="--stream-check";
            if(large.streamCheck&&args.Length>1)large.book.data.quality=args[1]=="720"?720:args[1]=="hls"?1080:0;
            return app.Run(large.w);
        }catch(Exception err){
            if(args.Length==0)MessageBox.Show("无法打开莹莹卫视，请检查播放器文件和 WebView2。");
            else if(args[0]=="--check")Console.Error.WriteLine(err);
            return 1;
        }
    }
}
