using System;
using System.IO;
using System.Linq;
using System.Collections.Generic;
using System.Runtime.InteropServices;
using System.Threading;
using System.Threading.Tasks;
using System.Text;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Input;
using System.Windows.Threading;
using System.Windows.Forms.Integration;
using System.Diagnostics;
using Ptr=System.IntPtr;

// LibVLC only receives a seekable byte source. It never receives a login, URL, or headers.
internal sealed class NativeFilm : Window {
    [DllImport("kernel32",CharSet=CharSet.Unicode,SetLastError=true)]static extern Ptr LoadLibraryEx(string name,Ptr file,int flags);
    static Ptr runtime;
    const string D="libvlc.dll";
    const CallingConvention C=CallingConvention.Cdecl;
    [UnmanagedFunctionPointer(C)]delegate int Open(Ptr user,out Ptr context,out ulong size);
    [UnmanagedFunctionPointer(C)]delegate Ptr Read(Ptr context,Ptr buffer,UIntPtr size);
    [UnmanagedFunctionPointer(C)]delegate int Seek(Ptr context,ulong offset);
    [UnmanagedFunctionPointer(C)]delegate void Audio(Ptr ctx,Ptr samples,uint count,long pts);
    [StructLayout(LayoutKind.Sequential)]struct Stats{
        internal int bytes;internal float rate;internal int demux;internal float bitrate;
        internal int corrupt,gaps,video,audio,displayed,lost,played,dropped,packets,sent;internal float bandwidth;
    }
    [StructLayout(LayoutKind.Sequential)]struct Track{internal int id;internal Ptr name,next;}
    [DllImport(D,CallingConvention=C)]static extern Ptr libvlc_new(int n,[In,MarshalAs(UnmanagedType.LPArray,ArraySubType=UnmanagedType.LPStr)]string[] args);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_release(Ptr obj);
    [DllImport(D,CallingConvention=C)]static extern Ptr libvlc_media_new_callbacks(Ptr lib,Open open,Read read,Seek seek,Ptr close,Ptr user);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_media_release(Ptr media);
    [DllImport(D,CallingConvention=C)]static extern int libvlc_media_get_stats(Ptr media,out Stats stats);
    [DllImport(D,CallingConvention=C)]static extern Ptr libvlc_media_player_new_from_media(Ptr media);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_media_player_release(Ptr p);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_media_player_set_hwnd(Ptr p,Ptr window);
    [DllImport(D,CallingConvention=C)]static extern int libvlc_media_player_play(Ptr p);
    [DllImport(D,CallingConvention=C)]static extern int libvlc_media_player_get_state(Ptr p);
    [DllImport(D,CallingConvention=C)]static extern long libvlc_media_player_get_length(Ptr p);
    [DllImport(D,CallingConvention=C)]static extern long libvlc_media_player_get_time(Ptr p);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_media_player_set_pause(Ptr p,int paused);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_media_player_set_time(Ptr p,long ms);
    [DllImport(D,CallingConvention=C)]static extern int libvlc_media_player_set_rate(Ptr p,float rate);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_media_player_stop(Ptr p);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_audio_set_callbacks(Ptr p,Audio audio,Ptr pause,Ptr resume,Ptr flush,Ptr drain,Ptr user);
    [DllImport(D,CallingConvention=C)]static extern int libvlc_audio_set_volume(Ptr p,int volume);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_audio_set_mute(Ptr p,int mute);
    [DllImport(D,CallingConvention=C)]static extern int libvlc_audio_get_track(Ptr p);
    [DllImport(D,CallingConvention=C)]static extern Ptr libvlc_audio_get_track_description(Ptr p);
    [DllImport(D,CallingConvention=C)]static extern int libvlc_audio_set_track(Ptr p,int track);
    [DllImport(D,CallingConvention=C)]static extern Ptr libvlc_video_get_spu_description(Ptr p);
    [DllImport(D,CallingConvention=C)]static extern int libvlc_video_get_spu(Ptr p);
    [DllImport(D,CallingConvention=C)]static extern int libvlc_video_set_spu(Ptr p,int track);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_track_description_list_release(Ptr data);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_video_set_key_input(Ptr p,uint enabled);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_video_set_mouse_input(Ptr p,uint enabled);
    [DllImport(D,CallingConvention=C)]static extern void libvlc_video_set_aspect_ratio(Ptr p,string ratio);
    Open open;Read read;Seek seek;Audio audio;
    readonly Original input;
    readonly MemoryStream demo;
    readonly byte[] buf=new byte[256*1024];
    readonly object gate=new object();
    readonly WindowsFormsHost host=new WindowsFormsHost();
    readonly System.Windows.Forms.Panel surface=new System.Windows.Forms.Panel{BackColor=System.Drawing.Color.Black};
    readonly DispatcherTimer timer=new DispatcherTimer{Interval=TimeSpan.FromMilliseconds(250)};
    readonly Stopwatch clock=Stopwatch.StartNew();
    readonly StackPanel bottom=new StackPanel{Background=new SolidColorBrush(Color.FromRgb(18,20,23))};
    long lastMove;
    int preferredSub=-1;
    System.Drawing.Point cursor;
    readonly Slider bar=new Slider{Minimum=0,Maximum=1,IsMoveToPointEnabled=true,Focusable=false};
    readonly Slider level=new Slider{Width=82,Maximum=100,IsMoveToPointEnabled=true,Focusable=false};
    readonly TextBlock stamp=new TextBlock{VerticalAlignment=VerticalAlignment.Center,Foreground=Brushes.White};
    readonly TextBlock info=new TextBlock{VerticalAlignment=VerticalAlignment.Center,Foreground=Brushes.Aquamarine,TextTrimming=TextTrimming.CharacterEllipsis};
    readonly bool probe;
    readonly Action<string> fallback;
    readonly Action<bool,string> report;
    readonly Action<int,int> save;
    readonly Action<int> jump;
    readonly bool canNext,canPrev,autoplay;
    readonly int start;
    static int volume=72;static bool muted;static float speed=1f;static DateTime until=DateTime.MaxValue;
    Ptr lib,media,player;
    volatile bool ended,readError;
    int pcm,signal;
    bool dragging,ready,finished,started,paused,switching,switched,seekIssued;
    long t,d,changedAt;
    int last=-100;
    Button toggle,mute,rate,aspect,skipButton;
    internal EpisodeGate Gate=new EpisodeGate(0,true,0);
    internal NativeFilm(Original source,byte[] fixture,string name,int resume,bool prev,bool next,bool auto,Action<int> change,Action<int,int> progress,Action<string> fail,Action<bool,string> check=null){
        input=source;demo=fixture!=null?new MemoryStream(fixture,false):null;
        canPrev=prev;canNext=next;autoplay=auto;start=resume;save=progress;jump=change;fallback=fail;report=check;probe=check!=null;
        Title=name+"  ·  莹莹卫视";Width=Math.Min(1260,SystemParameters.WorkArea.Width);Height=Math.Min(770,SystemParameters.WorkArea.Height);
        MinWidth=790;MinHeight=450;Background=Brushes.Black;WindowStartupLocation=WindowStartupLocation.CenterScreen;
        FontFamily=new FontFamily("Microsoft YaHei UI");FontSize=14;
        if(probe){ShowActivated=false;ShowInTaskbar=false;WindowStartupLocation=WindowStartupLocation.Manual;Left=-9000;Top=-9000;}
        var root=new DockPanel();Content=root;
        DockPanel.SetDock(bottom,Dock.Bottom);root.Children.Add(bottom);
        var upper=new DockPanel{Margin=new Thickness(14,8,14,4)};bottom.Children.Add(upper);
        skipButton=Add(upper,"重看片头",KeepSection);
        skipButton.Visibility=Visibility.Collapsed;DockPanel.SetDock(skipButton,Dock.Right);
        upper.Children.Add(stamp);stamp.Margin=new Thickness(0,0,15,0);
        info.Margin=new Thickness(15,0,0,0);DockPanel.SetDock(info,Dock.Right);upper.Children.Add(info);info.Text="原画加载中…";
        upper.Children.Add(bar);
        var row=new WrapPanel{Margin=new Thickness(10,0,10,9),HorizontalAlignment=HorizontalAlignment.Center};bottom.Children.Add(row);
        if(prev)Add(row,"上一集",()=>Move(-1));
        toggle=Add(row,"暂停",Pause);
        if(next)Add(row,"下一集",()=>Move(1));
        mute=Add(row,muted?"取消静音":"音量",()=>Volume(volume,!muted));level.Value=volume;row.Children.Add(level);
        level.ValueChanged+=(s,e)=>{if(!ended&&!probe)Volume((int)level.Value,false);};
        rate=Add(row,speed+"×",()=>Menu(rate,new[]{"0.5×","0.75×","1×","1.25×","1.5×","1.75×","2×"},i=>{speed=(i+2)*.25f;libvlc_media_player_set_rate(player,speed);rate.Content=speed+"×";}));
        Button a=null,b=null,z=null;
        a=Add(row,"音轨",()=>Tracks(a,false));b=Add(row,"字幕",()=>Tracks(b,true));
        string[] ratios={"适应","16:9","4:3","2.35:1"};
        aspect=Add(row,"适应",()=>Menu(aspect,ratios,i=>{aspect.Content=ratios[i];libvlc_video_set_aspect_ratio(player,new string[]{null,"16:9","4:3","235:100"}[i]);}));
        z=Add(row,"定时",()=>Menu(z,new[]{"15 分钟","30 分钟","60 分钟","取消定时"},i=>{until=i==3?DateTime.MaxValue:DateTime.Now.AddMinutes(i==0?15:i==1?30:60);z.Content=i==3?"定时":until.ToString("HH:mm");}));
        Add(row,"全屏",Full);Add(row,"返回",Close);
        host.Child=surface;root.Children.Add(host);
        bar.PreviewMouseLeftButtonDown+=(s,e)=>dragging=true;
        bar.AddHandler(UIElement.MouseLeftButtonUpEvent,new MouseButtonEventHandler((s,e)=>{if(dragging){dragging=false;Go((long)bar.Value);}}),true);
        bar.LostMouseCapture+=(s,e)=>{if(dragging){dragging=false;Go((long)bar.Value);}};
        surface.DoubleClick+=(s,e)=>Full();surface.MouseWheel+=(s,e)=>level.Value+=e.Delta>0?5:-5;
        PreviewKeyDown+=(s,e)=>{
            if(ended||player==Ptr.Zero)return;
            lastMove=clock.ElapsedMilliseconds;
            switch(e.Key){
              case Key.Enter:if(Gate.Undo||Gate.Warning>0){KeepSection();break;}Pause();break;
              case Key.Space:Pause();break;
              case Key.F:case Key.F11:Full();break;
              case Key.Escape:if(WindowStyle==WindowStyle.None)Full();else Close();break;
              case Key.M:Volume(volume,!muted);break;
              case Key.Left:Go(t-10000);break;
              case Key.Right:Go(t+10000);break;
              case Key.Up:level.Value+=5;break;
              case Key.Down:level.Value-=5;break;
              case Key.N:Move(1);break;case Key.P:Move(-1);break;default:return;
            }e.Handled=true;
        };
        Loaded+=(s,e)=>Start();timer.Tick+=(s,e)=>Tick();
        Closing+=(s,e)=>{if(!ended){Save();Release();}};
    }
    Button Add(Panel row,string label,Action a){
        var x=new Button{Content=label,Padding=new Thickness(10,6,10,6),BorderThickness=new Thickness(0),Focusable=false,Margin=new Thickness(3,1,3,1),Foreground=Brushes.White,Background=new SolidColorBrush(Color.FromRgb(44,46,50))};
        var template=new ControlTemplate(typeof(Button));
        var corner=new FrameworkElementFactory(typeof(Border));corner.SetValue(Border.CornerRadiusProperty,new CornerRadius(11));
        corner.SetBinding(Border.BackgroundProperty,new System.Windows.Data.Binding("Background"){RelativeSource=System.Windows.Data.RelativeSource.TemplatedParent});
        var text=new FrameworkElementFactory(typeof(ContentPresenter));text.SetValue(ContentPresenter.MarginProperty,new Thickness(12,6,12,6));corner.AppendChild(text);template.VisualTree=corner;x.Template=template;
        x.MouseEnter+=(s,e)=>x.Background=new SolidColorBrush(Color.FromRgb(65,74,77));x.MouseLeave+=(s,e)=>x.Background=new SolidColorBrush(Color.FromRgb(44,46,50));
        x.Click+=(s,e)=>{if(!ended&&player!=Ptr.Zero)a();};row.Children.Add(x);return x;
    }
    void Menu(Button anchor,string[] labels,Action<int> apply){
        var menu=new ContextMenu{PlacementTarget=anchor,Placement=System.Windows.Controls.Primitives.PlacementMode.Top};
        for(int i=0;i<labels.Length;i++){int id=i;var opt=new MenuItem{Header=labels[id]};opt.Click+=(s,e)=>{if(!ended)apply(id);};menu.Items.Add(opt);}
        menu.IsOpen=true;
    }
    List<int> Tracks(Button anchor,bool sub){
        var ids=new List<int>();var labels=new List<string>();
        var head=sub?libvlc_video_get_spu_description(player):libvlc_audio_get_track_description(player);
        int current=sub?libvlc_video_get_spu(player):libvlc_audio_get_track(player);
        try{
            for(Ptr p=head;p!=Ptr.Zero&&ids.Count<64;){
                var node=(Track)Marshal.PtrToStructure(p,typeof(Track));p=node.next;
                if(!sub&&node.id<0)continue;
                int len=0;while(node.name!=Ptr.Zero&&len<300&&Marshal.ReadByte(node.name,len)!=0)len++;
                byte[] b=new byte[len];if(len>0)Marshal.Copy(node.name,b,0,len);
                string label=Encoding.UTF8.GetString(b).ToLowerInvariant();
                if(sub&&node.id>=0&&(label.Contains("简体")||label.Contains("简中")||label.Contains("chs")||label.Contains("hans")||
                  (preferredSub<0&&(label.Contains("中")||label.Contains("chinese")||label.Contains("zho")||label.Contains("chi")))))preferredSub=node.id;
                ids.Add(node.id);labels.Add((current==node.id?"✓  ":"")+(node.id<0?"关闭字幕":len==0?(sub?"字幕 ":"音轨 ")+ids.Count:Encoding.UTF8.GetString(b)));
            }
        }finally{if(head!=Ptr.Zero)libvlc_track_description_list_release(head);}
        if(anchor!=null){
            if(!ids.Any(i=>i>=0))Menu(anchor,new[]{sub?"片源无内嵌字幕":"片源无可用音轨"},i=>{});
            else Menu(anchor,labels.ToArray(),i=>{if(sub)libvlc_video_set_spu(player,ids[i]);else libvlc_audio_set_track(player,ids[i]);});
        }
        return ids;
    }
    void Full(){
        lastMove=clock.ElapsedMilliseconds;bottom.Visibility=Visibility.Visible;
        bool full=WindowStyle==WindowStyle.None;
        WindowState=WindowState.Normal;WindowStyle=full?WindowStyle.SingleBorderWindow:WindowStyle.None;
        if(!full)WindowState=WindowState.Maximized;
    }
    void Move(int n){
        if(jump==null||switching||(n>0?!canNext:!canPrev))return;
        switching=true;Save();jump(n);
    }
    void Volume(int v,bool quiet){
        if(player==Ptr.Zero||probe)return;
        volume=v;muted=quiet;mute.Content=muted?"取消静音":"音量";
        libvlc_audio_set_volume(player,volume);libvlc_audio_set_mute(player,muted?1:0);
    }
    void Pause(){
        if(finished){if(jump!=null)jump(0);return;}
        paused=!paused;libvlc_media_player_set_pause(player,paused?1:0);
        toggle.Content=paused?"播放":"暂停";if(paused)Save();changedAt=clock.ElapsedMilliseconds;
    }
    void KeepSection(){
        int target=Gate.Keep();skipButton.Visibility=Visibility.Collapsed;
        if(target>=0)Go(target);
    }
    void Go(long target,bool automatic=false){
        if(d<=0||player==Ptr.Zero||ended)return;
        if(!automatic)Gate.Seek(target);
        target=Math.Max(0,Math.Min(d-200,target));libvlc_media_player_set_time(player,target);changedAt=clock.ElapsedMilliseconds;
    }
    void Save(){
        if(ready&&save!=null&&d>0&&t>0){
            last=(int)(t/1000);int length=(int)((d+999)/1000);
            try{save(finished?length:Math.Min(last,length-1),length);}catch{}
        }
    }
    void Fail(string reason){
        if(ended||switching)return;switching=true;timer.Stop();
        if(probe)report(false,reason);else if(fallback!=null)Dispatcher.BeginInvoke(new Action(()=>{if(!ended)fallback(reason);}));
    }
    static string Time(long ms){var s=TimeSpan.FromMilliseconds(Math.Max(0,ms));return ((int)s.TotalHours>0?((int)s.TotalHours)+":":"")+s.ToString(@"mm\:ss");}
    void Tick(){
        if(ended||player==Ptr.Zero||switching)return;
        long now=clock.ElapsedMilliseconds;
        if(!probe&&WindowStyle==WindowStyle.None){
            var nowAt=System.Windows.Forms.Cursor.Position;
            if(nowAt!=cursor||bottom.IsMouseOver||dragging||paused||!ready||finished)lastMove=now;
            cursor=nowAt;
            bottom.Visibility=now-lastMove<3500?Visibility.Visible:Visibility.Collapsed;
        }
        int state=libvlc_media_player_get_state(player);
        long pos=libvlc_media_player_get_time(player),len=libvlc_media_player_get_length(player);
        if(len>0)d=len;
        Stats st;libvlc_media_get_stats(media,out st);
        if(pos>=0&&pos!=t){t=pos;changedAt=now;}
        if(state==7||readError){Fail(readError?"原文件分段读取失败":"原画解码器未能打开本集");return;}
        if(d>0&&state==3&&!seekIssued){
            seekIssued=true;
            if(start>0&&start*1000L<d-1000)Go(start*1000L,true);
        }
        if(!started&&st.displayed>=2){
            started=true;
            if(!probe){
                Volume(volume,muted);
                if(speed!=1)libvlc_media_player_set_rate(player,speed);
                }
            var subs=Tracks(null,true);
            if(preferredSub>=0)libvlc_video_set_spu(player,preferredSub);
            else if(libvlc_video_get_spu(player)<0&&subs.Any(n=>n>=0))libvlc_video_set_spu(player,subs.First(n=>n>=0));
            if(!probe&&start>0)lastMove=now;
            if(probe&&demo==null&&subs.Any(n=>n>=0)&&libvlc_video_get_spu(player)<0){
                libvlc_video_set_spu(player,subs.First(n=>n>=0));
            }
        }
        if(started&&t>0&&st.audio>0&&(st.played>0||pcm>0)){

            ready=true;
            if(probe&&pcm>0&&st.displayed>=5&&t>=(demo!=null?600:8000)){
                if(demo!=null&&signal==0)return;
                if(demo!=null&&!switched){
                    var choices=Tracks(null,false);var subs=Tracks(null,true);
                    if(choices.Count<2||!subs.Any(x=>x>=0)){Fail("原画样片音轨或字幕缺失");return;}
                    if(libvlc_audio_set_track(player,choices[1])!=0||libvlc_video_set_spu(player,subs.First(x=>x>=0))!=0){Fail("原画样片切轨失败");return;}
                    switched=true;Interlocked.Exchange(ref pcm,0);Interlocked.Exchange(ref signal,0);Go(3200);return;
                }
                if(demo!=null&&(t<3350||libvlc_audio_get_track(player)!=Tracks(null,false).Last()||libvlc_video_get_spu(player)<0))return;
                timer.Stop();report(true,"video="+st.displayed+" audio="+st.audio+" PCM="+pcm+" signal="+signal+" timeMs="+t+" tracks="+Tracks(null,false).Count+" subs="+Tracks(null,true).Count(x=>x>=0)+" subtitlesOn="+(libvlc_video_get_spu(player)>=0));return;
            }
        }
        if(!ready&&now>25000){Fail(started?"未能解出原画音轨":"原画加载超时");return;}
        if(!probe&&started&&!ready&&t>0&&now>8500&&!paused){Fail("原画音轨暂不可用");return;}
        if(!paused&&!finished&&ready&&now-changedAt>20000){Fail("原画播放中断");return;}
        bool skipEnd=false;
        if(!probe&&ready&&state==3&&!dragging&&!paused&&!finished&&pos>=0){
            long target=Gate.Step(t,d,speed,now);
            if(target>0&&target<d)Go(target,true);
            else if(target>0&&target==d){skipEnd=true;libvlc_media_player_set_pause(player,1);}
        }
        if(!finished&&!paused&&!dragging&&(Gate.Undo||Gate.Warning>0)){
            skipButton.Content=Gate.Undo?"已跳片头 · 重看":"还剩 "+Gate.Warning+" 秒 · 保留片尾";
            skipButton.Visibility=Visibility.Visible;lastMove=now;bottom.Visibility=Visibility.Visible;
        }else skipButton.Visibility=Visibility.Collapsed;
        if((state==6||skipEnd)&&!finished){
            if(!ready||(!skipEnd&&d>0&&t<d-4500)){Fail("原画播放提前中断");return;}
            finished=true;t=d;Save();toggle.Content="重播";
            if(autoplay&&canNext){Move(1);return;}
        }
        if(!probe&&until<=DateTime.Now){until=DateTime.MaxValue;if(!paused&&!finished)Pause();}
        if(ready&&!paused&&!finished&&Math.Abs((int)(t/1000)-last)>=12)Save();
        stamp.Text=Time(t)+"  /  "+Time(d);
        info.Text=finished?"本集已结束":paused?"已暂停":ready?(now-changedAt>1800?"正在缓冲…":"原画"):"原画加载中…";
        bar.Maximum=Math.Max(1,d);if(!dragging)bar.Value=t;
    }
    void Start(){
        if(ended||lib!=Ptr.Zero)return;
        try{
            if(runtime==Ptr.Zero)runtime=LoadLibraryEx(Path.Combine(AppDomain.CurrentDomain.BaseDirectory,@"vlc\libvlc.dll"),Ptr.Zero,8);
            if(runtime==Ptr.Zero)throw new InvalidOperationException();
            var args=new[]{"--quiet","--ignore-config","--no-video-title-show","--no-sub-autodetect-file","--no-plugins-cache","--no-osd","--file-caching=900","--network-caching=1600","--sub-language=zh,chi,zho,chs,cht","--audio-language=zh,chi,zho,eng","--stats","--avcodec-hw=any"};
            lib=libvlc_new(args.Length,args);if(lib==Ptr.Zero)throw new InvalidOperationException();
            open=delegate(Ptr user,out Ptr ctx,out ulong size){
                ctx=Ptr.Zero;size=0;
                try{lock(gate){
                    if(ended)return -1;
                    size=(ulong)(input==null?demo.Length:input.Length);
                    if(input!=null)return input.Seek(0)?0:-1;
                    demo.Position=0;return 0;
                }}catch{return -1;}
            };
            read=(ctx,dst,n)=>{
                try{lock(gate){
                    if(ended)return new Ptr(-1);
                    int count=(int)Math.Min((ulong)buf.Length,n.ToUInt64());
                    int got=input==null?demo.Read(buf,0,count):input.Read(buf,count);
                    if(got<0)readError=true;
                    if(got>0)Marshal.Copy(buf,0,dst,got);return new Ptr(got);
                }}catch{readError=true;return new Ptr(-1);}
            };
            seek=(ctx,offset)=>{
                try{lock(gate){
                    if(ended||offset>Int64.MaxValue)return -1;
                    if(input!=null)return input.Seek((long)offset)?0:-1;
                    if(offset>(ulong)demo.Length)return -1;demo.Position=(long)offset;return 0;
                }}catch{return -1;}
            };
            media=libvlc_media_new_callbacks(lib,open,read,seek,Ptr.Zero,Ptr.Zero);
            if(media==Ptr.Zero)throw new InvalidOperationException();
            player=libvlc_media_player_new_from_media(media);if(player==Ptr.Zero)throw new InvalidOperationException();
            libvlc_media_player_set_hwnd(player,surface.Handle);
            libvlc_video_set_key_input(player,0);libvlc_video_set_mouse_input(player,0);
            if(probe){
                audio=(ctx,samples,count,pts)=>{if(count>0){
                        Interlocked.Increment(ref pcm);
                        for(int i=0;i<count&&i<512;i+=4){
                            int sample=Marshal.ReadInt16(samples,i*2);
                            if(sample>16||sample< -16){Interlocked.Increment(ref signal);break;}
                        }
                    }};
                libvlc_audio_set_callbacks(player,audio,Ptr.Zero,Ptr.Zero,Ptr.Zero,Ptr.Zero,Ptr.Zero);
            }else Volume(volume,muted);
            if(libvlc_media_player_play(player)!=0)throw new InvalidOperationException();
            timer.Start();
        }catch{Fail("无法启动原画解码器");}
    }
    void Release(){
        if(ended)return;ended=true;timer.Stop();if(input!=null)input.Dispose();
        if(player!=Ptr.Zero){libvlc_media_player_stop(player);libvlc_media_player_release(player);player=Ptr.Zero;}
        if(media!=Ptr.Zero){libvlc_media_release(media);media=Ptr.Zero;}
        if(lib!=Ptr.Zero){libvlc_release(lib);lib=Ptr.Zero;}
        if(demo!=null)demo.Dispose();host.Dispose();GC.KeepAlive(this);
    }
}
