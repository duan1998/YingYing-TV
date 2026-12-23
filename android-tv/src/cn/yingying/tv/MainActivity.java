package cn.yingying.tv;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.graphics.*;
import android.graphics.drawable.*;
import android.media.MediaPlayer;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.util.TypedValue;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.util.Locale;
import java.util.List;
import static cn.yingying.tv.TvTone.*;

public final class MainActivity extends Activity {
    static class Problem extends Exception { Problem(String text){super(text);} }
    private float unit;
    private boolean touchScreen,phoneMode,landscapePlayer;
    private final GrantScreen grantScreen=new GrantScreen();
    private PlayerTouch playerTouch;
    private FrameLayout root;
    private TextView notice,overlay;
    private EditText id,secret;
    Thread loading;
    private PlaybackSource server;
    VideoView video;
    volatile Vault vault;
    private AuthSession configured;
    private boolean invalidConfig;
    private static final Object AUTH_GATE=new Object();
    private boolean firstFrame;
    boolean ready,askedToPause;
    private boolean foreground,previewAtOpen;
    private BitmapCaptions bitmapCaptions;
    boolean demoMode;
    private boolean home;
    RemoteHub remoteHub;
    FamilyCenter family;
    private Button sample;
    volatile int epoch;
    private int videoWidth,videoHeight;
    // The installed phone app expects a numeric resolution and appends "P".
    int phoneQuality(){
        int requested=rules.streamQuality();
        if(requested!=PlayRules.ORIGINAL)return requested;
        return videoWidth>0&&videoHeight>0?videoHeight:1080;
    }
    private Handler handler;
    LibraryView library;
    History history;
    PlayRules rules;
    private PlayOptions options;
    private EpisodeSkip episodeSkip;
    private volatile Thread markerReader;
    private TextView skipNotice;
    private int skipAction;
    private String keepCreditsFor;
    private boolean jumpedIntro;
    private Handler timerHandler;
    private boolean openingStream,buffering;
    private int lastPosition;
    private PlayScrub scrub;
    private PlaySubtitles external;
    private final CaptionPreference captionPreference=new CaptionPreference();
    private MediaPlayer media;
    private TextView captions;
    private String selectedSubtitle;
    private boolean renderingFile,choosingFile,importExpired;
    private int appliedRate=100;
    private int delayMs,lastTrail=-1,pendingSeek=-1,importPos;
    private boolean importPaused;
    private long lastKeyAt;
    private static final int PICK_SUBS=1056;
    private final Runnable tick=new Runnable(){
        public void run(){
            if(video==null||!ready||demoMode||completed)return;
            int pos=video.getCurrentPosition(),duration=video.getDuration();
            if(renderingFile&&external!=null)cue(external.at(pos-delayMs));
            boolean running=foreground&&firstFrame&&options==null&&!askedToPause&&!buffering
                    &&(playerTouch==null||!playerTouch.scrubbing())&&video.isPlaying();
            int action=EpisodeSkip.NONE;
            if(running&&episodeSkip!=null){
                if(episodeSkip.pending())tryIntro(video,pos,duration);
                action=episodeSkip.update(pos,duration,appliedRate,SystemClock.elapsedRealtime());
                if(action==EpisodeSkip.FINISH){finishEpisode(pos,duration);return;}
                if(action==EpisodeSkip.SKIP_CREDITS){
                    seekStart=lastPosition=episodeSkip.afterCredits();
                    seekGuard=SystemClock.elapsedRealtime()+10000;
                    video.seekTo(seekStart);
                    action=EpisodeSkip.NONE;
                }
            }
            skipNotice(action);
            handler.postDelayed(this,renderingFile?180:action!=EpisodeSkip.NONE?250:500);
        }
    };
    private PlayRules.Settings playbackSettings(Library.Show show,Library.Episode episode){
        String genre=show==null?"":Art.get(this,show).genre;
        return new PlayRules.Settings(rules,show==null?null:show.path,
                EpisodeSkip.series(show,episode,queue==null?0:queue.size(),genre),
                show!=null&&MediaTags.anime(show,genre));
    }
    private void tryIntro(VideoView view,int position,int duration){
        if(episodeSkip==null||!episodeSkip.pending())return;
        int target=episodeSkip.startAt(position,duration);
        if(target==0)return;
        jumpedIntro=true;seekStart=lastPosition=target;
        seekGuard=SystemClock.elapsedRealtime()+10000;
        view.seekTo(target);
    }
    private void skipNotice(int action){
        if(action==skipAction||skipNotice==null)return;
        skipAction=action;
        if(action==EpisodeSkip.NONE){skipNotice.setVisibility(View.GONE);return;}
        String confirm=touchScreen?"点此":"按确定";
        skipNotice.setText(action==EpisodeSkip.UNDO?"已跳过片头   ·   "+confirm+"重看":
                action+" 秒后跳过片尾   ·   "+confirm+"保留");
        skipNotice.setVisibility(View.VISIBLE);
    }
    private void manualSeek(int target){
        skipNotice(EpisodeSkip.NONE);
        if(episodeSkip!=null&&video!=null){
            episodeSkip.manual(target,video.getDuration());
            if(episodeSkip.keepingTail())keepCreditsFor=queue.get(index).path;
        }
    }
    private void keepScene(){
        if(!ready||video==null||episodeSkip==null||options!=null||!foreground)return;
        rules.interaction();
        if(skipAction==EpisodeSkip.UNDO){
            jumpedIntro=false;seekStart=lastPosition=episodeSkip.replayAt();seekFromTouch(seekStart);
            info("重看片头");
        }else if(skipAction>0){
            episodeSkip.preserveTail();keepCreditsFor=queue.get(index).path;
            skipNotice(EpisodeSkip.NONE);info("本集保留片尾");
        }
    }
    private PlayMarks marks(){return new PlayMarks(history.store,playing==null?null:history.progressKey(playing.path));}
    private void resumePlayback(VideoView v){
        if(!foreground||v!=video){askedToPause=true;return;}
        v.start();
        if(v instanceof OriginalPlayerView){
            if(rules.speed!=appliedRate){
                try{((OriginalPlayerView)v).speed(rules.speed);appliedRate=rules.speed;}
                catch(RuntimeException unsupported){toast("当前片源不支持该倍速。");}
            }
            return;
        }
        if(demoMode||media==null||rules.speed==appliedRate)return;
        if(Build.VERSION.SDK_INT<23){toast("此系统不支持倍速播放。");return;}
        try{media.setPlaybackParams(media.getPlaybackParams().setSpeed(rules.speed/100f));appliedRate=rules.speed;}
        catch(RuntimeException failure){
            if(rules.speed!=100)toast("当前片源不支持该倍速，已尝试原速播放。");
            try{media.setPlaybackParams(media.getPlaybackParams().setSpeed(1f));appliedRate=100;}catch(RuntimeException ignored){}
        }
    }
    private void toast(String msg){Toast.makeText(this,msg,Toast.LENGTH_SHORT).show();}
    Library.Show playing;
    List<Library.Episode> queue;
    int index=-1,seekStart;
    private boolean completed;
    private long seekGuard;
    String nowPlaying="";
    private final Runnable checkpoint=new Runnable(){
        public void run(){if(video!=null&&!demoMode){remember(false);handler.postDelayed(this,5000);}}
    };
    private void remember(){remember(true);}
    private void remember(boolean flush){
        if(demoMode||video==null||!ready||!firstFrame||completed||playing==null||queue==null||index<0||index>=queue.size())return;
        try{
            int pos=video.getCurrentPosition(),duration=video.getDuration();
            if(seekStart>0&&pos+5000<seekStart&&SystemClock.elapsedRealtime()<seekGuard)return;
            if(pos>0){
                lastPosition=pos;
                if(!previewAtOpen&&!rules.preview){
                    history.save(playing,queue.get(index),pos,duration,false);
                    family.watch.checkpoint(pos,duration,false,flush,SystemClock.elapsedRealtime());
                    if(pos>=1000&&(lastTrail<0||Math.abs(pos-lastTrail)>=180000)){
                        marks().save(false,queue.get(index),pos);lastTrail=pos;
                    }
                }
            }
        }catch(RuntimeException ignored){}
    }
    @Override public void onTrimMemory(int level){
        super.onTrimMemory(level);if(level>=TRIM_MEMORY_RUNNING_LOW)Art.trim();
    }

