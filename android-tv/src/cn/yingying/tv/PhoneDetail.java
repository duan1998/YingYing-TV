package cn.yingying.tv;

import android.app.Activity;
import android.graphics.*;
import android.graphics.drawable.*;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Portrait library detail. Native children let ScrollView cancel taps when a drag starts. */
final class PhoneDetail extends ScrollView {
    interface Actions {
        void back();
        void play(int n,boolean restart);
        void manage();
    }

    private static final int MATCH=-1,WRAP=-2;
    private static final int BG=TvTone.BLACK, WHITE=TvTone.WHITE, SUB=TvTone.SUB;
    private static final Pattern SERIAL=Pattern.compile("^(?:第\\s*(\\d+)\\s*季\\s*·\\s*)?第\\s*(\\d+)\\s*集(?:\\s*·\\s*(\\d+))?$");
    private final Activity a;
    private final Actions actions;
    private final LinearLayout content;
    private final int widthDp;
    private final float density;
    private int restoreY=-1;
    private View selected;
    private TextView synopsis,expand;
    private boolean expanded;

    PhoneDetail(Activity a,Library.Show show,List<Library.Episode> episodes,History h,
                int currentIndex,String notice,Actions callbacks){
        super(a);
        this.a=a;this.actions=callbacks;
        density=getResources().getDisplayMetrics().density;
        widthDp=getResources().getConfiguration().smallestScreenWidthDp;
        setBackgroundColor(BG);
        setVerticalScrollBarEnabled(false);
        // The body must remain at its natural height even for a short episode list.
        setFillViewport(false);
        setClipToPadding(false);
        content=column();
        addView(content,new LayoutParams(MATCH,WRAP));
        Art.Meta m=Art.get(a,show);
        boolean anime=MediaTags.anime(show,m.genre);

        boolean film=MediaTags.film(show,m.genre);
        String kind=anime?"动漫":film?"电影":"剧集";
        hero(show,h,m,kind);
        LinearLayout body=column();
        body.setPadding(dp(18),dp(12),dp(18),dp(30));
        content.addView(body,MATCH,WRAP);
        boolean valid=currentIndex>=0&&currentIndex<episodes.size();
        if(!TextUtils.isEmpty(notice))body.addView(note(notice),MATCH,WRAP);
        else if(!valid)body.addView(note(episodes.isEmpty()?"暂无视频":"上次选择的视频已不在片库，请重新选择。"),MATCH,WRAP);
        if(valid)playback(body,show,h,episodes,currentIndex);
        description(body,m);
        if(!episodes.isEmpty()&&(!show.movie||episodes.size()>1||!valid))
            grid(body,episodes,h,currentIndex,film,h.stats(show));
    }

    /** Apply once Android has measured the wrapping text and the episode rows. */
    void restoreScroll(int y){restoreY=Math.max(0,y);requestLayout();}
    void restoreFrom(PhoneDetail previous){
        if(previous==null)return;
        if(previous.expanded&&synopsis!=null)setExpanded(true);
        restoreScroll(previous.getScrollY());
    }
    @Override protected void onLayout(boolean changed,int left,int top,int right,int bottom){
        super.onLayout(changed,left,top,right,bottom);
        if(restoreY>=0&&bottom>top){scrollTo(0,restoreY);restoreY=-1;}
    }

