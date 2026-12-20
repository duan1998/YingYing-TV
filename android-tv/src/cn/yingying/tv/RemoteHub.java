package cn.yingying.tv;
import android.app.*;
import android.content.*;
import android.media.*;
import android.os.*;
import android.view.KeyEvent;
import android.widget.Toast;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.net.ssl.KeyManager;
import org.json.*;
import cn.yingying.wire.Lan;

/** Companion is opt-in. No listeners in the background, no playback URLs or Baidu credentials on the wire. */
final class RemoteHub implements LanServer.Endpoint {
    private final MainActivity tv;
    private final SharedPreferences prefs;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final ExecutorService lifecycle=Executors.newSingleThreadExecutor(),indexer=Executors.newSingleThreadExecutor();
    private volatile boolean active,pairing;
    private volatile int cycle;
    private volatile LanServer server;
    private volatile String ip="";
    private TvSheet setup,approval,check,tracePanel;
    private final AtomicBoolean reviewing=new AtomicBoolean();
    private static final String[] TAGS={"","wish","watching","done","dropped"},LABELS={"","想看","在追","看完","弃剧"};
    private volatile int catalog;
    private volatile String lastScan="";
    private volatile String lastMedia="";
    private final Map<String,List<Library.Episode>> episodes=new ConcurrentHashMap<String,List<Library.Episode>>();
    private static LanServer.Notice fail(String s){return new LanServer.Notice(s);}
    RemoteHub(MainActivity tv){
        this.tv=tv;prefs=tv.getSharedPreferences("yy_companion_v1",Context.MODE_PRIVATE);
    }
    void start(){
        active=true;
        if(prefs.getBoolean("enabled",false)&&!prefs.getString("allowed","").isEmpty())launch(false);
    }
    void stop(){
        active=false;pairing=false;cycle++;catalog++;episodes.clear();ui.removeCallbacks(periodic);
        if(approval!=null)approval.dismiss();
        if(setup!=null)setup.dismiss();
        if(check!=null)check.dismiss();
        if(tracePanel!=null)tracePanel.dismiss();
        shut();
    }
    void destroy(){indexer.shutdownNow();lifecycle.shutdownNow();}
    void forget(){
        if(Looper.myLooper()!=Looper.getMainLooper()){
            ui.post(new Runnable(){public void run(){forget();}});return;
        }
        prefs.edit().clear().apply();cycle++;pairing=false;catalog++;
        episodes.clear();lastMedia="";ui.removeCallbacks(periodic);shut();
        if(approval!=null)approval.dismiss();
        if(setup!=null)setup.dismiss();
    }
    private void shut(){
        final LanServer old=server;server=null;
        if(old!=null)lifecycle.execute(new Runnable(){public void run(){old.close();}});
    }
    void settings(){
        if(Build.VERSION.SDK_INT<23){toast("配对需要 Android 6 或更高版本");return;}
        if(server!=null){panel();return;}
        toast("正在自检本机加密连接…");launch(true);
    }
    private void toast(String s){Toast.makeText(tv,s,Toast.LENGTH_SHORT).show();}
    private LanServer checkedServer(int generation)throws Exception{
        String saved=prefs.getString("identity",prefs.getString("allowed","").isEmpty()?TvIdentity.EC:TvIdentity.LEGACY);
        Set<String> candidates=new LinkedHashSet<String>();
        if(TvIdentity.LEGACY.equals(saved)||TvIdentity.RSA.equals(saved))candidates.add(saved);
        candidates.add(TvIdentity.EC);candidates.add(TvIdentity.RSA);
        boolean tested=false;
        for(String alias:candidates){
            if(!active||generation!=cycle)throw new InterruptedException();
            LanServer test=null;
            try{
                TvIdentity cert=new TvIdentity(alias);
                test=new LanServer(new KeyManager[]{cert},cert.cert,RemoteHub.this);
                tested=true;
                test.selfCheck();
                TvTrace.note("PAIR_READY",0,0,0,0);
                if(!active||generation!=cycle)throw new InterruptedException();
                // A phone pin belongs only to the identity it originally confirmed.
                if(!alias.equals(saved)&&!prefs.getString("allowed","").isEmpty()){
                    prefs.edit().remove("allowed").remove("device").remove("enabled").putString("identity",alias).apply();
                }else prefs.edit().putString("identity",alias).apply();
                return test;
            }catch(java.net.BindException busy){throw fail("遥控端口被占用，请退出莹莹卫视后重新打开");}
            catch(Exception error){if(test!=null)test.close();}
        }
        throw fail(tested?"本机加密连接自检失败，暂不能配对。请检查设备日期。":"未能初始化遥控密钥或监听服务，请检查设备日期和网络");
    }
    private void launch(final boolean show){
        final int generation=++cycle;
        lifecycle.execute(new Runnable(){public void run(){
            try{
                if(!active||generation!=cycle)return;
                ip=Lan.localIP();
                if(server==null){
                    LanServer opened=checkedServer(generation);
                    if(!show&&prefs.getString("allowed","").isEmpty()){
                        opened.close();throw fail("遥控身份已更新，请打开「手机遥控」重新配对");
                    }
                    server=opened;
                    if(!active||generation!=cycle){server=null;opened.close();return;}
                }
                ui.post(new Runnable(){public void run(){if(show&&active&&generation==cycle&&server!=null)panel();}});
            }catch(Exception e){
                String message=e instanceof LanServer.Notice?e.getMessage():"手机遥控暂不可用，请检查本机密钥库和局域网";
                if(active&&generation==cycle)TvTrace.note("PAIR_ERROR",TvTrace.kind(e),0,0,0);
                ui.post(()->{if(active&&generation==cycle)Toast.makeText(tv,message,Toast.LENGTH_LONG).show();});
            }
        }});
    }
    private void panel(){
        if(setup!=null&&setup.isShowing()||server==null)return;
        pairing=true;
        String prev=prefs.getString("device","");
        setup=new TvSheet(tv,"手机遥控")
            .pairing(server.code,ip.isEmpty()?"请检查无线网络":ip)
            .setMessage("加密连接自检通过。手机连上同一局域网后，在「莹莹遥控」输入配对码，再到电视上确认。"
            +"\n\n"+(prev.isEmpty()?"尚未配对":"已配对   "+prev+"，确认新手机会替换旧设备")
            +"\n关闭此窗口即停止新配对。已配对手机仍可在本应用打开时浏览片库和控制播放。")
            .action(DialogInterface.BUTTON_NEGATIVE,"返回",null)
            .action(DialogInterface.BUTTON_NEUTRAL,"解除配对并关闭",(d,which)->{forget();toast("配对已解除");});
        setup.setOnDismissListener(new DialogInterface.OnDismissListener(){public void onDismiss(DialogInterface d){
            pairing=false;
            if(prefs.getString("allowed","").isEmpty())shut();
        }});
        setup.show();
    }
    public String approve(final String address,final String model)throws Exception{
        final int generation=cycle;
        if(!active||!pairing||!reviewing.compareAndSet(false,true))throw fail("请先在电视打开「手机遥控」，每次仅配对一台");
        final CountDownLatch done=new CountDownLatch(1);
        final String[] value={null};
        try{
            ui.post(new Runnable(){public void run(){
                if(!active||!pairing||generation!=cycle||done.getCount()==0){done.countDown();return;}
                approval=new TvSheet(tv,"允许此手机控制电视？")
                    .setMessage(model+"     "+address+"\n仅在你刚刚发起配对时允许。会替换已有手机的连接权限。")
                    .action(DialogInterface.BUTTON_NEGATIVE,"拒绝",null)
                    .action(DialogInterface.BUTTON_POSITIVE,"允许配对",new DialogInterface.OnClickListener(){public void onClick(DialogInterface d,int which){
                        if(!active||!pairing||cycle!=generation||done.getCount()==0)return;
                        String token=Lan.randomToken();
                        try{
                            if(prefs.edit().putBoolean("enabled",true).putString("device",model)
                               .putString("allowed",Lan.digest(token.getBytes("UTF-8"))).commit()){
                                value[0]=token;TvTrace.note("PAIR_OK",0,0,0,0);toast("已配对 "+model);setup.dismiss();
                            }
                        }catch(Exception ignored){}
                        done.countDown();
                    }});
                approval.setOnDismissListener(new DialogInterface.OnDismissListener(){public void onDismiss(DialogInterface d){done.countDown();}});
                approval.show();
            }});
            if(!done.await(32,TimeUnit.SECONDS)||value[0]==null)throw fail("电视未确认配对，请重试");
            return value[0];
        }finally{
            done.countDown();
            ui.post(new Runnable(){public void run(){if(approval!=null)approval.dismiss();reviewing.set(false);}});
        }
    }
    public boolean accepts(String token)throws Exception{
        return active&&prefs.getBoolean("enabled",false)&&Lan.same(prefs.getString("allowed",""),Lan.digest(token.getBytes("UTF-8")));
    }
    public void install(InputStream in,int count)throws Exception{
        if(!onUi(new Callable<Boolean>(){public Boolean call(){return tv.inLibrary()&&tv.hasWindowFocus();}}))
            throw fail("请先将电视停在莹莹卫视片库首页");
        TvUpgrade.receive(tv,in,count);
    }
    private <T>T onUi(final Callable<T> call)throws Exception{
        final int generation=cycle;
        FutureTask<T> task=new FutureTask<T>(new Callable<T>(){public T call()throws Exception{
            if(!active||generation!=cycle)throw fail("电视暂不可用");
            return call.call();
        }});
        ui.post(task);
        try{return task.get(5,TimeUnit.SECONDS);}
        catch(ExecutionException e){if(e.getCause() instanceof LanServer.Notice)throw (LanServer.Notice)e.getCause();throw e;}
        finally{task.cancel(false);}
    }
    private final Runnable periodic=new Runnable(){public void run(){
        if(!active||tv.library==null)return;
        if(tv.inLibrary()&&!tv.temporary())catalogChanged();
        else ui.postDelayed(this,600000);
    }};
    void catalogChanged(){
        episodes.clear();lastScan="";
        ui.removeCallbacks(periodic);ui.postDelayed(periodic,1200000L);
        final List<Library.Show> shows=tv.visibleShows;
        if(shows==null||tv.vault==null)return;
        final int pass=++catalog;
        final Vault current=tv.vault;
        final AuthSession grant=current.session;
        if(grant==null||!grant.signedIn()||tv.temporary())return;
        indexer.execute(new Runnable(){public void run(){
            int seen=0,found=0;
            for(Library.Show item:tv.history.follow(shows)){
                if(!active||pass!=catalog||current.session!=grant||tv.vault!=current)return;
                try{
                    List<Library.Episode> eps=Library.episodes(grant.access,item);
                    if(eps.isEmpty())continue;
                    synchronized(current){
                        if(!active||pass!=catalog||current.session!=grant||tv.vault!=current)return;
                        int before=tv.history.stats(item).updates;
                        tv.history.indexed(item,eps);
                        if(tv.history.stats(item).updates>before)found++;
                        episodes.put(item.path,eps);seen++;
                    }
                }catch(Exception unavailable){if(Thread.currentThread().isInterrupted())return;}
            }
            final int changes=found;lastScan=seen>0?"本次已比对 "+seen+" 部在追影片":"";
            ui.post(new Runnable(){public void run(){
                if(!active||pass!=catalog||tv.vault!=current||tv.library==null)return;
                tv.library.trackingChanged();
                if(changes>0&&tv.inLibrary())toast(changes+" 部在追影片有更新");
            }});
        }});
    }
    private static final class Session {
        final Vault vault;
        final AuthSession grant;
        final List<Library.Show> shows;
        final Library.Show item;
        final int stamp;
        Session(Vault v,List<Library.Show> data,Library.Show show,int generation){
            vault=v;grant=v.session;shows=data;item=show;stamp=generation;
        }
    }
    private void valid(Session c)throws LanServer.Notice{
        if(!active||tv.vault!=c.vault||c.vault.session!=c.grant||!c.grant.signedIn()||c.stamp!=catalog)
            throw fail("片库正刷新，请稍后再试");
    }
    static String id(Library.Show item)throws Exception{return Lan.digest(item.path.getBytes("UTF-8")).substring(0,32);}
    private Session snapshot(String key)throws Exception{
        if(tv.library==null||tv.visibleShows==null||tv.vault==null||tv.vault.session==null||!tv.vault.session.signedIn())
            throw fail("请先在设备打开已授权的影库");
        Library.Show item=null;
        if(!key.isEmpty()){
            for(Library.Show s:tv.visibleShows)if(id(s).equals(key)){item=s;break;}
            if(item==null)throw fail("片库有变化，请刷新");
        }
        return new Session(tv.vault,tv.visibleShows,item,catalog);
    }
    private int progress(History.Entry h){return h==null||h.duration<=0?0:(int)Math.min(100,100L*h.position/h.duration);}
    private JSONObject state(final Session c)throws Exception{
        JSONArray data=new JSONArray();
        for(Library.Show s:c.shows){
            Art.Meta meta=Art.get(tv,s);
            History.Entry entry=tv.history.get(s);
            int tag=Math.max(0,Arrays.asList(TAGS).indexOf(tv.history.status(s)));
            data.put(new JSONObject().put("id",id(s)).put("title",meta.title).put("folder",s.path.substring(s.path.lastIndexOf('/')+1))
                .put("genre",meta.genre).put("summary",meta.summary).put("rating",meta.rating).put("year",meta.year)
                .put("cast",meta.cast).put("director",meta.director).put("initials",meta.initials)
                .put("movie",MediaTags.film(s,meta.genre))
                .put("progress",progress(entry)).put("last",entry==null?"":entry.title)
                .put("time",entry==null?0:entry.time).put("badge",tv.history.badge(s))
                .put("favorite",tv.history.favorite(s)).put("tag",LABELS[tag]));
        }
        final JSONArray rows=data;
        return onUi(new Callable<JSONObject>(){public JSONObject call()throws Exception{
            valid(c);
            boolean video=tv.video!=null&&!tv.demoMode;
            int position=0,duration=0;
            if(video&&tv.ready)try{position=tv.video.getCurrentPosition();duration=tv.video.getDuration();}catch(Exception ignored){}
            return new JSONObject().put("shows",rows).put("playing",video).put("paused",video&&tv.askedToPause)
                .put("now",video?tv.nowPlaying:"").put("position",Math.max(0,position)).put("duration",Math.max(0,duration))
                .put("quality",tv.phoneQuality()).put("original",tv.rules.streamQuality()==PlayRules.ORIGINAL)
                .put("auto",tv.rules.autoplay).put("temporary",tv.temporary())
                .put("sleep",tv.rules.timer()).put("status",lastScan);
        }});
    }
    private JSONObject poster(Library.Show item)throws Exception{
        String filename=Art.get(tv,item).poster;
        if(filename.isEmpty()||!filename.matches("[a-zA-Z0-9_.-]{1,120}"))throw fail("该片尚无海报");
        File cache=new File(tv.getCacheDir(),"yyart_"+filename);
        try(InputStream in=cache.isFile()?new FileInputStream(cache):tv.getAssets().open("art/"+filename)){
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] b=new byte[8192];int n;
            while((n=in.read(b))!=-1){if(n+bytes.size()>2100000)throw fail("海报较大");bytes.write(b,0,n);}
            return new JSONObject().put("jpeg",android.util.Base64.encodeToString(bytes.toByteArray(),android.util.Base64.NO_WRAP));
        }
    }
    private static boolean keyAllowed(int n){
        switch(n){
            case KeyEvent.KEYCODE_DPAD_CENTER:case KeyEvent.KEYCODE_ENTER:case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_DPAD_LEFT:case KeyEvent.KEYCODE_DPAD_RIGHT:case KeyEvent.KEYCODE_DPAD_UP:case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:case KeyEvent.KEYCODE_MEDIA_PAUSE:case KeyEvent.KEYCODE_MEDIA_PLAY:
            case KeyEvent.KEYCODE_MEDIA_NEXT:case KeyEvent.KEYCODE_MEDIA_PREVIOUS:case KeyEvent.KEYCODE_MEDIA_REWIND:
            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD:case KeyEvent.KEYCODE_MENU:case KeyEvent.KEYCODE_VOLUME_DOWN:
            case KeyEvent.KEYCODE_VOLUME_UP:return true;
            default:return false;
        }
    }
    private void control(int n)throws Exception{
        if(!keyAllowed(n)||(!tv.inLibrary()&&(tv.video==null||tv.demoMode)))throw fail("请先回到片库或播放页");
        if(n==KeyEvent.KEYCODE_VOLUME_DOWN||n==KeyEvent.KEYCODE_VOLUME_UP){
            AudioManager mgr=(AudioManager)tv.getSystemService(Context.AUDIO_SERVICE);
            mgr.adjustStreamVolume(AudioManager.STREAM_MUSIC,n==KeyEvent.KEYCODE_VOLUME_UP?AudioManager.ADJUST_RAISE:AudioManager.ADJUST_LOWER,AudioManager.FLAG_SHOW_UI);
        }else if(n==KeyEvent.KEYCODE_BACK&&tv.hasWindowFocus())tv.onBackPressed();
        else{
            tv.remoteKey(new KeyEvent(KeyEvent.ACTION_DOWN,n));
            tv.remoteKey(new KeyEvent(KeyEvent.ACTION_UP,n));
        }
    }
    public JSONObject command(final String op,final String key,final int n)throws Exception{
        final Session c=onUi(new Callable<Session>(){public Session call()throws Exception{return snapshot(key);}});
        if(op.equals("state"))return state(c);
        if(op.equals("diag"))return new JSONObject().put("text",report(c));
        final Library.Show item=c.item;
        if(item!=null&&op.equals("poster")){JSONObject art=poster(item);valid(c);return art;}
        if(item!=null&&(op.equals("episodes")||op.equals("play")||op.equals("play30"))){
            List<Library.Episode> cached=episodes.get(item.path);
            if(cached==null||op.equals("episodes")){
                cached=Library.episodes(c.grant.access,item);
                if(cached==null||cached.isEmpty())throw fail("本片暂无可用正片");
                valid(c);episodes.put(item.path,cached);
            }
            final List<Library.Episode> queue=cached;
            final int preferred=tv.history.preferred(item,queue);
            if(op.equals("episodes")){
                JSONArray list=new JSONArray();
                for(Library.Episode ep:queue)list.put(new JSONObject().put("title",ep.title).put("progress",progress(tv.history.episode(ep))));
                valid(c);
                return new JSONObject().put("items",list).put("selected",Math.max(0,preferred));
            }
            final int which=n==-1?preferred:n;
            if(which<0||which>=queue.size())throw fail("请重新选择集数");
            return onUi(new Callable<JSONObject>(){public JSONObject call()throws Exception{
                valid(c);
                if(!tv.hasWindowFocus()||(!tv.inLibrary()&&tv.video==null)||tv.demoMode)throw fail("请先关闭电视上的弹窗或返回首页");
                if(!tv.temporary())tv.history.indexed(item,queue);
                if(op.equals("play30"))tv.remoteOptions(tv.rules.quality,tv.rules.autoplay,30);
                tv.rules.interaction();
                tv.startEpisode(item,queue,which,false);
                return new JSONObject();
            }});
        }
        return onUi(new Callable<JSONObject>(){public JSONObject call()throws Exception{
            valid(c);
            if(pairing||reviewing.get()||(check!=null&&check.isShowing()))throw fail("请先关闭电视上的对话框");
            if(op.equals("key"))control(n);
            else if(op.equals("tag")&&item!=null&&n>=0&&n<TAGS.length){
                tv.history.status(item,TAGS[n]);tv.publishFollows();tv.library.trackingChanged();
            }else if(op.equals("favorite")&&item!=null&&(n==0||n==1)){
                tv.history.favorite(item,n==1);tv.library.trackingChanged();
            }else if(!tv.hasWindowFocus())throw fail("请先关闭电视上的对话框");
            else if(op.equals("quality")&&(n==720||n==1080))tv.remoteOptions(n,tv.rules.autoplay,-2);
            else if(op.equals("auto")&&(n==0||n==1))tv.remoteOptions(tv.rules.quality,n==1,-2);
            else if(op.equals("sleep")&&(n==0||n==-1||n==30||n==60||n==90))tv.remoteOptions(tv.rules.quality,tv.rules.autoplay,n);
            else if(op.equals("refresh")&&tv.inLibrary())tv.connect(c.grant,c.vault.remembered,false);
            else throw fail("这个操作当前不可用");
            return new JSONObject();
        }});
    }
    void inspectExo(String summary){lastMedia=summary==null?"":summary;}
    void inspect(MediaPlayer media){
        try{
            int tracks=0,subs=0;
            String codec="";
            MediaPlayer.TrackInfo[] list=media.getTrackInfo();
            if(list!=null)for(MediaPlayer.TrackInfo track:list){
                int type=track.getTrackType();
                if(type==MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)tracks++;
                if(PlayTracks.caption(type))subs++;
                if(Build.VERSION.SDK_INT>=23&&type==MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_VIDEO){
                    MediaFormat fmt=track.getFormat();
                    if(fmt!=null&&fmt.containsKey(MediaFormat.KEY_MIME))codec="  "+fmt.getString(MediaFormat.KEY_MIME);
                }
            }
            int w=media.getVideoWidth(),h=media.getVideoHeight();
            lastMedia="最近播放流    "+(w>0&&h>0?w+"×"+h:"分辨率未报告")+codec+"    音轨 "+tracks+"    独立字幕轨 "+subs;
        }catch(RuntimeException unavailable){lastMedia="当前播放器未报告轨道信息";}
    }
    private String report(Session c)throws Exception{
        String quota="未能读取容量";
        try{quota=Baidu.space(c.grant.access);}catch(Exception ignored){}
        valid(c);
        int seen=0,multi=0,gaps=0;
        for(Library.Show show:c.shows){
            WatchIndex.Info stats=tv.history.stats(show);
            if(stats.count>0)seen++;
            multi+=stats.duplicates;if(!stats.gaps.isEmpty())gaps++;
        }
        MediaCodecList codecs=new MediaCodecList(MediaCodecList.REGULAR_CODECS);
        boolean avc=false,hevc=false;
        for(MediaCodecInfo ci:codecs.getCodecInfos()){
            if(ci.isEncoder())continue;
            for(String type:ci.getSupportedTypes()){
                if(type.equalsIgnoreCase("video/avc"))avc=true;
                if(type.equalsIgnoreCase("video/hevc"))hevc=true;
            }
        }
        return "莹莹卫视 1.0.24    ·    Android "+Build.VERSION.RELEASE
            +"\n百度网盘    "+quota
            +"\n本机授权    "+(c.grant.canRenew()?"可按需续期":"当前有效，届时可能需扫码")
            +"\n片库    "+c.shows.size()+" 部，已记录集数 "+seen+" 部"
            +"\n已检查的目录    疑似缺集 "+gaps+" 部，额外片源 "+multi+" 个"
            +"\n本机解码器    H.264 "+(avc?"可用":"未报告")+"    H.265 "+(hevc?"可用":"未报告")
            +"\n手机遥控    "+(server==null?"关闭":prefs.getString("device","等待配对"))
            +(lastMedia.isEmpty()?"":"\n"+lastMedia)
            +(lastScan.isEmpty()?"":"\n"+lastScan)
            +"\n\n家庭管理    可配对、检查新版和处理协助请求。也可以用莹莹遥控在局域网传入安装包。";
    }
    private void traceSettings(){
        if(tracePanel!=null&&tracePanel.isShowing())return;
        final boolean on=TvTrace.enabled();
        tracePanel=new TvSheet(tv,"电脑日志")
            .setMessage(TvTrace.status()+"\n\n在本应用打开时，配好的电脑可通过局域网自动读取播放和遥控故障记录。"+
                "包括集序号、画质、耗时和错误类型。跳转失败时记录协议、端口和域名后缀。不会发送片名、文件路径、播放链接或账号信息。"+
                "\n\n仅向已配置的电脑同步手动标记「在追」的剧目编号。临时试看、未记住登录、离线片库或超过 30 部时暂停同步。编号不写入日志。"+
                "\n\n本机最多保留 192 条，电脑保留最近 7 天。关闭后清除电视上的记录，停止传输。")
            .action(DialogInterface.BUTTON_NEGATIVE,"返回",null);
        if(TvTrace.available())tracePanel.action(DialogInterface.BUTTON_POSITIVE,on?"关闭并清除":"开启电脑日志",(d,which)->{
            TvTrace.change(!on);tv.publishFollows();toast(on?"已关闭，电视日志已清除":"已开启电脑日志");
        });
        if(DeskFallback.available())
            tracePanel.action(DialogInterface.BUTTON_NEUTRAL,"播放协助",(d,which)->desktopSettings());
        tracePanel.show();
    }
    private void desktopSettings(){
        final boolean on=DeskFallback.enabled();
        new TvSheet(tv,"家庭电脑协助播放")
            .setMessage(DeskFallback.status()+"\n\n电视优先直连百度网盘。遇到分片跳转异常时，可让家里的电脑用已登录的网盘账号取同一集的分片。"+
                "\n\n电脑须开机并运行播放协助。文件路径、画质和分片号只通过加密连接传送，路径不写入日志。关闭后只用电视直连。")
            .action(DialogInterface.BUTTON_NEGATIVE,"返回",null)
            .action(DialogInterface.BUTTON_POSITIVE,on?"关闭协助":"开启协助",(d,which)->{
                DeskFallback.change(!on);toast(on?"已关闭电脑协助":"已开启电脑协助");
            }).show();
    }
    void diagnostics(){
        if(check!=null&&check.isShowing())return;
        final TvSheet current=check=new TvSheet(tv,"检测与更新")
            .setMessage("正在读取网盘容量、片库记录和本机解码器…")
            .action(DialogInterface.BUTTON_NEGATIVE,"返回",null)
            .action(8,"家庭管理",(d,which)->tv.family.show())
            .action(DialogInterface.BUTTON_NEUTRAL,"电脑日志",(d,which)->traceSettings())
            .action(DialogInterface.BUTTON_POSITIVE,"检查片库",null);
        current.getButton(DialogInterface.BUTTON_POSITIVE).setEnabled(false);
        current.show();
        final Session session;
        try{session=snapshot("");}catch(Exception unavailable){current.setMessage("请先在电视端连接百度网盘");return;}
        current.getButton(DialogInterface.BUTTON_POSITIVE).setOnClickListener(v->{
            v.setEnabled(false);
            current.getButton(DialogInterface.BUTTON_NEGATIVE).requestFocus();
            indexer.execute(()->{
                int success=0,duplicates=0,missing=0,failed=0,visited=0;
                StringBuilder issues=new StringBuilder();
                for(Library.Show item:session.shows){
                    if(!active||current!=check||!scanning||visited>=100)break;
                    visited++;
                    try{
                        valid(session);
                        List<Library.Episode> files=Library.episodes(session.grant.access,item);
                        synchronized(session.vault){
                            valid(session);
                            if(files.isEmpty())throw new IOException();
                            tv.history.indexed(item,files);
                            episodes.put(item.path,files);
                        }
                        WatchIndex.Info stats=tv.history.stats(item);success++;
                        duplicates+=stats.duplicates;
                        if(!stats.gaps.isEmpty())missing++;
                        if(issues.length()<320&&(stats.duplicates>0||!stats.gaps.isEmpty()))
                            issues.append("\n").append(item.title).append("  ").append(stats.gaps.isEmpty()?"":"疑似缺集 "+stats.gaps)
                               .append(stats.duplicates>0?"  额外片源 "+stats.duplicates:"");
                    }catch(Exception error){
                        failed++;if(issues.length()<320)issues.append("\n").append(item.title).append("  未能读取正片");
                        if(error instanceof LanServer.Notice||error instanceof SessionFlow.Expired||error instanceof SessionFlow.ScanRequired)break;
                    }
                    final String progress="已检查 "+visited+" / "+Math.min(session.shows.size(),100)+"，按返回可停止";
                    ui.post(()->{if(current.isShowing())current.setMessage(progress);});
                    try{Thread.sleep(300);}catch(InterruptedException ex){return;}
                }
                final String summary="检查 "+visited+" / "+session.shows.size()+" 部    读到正片 "+success+" 部    未读到 "+failed+" 部"
                    +"\n疑似缺集 "+missing+" 部    额外片源 "+duplicates+" 个\n仅比对文件名和剧集编号，未改动网盘。"
                    +(session.shows.size()>100?"单次最多检查前 100 部。":"")+issues;
                ui.post(()->{if(current.isShowing()){
                    current.setMessage(summary);v.setEnabled(true);if(tv.library!=null)tv.library.trackingChanged();
                }});
            });
        });
        scanning=true;current.setOnDismissListener(d->scanning=false);
        new Thread("yy-check"){public void run(){
            String text;
            try{text=report(session);}catch(Exception error){text="暂时无法获取完整状态，请回到首页后重试。";}
            final String result=text;
            ui.post(new Runnable(){public void run(){if(current.isShowing()){
                current.setMessage(result);current.getButton(DialogInterface.BUTTON_POSITIVE).setEnabled(true);
            }}});
        }}.start();
    }
    private volatile boolean scanning;
}