    @Override protected void onCreate(Bundle state){
        super.onCreate(null);
        android.content.res.Configuration cfg=getResources().getConfiguration();
        touchScreen=(cfg.uiMode & android.content.res.Configuration.UI_MODE_TYPE_MASK)!=android.content.res.Configuration.UI_MODE_TYPE_TELEVISION
            &&(getPackageManager().hasSystemFeature("android.hardware.touchscreen")
                ||cfg.touchscreen==android.content.res.Configuration.TOUCHSCREEN_FINGER);
        phoneMode=TvSheet.handset(this);
        TvTrace.install(getApplicationContext());
        DeskFallback.install(getApplicationContext());
        history=new History(this);
        rules=new PlayRules(getSharedPreferences("yy_options",MODE_PRIVATE),PlayRules.ORIGINAL);
        timerHandler=new Handler();
        displayMode(false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        root=new FrameLayout(this){
            @Override protected void dispatchDraw(Canvas canvas){
                super.dispatchDraw(canvas);
                if(rules.night&&!demoMode)canvas.drawColor(video==null?0x5c000000:0x1e000000);
            }
        };
        root.setBackgroundColor(BLACK);
        setContentView(root);
        handler=new Handler();
        remoteHub=new RemoteHub(this);
        // Retire the previous opt-in independently of device pairing and the personal vault.
        android.content.SharedPreferences oldReceive=getSharedPreferences("family-receive",MODE_PRIVATE);
        if(!oldReceive.getAll().isEmpty())oldReceive.edit().clear().apply();
        family=new FamilyCenter(this);
        restore();
    }
    // Read-only counters for local ADB diagnostics. No links, titles or account data.
    @Override public void dump(String prefix,java.io.FileDescriptor fd,java.io.PrintWriter out,String[] args){
        if(args!=null)for(String arg:args)if("yy-player".equals(arg)){
            out.println(prefix+"YY driveArt "+PanArt.status());
            out.println(prefix+"YY screen="+(video!=null?"player":openingStream?"loading":inLibrary()?"library":"panel")
                +" options="+(options!=null)+" qrCapture="+grantScreen.canCapture(foreground)+" grantAway="+grantScreen.away()+" "+(library==null?"":library.focusState()));
            if(rules!=null)out.println(prefix+"YY autoSkip="+rules.autoSkip+" preview="+rules.preview
                    +" autoplay="+rules.autoplay+" jumped="+jumpedIntro+" action="+skipAction
                    +(episodeSkip==null?"":" "+episodeSkip.status())+(options==null?"":" "+options.status()));
            if(video!=null){
                out.println(prefix+"YY engine="+(video instanceof OriginalPlayerView?"exo":"system")
                    +" episodeIndex="+index+" quality="+rules.streamQuality()+" size="+videoWidth+"x"+videoHeight
                    +" ready="+ready+" frame="+firstFrame+" playing="+video.isPlaying()+" pos="+video.getCurrentPosition()
                    +" duration="+video.getDuration()+" preview="+rules.preview
                    +" captionVisible="+(captions!=null&&captions.isShown()));
                if(video instanceof OriginalPlayerView)out.println(prefix+"YY "+((OriginalPlayerView)video).counters());
            }
            return;
        }
        super.dump(prefix,fd,out,args);
    }
    // Change the orientation of the same activity. The live session, selection
    // and player must survive transitions between the library and the film.
    private void displayMode(boolean player){
        landscapePlayer=player;
        android.util.DisplayMetrics m=getResources().getDisplayMetrics();
        float narrow=Math.min(m.widthPixels,m.heightPixels), wide=Math.max(m.widthPixels,m.heightPixels);
        unit=phoneMode&&!player ? narrow/380f : Math.min(wide/960f,narrow/540f);
        int o=!phoneMode ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE :
            player ? android.content.pm.ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE :
                android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT;
        if(getRequestedOrientation()!=o)setRequestedOrientation(o);
        immersive();
    }
    private void immersive(){
        if(phoneMode&&!landscapePlayer){
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
            if(android.os.Build.VERSION.SDK_INT>=21){
                getWindow().addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
                getWindow().setStatusBarColor(BLACK);
                getWindow().setNavigationBarColor(BLACK);
            }
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_VISIBLE);
            return;
        }
        if(phoneMode)getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE
            |View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
            |View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }
    @Override public void onWindowFocusChanged(boolean focused){super.onWindowFocusChanged(focused);if(focused)immersive();}
    @Override protected void onSaveInstanceState(Bundle out){ /* Deliberately ephemeral. */ }
    private void updateCapturePolicy(){
        if(grantScreen.canCapture(foreground))getWindow().clearFlags(WindowManager.LayoutParams.FLAG_SECURE);
        else getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
    }
    private void hideGrant(){
        if(grantScreen.hide())updateCapturePolicy();
    }
    @Override protected void onResume(){
        super.onResume();foreground=true;grantScreen.resume();updateCapturePolicy();publishFollows();
    }
    @Override protected void onPause(){
        foreground=false;grantScreen.pause();updateCapturePolicy();
        TvTrace.publishFollows(null);remember();
        if(video!=null){
            skipNotice(EpisodeSkip.NONE);
            askedToPause=true;video.pause();watchBuffer();
            info((touchScreen?"已暂停    ·    轻点画面显示控制":"已暂停    ·    按确定继续"));
        }
        super.onPause();
    }
    private void leave(){
        visibleShows=null;
        onlineCatalog=false;
        if(!rules.preview&&library!=null&&vault!=null&&vault.remembered&&library.lastPoster()!=null)
            history.store.edit().putString(history.progressKey("lastPoster"),library.lastPoster()).apply();
        timerHandler.removeCallbacksAndMessages(null);rules.timer(0,0);
        release();wipeInputs();library=null;playing=null;queue=null;retryAction=null;vault=null;configured=null;sample=null;notice=null;overlay=null;
        root.removeAllViews();
        rules.interaction();rules.preview=false;clearFile();
    }
    @Override protected void onStart(){super.onStart();TvTrace.start();DeskFallback.start();if(remoteHub!=null)remoteHub.start();family.start();}
    @Override protected void onStop(){family.stop();DeskFallback.stop();if(remoteHub!=null)remoteHub.stop();if(!choosingFile&&(!grantScreen.away()||isFinishing()))leave();TvTrace.stop();super.onStop();}
    @Override protected void onRestart(){super.onRestart();if(!choosingFile&&!grantScreen.away())restore();}
    @Override protected void onDestroy(){if(remoteHub!=null)remoteHub.destroy();leave();super.onDestroy();}
    private void wipeInputs(){
        if(id!=null)id.setText("");
        if(secret!=null)secret.setText("");
        id=null;secret=null;
    }
    private AuthSession packagedKeys()throws java.io.IOException{
        String[] names=getAssets().list("");
        if(names==null)throw new java.io.IOException();
        for(String name:names){
            if(!PackagedApp.FILE.equals(name))continue;
            InputStream input=getAssets().open(name);
            try{return PackagedApp.read(input);}finally{input.close();}
        }
        return null;
    }
    private void restore(){
        onlineCatalog=false;
        release();wipeInputs();home=false;demoMode=false;
        configured=null;invalidConfig=false;
        panel("正在读取本机授权…");
        final int generation=epoch;
        final Vault current=new Vault(this);vault=current;
        loading=new Thread("local-session"){
            public void run(){
                final AuthSession app;
                try{app=packagedKeys();}
                catch(Exception invalid){
                    post(generation,new Runnable(){public void run(){
                        loading=null;invalidConfig=true;setup(null);
                    }});
                    return;
                }
                synchronized(AUTH_GATE){if(generation!=epoch)return;current.restore();}
                post(generation,new Runnable(){public void run(){loading=null;configured=app;
                    if(!current.locked&&current.session!=null&&current.session.signedIn()&&!PackagedApp.conflicts(app,current.session)){
                        connect(current.session,current.remembered,false);
                    }else setup(null);}});
            }
        };
        loading.start();
    }
    private void release(){
        hideGrant();
        skipNotice=null;episodeSkip=null;skipAction=0;jumpedIntro=false;
        if(playerTouch!=null){playerTouch.hideOnKey();playerTouch=null;}
        TvTrace.publishFollows(null);
        // Numeric fields retained by existing desktop receivers, no file names or links.
        if(!demoMode&&video!=null)TvTrace.note("STOP",firstFrame?1:0,
            server==null?0:server.downloadedKiB(),server==null?0:server.reusedKiB(),
            server==null?0:server.firstBlockMs());
        remember();epoch++;
        Thread oldMarkers=markerReader;markerReader=null;
        if(oldMarkers!=null)oldMarkers.interrupt();
        if(options!=null){PlayOptions old=options;options=null;old.dismiss();}
        openingStream=false;buffering=false;
        handler.removeCallbacksAndMessages(null);
        if(loading!=null)loading.interrupt();
        loading=null;
        if(scrub!=null)scrub.close();
        scrub=null;media=null;captions=null;bitmapCaptions=null;pendingSeek=-1;lastKeyAt=0;
        VideoView v=video;video=null;
        if(v!=null)v.stopPlayback();
        if(server!=null)server.close();
        server=null;completed=false;ready=false;firstFrame=false;askedToPause=false;
        videoWidth=0;videoHeight=0;
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }
    private int px(float v){return Math.round(unit*v);}
    private int dim(int n){return n<0?n:px(n);}
    private void add(LinearLayout parent,View child,int width,int height,int margin){
        LinearLayout.LayoutParams params=new LinearLayout.LayoutParams(dim(width),dim(height));
        params.topMargin=px(margin);parent.addView(child,params);
    }
    private LinearLayout column(){
        LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;
    }
    private GradientDrawable bg(int c,int radius){
        GradientDrawable d=new GradientDrawable();d.setColor(c);d.setCornerRadius(px(radius));return d;
    }
    private TextView text(String s,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(s);t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(size));t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER_VERTICAL);t.setLineSpacing(px(3),1f);
        if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        t.setSaveEnabled(false);return t;
    }
    private Button button(String label,final Runnable run,boolean primary){
        Button b=new Button(this);b.setText(label);TvSheet.styleButton(b,px(25),primary);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(17));b.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        b.setGravity(Gravity.CENTER);b.setPadding(px(8),0,px(8),0);
        b.setFocusable(true);b.setAllCaps(false);
        b.setOnClickListener(new View.OnClickListener(){public void onClick(View v){run.run();}});
        return b;
    }
    private CheckBox option(String label){
        // System checkbox drawables vary by TV firmware. Keep the native checked
        // state and accessibility, with a mark that follows the focused text.
        CheckBox box=new CheckBox(this){
            private final Paint pen=new Paint(Paint.ANTI_ALIAS_FLAG);
            private final RectF square=new RectF();
            private final Path tick=new Path();
            @Override protected void onDraw(Canvas canvas){
                super.onDraw(canvas);
                float x=px(22),y=getHeight()/2f,r=px(9);
                square.set(x-r,y-r,x+r,y+r);
                pen.setColor(getCurrentTextColor());
                pen.setStrokeWidth(Math.max(1,px(1.6f)));
                pen.setStyle(isChecked()?Paint.Style.FILL:Paint.Style.STROKE);
                canvas.drawRoundRect(square,px(4),px(4),pen);
                if(!isChecked())return;
                pen.setColor(isEnabled()&&(isFocused()||isPressed())?WHITE:BLACK);
                pen.setStyle(Paint.Style.STROKE);pen.setStrokeWidth(Math.max(1,px(2)));
                pen.setStrokeCap(Paint.Cap.ROUND);pen.setStrokeJoin(Paint.Join.ROUND);
                tick.rewind();tick.moveTo(x-r*.53f,y);tick.lineTo(x-r*.12f,y+r*.41f);
                tick.lineTo(x+r*.55f,y-r*.4f);canvas.drawPath(tick,pen);
            }
        };
        box.setButtonDrawable((Drawable)null);
        TvSheet.styleButton(box,px(19),false);
        box.setPadding(px(42),0,px(12),0);box.setGravity(Gravity.LEFT|Gravity.CENTER_VERTICAL);
        box.setText(label);box.setFocusable(true);box.setSaveEnabled(false);
        box.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(16));
        return box;
    }
    private EditText entry(String hint,boolean last){
        EditText e=new EditText(this);
        e.setSingleLine();e.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_PASSWORD|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setImeOptions(EditorInfo.IME_FLAG_NO_EXTRACT_UI|(last?EditorInfo.IME_ACTION_DONE:EditorInfo.IME_ACTION_NEXT));
        e.setFilters(new InputFilter[]{new InputFilter.LengthFilter(160)});
        e.setHint(hint);TvSheet.styleInput(e,px(12),px(1));e.setSaveEnabled(false);
        if(Build.VERSION.SDK_INT>=26)e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS);
        e.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(18));
        e.setPadding(px(15),0,px(15),0);
        e.setOnEditorActionListener(new TextView.OnEditorActionListener(){
            public boolean onEditorAction(TextView t,int action,KeyEvent ev){
                if(action==EditorInfo.IME_ACTION_NEXT){secret.requestFocus();return true;}
                if(action==EditorInfo.IME_ACTION_DONE){hideKeyboard();View next=secret.focusSearch(View.FOCUS_DOWN);if(next!=null)next.requestFocus();return true;}
                return false;
            }});
        return e;
    }
    private void hideKeyboard(){
        InputMethodManager imm=(InputMethodManager)getSystemService(Context.INPUT_METHOD_SERVICE);
        if(imm!=null)imm.hideSoftInputFromWindow(root.getWindowToken(),0);
    }
    private LinearLayout panel(String label){
        if(phoneMode&&landscapePlayer)displayMode(false);
        hideGrant();
        root.removeAllViews();
        root.setBackgroundColor(BLACK);
        ScrollView scroller=new ScrollView(this);scroller.setFillViewport(true);
        scroller.setOverScrollMode(View.OVER_SCROLL_NEVER);
        root.addView(scroller,new FrameLayout.LayoutParams(-1,-1));
        LinearLayout row=new LinearLayout(this);row.setOrientation(phoneMode?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER);row.setPadding(px(20),px(14),px(20),px(14));
        scroller.addView(row,new ScrollView.LayoutParams(-1,-2));
        LinearLayout left=column();left.setGravity(Gravity.CENTER_VERTICAL);
        add(row,left,phoneMode?-1:376,-2,0);
        if(phoneMode){
            add(left,text("▶   莹莹卫视",20,WHITE,true),-1,-2,0);
        }else{
            add(left,text("▶   莹莹卫视",24,WHITE,true),-1,-2,0);
            add(left,text(demoMode?"本地测试片":"私人影库",43,WHITE,true),-1,-2,31);
            add(left,text(demoMode?"6 秒    ·    离线试播":"我的收藏    /    继续观看",21,WHITE,false),-1,-2,11);
        add(left,text("家庭版      ·      莹莹卫视  1.0.28",16,SUB,false),-1,-2,20);
            add(left,text(touchScreen?"轻点画面  播放控制\n拖动进度条  定位播放":"确定  播放或暂停\n左右  跳过 "+(demoMode?"2":"15")+" 秒      返回  退出播放",15,SUB,false),-1,-2,28);
        }
        sample=null;
        if(home&&hasDemo()){
            sample=button("免登录试播 · 6 秒测试片",new Runnable(){public void run(){demo();}},true);
            add(left,sample,phoneMode?-1:310,50,phoneMode?16:30);
            add(left,text(touchScreen?"内置样片，不连接网盘。":"内置样片，不连接网盘。按右键进入网盘区。",14,SUB,false),-1,-2,10);
        }
        LinearLayout right=column();
        GradientDrawable card=bg(PANEL,20);card.setStroke(Math.max(1,px(1)),EDGE);
        right.setBackground(card);
        int inset=px(phoneMode?18:26);
        right.setPadding(inset,px(23),inset,px(23));add(row,right,phoneMode?-1:478,-2,phoneMode?18:0);
        add(right,text(label,24,WHITE,true),-1,-2,0);
        return right;
    }
    private void erasePrompt(){
        release();wipeInputs();demoMode=false;home=false;
        LinearLayout b=panel("清除本机授权？");
        String detail=configured!=null?
            "本机登录记录将被删除，安装包内的应用信息仍会保留。下次可直接扫码连接百度网盘。":
            "删除这台设备中保存的两项应用凭证与授权。下次需重新填写并扫码。";
        add(b,text(detail+"本机观看记录将清除，已配对手机会解除连接。网盘文件不受影响。撤销百度端授权请到网盘账号授权管理。",16,SUB,false),-1,-2,16);
        Button cancel=button("取消，返回首页",new Runnable(){public void run(){setup(null);}},true);
        add(b,cancel,-1,46,16);
        add(b,button("确认清除本机授权",new Runnable(){public void run(){
            onlineCatalog=false;TvTrace.publishFollows(null);
            PanArt.clear(getApplicationContext());
            family.watch.cancel();
            boolean ok=vault.clear();library=null;visibleShows=null;queue=null;playing=null;history.clear();clearFile();
            remoteHub.forget();
            DeskFallback.change(false);
            setup(ok?"已清除本机授权。":"清除未完成，请到系统应用设置中清除应用数据。");
        }},false),-1,46,12);
        cancel.requestFocus();
    }
    private void clearButton(LinearLayout b){
        add(b,button(configured==null?"清除本机授权和应用凭证":"清除本机登录记录",new Runnable(){public void run(){erasePrompt();}},false),-1,43,11);
    }
    private void mainAction(LinearLayout b,Button play){
        play.setId(101);if(sample!=null){sample.setId(102);play.setNextFocusLeftId(102);sample.setNextFocusRightId(101);}
        add(b,play,-1,48,17);play.requestFocus();
    }
    private CheckBox rememberOption(LinearLayout box){
        CheckBox remember=option("记住本机授权");
        remember.setChecked(vault.supported);remember.setEnabled(vault.supported);
        add(box,remember,-1,37,8);
        return remember;
    }
    private void scanPage(String error){
        LinearLayout box=panel("连接百度网盘");
        add(box,text("家庭版已配置好应用信息。获取二维码后，可截图扫码授权，也可用设备码登录。",16,WHITE,false),-1,-2,13);
        if(error!=null)add(box,text(error,15,WHITE,true),-1,-2,9);
        final CheckBox remember=rememberOption(box);
        String detail=vault.supported?"勾选后在设备上加密保存登录状态并按需续期。共用设备可取消勾选。":
            "此设备暂时无法加密保存登录状态。下次打开需再次扫码。";
        add(box,text(detail,15,vault.supported?SUB:WHITE,!vault.supported),-1,-2,6);
        mainAction(box,button("获取百度授权二维码",new Runnable(){public void run(){
            connect(configured,remember.isChecked(),false);
        }},true));
        add(box,text("安装包含私人应用配置，请勿外传。",14,SUB,false),-1,-2,13);
    }
    private void setup(String error){
        release();wipeInputs();demoMode=false;home=true;
        if(vault==null){restore();return;}
        if(invalidConfig){
            LinearLayout b=panel("无法读取内置配置");
            add(b,text("请核对家庭版安装包的应用配置后重新打包。本机授权未变更，仍可试播左侧样片。",16,SUB,false),-1,-2,12);
            mainAction(b,button("重新读取",new Runnable(){public void run(){restore();}},true));
            return;
        }
        if(vault.locked){
            LinearLayout b=panel("无法读取本机授权");
            add(b,text(error==null?"系统密钥库暂时不可用或设备密钥已变更。重试不会覆盖原记录。":error,16,SUB,false),-1,-2,12);
            mainAction(b,button("重试读取",new Runnable(){public void run(){restore();}},true));
            clearButton(b);return;
        }
        if(PackagedApp.conflicts(configured,vault.session)){
            LinearLayout b=panel("应用配置已更换");
            add(b,text("上次保存的应用信息与当前安装包不一致。为避免混用授权，切换前请清除旧记录，再用新配置扫码。",16,SUB,false),-1,-2,12);
            mainAction(b,button("切换到新配置",new Runnable(){public void run(){erasePrompt();}},true));
            return;
        }
        if(configured!=null&&(vault.session==null||!vault.session.signedIn())){
            scanPage(error);return;
        }
        if(vault.session!=null){
            boolean signed=vault.session.signedIn();
            LinearLayout b=panel(signed?"网盘授权已保留":"应用凭证已就绪");
            String explain=vault.remembered?"本机已加密保存登录信息。":
                (configured!=null?"本次仅在内存中使用。下次打开需要再次扫码。":"本次仅在内存中使用。离开应用后需要重新输入。");
            if(signed)explain+=vault.session.canRenew()?"播放时按需自动续期。":"当前登录可用，无法自动续期时到期后需重新扫码。";
            else explain+="请扫码授权，无需重填 AppKey 和 SecretKey。";
            add(b,text(explain,16,SUB,false),-1,-2,14);
            if(error!=null)add(b,text(error,15,WHITE,true),-1,-2,12);
            Button action=button(signed?"打开我的影库":"扫码连接百度网盘",new Runnable(){public void run(){
                if(library!=null&&vault.session.signedIn())returnLibrary();else connect(vault.session,vault.remembered,false);
            }},true);
            mainAction(b,action);
            if(signed){
                final CheckBox online=option("自动匹配新片海报、简介和评分");
                online.setChecked(Art.enabled(this));add(b,online,-1,38,12);
                add(b,text("开启后向 TMDB 查询新片名，不发送网盘路径和授权。未匹配时使用本地封面。",14,SUB,false),-1,-2,3);
                online.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener(){
                    public void onCheckedChanged(CompoundButton v,boolean yes){
                        Art.enable(getApplicationContext(),yes);
                        if(yes&&library!=null)requestArt();
                    }
                });
                add(b,button("重新扫码授权 · 成功后解除手机配对",new Runnable(){public void run(){
                    connect(vault.session,vault.remembered,true);
                }},false),-1,43,11);
            }
            clearButton(b);return;
        }
        LinearLayout box=panel("连接个人应用");
        add(box,text("在百度网盘开放平台打开「莹莹卫视」编辑页，用可信键盘输入两个字段。请勿输入网盘密码。",15,SUB,false),-1,-2,10);
        id=entry("AppKey",false);secret=entry("SecretKey",true);
        add(box,id,-1,48,15);add(box,secret,-1,48,10);
        final CheckBox remember=rememberOption(box);
        String detail=vault.supported?"勾选后，获取二维码时即加密保存应用凭证，扫码成功后保存授权。共用设备可取消勾选。":"本机不支持安全保存。仅本次使用，离开应用后需重新输入。";
        notice=text(error==null?detail:error+"\n"+detail,14,error==null&&vault.supported?SUB:WHITE,error!=null);
        add(box,notice,-1,-2,6);
        Button go=button("获取百度授权二维码",new Runnable(){public void run(){
            String k=id.getText().toString().trim(),s=secret.getText().toString().trim();
            if(!PackagedApp.valid(k,s)){
                notice.setText("请核对两项内容。AppKey 与数字 AppID 不同。");return;}
            hideKeyboard();wipeInputs();connect(new AuthSession(k,s),remember.isChecked(),false);
        }},true);
        add(box,go,-1,48,15);
        id.setId(101);
        if(sample!=null){
            sample.setId(102);sample.setNextFocusRightId(101);go.setNextFocusLeftId(102);
            id.setNextFocusLeftId(102);secret.setNextFocusLeftId(102);
        }
        if(error==null&&sample!=null)sample.requestFocus();else id.requestFocus();
    }
    private boolean hasDemo(){
        try{
            String[] files=getAssets().list("demo");
            return files!=null&&java.util.Arrays.asList(files).containsAll(
                    java.util.Arrays.asList("tv_demo.m3u8","demo0.ts","demo1.ts","demo2.ts"));
        }catch(java.io.IOException unavailable){return false;}
    }
    private byte[] asset(String resource)throws Exception{
        InputStream stream=getAssets().open("demo/"+resource);
        try{
            ByteArrayOutputStream out=new ByteArrayOutputStream();byte[] buf=new byte[16384];
            int n;while((n=stream.read(buf))!=-1)out.write(buf,0,n);
            return out.toByteArray();
        }finally{stream.close();}
    }
    private void demo(){
        hideKeyboard();release();wipeInputs();home=false;demoMode=true;
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final int generation=epoch;
        panel("加载内置测试片");
        loading=new Thread("offline-sample"){
            public void run(){
                try{
                    byte[][] parts={asset("demo0.ts"),asset("demo1.ts"),asset("demo2.ts")};
                    final LocalHls hls=new LocalHls(new String(asset("tv_demo.m3u8"),"UTF-8"),parts);
                    runOnUiThread(new Runnable(){public void run(){
                        if(epoch!=generation||isFinishing()){hls.close();return;}
                        loading=null;play(new PlaybackSource(hls));
                    }});
                }catch(Exception e){
                    post(generation,new Runnable(){public void run(){result("样片加载失败","无法打开内置分片或本机回环端口。");}});
                }
            }
        };
        loading.start();
    }
    private void cancel(LinearLayout box){
        Button back=button("取消并返回",new Runnable(){public void run(){returnLibrary();}},false);
        add(box,back,-1,44,14);back.requestFocus();
    }
    private void post(final int generation,final Runnable job){
        runOnUiThread(new Runnable(){public void run(){if(epoch==generation&&!isFinishing())job.run();}});
    }
    boolean inLibrary(){return library!=null&&library.getParent()==root;}
    boolean familyReady(){
        return foreground&&!isFinishing()&&!isDestroyed()&&hasWindowFocus()&&inLibrary()&&
            video==null&&options==null&&!openingStream&&loading==null&&vault!=null&&vault.session!=null;
    }
    void familyRefresh(){if(familyReady())connect(vault.session,vault.remembered,false);}
    org.json.JSONObject familyReport(){return TvTrace.snapshot(root.getWidth(),root.getHeight());}
    void returnLibrary(){rules.interaction();attachLibrary(true);}
    void refreshWatch(boolean switched){
        if(!inLibrary())return;
        if(switched)library.update();
        if(temporary())return;
        final int here=epoch;
        final FamilyWatch.Read read=family.watch.read();
        if(read!=null)family.watch.after(()->runOnUiThread(()->{
            if(here!=epoch||isFinishing()||!inLibrary()||temporary())return;
            if(family.watch.select()||read.merge(visibleShows))library.progressChanged();
        }));
    }
    private void attachLibrary(boolean redraw){
        if(phoneMode&&landscapePlayer)displayMode(false);
        release();home=false;demoMode=false;
        if(library==null||vault==null||vault.session==null||!vault.session.signedIn()){setup(null);return;}
        root.removeAllViews();root.setBackgroundColor(BLACK);
        root.addView(library,new FrameLayout.LayoutParams(-1,-1));
        family.watch.end();
        boolean switched=family.watch.select();
        if(redraw||switched)library.update();
        library.requestFocus();publishFollows();
        family.libraryReady();
        if(redraw||switched)refreshWatch(false);
    }
    List<Library.Show> visibleShows;
    private boolean onlineCatalog;
    // Build an immutable, ID-only snapshot on the UI thread. A missing snapshot
    // is not an empty list. Never use watching() or follow() here: both can
    // include implicit history, and follow() rotates a five-show window.
    void publishFollows(){
        TvTrace.publishFollows(null);
        if(!TvTrace.enabled()||!foreground||!onlineCatalog||demoMode||temporary()||loading!=null||
                library==null||visibleShows==null||visibleShows.isEmpty()||
                (!inLibrary()&&(video==null||previewAtOpen))||vault==null||!vault.remembered||
                vault.session==null||!vault.session.signedIn())return;
        try{
            java.util.ArrayList<String> ids=new java.util.ArrayList<>();
            for(Library.Show show:visibleShows)if("watching".equals(history.status(show))){
                if(ids.size()>=LogWire.FOLLOW_LIMIT)return;
                ids.add(RemoteHub.id(show));
            }
            TvTrace.publishFollows(ids);
        }catch(Exception unavailable){/* Keep the previous PC snapshot, never send a partial list. */}
    }
    private void requestArt(){
        if(library==null||visibleShows==null)return;
        final java.lang.ref.WeakReference<LibraryView> weak=new java.lang.ref.WeakReference<LibraryView>(library);
        AuthSession signed=vault==null?null:vault.session;
        String access=onlineCatalog&&signed!=null&&signed.signedIn()?signed.access:null;
        PanArt.sync(getApplicationContext(),visibleShows,access,new ArtUpdate(weak));
    }
    private static final class ArtUpdate implements Runnable{
        final java.lang.ref.WeakReference<LibraryView> ref;
        ArtUpdate(java.lang.ref.WeakReference<LibraryView> r){ref=r;}
        public void run(){LibraryView v=ref.get();if(v!=null)v.newArtwork();}
    }
    private void browse(List<Library.Show> shows,boolean local){
        release();home=false;demoMode=false;
        if(shows==null||shows.isEmpty()){library=null;visibleShows=null;result("片库暂时为空","请确认网盘的「莹莹卫视」目录里有影视文件，然后刷新。");return;}
        if(!local)history.catalog(shows);
        LibraryView previous=library;
        LibraryView.Actions callbacks=new LibraryView.Actions(){
            public void select(Library.Show show){fetch(vault.session,vault.remembered,false,show,null,-1,false);}
            public void play(Library.Show show,List<Library.Episode> eps,int n,boolean fromStart){startEpisode(show,eps,n,fromStart);}
            public void account(){setup(null);}
            public void remote(){remoteHub.settings();}
            public void diagnostics(){remoteHub.diagnostics();}
            public void followChanged(){publishFollows();}
            public void options(){showOptions();}
            public String optionsLabel(){return rules.label();}
            public void refresh(){connect(vault.session,vault.remembered,false);}
        };
        library=phoneMode?new PhoneLibraryView(this,shows,history,callbacks):new LibraryView(this,shows,history,callbacks);
        library.touchMode(touchScreen);
        if(previous!=null)library.restoreSelection(previous);
        else if(vault!=null&&vault.remembered)library.restorePoster(history.store.getString(history.progressKey("lastPoster"),null));
        visibleShows=shows;onlineCatalog=!local;returnLibrary();if(!local)remoteHub.catalogChanged();requestArt();
        if(local)Toast.makeText(this,"在线目录暂不可用，显示已收录的片名。选集时将读取网盘。",Toast.LENGTH_LONG).show();
    }
    void startEpisode(Library.Show show,List<Library.Episode> eps,int n,boolean fromStart){
        if(eps==null||n<0||n>=eps.size()||vault==null)return;
        keepCreditsFor=null;
        rules.newEpisode();
        fetch(vault.session,vault.remembered,false,show,eps,n,fromStart);
    }
    void connect(final AuthSession initial,final boolean persist,final boolean rescan){
        fetch(initial,persist,rescan,null,null,-1,false);
    }
    private static final class Response{
        List<Library.Show> shows;
        List<Library.Episode> episodes;
        PlaybackSource stream;
        volatile EpisodeMarkers markers;
        int rendition;
        boolean local;
    }
    // Metadata is optional. No byte of this side request is on the startup
    // critical path. A late result cannot attach to the next play request.
    private void readMarkers(final Response r,final int generation,final String access,final String path){
        if(epoch!=generation||!rules.autoSkip)return;
        final Thread worker=new Thread("episode-markers"){
            public void run(){
                if(epoch!=generation||isInterrupted())return;
                try{r.markers=MarkerSource.read(access,path);}catch(Exception ignored){return;}
                if(r.markers==null||epoch!=generation||isInterrupted())return;
                handler.post(()->{
                    if(generation==epoch&&r.stream!=null&&server==r.stream&&episodeSkip!=null)
                        episodeSkip.detected(r.markers);
                });
            }
        };
        markerReader=worker;
        worker.start();
    }
    private Runnable retryAction;
    private void fetch(final AuthSession initial,final boolean persist,final boolean rescan,
            final Library.Show show,final List<Library.Episode> episodes,final int which,final boolean fromStart){
        fetch(initial,persist,rescan,show,episodes,which,fromStart,-1,false);
    }
    private void fetch(final AuthSession initial,final boolean persist,final boolean rescan,
            final Library.Show show,final List<Library.Episode> episodes,final int which,final boolean fromStart,
            final int seekOverride,final boolean keepPaused){
        if(show==null||rescan)onlineCatalog=false;
        release();home=false;demoMode=false;
        openingStream=episodes!=null;
        if(seekOverride<0)family.watch.select();
        final FamilyWatch.Read watchRead=show!=null&&!rules.preview&&seekOverride<0?family.watch.read():null;
        if(episodes!=null&&!rules.preview)history.attempt(show,episodes.get(which));
        final int quality=rules.streamQuality();
        final long requestStart=System.nanoTime();
        if(episodes!=null)TvTrace.note("OPEN",quality,rules.preview?0:which+1,0,0);
        if(initial==null){setup(null);return;}
        if(rescan){visibleShows=null;library=null;queue=null;playing=null;clearFile();}
        retryAction=new Runnable(){public void run(){
            if(vault.session!=null&&vault.session.signedIn())fetch(vault.session,vault.remembered,false,show,episodes,which,fromStart,seekOverride,keepPaused);
            else setup(null);
        }};
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        final int generation=epoch;
        final Vault current=vault;
        LinearLayout box=panel(!initial.signedIn()||rescan?"连接百度网盘":show==null?"打开影库":episodes==null?"读取剧集":"准备播放");
        notice=text("正在与百度建立连接…",17,SUB,false);add(box,notice,-1,-2,16);cancel(box);
        final Baidu.UI ui=new Baidu.UI(){
            public void pairing(final String code,final Bitmap qr){
                post(generation,new Runnable(){public void run(){
                    LinearLayout b=panel("确认百度网盘授权");
                    String protection=current.remembered?"授权后将加密保存登录状态。":"仅本次使用，离开应用需重新授权。";
                    add(b,text(protection+"请核对应用名和权限，授权可能包含其他目录和写入操作。",15,SUB,false),-1,-2,10);
                    if(qr!=null){
                        ImageView image=new ImageView(MainActivity.this);
                        image.setImageBitmap(qr);image.setBackgroundColor(Color.WHITE);
                        image.setPadding(px(5),px(5),px(5),px(5));add(b,image,touchScreen?136:170,touchScreen?136:170,11);
                    }
                    grantScreen.show(touchScreen,qr!=null);
                    updateCapturePolicy();
                    String instructions=touchScreen&&qr!=null
                        ?"截图后用百度网盘扫一扫，从相册选图。请勿转发，授权后删除截图。"
                        :"用百度网盘扫码或访问 openapi.baidu.com/device";
                    add(b,text(instructions,15,WHITE,false),-1,-2,10);
                    add(b,text("设备码   "+code,23,WHITE,true),-1,-2,6);
                    if(touchScreen)add(b,button("记下设备码，打开百度授权页",()->{
                        if(epoch!=generation||!foreground)return;
                        // The browser fallback also works when Baidu did not supply an image.
                        // Keep the pending device code out of URLs and the clipboard.
                        grantScreen.browser(true);
                        try{startActivity(new Intent(Intent.ACTION_VIEW,Uri.parse("https://openapi.baidu.com/device")));}
                        catch(RuntimeException unavailable){
                            grantScreen.browser(false);
                            Toast.makeText(MainActivity.this,"请用另一台设备扫码授权",Toast.LENGTH_LONG).show();
                        }
                    },true),-1,44,8);
                    cancel(b);
                }});
            }
            public void progress(final String s){
                post(generation,new Runnable(){public void run(){
                    LinearLayout b=panel(show==null?"我的影库":Art.get(MainActivity.this,show).title);
                    add(b,text(s,17,SUB,false),-1,-2,16);cancel(b);
                }});
            }
        };
        loading=new Thread("episode-check"){
            private void store(AuthSession session)throws Exception{
                synchronized(current){
                    if(generation!=epoch||vault!=current||isInterrupted())throw new InterruptedException();
                    current.set(session,persist);
                }
            }
            private Response runOnce()throws Exception{
                if(generation!=epoch||vault!=current)throw new InterruptedException();
                AuthSession grant=current.session;
                if(PackagedApp.conflicts(initial,grant))throw new Problem("应用信息已更新，请重新打开应用。");
                if(grant==null||(!grant.signedIn()&&persist!=current.remembered)){
                    grant=initial.keysOnly();store(grant);
                }
                if(rescan||!grant.signedIn()){
                    grant=Baidu.authorize(grant.keysOnly(),ui);
                    synchronized(current){
                        if(generation!=epoch||vault!=current||isInterrupted())throw new InterruptedException();
                        PanArt.clear(getApplicationContext());
                        store(grant);
                    }
                    if(rescan)runOnUiThread(()->{remoteHub.forget();DeskFallback.change(false);});
                }
                return SessionFlow.run(grant,System.currentTimeMillis(),new SessionFlow.Service<Response>(){
                    private AuthSession reserved;
                    public void save(AuthSession next)throws Exception{
                        synchronized(current){
                            // A completed renewal can arrive after Back. Only finalize our
                            // own reservation, never overwrite a sign-out or another login.
                            if(reserved!=null&&current.session==reserved&&next.signedIn()){
                                boolean interrupted=Thread.interrupted();
                                try{current.set(next,persist);}
                                finally{if(interrupted)Thread.currentThread().interrupt();}
                            }else store(next);
                            reserved=next;
                        }
                    }
                    public AuthSession renew(AuthSession old)throws Exception{
                        ui.progress("正在更新百度授权…");
                        return Baidu.renew(old);
                    }
                    public Response play(AuthSession session)throws Exception{
                        if(generation!=epoch||vault!=current||Thread.currentThread().isInterrupted())throw new InterruptedException();
                        Response r=new Response();
                        if(show==null){
                            ui.progress("正在读取百度网盘「莹莹卫视」…");
                            Art.init(getApplicationContext());
                            try{r.shows=Library.shows(session.access);}
                            catch(Problem ex){
                                if(rescan)throw ex;
                                r.shows=Art.snapshot(getApplicationContext());
                                if(r.shows.isEmpty())throw ex;
                                r.local=true;
                            }
                        }else if(episodes==null){
                            ui.progress("正在整理剧集…");
                            r.episodes=Library.episodes(session.access,show);
                            if(r.episodes==null||r.episodes.isEmpty())throw new Problem("暂未找到视频，请检查该文件夹或稍后刷新。");
                        }else{
                            Library.Episode ep=episodes.get(which);
                            captionPreference.episode(ep.path);
                            if(show!=null&&!show.movie)readMarkers(r,generation,session.access,ep.path);
                            int requested=quality;
                            if(quality==PlayRules.ORIGINAL){
                                ui.progress(ep.title+"   ·   正在读取网盘原文件…");
                                try{
                                    r.stream=PlaybackSource.original(session.access,ep.path);
                                    r.rendition=PlayRules.ORIGINAL;
                                    return r;
                                }catch(InterruptedException stopped){throw stopped;}
                                catch(Exception unavailable){
                                    if(epoch!=generation||Thread.currentThread().isInterrupted())throw new InterruptedException();
                                    TvTrace.note("FETCH_FAIL",TvTrace.kind(unavailable),PlayRules.ORIGINAL,TvTrace.elapsed(requestStart),0);
                                    requested=1080;
                                }
                            }
                            ui.progress(ep.title+"   ·   正在请求 "+requested+"P 播放清单…");
                            Baidu.Video opened=Baidu.openVideo(session.access,ep.path,ui,requested);
                            r.stream=new PlaybackSource(opened.source);r.rendition=opened.quality;
                            if(DeskFallback.enabled()&&!rules.preview){
                                final String mediaPath=ep.path;
                                final int rendition=opened.quality;
                                r.stream.backup((number,total)->DeskFallback.read(mediaPath,rendition,number,total));
                            }
                        }
                        return r;
                    }
                });
            }
            public void run(){
                try{
                    final Response r;
                    synchronized(AUTH_GATE){r=runOnce();}
                    if(watchRead!=null)watchRead.await();
                    runOnUiThread(new Runnable(){public void run(){
                        if(epoch!=generation||isFinishing()){if(r.stream!=null)r.stream.close();return;}
                        loading=null;
                        if(watchRead!=null&&!rules.preview){
                            boolean switched=family.watch.select();
                            if(!switched)watchRead.merge(java.util.Collections.singletonList(show));
                            history.resolve(show,episodes==null?r.episodes:episodes);
                            if(episodes!=null)history.attempt(show,episodes.get(which));
                        }
                        if(show==null){retryAction=null;browse(r.shows,r.local);}
                        else if(episodes==null){
                            retryAction=null;history.indexed(show,r.episodes);attachLibrary(false);
                            if(library!=null)library.episodes(show,r.episodes);
                        }else{
                            playing=show;queue=episodes;index=which;
                            if(r.rendition!=quality)TvTrace.note("FALLBACK",quality,r.rendition,0,0);
                            TvTrace.note("PLAYLIST",r.rendition,r.stream.count(),TvTrace.elapsed(requestStart),r.stream.original()?1:0);
                            if(r.rendition!=PlayRules.ORIGINAL&&quality==PlayRules.ORIGINAL){
                                rules.tryHD();
                                toast("原画暂不可用，本集改用 "+PlayRules.qualityName(r.rendition));
                            }
                            if(r.rendition==720&&rules.try720()&&quality!=PlayRules.ORIGINAL)toast("本集临时使用 720P，默认画质不变");
                            Library.Episode ep=episodes.get(which);
                            if(!rules.preview)family.watch.begin(show,ep,seekOverride>=0,SystemClock.elapsedRealtime());
                            else family.watch.end();
                            nowPlaying=Art.get(MainActivity.this,show).title+"    /    "+ep.title;
                            if(selectedSubtitle!=null&&!ep.hasPath(selectedSubtitle))clearFile();
                            int resume=rules.preview?0:history.resume(ep);
                            // Let both players validate the actual length before jumping.
                            seekStart=rules.initial(resume,seekOverride,fromStart);
                            episodeSkip=new EpisodeSkip(playbackSettings(show,ep),!fromStart&&seekOverride<0);
                            if(r.markers!=null)episodeSkip.detected(r.markers);
                            if(ep.hasPath(keepCreditsFor))episodeSkip.preserveTail();
                            if(seekOverride>=0)episodeSkip.manual(seekStart,0);
                            else if(!fromStart&&resume>0)episodeSkip.resumed(resume);
                            lastTrail=-1;
                            lastPosition=seekStart;askedToPause=keepPaused||!foreground;
                            retryAction=new Runnable(){public void run(){startEpisode(show,episodes,which,false);}};
                            play(r.stream);
                        }
                    }});
                }catch(SessionFlow.ScanRequired expired){
                    if(episodes!=null&&epoch==generation)TvTrace.note("FETCH_FAIL",TvTrace.kind(expired),quality,TvTrace.elapsed(requestStart),0);
                    post(generation,new Runnable(){public void run(){library=null;setup("未能延长或取得百度授权，请重新扫码。");}});
                }catch(final Exception e){
                    if(episodes!=null&&epoch==generation)TvTrace.note("FETCH_FAIL",TvTrace.kind(e),quality,TvTrace.elapsed(requestStart),0);
                    final String reason=e instanceof Problem?e.getMessage():(e instanceof java.io.IOException?"连接百度失败。请检查设备的网络和系统时间。":"百度没有返回预期的授权或视频数据。");
                    post(generation,new Runnable(){public void run(){result(show==null?"影库暂时无法打开":episodes==null?"无法读取剧集":"暂时无法播放",reason);}});
                }
            }
        };
        loading.start();
    }
    private void result(String title,String reason){
        boolean isStream=openingStream||video!=null;
        String dimensions=videoWidth>0&&videoHeight>0?videoWidth+" × "+videoHeight:"未报告尺寸";
        boolean rendered=firstFrame;
        release();
        if(demoMode){
            LinearLayout box=panel(title);
            add(box,text("本地试播    /    "+dimensions,20,WHITE,true),-1,-2,14);
            add(box,text((rendered?"收到首帧回调。":"未收到首帧回调。")+reason,16,WHITE,false),-1,-2,12);
            add(box,text("仅测试本机播放器，本次未连接百度。请同时确认实际画面和声音。",15,SUB,false),-1,-2,10);
            Button back=button("返回首页",new Runnable(){public void run(){setup(null);}},true);
            add(box,back,-1,46,20);
            add(box,button("再播一次",new Runnable(){public void run(){demo();}},false),-1,44,10);
            back.requestFocus();return;
        }
        if(vault==null||vault.session==null||!vault.session.signedIn()){setup(reason);return;}
        LinearLayout box=panel(title);
        add(box,text(reason,17,SUB,false),-1,-2,14);
        Button retry=button("重试",new Runnable(){public void run(){if(retryAction!=null)retryAction.run();else connect(vault.session,vault.remembered,false);}},true);
        add(box,retry,-1,48,20);
        if(isStream&&retryAction!=null){
            final int other=rules.streamQuality()==1080?720:1080;
            add(box,button("切换到 "+other+"P 并重试",new Runnable(){public void run(){
                rules.save(other,rules.autoplay);rules.newEpisode();retryAction.run();
            }},false),-1,46,10);
        }
        add(box,button("返回",new Runnable(){public void run(){returnLibrary();}},false),-1,46,10);
        retry.requestFocus();
    }
    private final Runnable stopTimer=new Runnable(){
        public void run(){
            long remaining=rules.left(SystemClock.elapsedRealtime());
            if(remaining<0)return;
            if(remaining>0){timerHandler.postDelayed(this,Math.min(remaining,30000L));return;}
            rules.timer(0,0);
            if(choosingFile)importExpired=true;
            if((video!=null&&!demoMode)||openingStream)returnLibrary();
            if(library!=null)library.invalidate();
            Toast.makeText(MainActivity.this,"定时结束，已停止播放",Toast.LENGTH_SHORT).show();
        }
    };
    boolean remoteKey(KeyEvent key){
        if(options!=null&&options.isShowing())return options.dispatchKeyEvent(key);
        return dispatchKeyEvent(key);
    }
    boolean temporary(){return rules.preview;}
    void remoteOptions(int quality,boolean autoplay,int timer){
        if(options!=null&&options.isShowing()||demoMode||choosingFile)return;
        rules.interaction();
        int old=rules.quality;
        rules.save(quality==720||quality==1080?quality:old,autoplay);
        setTimer(timer);
        if(library!=null)library.invalidate();
        if(video!=null&&ready&&old!=rules.quality&&queue!=null&&vault!=null){
            remember();
            rules.newEpisode();
            fetch(vault.session,vault.remembered,false,playing,queue,index,false,lastPosition,askedToPause);
        }
    }
    private void setTimer(int timer){
        if(timer==-2)return;
        timerHandler.removeCallbacks(stopTimer);
        rules.timer(timer,SystemClock.elapsedRealtime());
        if(timer>0)timerHandler.post(stopTimer);
    }
    void seekFromTouch(int target){
        if(!foreground||!ready||video==null||options!=null)return;
        rules.interaction();lastKeyAt=SystemClock.elapsedRealtime();
        pendingSeek=PlayerTouch.clamp(target,video.getDuration());seekGuard=0;
        manualSeek(pendingSeek);
        video.seekTo(pendingSeek);
    }
    void touchOptions(int page){
        if(!foreground||options!=null)return;
        showOptions();
        if(options!=null)options.selectPage(page);
    }
    private void showOptions(){
        if(options!=null||demoMode||(!inLibrary()&&(video==null||!ready)))return;
        rules.interaction();
        final int generation=epoch;
        final VideoView current=video;
        final boolean paused=askedToPause;
        final Library.Episode ep=current==null?null:queue.get(index);
        final Library.Show show=current==null?library.selection():playing;
        final PlayRules.Settings pending=playbackSettings(show,ep);
        if(episodeSkip!=null)pending.detected=episodeSkip.detected();
        pending.delay=delayMs;
        if(current!=null){
            skipNotice(EpisodeSkip.NONE);
            remember();askedToPause=true;current.pause();
            handler.removeCallbacks(bufferTimeout);
        }
        final int pos=current==null?0:Math.max(0,current.getCurrentPosition());
        final int duration=current==null?0:current.getDuration();
        options=new PlayOptions(this,rules,ep,pending,current instanceof OriginalPlayerView?
                ((OriginalPlayerView)current).choices(renderingFile):new PlayTracks(media,renderingFile),marks(),pos,duration,s->{
            if(generation!=epoch||current!=video||isFinishing())return;
            options=null;
            boolean reload=false;
            if(s!=null){
                reload=s.quality!=rules.quality||s.preview!=rules.preview;
                if(s.preview&&server!=null)server.backup(null);
                rules.apply(s);publishFollows();setTimer(s.timer);
                if(episodeSkip!=null)episodeSkip.configure(s);
                root.invalidate();
                if(library!=null)library.invalidate();
            }
            if(current==null)return;
            if(s!=null){
                if(s.subtitle!=PlayTracks.DEFAULT&&s.subtitle!=PlayTracks.FILE){
                    clearFile();cue("");
                    if(bitmapCaptions!=null)bitmapCaptions.show(null);
                }
                delayMs=s.delay;
                boolean replace=!ep.path.equals(ep.versions.get(s.version));
                List<Library.Episode> list=queue;
                if(replace){
                    list=new java.util.ArrayList<Library.Episode>(queue);
                    list.set(index,ep.withVersion(s.version));
                }
                if(s.bookmark&&!rules.preview){marks().save(true,ep,pos);toast("已添加书签   "+time(pos));}
                if(s.pickFile){
                    queue=list;chooseSubtitle(pos,paused);return;
                }
                int destination=index;
                int position=previewAtOpen&&!rules.preview?-1:pos;
                if(s.jump!=null&&!rules.preview){
                    int dest=s.jump.locate(list);
                    if(dest<0)toast("此时间点对应的文件已不在当前列表。");
                    else{destination=dest;position=s.jump.pos;}
                }
                if(reload||replace||destination!=index){
                    if(current instanceof OriginalPlayerView&&!replace&&destination==index&&
                            (s.subtitle>=0||s.subtitle==PlayTracks.OFF)){
                        try{((OriginalPlayerView)current).choose(PlayTracks.DEFAULT,s.subtitle);}
                        catch(RuntimeException stale){toast("字幕轨已变化，请重新选择。");}
                    }
                    rules.newEpisode();
                    fetch(vault.session,vault.remembered,false,playing,list,destination,false,position,paused);
                    return;
                }
                if(s.jump!=null){seekGuard=0;manualSeek(position);current.seekTo(position);}
                try{
                    if(s.audio!=PlayTracks.DEFAULT||s.subtitle!=PlayTracks.DEFAULT){
                        if(current instanceof OriginalPlayerView)((OriginalPlayerView)current).choose(s.audio,s.subtitle);
                        else PlayTracks.apply(media,s.audio,s.subtitle);
                    }
                }catch(RuntimeException badTrack){toast("播放器无法切换该轨道。");}
                styleCaptions();
            }
            askedToPause=paused;
            if(!paused){resumePlayback(current);watchBuffer();}
            info(paused?(touchScreen?"已暂停    ·    轻点画面显示控制":"已暂停    ·    按确定继续"):rules.label()+"   ·   "+PlayRules.speedLabel(rules.speed));
        });
        options.show();
    }
    private void styleCaptions(){
        if(captions==null)return;
        captions.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(PlayRules.FONT[rules.font]));
        captions.setTextColor(PlayRules.COLORS[rules.color]);
        FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(-2,-2,Gravity.CENTER_HORIZONTAL|Gravity.BOTTOM);
        p.bottomMargin=px(PlayRules.BOTTOM[rules.vertical]);p.leftMargin=p.rightMargin=px(40);
        captions.setLayoutParams(p);
    }
    private void cue(String text){
        if(captions==null)return;
        if(text==null)text="";
        if(!text.contentEquals(captions.getText()))captions.setText(text);
        int visible=text.length()==0?View.INVISIBLE:View.VISIBLE;
        if(captions.getVisibility()!=visible)captions.setVisibility(visible);
    }
    private void clearFile(){external=null;selectedSubtitle=null;renderingFile=false;delayMs=0;}
    private void chooseSubtitle(int pos,boolean paused){
        importPos=pos;importPaused=paused;choosingFile=true;importExpired=false;
        Intent pick=new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
        pick.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
        try{
            startActivityForResult(pick,PICK_SUBS);
            release();panel("正在选择本地字幕…");
        }catch(RuntimeException unsupported){
            choosingFile=false;askedToPause=paused;
            toast("当前系统没有可用的文件选择器。");
            if(video!=null&&!paused)resumePlayback(video);
        }
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=PICK_SUBS||!choosingFile)return;
        choosingFile=false;
        if(vault==null||vault.session==null||playing==null||queue==null){restore();return;}
        final Uri uri=result==RESULT_OK&&data!=null?data.getData():null;
        if(uri==null||!"content".equals(uri.getScheme())){resumeImport();return;}
        final int generation=epoch;
        LinearLayout box=panel("读取本地字幕…");cancel(box);
        loading=new Thread("read-local-subtitles"){
            public void run(){
                PlaySubtitles loaded=null;
                try(InputStream stream=getContentResolver().openInputStream(uri)){
                    if(stream!=null)loaded=PlaySubtitles.load(stream);
                }catch(Exception ignored){}
                final PlaySubtitles track=loaded;
                post(generation,()->{
                    loading=null;
                    if(track==null)toast("字幕打开失败，请选择 2 MB 以内的 SRT 或 VTT 文件。");
                    else{
                        external=track;renderingFile=true;selectedSubtitle=queue.get(index).path;
                        toast("已加载本集外挂字幕。");
                    }
                    resumeImport();
                });
            }
        };
        loading.start();
    }
    private void resumeImport(){
        if(importExpired||rules.left(SystemClock.elapsedRealtime())==0){returnLibrary();return;}
        fetch(vault.session,vault.remembered,false,playing,queue,index,false,importPos,importPaused);
    }
    private final Runnable bufferTimeout=new Runnable(){
        public void run(){if(buffering&&video!=null&&!askedToPause&&!demoMode){
            TvTrace.note("STALL",rules.streamQuality(),ready?1:0,35000,server==null?0:server.downloadedKiB());
            recover("缓冲超时，请检查网络或切换画质。");
        }}
    };
    private void watchBuffer(){
        handler.removeCallbacks(bufferTimeout);
        if(buffering&&!demoMode&&!askedToPause)handler.postDelayed(bufferTimeout,35000);
    }
    private void recover(final String reason){
        // Keep the same file, cache, episode, pause state and position. The system
        // player cannot re-enter this branch. Only then try the lower renditions.
        if(video instanceof OriginalPlayerView&&server!=null&&server.original()){
            final PlaybackSource keep=server;
            final boolean pause=askedToPause;
            remember();
            server=null;
            release();
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            seekStart=lastPosition;askedToPause=pause;
            TvTrace.note("FALLBACK",PlayRules.ORIGINAL,PlayRules.ORIGINAL,1,0);
            toast("正在用系统播放器重试本集原画");
            play(keep,false);
            return;
        }
        if(!demoMode&&server!=null&&server.original()&&playing!=null&&queue!=null&&
                index>=0&&index<queue.size()&&vault!=null&&vault.session!=null&&rules.tryHD()){
            if(firstFrame)remember();
            TvTrace.note("FALLBACK",PlayRules.ORIGINAL,1080,0,0);
            toast("原画播放遇到问题，本集切换到 1080P");
            fetch(vault.session,vault.remembered,false,playing,queue,index,false,lastPosition,askedToPause);
            return;
        }
        if(!firstFrame&&!demoMode&&playing!=null&&queue!=null&&index>=0&&index<queue.size()&&!askedToPause){
            if(vault!=null&&vault.session!=null&&rules.try720()){
                TvTrace.note("FALLBACK",1080,720,0,0);
                final int resume=lastPosition;
                toast("正在用 720P 重试本集，默认画质不变");
                fetch(vault.session,vault.remembered,false,playing,queue,index,false,resume,false);
            }else result("本集暂时无法播放",nowPlaying+"  ·  "+PlayRules.qualityName(rules.streamQuality())+"\n"+reason);
            return;
        }
        if(demoMode||playing==null||queue==null||askedToPause||!rules.retry(SystemClock.elapsedRealtime())){
            result("播放器未能继续",reason);return;
        }
        remember();
        final int resume=lastPosition;
        release();openingStream=true;
        final int generation=epoch;
        LinearLayout box=panel("正在恢复播放");
        add(box,text(nowPlaying+"\n将从 "+time(resume)+" 重新连接…",16,SUB,false),-1,-2,18);cancel(box);
        handler.postDelayed(new Runnable(){public void run(){
            if(generation==epoch&&vault!=null&&vault.session!=null)
                fetch(vault.session,vault.remembered,false,playing,queue,index,false,resume,false);
        }},rules.backoff());
    }
    private static String time(int ms){int s=Math.max(0,ms/1000);return String.format(Locale.US,"%02d:%02d",s/60,s%60);}
    private final Runnable hide=new Runnable(){public void run(){if(video!=null&&firstFrame&&video.isPlaying())overlay.setVisibility(View.GONE);}};
    private void info(String label){
        if(video==null)return;
        handler.removeCallbacks(hide);
        String size=(server!=null&&server.original()?(video instanceof OriginalPlayerView?"   ·   原画   ·   ExoPlayer":"   ·   原画   ·   系统播放器"):"")+
            (videoWidth>0&&videoHeight>0?"   ·   "+videoWidth+" × "+videoHeight:"");
        String progress=ready?"     "+time(video.getCurrentPosition())+" / "+time(video.getDuration()):"";
        overlay.setText((demoMode?"本地试播    /    6 秒测试片":nowPlaying)+size+progress+"\n"+label);overlay.setVisibility(View.VISIBLE);
        if(ready&&firstFrame&&!askedToPause)handler.postDelayed(hide,5000);
    }
    private void finishEpisode(int pos,int duration){
        if(completed||demoMode||playing==null||queue==null)return;
        completed=true;
        if(!previewAtOpen&&!rules.preview){
            history.save(playing,queue.get(index),Math.max(0,pos),duration,true);
            if(firstFrame)family.watch.checkpoint(pos,duration,true,true,SystemClock.elapsedRealtime());
        }
        int next=History.next(queue,index);
        if(!rules.advance(SystemClock.elapsedRealtime())||next<0){
            returnLibrary();toast(next>=0?"本集已播完":"已播完");return;
        }
        if(rules.askBeforeNext()){
            release();openingStream=true;
            LinearLayout b=panel("还在看吗？");
            add(b,text("已经连续播放 "+rules.guard+" 集。25 秒内没有操作将暂停连播。",17,SUB,false),-1,-2,14);
            Button go=button("继续播放下一集",()->{rules.interaction();startEpisode(playing,queue,next,false);},true);
            add(b,go,-1,50,16);
            add(b,button("停止连播",()->returnLibrary(),false),-1,46,12);go.requestFocus();
            handler.postDelayed(()->returnLibrary(),25000);
        }else startEpisode(playing,queue,next,false);
    }
    private void play(final PlaybackSource source){
        play(source,!demoMode&&source.original());
    }
    private void play(final PlaybackSource source,boolean exo){
        if(phoneMode)displayMode(true);
        final long videoStart=System.nanoTime();
        previewAtOpen=rules.preview;
        askedToPause=askedToPause||!foreground;
        openingStream=false;server=source;root.removeAllViews();root.setBackgroundColor(Color.BLACK);
        final OriginalPlayerView original=exo?new OriginalPlayerView(this,captionPreference):null;
        final VideoView view=exo?original:new VideoView(this);video=view;
        root.addView(view,new FrameLayout.LayoutParams(-1,-1,Gravity.CENTER));publishFollows();
        if(!demoMode){
            if(exo){
                bitmapCaptions=new BitmapCaptions(this,view);
                root.addView(bitmapCaptions,new FrameLayout.LayoutParams(-1,-1));
            }
            captions=text("",21,WHITE,true);captions.setMaxLines(4);captions.setGravity(Gravity.CENTER);
            captions.setShadowLayer(px(3),0,px(1),Color.BLACK);captions.setBackground(bg(0x80000000,5));
            captions.setPadding(px(8),px(2),px(8),px(2));captions.setVisibility(View.INVISIBLE);
            root.addView(captions);styleCaptions();
            scrub=new PlayScrub(root,view,unit,handler);
        }
        overlay=text("",17,WHITE,false);overlay.setBackground(bg(0xe6101011,14));
        overlay.setPadding(px(17),px(10),px(17),px(10));
        FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.LEFT);
        p.leftMargin=px(35);p.rightMargin=px(35);p.bottomMargin=px(27);p.gravity=Gravity.TOP|Gravity.LEFT;p.topMargin=px(27);root.addView(overlay,p);
        playerTouch=new PlayerTouch(this,view,overlay);
        root.addView(playerTouch,new FrameLayout.LayoutParams(-1,-1));
        if(!demoMode){
            skipNotice=text("",16,WHITE,true);
            skipNotice.setGravity(Gravity.CENTER);skipNotice.setSingleLine(true);
            skipNotice.setMinHeight(px(48));skipNotice.setPadding(px(18),0,px(18),0);
            GradientDrawable pill=bg(0xeb19191b,24);pill.setStroke(Math.max(1,px(1)),0x66ffffff);
            skipNotice.setBackground(pill);skipNotice.setVisibility(View.GONE);
            skipNotice.setOnClickListener(v->keepScene());skipNotice.setFocusable(false);
            FrameLayout.LayoutParams badge=new FrameLayout.LayoutParams(-2,-2,Gravity.RIGHT|Gravity.TOP);
            badge.rightMargin=px(26);badge.topMargin=px(94);root.addView(skipNotice,badge);
        }
        info(demoMode?"正在准备样片…":source.original()?"正在读取网盘原文件…":"正在读取视频分片   ·   "+rules.streamQuality()+"P");
        view.setOnPreparedListener(new MediaPlayer.OnPreparedListener(){public void onPrepared(MediaPlayer mp){
            if(view!=video)return;
            ready=true;videoWidth=exo?original.width():mp.getVideoWidth();videoHeight=exo?original.height():mp.getVideoHeight();
            if(!demoMode)TvTrace.note("PREPARED",videoWidth,videoHeight,TvTrace.elapsed(videoStart),source.downloadedKiB());
            media=mp;appliedRate=100;
            if(!demoMode&&!exo){
                mp.setOnSeekCompleteListener(sender->{if(view==video&&scrub!=null)scrub.settled();});
                mp.setOnTimedTextListener((sender,value)->{
                    if(view==video&&!renderingFile)cue(value==null?"":value.getText());
                });
                if(renderingFile){
                    try{PlayTracks.apply(mp,PlayTracks.DEFAULT,PlayTracks.OFF);}catch(RuntimeException ignored){}
                }
            }
            if(!demoMode&&seekStart>0){
                int duration=view.getDuration();
                if(duration>0&&seekStart>=duration-1000){seekStart=0;if(exo)view.seekTo(0);}
                if(seekStart>0){
                    manualSeek(seekStart);
                    if(!exo)view.seekTo(seekStart);
                    seekGuard=SystemClock.elapsedRealtime()+10000;
                }
            }else if(!demoMode)tryIntro(view,view.getCurrentPosition(),view.getDuration());
            if(!demoMode){handler.postDelayed(checkpoint,5000);handler.postDelayed(tick,250);}
            info(askedToPause?(touchScreen?"已暂停    ·    轻点画面显示控制":"已暂停    ·    按确定继续"):jumpedIntro?"正在跳过片头…":!demoMode&&seekStart>0?"从 "+time(seekStart)+" 继续播放":"正在加载画面…");
            if(!askedToPause)resumePlayback(view);
        }});
        view.setOnInfoListener(new MediaPlayer.OnInfoListener(){public boolean onInfo(MediaPlayer mp,int what,int extra){
            if(video!=view)return true;
            if(what==MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START){
                firstFrame=true;videoWidth=exo?original.width():mp.getVideoWidth();videoHeight=exo?original.height():mp.getVideoHeight();
                if(!demoMode)TvTrace.note("FRAME",videoWidth,videoHeight,TvTrace.elapsed(videoStart),source.downloadedKiB());
                if(!exo&&!demoMode&&!rules.preview&&remoteHub!=null)handler.post(()->{
                    if(view==video&&mp==media&&firstFrame)remoteHub.inspect(mp);
                });
                info(touchScreen?(askedToPause?"已暂停    ·    轻点画面显示控制":"轻点画面查看播放控制"):demoMode?"确定暂停    ·    左右跳转 2 秒":askedToPause?(touchScreen?"已暂停    ·    轻点画面显示控制":"已暂停    ·    按确定继续"):(seekStart>0&&!jumpedIntro?"续播 "+time(seekStart)+"    ·    ":"")+"左右 15 秒    ·    上下换集    ·    菜单设置");
            }else if(what==MediaPlayer.MEDIA_INFO_AUDIO_NOT_PLAYING&&!demoMode&&!exo){
                // A video-only frame is not success if the system rejected its audio decoder.
                handler.post(()->{
                    if(video!=view||server!=source)return;
                    TvTrace.note("PLAYER_ERROR",what,extra,TvTrace.elapsed(videoStart),source.downloadedKiB());
                    if(source.original()&&rules.streamQuality()==PlayRules.ORIGINAL)
                        recover("设备无法解码原画音轨。");
                    else toast("当前音轨无法播放，请切换音轨或画质。");
                });
            }else if(what==MediaPlayer.MEDIA_INFO_BUFFERING_START){buffering=true;watchBuffer();info("正在缓冲…");}
            else if(what==MediaPlayer.MEDIA_INFO_BUFFERING_END){buffering=false;watchBuffer();if(firstFrame)info(askedToPause?"已暂停":"继续播放");}
            return true;
        }});
        view.setOnCompletionListener(new MediaPlayer.OnCompletionListener(){public void onCompletion(MediaPlayer mp){
            if(view!=video)return;
            if(demoMode)result("本地试播已结束","可按返回键回到首页。");
            else{
                int duration=view.getDuration(),pos=view.getCurrentPosition();
                if(!firstFrame){recover(source.failure().isEmpty()?"播放器未能显示首帧。":source.failure());return;}
                int actual=pos>0?pos:lastPosition;
                if(PlayRules.premature(actual,duration)||(actual<=0&&source.failure().length()>0)){
                    recover("视频在片尾前中断，已保留进度。");return;
                }
                finishEpisode(pos,duration);
            }
        }});
        view.setOnErrorListener(new MediaPlayer.OnErrorListener(){public boolean onError(MediaPlayer mp,int what,int extra){
            if(video==view){
                if(!demoMode)TvTrace.note("PLAYER_ERROR",what,extra,TvTrace.elapsed(videoStart),source.downloadedKiB());
                String msg=source.failure().length()>0?source.failure():"系统播放器错误 "+what+" / "+extra+"。请检查网络或切换画质。";
                if(!demoMode&&(source.original()||!firstFrame||source.failure().length()>0||extra==MediaPlayer.MEDIA_ERROR_IO||extra==MediaPlayer.MEDIA_ERROR_TIMED_OUT))
                    recover(msg);
                else result("播放器未能继续",msg);
            }
            return true;
        }});
        handler.postDelayed(new Runnable(){
            int elapsed;
            public void run(){
                if(video!=view||firstFrame)return;
                if(!foreground||(ready&&askedToPause)||options!=null){handler.postDelayed(this,1000);return;}
                elapsed++;
                if(!demoMode&&!source.failure().isEmpty()){recover(source.failure());return;}
                if(elapsed>=(demoMode?25:LocalHls.STARTUP_SECONDS)){
                    if(!demoMode)TvTrace.note("STALL",rules.streamQuality(),ready?1:0,TvTrace.elapsed(videoStart),source.downloadedKiB());
                    if(demoMode)result("等待首帧超时","本机播放器没有显示样片。");
                    else recover(ready?"播放器已就绪，但未收到视频首帧。":"等待网盘分片或播放器准备超时。");
                }else handler.postDelayed(this,1000);
            }
        },1000);
        try{
            if(exo)original.open(source,seekStart,renderingFile,new OriginalPlayerView.Events(){
                public void subtitle(String text,androidx.media3.common.text.CueGroup group){
                    if(view!=video||renderingFile)return;
                    cue(text);
                    if(bitmapCaptions!=null)bitmapCaptions.show(group);
                }
                public void settled(){if(view==video&&scrub!=null)scrub.settled();}
                public void tracks(String summary){
                    if(view==video&&!rules.preview&&remoteHub!=null)remoteHub.inspectExo(summary);
                }
            });
            else view.setVideoURI(Uri.parse(source.location()));
            view.requestFocus();if(!askedToPause)view.start();
        }
        catch(Exception|LinkageError e){
            if(!demoMode)TvTrace.note("PLAYER_ERROR",0,TvTrace.kind(e),TvTrace.elapsed(videoStart),source.downloadedKiB());
            if(source.original())recover("本机播放器无法打开原文件。");
            else result("启动失败","本机播放器无法打开 HLS 流。");
        }
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        if(playerTouch!=null&&e.getAction()==KeyEvent.ACTION_DOWN)playerTouch.hideOnKey();
        int k=e.getKeyCode();
        if(e.getAction()==KeyEvent.ACTION_DOWN)rules.interaction();
        if(video==null)return super.dispatchKeyEvent(e);
        if(skipAction!=EpisodeSkip.NONE&&(k==KeyEvent.KEYCODE_DPAD_CENTER||k==KeyEvent.KEYCODE_ENTER)){
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)keepScene();
            return true;
        }
        if(!demoMode&&(k==KeyEvent.KEYCODE_MENU||k==KeyEvent.KEYCODE_SETTINGS)){
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)showOptions();
            return true;
        }
        if(k==KeyEvent.KEYCODE_BACK){
            if(e.getAction()==KeyEvent.ACTION_UP)onBackPressed();return true;
        }
        boolean next=k==KeyEvent.KEYCODE_DPAD_DOWN||k==KeyEvent.KEYCODE_MEDIA_NEXT;
        boolean prev=k==KeyEvent.KEYCODE_DPAD_UP||k==KeyEvent.KEYCODE_MEDIA_PREVIOUS;
        if(!demoMode&&(next||prev)){
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0){
                int n=index+(next?1:-1);
                if(n>=0&&n<queue.size())startEpisode(playing,queue,n,false);
                else info(next?"已经是最后一集":"已经是第一集");
            }
            return true;
        }
        boolean left=k==KeyEvent.KEYCODE_DPAD_LEFT||k==KeyEvent.KEYCODE_MEDIA_REWIND;
        boolean right=k==KeyEvent.KEYCODE_DPAD_RIGHT||k==KeyEvent.KEYCODE_MEDIA_FAST_FORWARD;
        boolean toggle=k==KeyEvent.KEYCODE_DPAD_CENTER||k==KeyEvent.KEYCODE_ENTER||k==KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE||k==KeyEvent.KEYCODE_MEDIA_PLAY||k==KeyEvent.KEYCODE_MEDIA_PAUSE;
        if(!left&&!right&&!toggle)return super.dispatchKeyEvent(e);
        if(e.getAction()!=KeyEvent.ACTION_DOWN||!foreground||(!ready&&!toggle))return true;
        if(left||right){
            long now=SystemClock.elapsedRealtime();
            if(e.getRepeatCount()>0&&now-lastKeyAt<350)return true;
            int seconds=demoMode?2:PlayRules.seekStep(e.getRepeatCount());
            int base=now-lastKeyAt<1100&&pendingSeek>=0?pendingSeek:video.getCurrentPosition();
            int target=base+(left?-1:1)*seconds*1000;
            int duration=video.getDuration();
            if(duration>0)target=Math.min(target,duration-1000);
            lastKeyAt=now;pendingSeek=Math.max(0,target);seekGuard=0;
            manualSeek(pendingSeek);
            if(scrub!=null)scrub.show(pendingSeek,duration);
            video.seekTo(pendingSeek);info((left?"后退 ":"前进 ")+seconds+" 秒    ·    "+time(pendingSeek));
        }else if(e.getRepeatCount()==0){
            askedToPause=k==KeyEvent.KEYCODE_MEDIA_PAUSE||(k!=KeyEvent.KEYCODE_MEDIA_PLAY&&!askedToPause);
            if(askedToPause){video.pause();remember();}
            else if(ready)resumePlayback(video);
            else video.start();
            watchBuffer();
            info(askedToPause?(touchScreen?"已暂停    ·    轻点画面显示控制":"已暂停    ·    按确定继续"):ready?"继续播放":"正在加载画面…");
        }
        return true;
    }
    @Override public void onBackPressed(){
        if(demoMode)setup(null);
        else if(inLibrary()){if(!library.back())super.onBackPressed();}
        else if(!home||library!=null)returnLibrary();
        else super.onBackPressed();
    }
}
