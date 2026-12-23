package cn.yingying.tv;

import android.app.Activity;
import android.app.Dialog;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.SystemClock;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.util.*;
import static cn.yingying.tv.TvTone.*;

final class PlayOptions extends Dialog {
    interface Listener{void close(PlayRules.Settings apply);}
    private interface Change{void run(int step);}
    private final float unit;
    private final boolean phone;
    private final LinearLayout rail,box;
    private final ScrollView scroll;
    private final TextView hint;
    private final Library.Episode episode;
    private final PlayRules rules;
    private final PlayRules.Settings s;
    private final PlayTracks tracks;
    private final PlayMarks marks;
    private final int pos,duration;
    private final String[] titles={"播放","片头片尾","片源与音轨","字幕","书签","观看轨迹"};
    private final Button[] tabs=new Button[titles.length];
    private final int[] timers={0,-1,30,60,90};
    private final int[] offsets={0,5,10,15,20,30,45,60,75,90,105,120,150,180,210,240,270,300,360,420,480};
    private static final int[] PRESSED={android.R.attr.state_pressed},FOCUSED={android.R.attr.state_focused},
        CURRENT={android.R.attr.state_activated},REST={};
    private static final ColorStateList LABELS=new ColorStateList(
        new int[][]{PRESSED,FOCUSED,REST},new int[]{BLACK,BLACK,WHITE});
    private static final ColorStateList TAB_LABELS=new ColorStateList(
        new int[][]{PRESSED,FOCUSED,CURRENT,REST},new int[]{BLACK,BLACK,BLACK,SUB});
    private int page=0;
    private boolean submit,rebuilding;
    private final Button done;
    PlayOptions(Activity a,PlayRules policy,Library.Episode current,PlayRules.Settings settings,
            PlayTracks choices,PlayMarks trail,int position,int length,final Listener listener){
        super(a,android.R.style.Theme_Holo_NoActionBar_Fullscreen);
        rules=policy;episode=current;s=settings;tracks=choices;marks=trail;pos=position;duration=length;
        if(current!=null)s.version=Math.max(0,current.versions.indexOf(current.path));
        android.util.DisplayMetrics m=a.getResources().getDisplayMetrics();
        phone=TvSheet.handset(a);
        boolean portrait=phone&&m.heightPixels>m.widthPixels;
        unit=phone?m.density:Math.min(m.widthPixels/960f,m.heightPixels/540f);
        getWindow().setBackgroundDrawableResource(android.R.color.transparent);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        getWindow().getDecorView().setSystemUiVisibility(5894);
        FrameLayout shade=new FrameLayout(a);
        shade.setBackgroundColor(0xb3000000);
        GradientDrawable panel=bg(PANEL,16);panel.setStroke(Math.max(1,px(1)),EDGE);
        LinearLayout wrap=column();wrap.setBackground(panel);
        if(phone){
            int x=px(portrait?10:24),y=px(portrait?28:10);
            shade.setPadding(x,y,x,y);
            wrap.setPadding(px(12),px(10),px(12),px(12));
            shade.addView(wrap,new FrameLayout.LayoutParams(m.widthPixels-2*x>px(720)?px(720):-1,-1,Gravity.CENTER));
        }else{
            wrap.setPadding(px(26),px(16),px(26),px(16));
            shade.addView(wrap,new FrameLayout.LayoutParams(px(778),px(480),Gravity.CENTER));
        }
        setContentView(shade);
        if(phone)getWindow().setLayout(-1,-1);
        TextView header=label("播放设置"+(current==null?"":"        "+current.title+"   ·   "+time(pos)),phone?19:21,WHITE);
        header.setTypeface(Typeface.DEFAULT,Typeface.BOLD);wrap.addView(header,-1,px(phone&&!portrait?30:40));
        rail=column();box=column();
        scroll=new ScrollView(a);scroll.setVerticalScrollBarEnabled(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        hint=label("",14,SUB);hint.setSingleLine(false);hint.setEllipsize(null);
        if(phone){
            // Keep navigation and apply/cancel pinned even while scrolling long histories.
            wrap.addView(rail,-1,-2);
            wrap.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
            LinearLayout items=column();items.addView(box,-1,-2);
            hint.setPadding(px(6),px(12),px(6),px(10));
            items.addView(hint,-1,-2);
            scroll.addView(items,new ScrollView.LayoutParams(-1,-2));
        }else{
            LinearLayout row=new LinearLayout(a);wrap.addView(row,-1,px(358));
            row.addView(rail,px(152),-1);
            scroll.setPadding(px(22),0,px(5),0);
            row.addView(scroll,new LinearLayout.LayoutParams(0,-1,1));
            scroll.addView(box,new ScrollView.LayoutParams(-1,-2));
            hint.setMaxLines(2);wrap.addView(hint,-1,px(50));
        }
        LinearLayout strip=rail;
        for(int i=0;i<titles.length;i++){
            final int p=i;
            if(phone&&(i==0||portrait&&i==3)){
                strip=new LinearLayout(a);rail.addView(strip,-1,-2);
            }
            final Button b=tabs[i]=button(strip,titles[i]);
            b.setOnClickListener(new View.OnClickListener(){public void onClick(View v){openPage(p);first();}});
            b.setOnFocusChangeListener(new View.OnFocusChangeListener(){public void onFocusChange(View v,boolean f){
                if(!phone&&f&&!rebuilding&&page!=p)openPage(p);
            }});
        }
        if(phone){
            LinearLayout footer=new LinearLayout(a);wrap.addView(footer,-1,-2);
            button(footer,"取消").setOnClickListener(v->cancel());
            done=button(footer,"应用并返回");done.setActivated(true);
        }else done=button(rail,"应用并返回");
        done.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        done.setOnClickListener(new View.OnClickListener(){public void onClick(View v){apply();}});
        setOnDismissListener(new DialogInterface.OnDismissListener(){public void onDismiss(DialogInterface d){
            listener.close(submit?s:null);
        }});
        openPage(0);first();
    }
    void selectPage(int p){if(p>=0&&p<titles.length){openPage(p);first();}}
    String status(){
        View current=getCurrentFocus();
        return "page="+page+" row="+(current==null?-1:box.indexOfChild(current))
                +" draftPreview="+s.preview+" draftSkip="+s.autoSkip;
    }
    private void first(){for(int i=0;i<box.getChildCount();i++)if(box.getChildAt(i).requestFocus())return;}
    private void apply(){submit=true;dismiss();}
    private static String time(int ms){return String.format(Locale.US,"%02d:%02d",Math.max(ms,0)/60000,Math.max(ms,0)/1000%60);}
    private static String on(boolean value){return value?"开":"关";}
    private static String offset(int value){return value==0?"关闭":time(value*1000);}
    private static int cycle(int[] values,int old,int dir){
        for(int i=0;i<values.length;i++)if(values[i]==old)return values[(i+dir+values.length)%values.length];
        return values[0];
    }
    private void skipSwitch(){
        setting("自动跳过首尾",s.autoSkip?"已开启":"已关闭",d->s.autoSkip=!s.autoSkip);
    }
    private void openPage(int next){
        rebuilding=true;
        page=next;
        for(int i=0;i<titles.length;i++){
            Button tab=tabs[i];
            tab.setActivated(i==page);
            if(!phone)tab.setText((i==page?"●  ":"    ")+titles[i]);
        }
        box.removeAllViews();scroll.scrollTo(0,0);content();rebuilding=false;
    }
    private void content(){
        String guide=phone?"点按选项切换，选好后点「应用并返回」。":"确定或右键调整，左键回分类，菜单键应用，返回取消";
        hint.setText(guide);
        if(page==0){
            setting("播放画质",PlayRules.qualityOption(s.quality),d->s.quality=PlayRules.nextQuality(s.quality,d));
            setting("倍速播放",PlayRules.speedLabel(s.speed),d->s.speed=cycle(PlayRules.RATES,s.speed,d));
            setting("自动连播",on(s.autoplay),d->s.autoplay=!s.autoplay);
            skipSwitch();
            int t=s.timer==-2?rules.timer():s.timer;
            String sleep=t<0?"播完本集停止":t==0?"关闭":s.timer==-2?"剩余 "+((rules.left(SystemClock.elapsedRealtime())+59999)/60000)+" 分钟":t+" 分钟";
            setting("睡眠定时",sleep,d->s.timer=cycle(timers,t,d));
            setting("无人操作保护",s.guard==0?"关闭":"连播 "+s.guard+" 集后确认",d->s.guard=cycle(new int[]{0,2,3,4,5,6},s.guard,d));
            setting("夜间模式",on(s.night),d->s.night=!s.night);
            setting("临时试看",s.preview?"不记进度":"关",d->s.preview=!s.preview);
            String qualityTip=s.quality==PlayRules.ORIGINAL?"原画无法播放时，本集自动尝试 1080P、720P。下一集仍优先原画。":
                s.quality==1080?"1080P 无法播放时，本集自动尝试 720P。下一集仍优先 1080P。":
                "仅请求 720P。定时只停止播放，临时试看在退出应用时关闭。";
            hint.setText(guide+"\n"+qualityTip);
        }else if(page==1){
            skipSwitch();
            if(!s.autoSkip){
                note("已关闭本机所有剧集的自动跳过，保留各剧的时长设置。");
            }else if(s.series){
                String name=s.show.substring(s.show.lastIndexOf('/')+1);
                boolean custom=s.adjusted(),off=custom&&s.intro==0&&s.outro==0;
                note(name);
                setting("本剧跳过首尾",off?"本剧关闭":custom?"自定时长":"逐集识别",d->{
                    if(off)s.resetSkip();else{s.manualSkip=true;s.intro=s.outro=0;}
                });
                if(!custom){
                    EpisodeMarkers m=s.detected;
                    if(episode==null)note("播放时自动读取本集时间点。");
                    else if(m==null||!m.accepts(duration))note("本集暂无可用时间点，保留完整内容。");
                    else{
                        if(m.headTo>0)note("片头     "+time(m.headFrom)+"  –  "+time(m.headTo));
                        if(m.tailTo>0)note("片尾     "+time(m.tailFrom)+"  –  "+time(m.tailTo));
                    }
                }
                if(custom)setting("恢复逐集识别","本剧",d->s.resetSkip());
                if(!off){
                    setting("自定片头",custom?offset(s.intro):"自动",d->{s.manualSkip=true;s.intro=cycle(offsets,s.intro,d);});
                    setting("自定片尾",custom?offset(s.outro):"自动",d->{s.manualSkip=true;s.outro=cycle(offsets,s.outro,d);});
                    if(episode!=null&&pos>=1000&&pos<=480000)setting("用此刻作片头结束",time(pos),d->{s.manualSkip=true;s.intro=pos/1000;});
                    if(episode!=null&&pos>0&&duration-pos>=1000&&duration-pos<=480000)setting("用此刻作片尾开始",time(pos),d->{s.manualSkip=true;s.outro=(duration-pos)/1000;});
                }
                hint.setText(guide+"\n自定时长对整部剧生效。选「从头播放」可看完整片头。");
            }else note("按每集的实际片头片尾自动跳过，保留彩蛋。电影和未识别的部分完整播放。");
            setting("续播前回顾 15 秒",on(s.recap),d->s.recap=!s.recap);
        }else if(page==2){
            if(episode==null){note("播放正片后可切换片源和音轨");return;}
            String path=episode.versions.get(s.version);
            if(episode.versions.size()>1)setting("片源",(s.version+1)+" / "+episode.versions.size(),d->s.version=(s.version+episode.versions.size()+d)%episode.versions.size());
            note(path.substring(path.lastIndexOf('/')+1));
            if(tracks.audio.size()>1)setting("本集音轨",PlayTracks.title(tracks.audio,s.audio==-2?tracks.sound:s.audio),d->s.audio=PlayTracks.next(tracks.audio,s.audio==-2?tracks.sound:s.audio,d));
            else note(tracks.audio.size()==1?"单音轨   "+tracks.audio.get(0).name:"当前片源没有可切换的音轨");
            hint.setText("切换画质或片源后将重新读取音轨。音轨信息取决于百度返回的视频。");
        }else if(page==3){
            if(episode!=null){
                if(tracks.captions.size()>1)setting("本集字幕",PlayTracks.title(tracks.captions,s.subtitle==-2?tracks.sub:s.subtitle),d->s.subtitle=PlayTracks.next(tracks.captions,s.subtitle==-2?tracks.sub:s.subtitle,d));
                else note("当前视频没有可切换的内嵌字幕");
                action("打开本地字幕    ·    SRT / VTT",()->{s.pickFile=true;apply();});
            }
            setting("字幕大小",new String[]{"小","标准","大","加大","特大"}[s.font],d->s.font=(s.font+5+d)%5);
            setting("字幕颜色",PlayRules.COLOR_NAMES[s.color],d->s.color=(s.color+3+d)%3);
            setting("字幕位置",new String[]{"靠下","标准","偏上","再高一点"}[s.vertical],d->s.vertical=(s.vertical+4+d)%4);
            if(episode!=null)setting("外挂同步",s.delay==0?"同步":(s.delay<0?"提前 ":"延后 ")+(Math.abs(s.delay)/1000f)+" 秒",d->s.delay=cycle(new int[]{0,500,1000,1500,2000,2500,3000,-3000,-2500,-2000,-1500,-1000,-500},s.delay,d));
            hint.setText("字号、颜色和位置用于本地字幕和播放器可渲染的文本。画面自带的字幕无法调整。");
        }else{
            if(episode==null){note("播放正片后可查看本剧记录");return;}
            if(s.preview){note("临时试看中，关闭后可使用记录");return;}
            boolean manual=page==4;
            if(manual)action("添加书签   ·   "+time(pos),()->{s.bookmark=true;apply();});
            final List<PlayMarks.Mark> saved=marks.read(manual);
            if(saved.isEmpty())note(manual?"还没有书签":"播放过程中会保留最近的时间点");
            for(final PlayMarks.Mark m:saved){
                action(m.label(),()->{s.jump=m;apply();});
            }
            hint.setText((phone?"点按":"确定")+(manual?"回到该书签。每部剧保留最近 20 个书签。":"回到该时间点。每部剧保留最近 32 条轨迹，每 3 分钟记录一次。"));
        }
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        int key=e.getKeyCode();
        if(key==KeyEvent.KEYCODE_MENU){
            if(e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()==0)apply();
            return true;
        }
        View f=getCurrentFocus();
        if(f!=null&&f.getParent()==box){
            if(key==KeyEvent.KEYCODE_DPAD_LEFT){
                if(e.getAction()==KeyEvent.ACTION_DOWN)tabs[page].requestFocus();
                return true;
            }
            if(key==KeyEvent.KEYCODE_DPAD_RIGHT){
                if(f.getTag() instanceof Change&&e.getAction()==KeyEvent.ACTION_DOWN&&e.getRepeatCount()%3==0)f.performClick();
                return true;
            }
            if(key==KeyEvent.KEYCODE_DPAD_DOWN&&f==box.getChildAt(box.getChildCount()-1)){
                if(e.getAction()==KeyEvent.ACTION_DOWN)done.requestFocus();
                return true;
            }
        }
        if(f!=null&&f.getParent()==rail&&key==KeyEvent.KEYCODE_DPAD_RIGHT){
            if(e.getAction()==KeyEvent.ACTION_DOWN)first();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }
    private void note(String line){
        TextView text=label(line,15,SUB);
        if(phone){
            text.setSingleLine(false);text.setEllipsize(null);
            text.setPadding(px(6),px(12),px(6),px(6));
        }
        box.addView(text,-1,phone?-2:px(44));
    }
    private void action(String title,final Runnable action){
        Button b=button(box,title);b.setOnClickListener(v->action.run());
    }
    private void setting(String label,String value,final Change change){
        final View b=phone?touchSetting(label,value):button(box,label+"        "+value);
        b.setTag(change);
        b.setOnClickListener(v->{
            int index=box.indexOfChild(b);
            rebuilding=true;change.run(1);box.removeAllViews();content();
            if(index<box.getChildCount())box.getChildAt(index).requestFocus();
            rebuilding=false;
        });
    }
    private View touchSetting(String name,String value){
        LinearLayout row=new LinearLayout(getContext());
        row.setFocusable(true);row.setGravity(Gravity.CENTER_VERTICAL);
        row.setBackground(buttonColors(false,false));row.setMinimumHeight(px(52));
        row.setPadding(px(14),px(8),px(14),px(8));
        TextView title=label(name,16,WHITE),detail=label(value,15,WHITE);
        title.setDuplicateParentStateEnabled(true);title.setTextColor(LABELS);
        detail.setDuplicateParentStateEnabled(true);detail.setTextColor(TAB_LABELS);
        detail.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);
        detail.setPadding(px(8),0,0,0);
        detail.setSingleLine(false);detail.setMaxLines(2);detail.setEllipsize(android.text.TextUtils.TruncateAt.END);
        row.addView(title,-2,-2);row.addView(detail,new LinearLayout.LayoutParams(0,-2,1));
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.topMargin=px(7);box.addView(row,lp);
        return row;
    }
    private int px(int n){return Math.round(unit*n);}
    private LinearLayout column(){LinearLayout l=new LinearLayout(getContext());l.setOrientation(LinearLayout.VERTICAL);return l;}
    private GradientDrawable bg(int c,int r){GradientDrawable g=new GradientDrawable();g.setColor(c);g.setCornerRadius(px(r));return g;}
    private TextView label(String text,int size,int color){
        TextView b=new TextView(getContext());b.setText(text);b.setSingleLine();b.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        b.setTextColor(color);b.setGravity(Gravity.LEFT|Gravity.CENTER_VERTICAL);b.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(size));return b;
    }
    private StateListDrawable buttonColors(boolean tab,boolean transparent){
        StateListDrawable colors=new StateListDrawable();
        colors.addState(PRESSED,bg(0xffdedede,8));
        colors.addState(FOCUSED,bg(FOCUS,8));
        colors.addState(CURRENT,bg(tab?FOCUS:EDGE,8));
        colors.addState(REST,bg(transparent?PANEL:TILE,8));
        return colors;
    }
    private Button button(LinearLayout parent,String title){
        final Button b=new Button(getContext());
        boolean tab=phone&&parent!=box;
        b.setText(title);b.setAllCaps(false);b.setFocusable(true);b.setSingleLine(true);b.setEllipsize(android.text.TextUtils.TruncateAt.MIDDLE);
        b.setBackground(buttonColors(tab,parent==rail));
        b.setGravity(tab?Gravity.CENTER:Gravity.CENTER_VERTICAL|Gravity.LEFT);
        b.setPadding(px(tab?2:14),0,px(tab?2:12),0);
        b.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(tab?14:16));b.setTextColor(tab?TAB_LABELS:LABELS);
        LinearLayout.LayoutParams p=tab?new LinearLayout.LayoutParams(0,px(48),1):new LinearLayout.LayoutParams(-1,px(phone?52:43));
        if(tab&&parent.getChildCount()>0)p.leftMargin=px(4);
        p.topMargin=px(tab?4:7);parent.addView(b,p);
        return b;
    }
}