    private int dp(float n){return Math.round(density*n);}
    private LinearLayout column(){
        LinearLayout c=new LinearLayout(a);c.setOrientation(LinearLayout.VERTICAL);return c;
    }
    private LinearLayout row(){
        LinearLayout r=new LinearLayout(a);r.setGravity(Gravity.CENTER_VERTICAL);return r;
    }
    private TextView text(String value,int sp,int color,boolean bold){
        TextView t=new TextView(a);t.setText(value);t.setTextColor(color);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP,sp);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    private GradientDrawable shape(int fill,int radius,int edge){
        GradientDrawable d=new GradientDrawable();
        d.setColor(fill);d.setCornerRadius(dp(radius));if(edge!=0)d.setStroke(dp(1),edge);return d;
    }
    private Drawable button(int fill,int radius,int edge){
        StateListDrawable states=new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_pressed},shape(fill==WHITE?0xffc7c7c8:0xff48484a,radius,edge));
        states.addState(new int[]{},shape(fill,radius,edge));
        return states;
    }
    private TextView control(String label,int sp,int foreground,int bg,int radius,Runnable onClick){
        TextView t=text(label,sp,foreground,true);
        t.setGravity(Gravity.CENTER);t.setMinHeight(dp(48));
        t.setPadding(dp(12),dp(8),dp(12),dp(8));
        t.setBackground(button(bg,radius,0));
        t.setOnClickListener(v->{if(isAttachedToWindow())onClick.run();});
        return t;
    }
    private TextView note(String s){
        TextView t=text(s,14,SUB,false);
        t.setPadding(0,0,0,dp(12));return t;
    }
    private static String join(String... fields){
        StringBuilder s=new StringBuilder();
        for(String f:fields)if(!TextUtils.isEmpty(f)){
            if(s.length()>0)s.append("   ·   ");
            s.append(f.trim());
        }
        return s.toString();
    }
    // Keep the original label measured even when the logo is visible. Metadata and
    // controls below it keep their position through both catalog and bitmap updates.
    static View titleArea(TextView title,Library.Show show,Art.Meta meta,int textHeight,int logoHeight,int maxWidth){
        FrameLayout area=new FrameLayout(title.getContext());
        area.setMinimumHeight(logoHeight);
        area.addView(title,new FrameLayout.LayoutParams(MATCH,textHeight,Gravity.BOTTOM));
        if(TextUtils.isEmpty(meta.logo))return area;
        ImageView logo=new ImageView(title.getContext()){
            @Override public void setImageBitmap(Bitmap bitmap){
                boolean ready=bitmap!=null&&!bitmap.isRecycled();
                super.setImageBitmap(ready?bitmap:null);
                setVisibility(ready?VISIBLE:INVISIBLE);
                title.setVisibility(ready?INVISIBLE:VISIBLE);
            }
        };
        logo.setVisibility(INVISIBLE);
        logo.setContentDescription(title.getText());
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setAdjustViewBounds(true);
        logo.setMaxWidth(maxWidth);
        area.addView(logo,new FrameLayout.LayoutParams(WRAP,logoHeight,Gravity.START|Gravity.BOTTOM));
        Art.loadLogo(logo,show);
        return area;
    }
    private void hero(Library.Show show,History h,Art.Meta m,String kind){
        FrameLayout hero=new FrameLayout(a);
        content.addView(hero,MATCH,WRAP);
        // An asynchronously decoded backdrop must not resize the hero or move a tap target.
        ImageView art=new ImageView(a){
            @Override protected void onMeasure(int w,int h){
                super.onMeasure(w,MeasureSpec.getMode(h)==MeasureSpec.EXACTLY?h:MeasureSpec.makeMeasureSpec(1,MeasureSpec.EXACTLY));
            }
        };
        art.setScaleType(ImageView.ScaleType.CENTER_CROP);
        art.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        hero.addView(art,MATCH,MATCH);
        Art.load(art,show,true);
        // A plain MATCH_PARENT View measures to the full viewport under
        // AT_MOST, which can leave zero height for the buttons below it.
        View veil=new View(a){
            @Override protected void onMeasure(int w,int h){
                super.onMeasure(w,MeasureSpec.getMode(h)==MeasureSpec.EXACTLY?h:MeasureSpec.makeMeasureSpec(1,MeasureSpec.EXACTLY));
            }
        };
        veil.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{0x6409090a,0x0509090a,0x1009090a,0x4a09090a,0xcb09090a,BG}));
        hero.addView(veil,MATCH,MATCH);
        LinearLayout info=column();
        info.setMinimumHeight(dp(Math.max(238,Math.min(378,widthDp*.73f))));
        info.setGravity(Gravity.BOTTOM);
        info.setPadding(dp(18),dp(106),dp(18),dp(4));
        TextView title=text(m.title.isEmpty()?show.title:m.title,29,WHITE,true);
        title.setShadowLayer(dp(9),0,dp(1),0xc0000000);
        info.addView(titleArea(title,show,m,WRAP,dp(76),dp(282)),MATCH,WRAP);
        String rating=m.rating.isEmpty()?"":"TMDB "+m.rating;
        String genre=m.genre.contains(kind)?"":kind;
        TextView facts=text(join(genre,m.year,m.genre,rating),13,0xffdededf,false);
        facts.setPadding(0,dp(4),0,0);facts.setLineSpacing(dp(3),1);
        info.addView(facts,MATCH,WRAP);
        hero.addView(info,MATCH,WRAP);
        LinearLayout top=row();
        top.setPadding(dp(14),dp(12),dp(14),0);
        TextView back=control("",14,WHITE,0xb0141416,26,actions::back);
        back.setContentDescription("返回片库");
        symbol(back,Mark.BACK,24,WHITE);
        top.addView(back,dp(48),dp(48));
        top.addView(new Space(a),new LinearLayout.LayoutParams(0,1,1));
        String list=h.status(show).isEmpty()?"追剧":h.stateName(show);
        String favorite=h.favorite(show)?"已收藏":"收藏";
        TextView manage=control(favorite+"  /  "+list,14,WHITE,0xb0141416,26,actions::manage);
        manage.setMaxWidth(dp(Math.max(140,widthDp-100)));
        symbol(manage,h.favorite(show)?Mark.FILLED:Mark.SAVE,18,WHITE);
        top.addView(manage,WRAP,WRAP);
        hero.addView(top,MATCH,WRAP);
    }

    private static String clock(int value){
        int n=Math.max(0,value/1000);
        return n<3600?String.format(Locale.ROOT,"%02d:%02d",n/60,n%60):
            String.format(Locale.ROOT,"%d:%02d:%02d",n/3600,n/60%60,n%60);
    }
    private void playback(LinearLayout body,Library.Show show,History history,List<Library.Episode> eps,int n){
        Library.Episode e=eps.get(n);
        History.Entry mark=history.episode(e);
        boolean resume=mark!=null&&!mark.ended()&&mark.position>=3000;
        boolean retry=e.hasPath(history.pendingPath(show));
        String verb=retry?"重试播放":resume?"继续播放":mark!=null&&mark.ended()?"重新播放":"立即播放";
        Matcher number=SERIAL.matcher(e.title);
        String caption=number.matches()?"第 "+number.group(2)+" 集":"";
        String label=caption.isEmpty()?verb:verb+"   "+caption;
        LinearLayout buttons=row();
        TextView play=control(label,16,TvTone.INK,WHITE,15,()->actions.play(n,false));
        symbol(play,Mark.PLAY,19,TvTone.INK);
        buttons.addView(play,new LinearLayout.LayoutParams(0,MATCH,1));
        if(resume){
            TextView restart=control("从头看",15,WHITE,TvTone.TILE,15,()->actions.play(n,true));
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(WRAP,MATCH);p.leftMargin=dp(10);
            buttons.addView(restart,p);
        }
        body.addView(buttons,MATCH,WRAP);
        String name=!show.movie&&(caption.isEmpty()||!e.title.equals(caption))?e.title:"";
        String played=resume?"已看到 "+clock(mark.position)+(mark.duration>0?" / "+clock(mark.duration):""):"";
        if(!name.isEmpty()||!played.isEmpty()){
            TextView detail=text(join(name,played),13,SUB,false);
            detail.setPadding(0,dp(9),0,0);detail.setLineSpacing(dp(3),1);body.addView(detail,MATCH,WRAP);
        }
    }

    private void description(LinearLayout body,Art.Meta m){
        if(m.summary.isEmpty()&&m.director.isEmpty()&&m.cast.isEmpty())return;
        LinearLayout heading=row();
        heading.setPadding(0,dp(9),0,0);
        heading.addView(text("简介",18,WHITE,true),new LinearLayout.LayoutParams(0,WRAP,1));
        expand=control("展开",14,SUB,0,12,()->setExpanded(!expanded));
        expand.setMinWidth(dp(60));heading.addView(expand,WRAP,WRAP);
        body.addView(heading,MATCH,WRAP);
        StringBuilder s=new StringBuilder(m.summary);
        if(!m.director.isEmpty()){if(s.length()>0)s.append('\n');s.append("导演    ").append(m.director);}
        if(!m.cast.isEmpty()){if(s.length()>0)s.append('\n');s.append("主演    ").append(m.cast);}
        synopsis=text(s.toString(),15,0xffcacacd,false);
        synopsis.setLineSpacing(dp(5),1);synopsis.setEllipsize(TextUtils.TruncateAt.END);
        synopsis.setMaxLines(3);
        synopsis.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->{
            android.text.Layout layout=synopsis.getLayout();
            if(layout==null||layout.getLineCount()==0)return;
            int last=layout.getLineCount()-1;
            boolean more=last>=3||layout.getEllipsisCount(last)>0||layout.getLineEnd(last)<synopsis.length();
            expand.setVisibility(more?VISIBLE:INVISIBLE);
            synopsis.setClickable(more);
        });
        synopsis.setOnClickListener(v->setExpanded(!expanded));
        body.addView(synopsis,MATCH,WRAP);
    }
    private void setExpanded(boolean value){
        expanded=value;expand.setText(value?"收起":"展开");
        synopsis.setMaxLines(value?Integer.MAX_VALUE:3);
    }

    private void grid(LinearLayout body,List<Library.Episode> eps,History history,int current,boolean film,WatchIndex.Info stats){
        LinearLayout heading=row();
        heading.setPadding(0,dp(10),0,dp(2));heading.setMinimumHeight(dp(60));
        heading.addView(text(film?"播放列表":"选集",18,WHITE,true),WRAP,WRAP);
        TextView count=text("  "+eps.size(),15,SUB,false);
        heading.addView(count,new LinearLayout.LayoutParams(0,WRAP,1));
        if(eps.size()>15&&current>=0&&current<eps.size()){
            TextView locate=control("定位当前",14,SUB,0,12,()->{
                if(selected==null)return;
                Rect bounds=new Rect();
                selected.getDrawingRect(bounds);offsetDescendantRectToMyCoords(selected,bounds);
                smoothScrollTo(0,Math.max(0,bounds.top-getHeight()/3));
            });
            heading.addView(locate,WRAP,WRAP);
        }
        body.addView(heading,MATCH,WRAP);
        String gaps=stats.gaps.isEmpty()?"":"疑似缺集  "+stats.gaps;
        String versions=stats.duplicates>0?stats.duplicates+" 个其他版本":"";
        if(!gaps.isEmpty()||!versions.isEmpty())body.addView(note(join(gaps,versions)),MATCH,WRAP);

        int columns=Math.max(2,Math.min(8,(widthDp-26)/68));
        String season=null;
        LinearLayout line=null;
        int col=0;
        for(int i=0;i<eps.size();i++){
            Library.Episode ep=eps.get(i);
            Matcher match=SERIAL.matcher(ep.title);
            boolean serial=match.matches();
            String group=serial?match.group(1):null;
            if(!serial||!TextUtils.equals(season,group)){
                if(line!=null)finishRow(line,columns-col);
                line=null;season=group;
                if(group!=null){
                    TextView t=text("第 "+group+" 季",14,SUB,true);
                    t.setPadding(0,dp(6),0,dp(10));body.addView(t,MATCH,WRAP);
                }
            }
            if(line==null){
                line=row();col=0;
                LinearLayout.LayoutParams row=new LinearLayout.LayoutParams(MATCH,WRAP);
                row.bottomMargin=dp(9);if(serial)row.rightMargin=-dp(8);
                body.addView(line,row);
            }
            String label=serial?match.group(2)+(match.group(3)==null?"":" · "+match.group(3)):ep.title;
            boolean active=i==current;
            History.Entry entry=history.episode(ep);
            TextView cell=new EpisodeButton(entry,active);
            cell.setText(label);cell.setGravity(serial?Gravity.CENTER:Gravity.CENTER_VERTICAL|Gravity.LEFT);
            cell.setTextColor(WHITE);
            cell.setTextSize(TypedValue.COMPLEX_UNIT_SP,serial?16:15);
            if(active)cell.setTypeface(Typeface.DEFAULT_BOLD);
            cell.setMinHeight(dp(54));
            int pad=dp(serial?5:15);
            cell.setPadding(pad,dp(10),pad,dp(12));
            cell.setBackground(button(active?0xff343437:TvTone.PANEL,12,active?WHITE:0));
            String state=entry==null?"":entry.ended()?"已看完":"已看到 "+clock(entry.position);
            cell.setContentDescription(join(ep.title,active?"当前选择":"",state));
            int index=i;
            cell.setOnClickListener(v->{if(isAttachedToWindow())actions.play(index,false);});
            if(active)selected=cell;
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,MATCH,1);
            if(serial)p.rightMargin=dp(8);
            line.addView(cell,p);
            if(!serial||++col==columns)line=null;
        }
        if(line!=null)finishRow(line,columns-col);
    }
    private void finishRow(LinearLayout line,int remaining){
        // Reserve the missing cells' gutters too, keeping all columns aligned.
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,MATCH,remaining);
        p.rightMargin=remaining*dp(8);
        line.addView(new Space(a),p);
    }

    private final class EpisodeButton extends TextView {
        final float ratio;
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        EpisodeButton(History.Entry entry,boolean active){
            super(PhoneDetail.this.a);
            ratio=entry!=null&&entry.duration>0?Math.min(1,entry.position/(float)entry.duration):0;
            paint.setStrokeWidth(dp(2));paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setColor(active?WHITE:SUB);
        }
        @Override protected void onDraw(Canvas canvas){
            super.onDraw(canvas);
            if(ratio>0){
                float x=dp(11),y=getHeight()-dp(6);
                canvas.drawLine(x,y,x+ratio*(getWidth()-2*x),y,paint);
            }
        }
    }

    private void symbol(TextView text,int kind,int size,int color){
        Mark mark=new Mark(kind,color);
        mark.setBounds(0,0,dp(size),dp(size));
        text.setCompoundDrawables(mark,null,null,null);
        if(text.length()>0)text.setCompoundDrawablePadding(dp(6));
    }
    private static final class Mark extends Drawable {
        static final int PLAY=0,BACK=1,SAVE=2,FILLED=3;
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final Path path=new Path();
        Mark(int kind,int color){
            paint.setColor(color);
            paint.setStrokeWidth(2);paint.setStrokeJoin(Paint.Join.ROUND);paint.setStrokeCap(Paint.Cap.ROUND);
            if(kind==BACK||kind==SAVE)paint.setStyle(Paint.Style.STROKE);
            if(kind==BACK){
                path.moveTo(15,5);path.lineTo(8,12);path.lineTo(15,19);
            }else if(kind==PLAY){
                path.moveTo(5,3);path.lineTo(21,12);path.lineTo(5,21);path.close();
            }else{
                path.moveTo(5,3);path.lineTo(19,3);path.lineTo(19,21);
                path.lineTo(12,16);path.lineTo(5,21);path.close();
            }
        }
        @Override public void draw(Canvas c){
            Rect r=getBounds();
            c.save();c.translate(r.left,r.top);c.scale(r.width()/24f,r.height()/24f);
            c.drawPath(path,paint);c.restore();
        }
        @Override public int getOpacity(){return PixelFormat.TRANSLUCENT;}
        @Override public void setAlpha(int value){paint.setAlpha(value);}
        @Override public void setColorFilter(ColorFilter filter){paint.setColorFilter(filter);}
    }
}
