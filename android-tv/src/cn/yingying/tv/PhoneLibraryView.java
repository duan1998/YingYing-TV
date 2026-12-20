package cn.yingying.tv;

import android.app.Activity;
import android.app.AlertDialog;
import android.graphics.*;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.*;
import android.widget.*;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;

/** Native phone shelves. ListView owns drag, fling, cancellation and row recycling. */
final class PhoneLibraryView extends LibraryView {
    private static final int BG=TvTone.BLACK, WHITE=TvTone.WHITE, SUB=TvTone.SUB;
    private static final int MATCH=-1,WRAP=-2;
    private static final int[] GENRES={HOME,DRAMA,MOVIE,ANIME,ALL};
    private static final String[] LABELS={"推荐","剧集","电影","动漫","全部"};
    private static final int[] TABS={HOME,TRACK,MOOD,RECENT,USER};
    private static final String[] NAMES={"首页","追剧","发现","历史","我的"};
    private final HashMap<String,Position> positions=new HashMap<>();
    private ListView list;
    private HorizontalScrollView chips;
    private String visible="";
    private boolean profile;
    private PhoneDetail page;
    // Coalesce metadata deliveries and keep the current fling alive.
    private boolean scrolling,artPending;
    private final Runnable deliverArt=()->{
        if(!scrolling&&artPending){
            artPending=false;
            super.newArtwork();
        }
    };
    @Override public void newArtwork(){
        artPending=true;
        removeCallbacks(deliverArt);
        postDelayed(deliverArt,220);
    }
    @Override protected void onDetachedFromWindow(){
        scrolling=false;
        super.onDetachedFromWindow();
    }
    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        if(artPending)post(deliverArt);
    }
    private Library.Show shown;
    private int previous=HOME,previousTab;
    private final float density;
    private final int width;
    private static class Position {
        int index,offset,x;
    }
    PhoneLibraryView(Activity a,List<Library.Show> items,History h,Actions callbacks){
        super(a,items,h,callbacks);
        density=getResources().getDisplayMetrics().density;
        int w=getResources().getConfiguration().smallestScreenWidthDp;
        width=w>0?w:360;
        setBackgroundColor(BG);
        render();
    }
    @Override boolean isPhone(){return true;}
    @Override void restoreSelection(LibraryView old){
        if(old instanceof PhoneLibraryView){
            PhoneLibraryView p=(PhoneLibraryView)old;
            p.rememberPosition();
            positions.putAll(p.positions);
            previous=p.previous;previousTab=p.previousTab;
            visible="";
        }
        super.restoreSelection(old);
    }
    @Override String focusState(){
        return "phone=true section="+(profile?USER:section)+" count="+row.size()+" detail="+(detail!=null)
            +" first="+(list==null?-1:list.getFirstVisiblePosition())+" offset="+(list==null||list.getChildCount()==0?0:list.getChildAt(0).getTop())
            +" scroll="+(page==null?0:page.getScrollY());
    }
    private void rememberPosition(){
        if(list==null||visible.isEmpty()||list.getChildCount()==0)return;
        Position p=new Position();
        p.index=list.getFirstVisiblePosition();
        p.offset=list.getChildAt(0).getTop();
        if(chips!=null)p.x=chips.getScrollX();
        positions.put(visible,p);
    }
    private void open(int category,int tab,String value){
        if(category==FIND){
            if(section!=FIND){previous=section;previousTab=currentTab();}
            if(!query.equals(value)){positions.remove(FIND+"/0");if(section==FIND)visible="";}
        }
        profile=category==USER;
        if(profile)render();
        else phoneFilter(category,tab,value);
    }
    private int currentTab(){return section==TRACK?track:section==MOOD?mood:0;}
    @Override public boolean back(){
        if(detail!=null){phoneCloseDetail();return true;}
        if(!profile&&section==FIND){open(previous,previousTab,"");return true;}
        if(profile||section!=HOME){open(HOME,0,"");return true;}
        return false;
    }
    @Override void onLibraryChanged(){render();}
    private void render(){
        rememberPosition();
        removeAllViews();
        list=null;chips=null;scrolling=false;
        if(artPending)post(deliverArt);
        if(detail!=null){
            Library.Show show=detail;
            List<Library.Episode> eps=episodes;
            PhoneDetail next=new PhoneDetail(activity,show,eps,history,selectionNotice.isEmpty()?epCursor:-1,
                selectionNotice.replace("按确定重播本集","可从头播放"),new PhoneDetail.Actions(){
                public void back(){phoneCloseDetail();}
                public void play(int n,boolean restart){actions.play(show,eps,n,restart);}
                public void manage(){manageShow(show);}
            });
            if(shown==show&&page!=null)next.restoreFrom(page);
            page=next;shown=show;
            addView(page,MATCH,MATCH);
            return;
        }
        page=null;shown=null;
        LinearLayout screen=linear(true);
        addView(screen,MATCH,MATCH);
        int active=profile?USER:section;
        boolean browse=active==HOME||active>=DRAMA&&active<=ALL;
        String key=active+"/"+(active==TRACK||active==MOOD?currentTab():0);
        Position saved=positions.get(key);
        visible=key;
        screen.addView(header(active,browse),MATCH,dp(58));
        if(browse)screen.addView(genres(),MATCH,dp(47));
        else if(active==TRACK||active==MOOD)screen.addView(filters(saved),MATCH,dp(52));
        if(profile)screen.addView(profileView(),new LinearLayout.LayoutParams(MATCH,0,1));
        else{
            list=new ListView(activity);
            list.setDivider(null);list.setDividerHeight(0);
            list.setVerticalScrollBarEnabled(false);
            list.setCacheColorHint(Color.TRANSPARENT);
            list.setSelector(android.R.color.transparent);
            list.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
            list.setScrollingCacheEnabled(false);
            list.setItemsCanFocus(true);
            list.setOnScrollListener(new AbsListView.OnScrollListener(){
                public void onScroll(AbsListView v,int first,int count,int total){}
                public void onScrollStateChanged(AbsListView v,int state){
                    if(v!=list)return;
                    scrolling=state!=SCROLL_STATE_IDLE;
                    if(!scrolling&&artPending)post(deliverArt);
                }
            });
            list.setClipToPadding(false);
            list.setPadding(0,0,0,dp(12));
            screen.addView(list,new LinearLayout.LayoutParams(MATCH,0,1));
            boolean calendar=section==TRACK&&track==9;
            boolean feature=active==HOME&&!row.isEmpty();
            LinearLayout intro=linear(true);
            if(feature)intro.addView(hero(row.get(0)),MATCH,dp(Math.min(316,Math.round(width*.65f))));
            int start=feature?1:0;
            int size=calendar?events.size():row.size()-start;
            if(feature&&size>0){
                LinearLayout line=linear(false);
                inset(line,17,0,9,0);
                grow(line,label("我的片库",19,WHITE,true),1);
                line.addView(click(pill("查看全部  ›",13,SUB,0),()->open(ALL,0,"")),WRAP,MATCH);
                intro.addView(line,MATCH,dp(57));
            }else if(!feature){
                if(active==FIND){
                    TextView result=label(query.isEmpty()?"全部影片":"“"+query+"”  ·  "+size+" 部",14,SUB,false);
                    inset(result,17,0,17,0);intro.addView(result,MATCH,dp(41));
                }else intro.addView(new View(activity),MATCH,dp(10));
            }
            if(size==0&&!feature)intro.addView(empty(active,calendar),MATCH,dp(300));
            list.addHeaderView(intro,null,false);
            Rows adapter=new Rows(start,calendar,active==RECENT);
            list.setAdapter(adapter);
            if(saved!=null)list.setSelectionFromTop(Math.min(saved.index,adapter.getCount()),saved.offset);
        }
        View divider=new View(activity);divider.setBackgroundColor(0xff272729);
        screen.addView(divider,MATCH,Math.max(1,dp(.5f)));
        screen.addView(nav(browse||active==FIND?HOME:active),MATCH,dp(63));
    }
    private View header(int active,boolean browse){
        LinearLayout top=linear(false);inset(top,active==FIND?3:17,0,6,0);
        if(browse)top.addView(new Glyph(8,WHITE,24),dp(29),MATCH);
        if(active==FIND)top.addView(icon(7,"返回",()->back()),dp(46),MATCH);
        String title=browse?"莹莹卫视":active==TRACK?"我的追剧":active==MOOD?"发现":active==RECENT?"观看历史":active==FIND?"搜索结果":"我的";
        grow(top,label(title,22,WHITE,true),1);
        if(active!=USER){
            top.addView(icon(5,"搜索片库",()->TvSheet.input(activity,section==FIND?query:"",q->open(FIND,0,q))),dp(48),MATCH);
            if(browse)top.addView(icon(6,"刷新片库",actions::refresh),dp(48),MATCH);
        }
        return top;
    }
    private View genres(){
        LinearLayout bar=linear(false);inset(bar,12,0,12,4);
        for(int i=0;i<GENRES.length;i++){
            int cat=GENRES[i];boolean sel=section==cat;
            TextView t=label(LABELS[i],15,sel?BG:SUB,sel);t.setGravity(Gravity.CENTER);
            t.setBackground(surface(sel?WHITE:0,18));
            t.setSelected(sel);
            LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(0,dp(35),1);
            p.leftMargin=p.rightMargin=dp(3);
            bar.addView(click(t,()->{if(section!=cat)open(cat,0,"");else list.smoothScrollToPositionFromTop(0,0,260);}),p);
        }
        return bar;
    }
    private View filters(Position saved){
        HorizontalScrollView strip=chips=new HorizontalScrollView(activity);
        strip.setHorizontalScrollBarEnabled(false);strip.setOverScrollMode(OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout rail=linear(false);inset(rail,15,0,7,0);
        strip.addView(rail,WRAP,MATCH);
        boolean trackMode=section==TRACK;
        String[] items=trackMode?TRACKS:MOODS;
        for(int i=0;i<items.length;i++){
            int pos=i;boolean sel=currentTab()==pos;
            TextView t=pill(items[i],14,sel?BG:WHITE,sel?WHITE:TvTone.PANEL);
            t.setSelected(sel);
            LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(WRAP,dp(37));
            lp.rightMargin=dp(8);
            rail.addView(click(t,()->open(trackMode?TRACK:MOOD,pos,"")),lp);
            if(sel)strip.post(()->{
                if(strip!=chips)return;
                int x=saved==null?0:saved.x;
                if(t.getLeft()<x||t.getRight()>x+strip.getWidth())x=(t.getRight()+t.getLeft()-strip.getWidth())/2;
                strip.scrollTo(Math.max(x,0),0);
            });
        }
        return strip;
    }
    private View nav(int active){
        LinearLayout bar=linear(false);inset(bar,6,0,6,0);
        for(int i=0;i<TABS.length;i++){
            int dest=TABS[i],color=active==dest?WHITE:0xff9b9ba1;
            LinearLayout item=linear(true);item.setGravity(Gravity.CENTER);
            item.addView(new Glyph(i,color,23),dp(30),dp(28));
            item.addView(label(NAMES[i],11,color,active==dest),WRAP,dp(19));
            item.setSelected(active==dest);item.setBackground(surface(0,15));
            bar.addView(click(item,()->{
                if(dest==active&&list!=null&&dest==section)list.smoothScrollToPositionFromTop(0,0,260);
                else open(dest,dest==TRACK?track:dest==MOOD?mood:0,"");
            }),new LinearLayout.LayoutParams(0,MATCH,1));
        }
        return bar;
    }
    private View hero(Library.Show s){
        FrameLayout wrap=new FrameLayout(activity);
        FrameLayout hero=new FrameLayout(activity);
        FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(MATCH,MATCH);
        p.setMargins(dp(15),dp(8),dp(15),0);wrap.addView(hero,p);
        round(hero,17);
        ImageView art=image(s,true);hero.addView(art,MATCH,MATCH);
        View shade=new View(activity);
        shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,new int[]{0x09000000,0x17000000,0xdd030304}));
        hero.addView(shade,MATCH,MATCH);
        hero.setContentDescription(name(s)+"，查看详情");
        click(hero,()->phoneSelect(s,false));
        LinearLayout overlay=linear(true);inset(overlay,16,0,16,15);
        hero.addView(overlay,new FrameLayout.LayoutParams(MATCH,WRAP,Gravity.BOTTOM));
        Art.Meta data=info(s);
        TextView title=label(name(s),24,WHITE,true);
        overlay.addView(PhoneDetail.titleArea(title,s,data,dp(37),dp(58),dp(238)),MATCH,WRAP);
        String tags=join(data.year,data.genre);
        if(!tags.isEmpty())overlay.addView(label(tags,13,0xffe3e3e6,false),MATCH,dp(21));
        LinearLayout buttons=linear(false);inset(buttons,0,11,0,0);
        String play=shelfPlayLabel(s);
        TextView go=pill("▶   "+play,14,BG,WHITE);go.setMaxWidth(dp(width-170));
        buttons.addView(click(go,()->phoneSelect(s,true)),WRAP,MATCH);
        buttons.addView(new View(activity),dp(10),1);
        buttons.addView(click(pill(MediaTags.film(s,data.genre)?"详情":"选集",14,WHITE,0x8038383d),()->phoneSelect(s,false)),dp(80),MATCH);
        overlay.addView(buttons,MATCH,dp(54));
        return wrap;
    }

    private final class Rows extends BaseAdapter {
        final ArrayList<Library.Show> data=new ArrayList<>(row);
        final ArrayList<String> dates=new ArrayList<>(events);
        final int start,columns;
        final boolean calendar,recent;
        Rows(int start,boolean calendar,boolean recent){
            this.start=start;this.calendar=calendar;this.recent=recent;
            columns=recent?1:width>=480?4:3;
        }
        public int getCount(){return calendar?dates.size():(data.size()-start+columns-1)/columns;}
        public Object getItem(int n){return calendar?dates.get(n):data.get(start+n*columns);}
        public long getItemId(int n){return n;}
        public boolean isEnabled(int n){return false;}
        public boolean areAllItemsEnabled(){return false;}
        public View getView(int n,View recycled,ViewGroup parent){
            if(calendar){
                TextView v=recycled==null?label("",14,WHITE,false):(TextView)recycled;
                v.setSingleLine(false);v.setMaxLines(3);inset(v,18,14,18,14);
                v.setText(dates.get(n).replaceAll(" {2,}","   "));return v;
            }
            if(recent){
                Library.Show s=data.get(n);
                LinearLayout line=linear(false);inset(line,16,0,15,12);
                FrameLayout shot=new FrameLayout(activity);round(shot,10);
                shot.addView(image(s,true),MATCH,MATCH);
                line.addView(shot,dp(width*.36f),dp(width*.215f));
                LinearLayout desc=linear(true);inset(desc,12,0,3,0);desc.setGravity(Gravity.CENTER_VERTICAL);
                desc.addView(label(name(s),16,WHITE,true),MATCH,dp(28));
                desc.addView(label(shelfPlayLabel(s),13,SUB,false),MATCH,dp(23));
                grow(line,desc,1);
                line.addView(icon(8,"继续播放 "+name(s),()->phoneSelect(s,true)),dp(46),dp(56));
                return click(line,()->phoneSelect(s,false));
            }
            LinearLayout line=(LinearLayout)recycled;
            if(line==null){
                line=linear(false);inset(line,10,0,10,12);
                int w=(width-20)/columns-10;
                for(int i=0;i<columns;i++){
                    Poster card=new Poster(w);grow(line,card,1);
                }
            }
            for(int i=0;i<columns;i++){
                int j=start+n*columns+i;
                Poster card=(Poster)line.getChildAt(i);
                if(j<data.size()){card.setVisibility(VISIBLE);card.bindPoster(data.get(j));}
                else card.setVisibility(INVISIBLE);
            }
            return line;
        }
    }
    private final class Poster extends LinearLayout {
        private final ImageView cover;
        private final TextView badge,title;
        private Library.Show item;
        Poster(int w){
            super(PhoneLibraryView.this.activity);
            setOrientation(VERTICAL);inset(this,5,0,5,0);
            FrameLayout tile=new FrameLayout(getContext());round(tile,10);
            addView(tile,MATCH,dp(w*1.45f));
            cover=new ImageView(getContext());cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
            tile.addView(cover,MATCH,MATCH);
            badge=label("",10,WHITE,true);inset(badge,6,3,6,3);badge.setBackground(shape(0xbb111113,6));
            FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(WRAP,WRAP,Gravity.RIGHT|Gravity.TOP);
            p.topMargin=p.rightMargin=dp(5);tile.addView(badge,p);
            title=label("",14,WHITE,false);inset(title,1,5,0,0);
            addView(title,MATCH,dp(31));
            click(this,()->phoneSelect(item,false));
        }
        void bindPoster(Library.Show s){
            if(s==item)return;
            item=s;title.setText(name(s));
            Art.load(cover,s,false);
            int updates=stats(s).updates;
            String note=updates>0?"更新 "+updates+" 集":history.favorite(s)?"已收藏":
                !history.status(s).isEmpty()?history.stateName(s):"";
            badge.setText(note);badge.setVisibility(note.isEmpty()?GONE:VISIBLE);
        }
    }
    private View empty(int active,boolean calendar){
        LinearLayout box=linear(true);box.setGravity(Gravity.CENTER);
        String message=calendar?"还没有更新记录":active==RECENT?"还没有观看记录":active==FIND?"没找到相关影片":
            active==TRACK?"这里暂时没有影片":"暂时没有匹配的影片";
        box.addView(label(message,17,SUB,true),WRAP,dp(66));
        box.addView(click(pill(active==FIND?"重新搜索":"浏览全部",14,BG,WHITE),()->{
            if(active==FIND)TvSheet.input(activity,query,q->open(FIND,0,q));
            else open(ALL,0,"");
        }),dp(120),dp(44));
        return box;
    }
    private View profileView(){
        ScrollView sc=new ScrollView(activity);sc.setVerticalScrollBarEnabled(false);
        LinearLayout body=linear(true);inset(body,16,10,16,30);sc.addView(body,MATCH,WRAP);
        LinearLayout counts=linear(false);counts.setBackground(shape(TvTone.PANEL,16));
        int[] types={2,0,1};
        for(int t:types){
            LinearLayout item=linear(true);item.setGravity(Gravity.CENTER);
            item.addView(label(""+phoneCount(t),22,WHITE,true),WRAP,dp(33));
            item.addView(label(TRACKS[t],13,SUB,false),WRAP,dp(23));
            counts.addView(click(item,()->open(TRACK,t,"")),new LinearLayout.LayoutParams(0,MATCH,1));
        }
        body.addView(counts,MATCH,dp(92));
        body.addView(new View(activity),MATCH,dp(19));
        option(body,"播放设置",actions.optionsLabel(),actions::options);
        if(activity instanceof MainActivity){
            FamilyCenter center=((MainActivity)activity).family;
            option(body,"家庭管理","配对与更新",center::show);
        }
        option(body,"百度网盘授权","",actions::account);
        option(body,"刷新片库",all.size()+" 部",actions::refresh);
        option(body,"手机遥控","",actions::remote);
        option(body,"检测更新","",actions::diagnostics);
        TextView version=label("莹莹卫视   ·   公开版  1.0.24",13,TvTone.DIM,false);
        version.setGravity(Gravity.CENTER);body.addView(version,MATCH,dp(58));
        return sc;
    }
    private void option(LinearLayout body,String text,String hint,Runnable action){
        LinearLayout tile=linear(false);tile.setBackground(surface(TvTone.PANEL,13));inset(tile,16,0,14,0);
        tile.addView(label(text,16,WHITE,false),WRAP,MATCH);
        TextView extra=label(hint,12,SUB,false);extra.setGravity(Gravity.RIGHT|Gravity.CENTER_VERTICAL);
        inset(extra,10,0,8,0);grow(tile,extra,1);
        tile.addView(label("›",22,SUB,false),WRAP,MATCH);
        LinearLayout.LayoutParams p=new LinearLayout.LayoutParams(MATCH,dp(58));p.bottomMargin=dp(9);
        body.addView(click(tile,action),p);
    }
    private void manageShow(Library.Show s){
        String[] states={history.favorite(s)?"取消收藏":"加入收藏","想看","正在追","已看完","弃剧","取消标记"};
        AlertDialog dialog=new AlertDialog.Builder(activity,android.os.Build.VERSION.SDK_INT>=21?
            android.R.style.Theme_Material_Dialog_Alert:android.R.style.Theme_Holo_Dialog)
            .setTitle("收藏与追剧").setItems(states,(d,i)->{if(detail==s)phoneManage(i);})
            .setNegativeButton("取消",null).create();
        dialog.getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);dialog.show();
    }
    private int dp(float f){return Math.round(density*f);}
    private void inset(View v,int l,int t,int r,int b){v.setPadding(dp(l),dp(t),dp(r),dp(b));}
    private String join(String a,String b){
        if(TextUtils.isEmpty(a))return b==null?"":b;
        return TextUtils.isEmpty(b)?a:a+"   ·   "+b;
    }
    private LinearLayout linear(boolean vertical){
        LinearLayout v=new LinearLayout(activity);v.setOrientation(vertical?LinearLayout.VERTICAL:LinearLayout.HORIZONTAL);
        if(!vertical)v.setGravity(Gravity.CENTER_VERTICAL);return v;
    }
    private void grow(LinearLayout parent,View v,int weight){
        parent.addView(v,new LinearLayout.LayoutParams(0,WRAP,weight));
    }
    private <T extends View> T click(T v,Runnable action){
        v.setOnClickListener(view->action.run());return v;
    }
    private TextView label(String s,int size,int color,boolean bold){
        TextView t=new TextView(activity);t.setText(s);t.setGravity(Gravity.CENTER_VERTICAL);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP,size);t.setTextColor(color);t.setSingleLine();
        t.setEllipsize(TextUtils.TruncateAt.END);t.setIncludeFontPadding(false);
        if(bold)t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }
    private TextView pill(String s,int size,int color,int bg){
        TextView t=label(s,size,color,true);t.setGravity(Gravity.CENTER);
        t.setBackground(surface(bg,40));inset(t,14,0,14,0);return t;
    }
    private GradientDrawable shape(int color,int radius){
        GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(dp(radius));return g;
    }
    private StateListDrawable surface(int color,int r){
        StateListDrawable d=new StateListDrawable();
        d.addState(new int[]{android.R.attr.state_pressed},shape(color==WHITE?0xffd0d0d2:0xff404044,r));
        d.addState(new int[0],shape(color,r));return d;
    }
    private void round(View v,int r){
        v.setBackground(shape(TvTone.PANEL,r));
        if(android.os.Build.VERSION.SDK_INT>=21)v.setClipToOutline(true);
    }
    private ImageView image(Library.Show s,boolean wide){
        ImageView v=new ImageView(activity);v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Art.load(v,s,wide);return v;
    }
    private View icon(int kind,String title,Runnable action){
        View g=new Glyph(kind,WHITE,22);g.setContentDescription(title);g.setBackground(surface(0,24));
        return click(g,action);
    }
    private final class Glyph extends View {
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        final int type,side;
        final Path path=new Path();
        Glyph(int type,int color,int side){
            super(PhoneLibraryView.this.activity);this.type=type;this.side=dp(side);
            paint.setColor(color);paint.setStyle(Paint.Style.STROKE);paint.setStrokeWidth(1.85f);
            paint.setStrokeJoin(Paint.Join.ROUND);paint.setStrokeCap(Paint.Cap.ROUND);
        }
        protected void onDraw(Canvas c){
            c.save();c.translate((getWidth()-side)/2f,(getHeight()-side)/2f);c.scale(side/24f,side/24f);
            Path p=path;p.rewind();Paint b=paint;
            switch(type){
            case 0:
                p.moveTo(3,10);p.lineTo(12,2.5f);p.lineTo(21,10);p.lineTo(21,21);p.lineTo(15,21);p.lineTo(15,15);
                p.lineTo(9,15);p.lineTo(9,21);p.lineTo(3,21);p.close();break;
            case 1:
                p.moveTo(5,3);p.lineTo(19,3);p.lineTo(19,21);p.lineTo(12,16.5f);p.lineTo(5,21);p.close();
                p.moveTo(9,8);p.lineTo(15,8);break;
            case 2:
                c.drawCircle(12,12,9,b);p.moveTo(8,16);p.lineTo(10,10);p.lineTo(16,8);p.lineTo(14,14);p.close();break;
            case 3:
                c.drawCircle(12,12,9,b);p.moveTo(12,6);p.lineTo(12,12);p.lineTo(16,14);break;
            case 4:
                c.drawCircle(12,7.5f,4.5f,b);p.moveTo(3.5f,21);p.cubicTo(4,12,20,12,20.5f,21);break;
            case 5:
                c.drawCircle(10,10,7,b);p.moveTo(15,15);p.lineTo(21,21);break;
            case 6:
                p.moveTo(20,8);p.cubicTo(15,-1,3,3,3,12);p.cubicTo(3,22,17,25,21,14);
                p.moveTo(20,3);p.lineTo(20,8);p.lineTo(15,8);break;
            case 7:
                p.moveTo(15,4);p.lineTo(7,12);p.lineTo(15,20);break;
            default:
                b.setStyle(Paint.Style.FILL_AND_STROKE);
                p.moveTo(5,4);p.lineTo(20,12);p.lineTo(5,20);p.close();break;
            }
            c.drawPath(p,b);c.restore();
        }
    }
}
