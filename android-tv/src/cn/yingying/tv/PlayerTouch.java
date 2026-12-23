package cn.yingying.tv;

import android.content.Context;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.util.Locale;

/** Touch chrome is constructed on first tap. The VideoView keeps TV and keyboard focus. */
final class PlayerTouch extends FrameLayout {
    private final MainActivity host;
    private final VideoView video;
    private final TextView legacy;
    private final boolean demo;
    private FrameLayout chrome;
    private TextView elapsed,length;
    private Timeline bar;
    private Icon toggle,rewind,forward;
    private View audio,subtitle,options,skip;
    private float unit;
    private int duration,preview;
    private long previewUntil;
    private boolean touching,dragging,cancelled,fromTouch;
    private final Runnable refresh=()->{
        if(visible()&&current())update();
    };
    private final Runnable timeout=this::hide;

    PlayerTouch(MainActivity activity,VideoView source,TextView message){
        super(activity);host=activity;video=source;legacy=message;demo=activity.demoMode;
        setDescendantFocusability(FOCUS_BLOCK_DESCENDANTS);
        setContentDescription("显示或隐藏播放控制");
        setOnClickListener(v->{
            if(visible())hide();
            else if(current()){
                if(chrome==null)build();
                host.rules.interaction();
                legacy.setAlpha(0f);
                chrome.setVisibility(VISIBLE);update();schedule();
            }
        });
        setFocusable(false);
    }
    private boolean current(){return host.video==video&&isAttachedToWindow();}
    boolean scrubbing(){return dragging;}
    private boolean visible(){return chrome!=null&&chrome.getVisibility()==VISIBLE;}
    private int px(float x){return Math.round(unit*x);}
    private static GradientDrawable shade(boolean top){
        return new GradientDrawable(top?GradientDrawable.Orientation.TOP_BOTTOM:GradientDrawable.Orientation.BOTTOM_TOP,
            new int[]{0xe8000000,0x98000000,0x00000000});
    }
    private LinearLayout row(int gravity,int height){
        LinearLayout row=new LinearLayout(host);
        row.setGravity(Gravity.CENTER);
        chrome.addView(row,new LayoutParams(-1,px(height),gravity));
        return row;
    }
    private TextView label(String value,int size){
        TextView v=new TextView(host);
        v.setText(value);v.setTextColor(Color.WHITE);v.setSingleLine(true);
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(size));v.setGravity(Gravity.CENTER);
        return v;
    }
    private TextView section(LinearLayout row,String name,int tab){
        TextView v=label(name,15);v.setTypeface(Typeface.DEFAULT_BOLD);
        v.setOnClickListener(b->{if(current()&&host.ready){hide();host.touchOptions(tab);}});
        v.setOnTouchListener((b,event)->{
            b.setAlpha(event.getActionMasked()==MotionEvent.ACTION_DOWN?.62f:1f);return false;
        });
        row.addView(v,px(56),px(48));
        return v;
    }
    private void build(){
        unit=Math.min(Math.min(getWidth()/460f,getHeight()/270f),
            Math.max(getResources().getDisplayMetrics().density,Math.min(getWidth()/800f,getHeight()/450f)));
        chrome=new FrameLayout(host);
        addView(chrome,new LayoutParams(-1,-1));
        chrome.setBackgroundColor(0x32000000);
        int margin=Math.max(px(12),getWidth()/24);
        LinearLayout top=row(Gravity.TOP,90);
        top.setBackground(shade(true));top.setPadding(margin,px(6),margin,px(28));
        icon(top,Icon.BACK,"返回",52,()->{hide();host.onBackPressed();});
        TextView title=label(demo?"本地试播":host.nowPlaying,16);
        title.setGravity(Gravity.LEFT|Gravity.CENTER_VERTICAL);title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTypeface(Typeface.DEFAULT_BOLD);title.setPadding(px(4),0,px(10),0);
        top.addView(title,new LinearLayout.LayoutParams(0,-1,1));
        if(!demo){
            skip=section(top,"首尾",1);
            audio=section(top,"音轨",2);
            subtitle=section(top,"字幕",3);
            options=section(top,"设置",0);
        }
        LinearLayout middle=row(Gravity.CENTER,78);
        boolean episodes=!demo&&host.queue!=null&&host.queue.size()>1;
        if(episodes)enable(icon(middle,Icon.PREV,"上一集",66,()->key(KeyEvent.KEYCODE_MEDIA_PREVIOUS)),host.index>0);
        rewind=icon(middle,Icon.REWIND,demo?"后退 2 秒":"后退 15 秒",76,()->jump(-1));
        toggle=icon(middle,Icon.PLAY,"播放",78,()->key(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE));
        forward=icon(middle,Icon.FORWARD,demo?"前进 2 秒":"前进 15 秒",76,()->jump(1));
        if(episodes)enable(icon(middle,Icon.NEXT,"下一集",66,()->key(KeyEvent.KEYCODE_MEDIA_NEXT)),host.index+1<host.queue.size());
        LinearLayout bottom=row(Gravity.BOTTOM,92);
        bottom.setBackground(shade(false));bottom.setPadding(margin,px(26),margin,px(14));
        elapsed=label("00:00",14);length=label("--:--",14);
        bottom.addView(elapsed,px(74),-1);
        bar=new Timeline(host);
        bottom.addView(bar,new LinearLayout.LayoutParams(0,-1,1));
        bottom.addView(length,px(74),-1);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener(){
            public void onStartTrackingTouch(SeekBar b){dragging=true;previewUntil=0;}
            public void onProgressChanged(SeekBar b,int value,boolean user){
                if(user&&dragging)elapsed.setText(time(value));
            }
            public void onStopTrackingTouch(SeekBar b){
                boolean commit=dragging&&!cancelled;
                dragging=false;
                if(commit)commitSeek(b.getProgress());
            }
        });
    }
    private Icon icon(LinearLayout row,int shape,String desc,int size,Runnable action){
        Icon b=new Icon(host,shape);b.setContentDescription(desc);
        b.setOnClickListener(v->{if(current())action.run();});
        row.addView(b,px(size),px(size));
        return b;
    }
    private void enable(View v,boolean enabled){v.setEnabled(enabled);v.setAlpha(enabled?1f:.36f);}
    private void key(int code){
        if(code!=KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)hide();
        fromTouch=true;
        try{host.dispatchKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN,code));}
        finally{fromTouch=false;}
        if(current()&&visible()){
            legacy.setVisibility(GONE);
            update();schedule();
        }
    }
    private void jump(int direction){
        int base=SystemClock.uptimeMillis()<previewUntil?preview:video.getCurrentPosition();
        commitSeek((long)base+direction*(demo?2000:15000));
    }
    private void commitSeek(long value){
        if(!current()||!host.ready||duration<=0)return;
        preview=clamp(value,duration);
        previewUntil=SystemClock.uptimeMillis()+850;
        host.seekFromTouch(preview);update();schedule();
    }
    static int clamp(long target,int total){
        return (int)Math.max(0,Math.min(target,(long)total-1000));
    }
    static String time(int ms){
        int n=Math.max(0,ms)/1000;
        if(n>=3600)return String.format(Locale.ROOT,"%d:%02d:%02d",n/3600,n/60%60,n%60);
        return String.format(Locale.ROOT,"%02d:%02d",n/60,n%60);
    }
    private void update(){
        removeCallbacks(refresh);
        if(!visible()||!current())return;
        boolean ready=host.ready;
        toggle.playState(host.askedToPause);
        if(!demo){enable(skip,ready);enable(audio,ready);enable(subtitle,ready);enable(options,ready);}
        if(!dragging){
            int total=ready?video.getDuration():0;
            duration=Math.max(0,total);
            int position=!ready?0:SystemClock.uptimeMillis()<previewUntil?preview:video.getCurrentPosition();
            enable(rewind,duration>1000);enable(forward,duration>1000);enable(bar,duration>1000);
            bar.setMax(Math.max(1,duration));bar.setProgress(duration>0?position:0);
            elapsed.setText(time(position));length.setText(duration>0?time(duration):"--:--");
        }
        postDelayed(refresh,350);
    }
    private void schedule(){
        removeCallbacks(timeout);
        if(!touching&&visible())postDelayed(timeout,host.askedToPause?6500:3800);
    }
    void hideOnKey(){if(!fromTouch)hide();}
    private void hide(){
        removeCallbacks(refresh);removeCallbacks(timeout);dragging=false;
        if(visible()){
            chrome.setVisibility(GONE);
            legacy.setAlpha(1f);
        }
    }
    @Override public boolean dispatchTouchEvent(MotionEvent e){
        int action=e.getActionMasked();
        cancelled=action==MotionEvent.ACTION_CANCEL;
        if(action==MotionEvent.ACTION_DOWN){touching=true;removeCallbacks(timeout);}
        boolean consumed=super.dispatchTouchEvent(e);
        if(cancelled||action==MotionEvent.ACTION_UP){touching=false;schedule();}
        return consumed;
    }
    @Override protected void onWindowVisibilityChanged(int visibility){
        super.onWindowVisibilityChanged(visibility);
        if(visibility!=VISIBLE)hide();
    }
    @Override protected void onDetachedFromWindow(){hide();super.onDetachedFromWindow();}

    /** Let SeekBar handle taps, RTL, drag tracking and accessibility. Only its paint is custom. */
    private final class Timeline extends SeekBar{
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        Timeline(Context context){
            super(context);setContentDescription("播放进度");setThumb(null);setBackground(null);
            setPadding(px(10),0,px(10),0);
        }
        @Override protected synchronized void onDraw(Canvas canvas){
            float start=getPaddingLeft(),end=getWidth()-getPaddingRight(),mid=getHeight()/2f;
            if(getLayoutDirection()==LAYOUT_DIRECTION_RTL){float t=start;start=end;end=t;}
            float at=start+(end-start)*getProgress()/Math.max(1,getMax());
            p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeWidth(unit*(dragging?5:3));
            p.setColor(0x69ffffff);canvas.drawLine(start,mid,end,mid,p);
            p.setColor(Color.WHITE);canvas.drawLine(start,mid,at,mid,p);
            canvas.drawCircle(at,mid,unit*(dragging?8:5),p);
        }
    }

    /** Shape artwork in a local 64-unit square, independent of OEM icon fonts. */
    private final class Icon extends View{
        static final int BACK=0,PREV=1,REWIND=2,PLAY=3,FORWARD=4,NEXT=5;
        final int shape;
        final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path=new Path();
        boolean play;
        Icon(Context context,int kind){super(context);shape=kind;setSoundEffectsEnabled(false);}
        void playState(boolean paused){
            if(play!=paused){play=paused;invalidate();}
            setContentDescription(play?"播放":"暂停");
        }
        @Override protected void drawableStateChanged(){super.drawableStateChanged();invalidate();}
        private void triangle(Canvas c,float x,float y,float w,float h){
            path.reset();path.moveTo(x,y-h*.5f);path.lineTo(x+w,y);path.lineTo(x,y+h*.5f);path.close();c.drawPath(path,p);
        }
        @Override protected void onDraw(Canvas c){
            float s=Math.min(getWidth(),getHeight())/64f;
            c.save();c.translate(getWidth()*.5f,getHeight()*.5f);c.scale(s,s);
            p.setStyle(Paint.Style.FILL);p.setColor(shape==PLAY?Color.WHITE:shape==BACK?Color.TRANSPARENT:0x98000000);
            if(isPressed())p.setColor(shape==PLAY?0xffc6c6c6:0xd5454545);
            c.drawCircle(0,0,shape==PLAY?26:21,p);
            p.setColor(shape==PLAY?0xff101011:Color.WHITE);
            if(shape==PLAY){
                if(play)triangle(c,-6,0,16,19);
                else{c.drawRect(-7,-9,-2,9,p);c.drawRect(2,-9,7,9,p);}
            }else if(shape==BACK){
                p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeWidth(3);p.setStyle(Paint.Style.STROKE);
                path.reset();path.moveTo(5,-11);path.lineTo(-6,0);path.lineTo(5,11);c.drawPath(path,p);
            }else if(shape==NEXT||shape==PREV){
                if(shape==PREV)c.scale(-1,1);
                triangle(c,-7,0,12,16);c.drawRect(5,-8,7.5f,8,p);
            }else{
                c.save();if(shape==FORWARD)c.scale(-1,1);
                p.setStrokeWidth(1.7f);p.setStyle(Paint.Style.STROKE);
                c.drawArc(-12,-12,12,12,-95,314,false,p);
                p.setStyle(Paint.Style.FILL);triangle(c,1,-12,-5.5f,7);c.restore();
                p.setTextAlign(Paint.Align.CENTER);p.setTextSize(10.3f);p.setTypeface(Typeface.DEFAULT_BOLD);
                c.drawText(demo?"2":"15",0,3.6f,p);
            }
            c.restore();
        }
    }
}
