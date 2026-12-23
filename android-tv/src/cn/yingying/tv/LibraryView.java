package cn.yingying.tv;

import android.app.Activity;
import android.graphics.*;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.view.KeyEvent;
import android.view.MotionEvent;
import android.view.VelocityTracker;
import android.view.ViewConfiguration;
import android.widget.FrameLayout;
import android.widget.OverScroller;
import java.util.*;

/** The whole TV browser is one focus target. At most eight poster slots and a
 * backdrop survive a change of selection, regardless of the size of the drive. */
class LibraryView extends FrameLayout {
    interface Actions {
        void select(Library.Show show);
        void play(Library.Show show,List<Library.Episode> episodes,int index,boolean fromStart);
        void account();
        void refresh();
        void options();
        void remote();
        void diagnostics();
        default void followChanged(){}
        String optionsLabel();
    }
    private static final int BG=TvTone.BLACK,WHITE=TvTone.WHITE,FOCUS=TvTone.FOCUS,
        SOFT=0xffd1d1d3,MUTED=TvTone.SUB,NOTE=0xffe2e2e4;
    private static final int NAV=0,SHELF=1,PRIMARY=2,RESTART=3,GRID=4,LISTS=5,CHOOSE=6;
    static final int HOME=0,RECENT=1,DRAMA=2,MOVIE=3,ANIME=4,ALL=5,FIND=6,REFRESH=7,USER=8,SETTINGS=9;
    static final int TRACK=10,MOOD=11,REMOTE=12,CHECK=13;
    private static final int COLS=5,ROWS=4;
    private static final String[] MENU={"首页","历史","剧集","电影","动漫","全部","搜索","刷新","账号","设置","追剧","推荐","手机遥控","检测更新"};
    private static final int[] ORDER={HOME,RECENT,TRACK,MOOD,DRAMA,MOVIE,ANIME,ALL,FIND,REFRESH,SETTINGS,REMOTE,CHECK,USER};
    private static int menuIndex(int item){for(int i=0;i<ORDER.length;i++)if(ORDER[i]==item)return i;return 0;}
    private static int menuY(int i){return 96+44*i+(i>=9?10:0);}
    static final String[] TRACKS={"正在追","想看清单","我的收藏","最近新增","有新集","已追平","疑似缺集","已看完","已弃剧","更新日历"};
    static final String[] MOODS={"为我挑选","热血爽感","轻松下饭","心动时刻","烟火人间","半小时内","随机一部"};
    private static final String[] WORDS={"","热血|复仇|逆袭|奇幻|动作|冒险|都市|成长","轻喜|喜剧|搞笑|美食|主厨|厨师|日常","浪漫|爱情|恋爱|甜宠|情感|恋人","家庭|生活|治愈|家乡|小城|烟火|温情|年代","",""};
    private static final String[] STATES={"","wish","watching","done","dropped",""};
    private static final int CHOOSE_TRACK=1,CHOOSE_MOOD=2,MANAGE=3,CALENDAR=4;
    private int panel,pick,calendarOffset;
    int track,mood;
    private String luckyPath="";
    final ArrayList<String> events=new ArrayList<>();
    private final HashMap<String,Integer> ranks=new HashMap<>();
    private final HashMap<String,String> reasons=new HashMap<>();
    private final HashMap<String,WatchIndex.Info> indexed=new HashMap<>();
    final Activity activity;
    final History history;
    final Actions actions;
    final ArrayList<Library.Show> all=new ArrayList<>(),row=new ArrayList<>();
    private final Map<String,History.Entry> played=new HashMap<>(),episodeMarks=new HashMap<>();
    // A finished episode alone is not evidence that the series is complete.
    // Cache the known successor only until the next catalogue refresh.
    private final Map<String,String> successors=new HashMap<>();
    private final Map<String,Art.Meta> meta=new HashMap<>();
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG|Paint.FILTER_BITMAP_FLAG);
    private final RectF r=new RectF();
    private final Path path=new Path();
    private final class Slot extends android.widget.ImageView {
        String source;
        boolean driveShown,identified;
        Slot(){super(activity);}
        @Override public void setImageBitmap(Bitmap b){super.setImageBitmap(b);LibraryView.this.invalidate();}
        @Override public void setImageDrawable(Drawable d){super.setImageDrawable(d);LibraryView.this.invalidate();}
        void bind(Library.Show s,boolean hero){
            String key=s==null?null:s.path;
            if(key==null?source==null:key.equals(source))return;
            source=key;identified=driveShown=false;setImageDrawable(null);
            if(s!=null)Art.load(this,s,hero);
        }
    }
    // Two cards can be only partly visible mid-drag. A ring keeps the same
    // ImageView for each overlapping card, even while a cover is decoding.
    private final Slot[] posters=new Slot[8];
    private final Slot hero,wordmark;
    private final Slot preview;
    private Library.Show previewShow;
    private int[] totals;
    private Library.Show[] examples;
    private int nav=HOME,zone=SHELF,offset,epStart;
    int section=HOME,cursor,epCursor;
    String query="";
    private int shelfSection=HOME,shelfIndex;
    private String shelfPath;
    List<Library.Episode> episodes;
    Library.Show detail;
    private boolean quickPlay,replayRequested;
    private boolean touch;
    void touchMode(boolean active){if(touch!=active){touch=active;invalidate();}}
    private String requestedTitle="";
    String selectionNotice="";
    private boolean initialized;
    // isPhone is also used while constructing the base view. Overrides must
    // return a constant. Render the initial phone UI after super() returns.
    boolean isPhone(){return false;}
    void onLibraryChanged(){}
    private final Runnable clock=new Runnable(){
        public void run(){invalidate();postDelayed(this,30000);}
    };
    LibraryView(Activity a,List<Library.Show> shows,History h,Actions callbacks){
        super(a);activity=a;history=h;actions=callbacks;
        if(shows!=null)all.addAll(shows);
        if(isPhone()){
            hero=wordmark=preview=null;
        }else{
            setWillNotDraw(false);setFocusable(true);setFocusableInTouchMode(true);
            hero=new Slot();wordmark=new Slot();preview=new Slot();for(int i=0;i<posters.length;i++)posters[i]=new Slot();
        }
        update();
        if(row.isEmpty()){zone=NAV;nav=REFRESH;}
        initialized=true;
        if(!isPhone())requestFocus();
    }
    @Override protected void onAttachedToWindow(){super.onAttachedToWindow();if(artWaiting)newArtwork();if(!isPhone()){removeCallbacks(clock);postDelayed(clock,30000);}}
    @Override protected void onDetachedFromWindow(){
        removeCallbacks(clock);removeCallbacks(retryArtwork);stopMotion();super.onDetachedFromWindow();
    }
    private static String clean(String v){return v==null?"":v.trim().replace('\n',' ').replace('\r',' ');}
    Art.Meta info(Library.Show s){
        Art.Meta data=meta.get(s.path);
        if(data==null){data=Art.get(activity,s);meta.put(s.path,data);}
        return data;
    }
    String name(Library.Show s){
        String result=clean(info(s).title);return result.length()==0?s.title:result;
    }
    private boolean animation(Library.Show s){
        return MediaTags.anime(s,info(s).genre);

    }
    private boolean film(Library.Show s){
        return MediaTags.film(s,info(s).genre);
    }
    private boolean matches(Library.Show s){
        switch(section){
            case RECENT:return played.containsKey(s.path);
            case DRAMA:return !film(s)&&!animation(s);
            case MOVIE:return film(s);
            case ANIME:return animation(s);
            case FIND:return contains(s,query);
            case TRACK:return inTrack(s,track);
            case MOOD:return inMood(s);
            default:return true;
        }
    }
    private Library.Show current(){return detail!=null?detail:row.isEmpty()?null:row.get(cursor);}
    Library.Show selection(){return current();}
    String focusState(){
        int driveCount=0;
        for(Slot slot:posters)if(slot!=null&&slot.driveShown)driveCount++;
        return "section="+section+" zone="+zone+" cursor="+cursor+" count="+row.size()
            +" detail="+(detail!=null)+" epCursor="+epCursor+" panel="+panel
            +" episodeCount="+(episodes==null?0:episodes.size())
            +" shelfX="+Math.round(position(POSTERS))+" gridY="+Math.round(position(EPISODES))
            +" searchY="+Math.round(position(RESULTS))+" calendarY="+Math.round(position(DATES))
            +" driveCards="+driveCount+" driveHero="+(hero!=null&&hero.driveShown)
            +" logoVisible="+(wordmark!=null&&wordmark.getDrawable() instanceof BitmapDrawable);
    }
    String lastPoster(){return detail!=null?detail.path:shelfPath;}
    void restorePoster(String path){
        if(path==null||detail!=null||section!=HOME)return;
        for(int i=0;i<row.size();i++)if(path.equals(row.get(i).path)){
            cursor=i;zone=SHELF;offset=0;bind();return;
        }
    }
    private void refill(Library.Show keep){
        if(section==MOOD)rank();
        row.clear();for(Library.Show s:all)if(matches(s))row.add(s);
        if(section==MOOD||section==TRACK)Collections.sort(row,new Comparator<Library.Show>(){
            public int compare(Library.Show a,Library.Show b){
                if(section==MOOD)return Integer.compare(ranks.get(b.path),ranks.get(a.path));
                if(track==3)return history.added(b).compareTo(history.added(a));
                if(track==4)return stats(b).date.compareTo(stats(a).date);
                History.Entry x=played.get(a.path),y=played.get(b.path);
                return Long.compare(y==null?0:y.time,x==null?0:x.time);
            }
        });
        if(section==RECENT||section==HOME)Collections.sort(row,new Comparator<Library.Show>(){
            public int compare(Library.Show a,Library.Show b){
                History.Entry x=played.get(a.path),y=played.get(b.path);
                return Long.compare(y==null?0:y.time,x==null?0:x.time);
            }
        });
        cursor=0;offset=0;
        if(keep!=null){
            for(int i=0;i<row.size();i++)if(row.get(i).path.equals(keep.path)){cursor=i;break;}
        }
        if(row.isEmpty()&&detail==null)zone=NAV;
        bind();
    }
    // Moving through sidebar items previews categories. Preserve the last
    // actual poster instead of resetting to whichever category we passed.
    void restoreSelection(LibraryView old){
        if(old==null)return;
        boolean phone=isPhone()&&old.isPhone();
        if(!phone&&(old.shelfPath==null||all.isEmpty()))return;
        // Phone tabs are final selections even if empty (e.g. an empty
        // favorites list). TV sidebar previews still follow the last poster.
        query=old.query;track=old.track;mood=old.mood;luckyPath=old.luckyPath;
        section=nav=phone?old.section:old.shelfSection;zone=SHELF;
        String target=phone?old.lastPoster():old.shelfPath;
        int nearby=phone?old.cursor:old.shelfIndex;
        Library.Show found=null;
        if(target!=null)for(Library.Show s:all)if(target.equals(s.path)){found=s;break;}
        refill(found);
        if(row.isEmpty()){
            if(!phone&&section!=HOME){section=nav=HOME;zone=SHELF;refill(found);}
            return;
        }
        if((found==null||!row.contains(found))&&cursor!=Math.min(nearby,row.size()-1)){
            cursor=Math.min(nearby,row.size()-1);bind();
        }
    }
    public void update(){
        Library.Show keep=current();
        indexed.clear();
        played.clear();episodeMarks.clear();quickPlay=false;
        for(Library.Show s:all){History.Entry h=history.get(s);if(h!=null)played.put(s.path,h);}
        if(detail!=null)preferred();
        refill(keep);
    }
    // Refresh the shelf without cancelling a pending quick-play or moving
    // the user's episode grid cursor while the network read was in flight.
    void progressChanged(){
        if(detail==null&&!quickPlay){update();return;}
        played.clear();episodeMarks.clear();
        for(Library.Show s:all){History.Entry h=history.get(s);if(h!=null)played.put(s.path,h);}
        if(detail!=null&&zone==PRIMARY)preferred();
        if(isPhone())onLibraryChanged();
        invalidate();
    }
    private void rememberShelf(Library.Show s){
        if(s!=null&&detail==null&&zone!=NAV){shelfPath=s.path;shelfSection=section;shelfIndex=cursor;}
    }
    private int boundFirst=-1;
    private void bindPosters(int first){
        boundFirst=first;
        for(int i=first;i<first+posters.length;i++)
            posters[i%posters.length].bind(i<row.size()?row.get(i):null,false);
    }
    private void bind(){
        stopMotion();
        Library.Show s=current();
        rememberShelf(s);
        if(isPhone()){
            if(section==TRACK&&track==9)loadEvents();
            if(initialized)onLibraryChanged();
            return;
        }
        if(cursor<offset)offset=cursor;
        if(cursor>=offset+6)offset=cursor-5;
        hero.bind(s,true);
        String logo=s==null?null:info(s).logo;
        if(logo==null||logo.isEmpty())logo=null;
        if(!java.util.Objects.equals(wordmark.source,logo)){
            wordmark.source=logo;
            Art.loadLogo(wordmark,logo==null?null:s);
        }
        bindPosters(offset);
        String acc=zone==NAV?MENU[nav]:s==null?"片库为空":name(s);
        if(detail!=null){
            acc+=" "+ep().title+" "+(zone==RESTART?"从头播放":zone==PRIMARY?detailPlayLabel():"选集");
            if(!selectionNotice.isEmpty())acc+=" "+selectionNotice;
        }else if(s!=null&&zone==PRIMARY)acc+=" "+shelfPlayLabel(s);
        else if(s!=null&&zone==CHOOSE)acc+=" "+chooseLabel(s);
        if(panel>0)acc=panel==CALENDAR?"更新日历":panelItems()[pick];
        if(panel==CHOOSE_MOOD||panel==CHOOSE_TRACK){
            if(panel==CHOOSE_TRACK&&totals==null){
                totals=new int[9];examples=new Library.Show[9];
                for(Library.Show show:all)for(int tab=0;tab<9;tab++)if(inTrack(show,tab)){
                    if(totals[tab]++==0)examples[tab]=show;
                }
            }
            previewShow=panel==CHOOSE_TRACK&&pick<9?examples[pick]:s;
            if(previewShow==null)previewShow=s;
            if(previewShow==null&&!all.isEmpty())previewShow=all.get(0);
            preview.bind(previewShow,true);
        }else if(previewShow!=null){
            previewShow=null;preview.bind(null,true);totals=null;examples=null;
        }
        setContentDescription(acc);invalidate();
        if(initialized)onLibraryChanged();
    }
    void trackingChanged(){
        indexed.clear();totals=null;
        if(panel==CALENDAR)loadEvents();
        if(section==TRACK||section==MOOD)refill(current());else bind();
    }
    private boolean artWaiting;
    private final Runnable retryArtwork=()->newArtwork();
    public void newArtwork(){
        removeCallbacks(retryArtwork);
        if(!isPhone()&&(motionArea!=NONE||velocity!=null)){
            artWaiting=true;
            postDelayed(retryArtwork,160);
            return;
        }
        artWaiting=false;
        Library.Show keep=current();
        meta.clear();
        if(!isPhone()){
            hero.source=null;preview.source=null;
            for(Slot slot:posters)slot.source=null;
        }
        if(section==MOVIE||section==DRAMA||section==ANIME||section==FIND||section==MOOD)refill(keep);
        else bind();
    }
    private Library.Episode ep(){return episodes.get(epCursor);}
    private History.Entry mark(Library.Episode episode){
        if(!episodeMarks.containsKey(episode.path))episodeMarks.put(episode.path,history.episode(episode));
        return episodeMarks.get(episode.path);
    }
    private void focusEpisode(int n){
        epCursor=n;
        int lastTop=Math.max(0,(episodes.size()+COLS-1)/COLS-ROWS);
        epStart=Math.min(lastTop,epCursor/(COLS*ROWS)*ROWS)*COLS;
    }
    private void focusPlay(){
        // Moving through other rows to reach the button does not confirm them.
        if(!history.pendingPath(detail).isEmpty()){
            int target=history.preferred(detail,episodes);
            if(target>=0)focusEpisode(target);
        }
        zone=PRIMARY;
    }
    private boolean preferred(){
        History.Entry h=played.get(detail.path);
        int target=history.preferred(detail,episodes);
        focusEpisode(Math.max(0,target));
        if(target>=0&&h!=null&&h.ended()&&history.pendingPath(detail).isEmpty()){
            if(episodes.get(epCursor).hasPath(h.path))successors.put(h.path,"");
            else if(epCursor>0)successors.put(h.path,episodes.get(epCursor).title);
        }
        zone=target<0?GRID:PRIMARY;
        selectionNotice=target<0?"上次选择的视频已不在片库，请重新选集":"";
        return target>=0;
    }
    public void episodes(Library.Show show,List<Library.Episode> list){
        if(show==null||list==null||list.isEmpty()){quickPlay=false;return;}
        panel=0;indexed.remove(show.path);history.acknowledge(show);
        detail=show;episodes=list;episodeMarks.clear();
        History.Entry incoming=history.get(show);
        if(incoming==null)played.remove(show.path);else played.put(show.path,incoming);
        boolean choose=zone==CHOOSE;
        boolean found=preferred();
        if(choose)zone=GRID;
        History.Entry recent=played.get(show.path);
        // A refreshed catalogue might not contain the saved file, or there
        // may be no next episode. Let the user decide what to replay.
        boolean play=quickPlay&&found&&(!history.pendingPath(show).isEmpty()||recent==null||
            (ep().hasPath(recent.path)&&(!recent.ended()||replayRequested))||
            (recent.ended()&&epCursor>0&&episodes.get(epCursor-1).hasPath(recent.path)));
        if(quickPlay&&found){
            if(!play)selectionNotice="暂时没有下一集，按确定重播本集";
            else if(!requestedTitle.isEmpty()&&!requestedTitle.equals(ep().title)){
                play=false;zone=GRID;selectionNotice="剧集列表已变化，请重新确认要播放的集数";
            }
        }
        quickPlay=replayRequested=false;requestedTitle="";
        bind();if(!isPhone())requestFocus();
        if(play)actions.play(show,list,epCursor,false);
    }
    private void filter(int which){
        nav=which;
        if(which<=ALL&&section!=which){section=which;refill(null);}
        else bind();
    }
    private static final String LETTERS="ABCDEFGHIJKLMNOPQRSTUVWXYZ1234567890";
    private static final String[] SEARCH_TOOLS={"退格","清空","中文输入","查看结果"};
    private final List<Library.Show> hits=new ArrayList<>();
    private boolean searching;
    private int searchKey,resultIndex;
    private String draft="";
    private boolean contains(Library.Show s,String q){
        Art.Meta m=info(s);
        return (name(s)+" "+s.title+" "+clean(m.genre)+" "+clean(m.director)+" "+clean(m.cast)+" "+clean(m.initials)).toLowerCase(Locale.ROOT).contains(q.toLowerCase(Locale.ROOT));
    }
    private void search(){
        searching=true;searchKey=0;draft="";refreshHits();
    }
    private void refreshHits(){
        stopMotion();hits.clear();resultIndex=0;
        for(Library.Show s:all)if(draft.isEmpty()||contains(s,draft))hits.add(s);
        searchFocus();
    }
    private void searchFocus(){
        setContentDescription("搜索  "+draft+"  "+hits.size()+" 部   "+(searchKey<36?LETTERS.substring(searchKey,searchKey+1):
            searchKey<40?SEARCH_TOOLS[searchKey-36]:hits.isEmpty()?"无匹配":name(hits.get(resultIndex))));
        invalidate();
    }
    private void applySearch(Library.Show target){
        query=draft.trim();searching=false;hits.clear();
        section=nav=query.isEmpty()?ALL:FIND;zone=SHELF;refill(target);requestFocus();
    }
    private void inputChinese(){
        TvSheet.input(activity,draft,value->{if(searching){draft=value.trim();applySearch(null);}});
    }
    private void selectSearch(){
        if(searchKey==40){
            if(!hits.isEmpty()){applySearch(hits.get(resultIndex));confirm();}
        }else if(searchKey==39)applySearch(null);
        else if(searchKey==38)inputChinese();
        else{
            if(searchKey==37)draft="";
            else if(searchKey==36){if(!draft.isEmpty())draft=draft.substring(0,draft.length()-1);}
            else if(draft.length()<48)draft+=LETTERS.charAt(searchKey);
            refreshHits();
        }
    }
    private void navigateSearch(int key,int repeat){
        boolean left=key==KeyEvent.KEYCODE_DPAD_LEFT,right=key==KeyEvent.KEYCODE_DPAD_RIGHT;
        boolean up=key==KeyEvent.KEYCODE_DPAD_UP,down=key==KeyEvent.KEYCODE_DPAD_DOWN;
        if(key==KeyEvent.KEYCODE_MENU){if(repeat==0)inputChinese();return;}
        if(key==KeyEvent.KEYCODE_DPAD_CENTER||key==KeyEvent.KEYCODE_ENTER||key==KeyEvent.KEYCODE_NUMPAD_ENTER){
            if(repeat==0||searchKey==36)selectSearch();return;
        }
        if(searchKey==40){
            if(left)searchKey=5+6*Math.min(5,resultIndex);
            if(up||down)resultIndex=Math.max(0,Math.min(hits.size()-1,resultIndex+(up?-1:1)));
        }else if(searchKey>=36){
            if(up)searchKey=30+new int[]{0,1,3,5}[searchKey-36];
            if(left&&searchKey>36)searchKey--;
            if(right&&(searchKey<39||!hits.isEmpty()))searchKey++;
        }else{
            if(up)searchKey=searchKey<6?36+searchKey*4/6:searchKey-6;
            if(down)searchKey=searchKey>=30?36+(searchKey-30)*4/6:searchKey+6;
            if(left)searchKey+=searchKey%6==0?5:-1;
            if(right)searchKey=searchKey%6==5?(hits.isEmpty()?searchKey-5:40):searchKey+1;
        }
        searchFocus();
    }
    private int hitStart(){
        if(touch)return Math.min(Math.max(0,hits.size()-7),resultIndex);
        return Math.max(0,resultIndex-6);
    }
    private void touchSearch(float x,float y){
        if(x<73||x>1207||y<49||y>669||x>=1065&&y<142){back();return;}
        if(x>=120&&x<640&&y>=126&&y<204){inputChinese();return;}
        if(x>=125&&x<641&&y>=210&&y<540)searchKey=(int)((y-210)/55)*6+(int)((x-125)/86);
        else if(x>=125&&x<641&&y>=550&&y<608)searchKey=36+(int)((x-125)/129);
        else if(x>=705&&x<1160&&y>=149&&y<604){
            int pos=(int)((position(RESULTS)+y-149)/RESULT_STEP);
            if(pos>=hits.size())return;
            resultIndex=pos;searchKey=40;
        }else return;
        selectSearch();
    }
    private void searchPanel(Canvas c){
        c.drawColor(0xcc000000);
        box(c,73,49,1134,620,30,TvTone.PANEL);
        box(c,679,49,528,620,30,0xff202022);
        box(c,679,76,46,566,0,0xff202022);
        text(c,"搜索片库",125,104,31,WHITE,true,250);
        text(c,touch?"点击输入框打字":"菜单键   中文输入",474,106,17,SOFT,false,170);
        box(c,125,142,506,53,13,TvTone.BLACK);
        text(c,draft.isEmpty()?"输入片名首字母，如 XCLF":draft,145,168,22,draft.isEmpty()?MUTED:FOCUS,false,466);
        for(int i=0;i<40;i++){
            boolean tool=i>=36,active=searchKey==i;
            int x=tool?125+(i-36)*129:125+(i%6)*86,y=tool?555:210+i/6*55,w=tool?119:76;
            box(c,x,y,w,46,13,active?FOCUS:tool?TvTone.EDGE:0xff2b2b2e);
            center(c,tool?SEARCH_TOOLS[i-36]:LETTERS.substring(i,i+1),x+w*.5f,y+23,tool?19:22,active?BG:WHITE,true,w-9);
        }
        text(c,touch?"点击字母或数字筛选影片":"方向键移动      确定输入      返回关闭",125,633,16,MUTED,false,520);
        text(c,draft.isEmpty()?"全部影片":"匹配影片",721,104,26,WHITE,true,230);
        text(c,hits.size()+" 部",touch?928:1062,104,20,FOCUS,true,112);
        if(touch)returnButton(c);
        if(hits.isEmpty())center(c,"没有匹配，试试更短的关键词",941,334,21,SOFT,false,414);
        int start=clipList(c,RESULTS,700,149,1172,604);
        for(int i=start;i<Math.min(hits.size(),start+8);i++){
            int y=149+(i-start)*RESULT_STEP;boolean hot=searchKey==40&&resultIndex==i;
            Library.Show s=hits.get(i);
            if(hot)box(c,709,y,455,56,16,FOCUS);
            text(c,num(i+1),727,y+28,17,hot?BG:MUTED,false,55);
            text(c,name(s),787,y+28,21,hot?BG:WHITE,true,345);
            if(!hot)box(c,727,y+59,417,1,0,TvTone.EDGE);
        }
        c.restore();
        text(c,touch?(hits.size()>7?"上下滑动      ":"")+"点击片名选集":"移到片名处，按确定进入选集",725,633,16,SOFT,false,427);
    }
    private void returnButton(Canvas c){
        box(c,1078,80,98,46,23,TvTone.EDGE);
        center(c,"返回",1127,103,20,WHITE,true,88);
    }
    WatchIndex.Info stats(Library.Show s){
        WatchIndex.Info t=indexed.get(s.path);
        if(t==null)indexed.put(s.path,t=history.stats(s));
        return t;
    }
    private boolean inTrack(Library.Show s,int tab){
        String st=history.status(s);
        History.Entry h=played.get(s.path);
        switch(tab){
            case 0:return history.watching(s);
            case 1:return "wish".equals(st);
            case 2:return history.favorite(s);
            case 3:return history.added(s).startsWith("20");
            case 4:return stats(s).updates>0;
            case 5:return h!=null&&h.ended()&&stats(s).count>1&&h.path.equals(stats(s).last);
            case 6:return !stats(s).gaps.isEmpty();
            case 7:return "done".equals(st);
            case 8:return "dropped".equals(st);
            default:return false;
        }
    }
    private String[] tags(Library.Show s){return clean(info(s).genre).split("[ ·、/，,]+");}
    private boolean inMood(Library.Show s){
        if(!ranks.containsKey(s.path))return false;
        if(mood==6)return luckyPath.equals(s.path);
        if(mood==5){
            History.Entry h=played.get(s.path);
            return h!=null&&!h.ended()&&h.duration>0&&h.duration-h.position<=1800000;
        }
        return mood==0||(name(s)+" "+clean(info(s).genre)+" "+clean(info(s).summary)).matches(".*("+WORDS[mood]+").*");
    }
    private void rank(){
        Map<String,Integer> weights=new HashMap<>();
        ranks.clear();reasons.clear();
        for(Library.Show s:all){
            int score=history.favorite(s)?4:0;
            if("dropped".equals(history.status(s)))score=-2;
            else if(played.containsKey(s.path))score+=2;
            if(score!=0)for(String tag:tags(s))if(tag.length()>0&&!"电影".equals(tag)&&!"剧集".equals(tag))
                weights.put(tag,(weights.containsKey(tag)?weights.get(tag):0)+score);
        }
        ArrayList<String> candidates=new ArrayList<>();
        for(Library.Show s:all){
            String st=history.status(s);
            if("dropped".equals(st)||"done".equals(st))continue;
            int score=0;String reason="从片库中挑选";
            for(String tag:tags(s)){
                if(tag.matches("都市|美食|轻喜|喜剧|奇幻|动漫|爱情|动画|家庭")){score+=4;reason="偏好匹配 · "+tag;}
                if(weights.containsKey(tag)){
                    int w=weights.get(tag)-(history.favorite(s)?4:0)-(played.containsKey(s.path)?2:0);
                    score+=w*2;if(w>0)reason="你常看或收藏 · "+tag;
                }
            }
            if(!played.containsKey(s.path))score+=3;
            if("wish".equals(st)){score+=6;reason="已加入想看清单";}
            if(stats(s).updates>0){score+=8;reason="你追的剧有更新";}
            else if(history.favorite(s)){score+=4;reason="来自你的收藏";}
            ranks.put(s.path,score);reasons.put(s.path,reason);candidates.add(s.path);
        }
        if(mood==6&&!candidates.isEmpty()&&!candidates.contains(luckyPath))
            luckyPath=candidates.get(new Random().nextInt(candidates.size()));
    }
    void loadEvents(){
        events.clear();
        for(Library.Show s:all){
            String date=history.added(s);
            if(date.startsWith("20"))events.add(date+"     新入库      "+name(s));
            for(String rec:stats(s).events.split(",")){
                int sep=rec.indexOf('+');
                if(sep==10)events.add(rec.substring(0,10)+"     + "+rec.substring(11)+" 集       "+name(s));
            }
        }
        Collections.sort(events,Collections.reverseOrder());
        calendarOffset=Math.min(calendarOffset,Math.max(0,events.size()-7));
    }
    private String[] panelItems(){
        if(panel==CHOOSE_TRACK)return TRACKS;
        if(panel==CHOOSE_MOOD)return MOODS;
        return new String[]{detail!=null&&history.favorite(detail)?"移出收藏":"加入收藏","想看","在追","已看完","弃剧","取消标记"};
    }
    private void choose(){
        if(panel==CALENDAR){panel=CHOOSE_TRACK;pick=9;bind();return;}
        if(panel==MANAGE){
            if(pick==0)history.favorite(detail,!history.favorite(detail));
            else {history.status(detail,STATES[pick]);actions.followChanged();}
            if(pick>0||isPhone()){panel=0;zone=LISTS;}
            refill(detail);return;
        }
        if(panel==CHOOSE_TRACK&&pick==9){panel=CALENDAR;calendarOffset=0;loadEvents();bind();return;}
        section=nav=panel==CHOOSE_TRACK?TRACK:MOOD;
        if(section==TRACK)track=pick;else{mood=pick;luckyPath="";}
        panel=0;zone=SHELF;refill(null);
    }
    // Native phone controls enter the same catalogue and playback paths as
    // the TV controls, without creating the TV's focus panels or image slots.
    void phoneFilter(int category,int tab,String search){
        if(category==TRACK){
            if(tab<0||tab>=TRACKS.length)return;
            track=tab;
        }else if(category==MOOD){
            if(tab<0||tab>=MOODS.length)return;
            mood=tab;luckyPath="";
        }else if(category==FIND)query=clean(search);
        else if(category<HOME||category>ALL)return;
        clearDetail();
        section=nav=category;zone=SHELF;refill(null);
    }
    void phoneSelect(Library.Show show,boolean playNow){
        if(show==null||detail!=null)return;
        int index=row.indexOf(show);
        if(index<0)return;
        cursor=index;zone=playNow?PRIMARY:CHOOSE;
        rememberShelf(show);
        confirm();
    }
    void phoneManage(int item){
        if(detail==null||item<0||item>=STATES.length)return;
        panel=MANAGE;pick=item;choose();
    }
    int phoneCount(int tab){
        if(tab==9){loadEvents();return events.size();}
        int total=0;
        for(Library.Show show:all)if(inTrack(show,tab))total++;
        return total;
    }
    private void clearDetail(){
        detail=null;episodes=null;episodeMarks.clear();panel=0;quickPlay=false;
        zone=row.isEmpty()?NAV:SHELF;
    }
    void phoneCloseDetail(){
        if(detail!=null){clearDetail();bind();}
    }
    public boolean back(){
        if(motionArea!=NONE)commitMotion();
        if(searching){searching=false;hits.clear();bind();return true;}
        if(panel!=0){if(panel==CALENDAR){panel=CHOOSE_TRACK;pick=9;}else panel=0;bind();return true;}
        quickPlay=false;
        if(detail!=null){clearDetail();bind();return true;}
        if((section==TRACK||section==MOOD)&&zone!=NAV){panel=section==TRACK?CHOOSE_TRACK:CHOOSE_MOOD;pick=section==TRACK?track:mood;bind();return true;}
        if(section!=HOME||zone==NAV&&nav!=HOME){zone=SHELF;filter(HOME);return true;}
        if(zone!=NAV&&!row.isEmpty()){zone=NAV;nav=HOME;bind();return true;}
        return false;
    }
    private void confirm(){
        if(panel!=0){choose();return;}
        if(detail!=null&&zone==LISTS){panel=MANAGE;pick=0;bind();return;}
        if(detail!=null){actions.play(detail,episodes,epCursor,zone==RESTART);return;}
        if(zone==NAV){
            if(nav==REFRESH){actions.refresh();return;}
            if(nav==USER){actions.account();return;}
            if(nav==SETTINGS){actions.options();return;}
            if(nav==REMOTE){actions.remote();return;}
            if(nav==CHECK){actions.diagnostics();return;}
            if(nav==TRACK||nav==MOOD){panel=nav==TRACK?CHOOSE_TRACK:CHOOSE_MOOD;pick=nav==TRACK?track:mood;bind();return;}
            if(nav==FIND){search();return;}
            if(!row.isEmpty())zone=SHELF;
            bind();return;
        }
        if(!row.isEmpty()){
            quickPlay=zone==PRIMARY;
            History.Entry h=played.get(current().path);
            replayRequested=quickPlay&&h!=null&&h.ended()&&(current().movie||"".equals(successors.get(h.path)));
            requestedTitle=quickPlay?shelfTarget(current()):"";
            actions.select(current());
        }
    }
    private void move(int dx,int dy){
        if(panel!=0){
            if(panel==CALENDAR)calendarOffset=Math.max(0,Math.min(Math.max(0,events.size()-7),calendarOffset+dy+dx*7));
            else pick=Math.max(0,Math.min(panelItems().length-1,pick+dy+dx));
            bind();return;
        }
        if(detail!=null){
            selectionNotice="";
            if(zone==GRID){
                if(dy<0&&epCursor<COLS)focusPlay();
                else{
                    int n=epCursor+dx+dy*COLS;
                    if(dy>0&&n>=episodes.size())n=episodes.size()-1;
                    epCursor=Math.max(0,Math.min(episodes.size()-1,n));
                    if(epCursor<epStart)epStart=epCursor/COLS*COLS;
                    else if(epCursor>=epStart+COLS*ROWS)epStart=(epCursor/COLS-ROWS+1)*COLS;
                }
            }else if(dy>0)zone=GRID;
            else if(dx!=0)zone=dx>0?(zone==PRIMARY?RESTART:LISTS):(zone==LISTS?RESTART:PRIMARY);
        }else if(zone==NAV){
            if(dy!=0){filter(ORDER[Math.max(0,Math.min(ORDER.length-1,menuIndex(nav)+dy))]);return;}
            if(dx>0&&(nav==TRACK||nav==MOOD)){confirm();return;}
            if(dx>0&&!row.isEmpty()){zone=SHELF;nav=section;}
        }else if(zone==CHOOSE&&dx<0)zone=PRIMARY;
        else if((zone==PRIMARY||zone==CHOOSE)&&dx>0)zone=CHOOSE;
        else if(dx<0&&(cursor==0||zone==PRIMARY)){zone=NAV;nav=section;}
        else if(dx!=0){cursor=Math.max(0,Math.min(row.size()-1,cursor+dx));zone=SHELF;}
        else if(dy<0)zone=PRIMARY;
        else if(dy>0){
            if(zone==SHELF&&section==HOME&&!played.isEmpty()){filter(RECENT);return;}
            zone=SHELF;
        }
        bind();
    }
    @Override public boolean onKeyDown(int key,KeyEvent event){
        if(isPhone())return super.onKeyDown(key,event);
        if(motionArea!=NONE)commitMotion();
        if(searching&&key!=KeyEvent.KEYCODE_BACK){navigateSearch(key,event.getRepeatCount());return true;}
        switch(key){
            case KeyEvent.KEYCODE_DPAD_LEFT:move(-1,0);break;
            case KeyEvent.KEYCODE_DPAD_RIGHT:move(1,0);break;
            case KeyEvent.KEYCODE_DPAD_UP:move(0,-1);break;
            case KeyEvent.KEYCODE_DPAD_DOWN:move(0,1);break;
            case KeyEvent.KEYCODE_MENU:
                if(event.getRepeatCount()==0){
                    if(panel!=0){panel=0;bind();break;}
                    if(detail==null){zone=NAV;nav=section;}
                    else actions.options();
                    bind();
                }
                break;
            case KeyEvent.KEYCODE_DPAD_CENTER:case KeyEvent.KEYCODE_ENTER:case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if(event.getRepeatCount()==0)confirm();break;
            default:return super.onKeyDown(key,event);
        }
        return true;
    }
    // Fit and center the same logical stage for drawing and hit testing. Never
    // let a tap on a phone's side margin become a tap on the navigation rail.
    private float stageScale(){return Math.min(getWidth()/1280f,getHeight()/720f);}
    private float stageX(float scale){return (getWidth()-1280*scale)/2;}
    private float stageY(float scale){return (getHeight()-720*scale)/2;}
    // Keep offsets in stage units. Android's drag threshold, velocity and
    // friction operate on display pixels, including on high-density tablets.
    private static final int NONE=0,POSTERS=1,EPISODES=2,RESULTS=3,DATES=4;
    private static final int POSTER_STEP=166,ROW_STEP=68,RESULT_STEP=65,DATE_STEP=52;
    private OverScroller scroller;
    private VelocityTracker velocity;
    private ViewConfiguration config;
    private int motionArea,dragArea;
    private boolean moved,stopTap,flinging;
    private float downX,downY,origin,travel;
    private int step(int area){
        return area==POSTERS?POSTER_STEP:area==EPISODES?ROW_STEP:area==RESULTS?RESULT_STEP:DATE_STEP;
    }
    private int limit(int area){
        switch(area){
            case POSTERS:return Math.max(0,row.size()-6)*POSTER_STEP;
            case EPISODES:return episodes==null?0:Math.max(0,(episodes.size()+COLS-1)/COLS-ROWS)*ROW_STEP;
            case RESULTS:return Math.max(0,hits.size()-7)*RESULT_STEP;
            case DATES:return Math.max(0,events.size()-7)*DATE_STEP;
            default:return 0;
        }
    }
    private float position(int area){
        if(area==motionArea)return travel;
        switch(area){
            case POSTERS:return offset*POSTER_STEP;
            case EPISODES:return epStart/COLS*ROW_STEP;
            case RESULTS:return hitStart()*RESULT_STEP;
            case DATES:return calendarOffset*DATE_STEP;
            default:return 0;
        }
    }
    private int areaAt(float x,float y){
        if(searching)return x>=680&&y>=142&&y<610?RESULTS:NONE;
        if(panel==CALENDAR)return y>=190&&y<=590?DATES:NONE;
        if(panel!=0||x<160)return NONE;
        return detail!=null?EPISODES:POSTERS;
    }
    private int clipList(Canvas c,int area,float left,float top,float right,float bottom){
        float pos=position(area);
        int first=(int)(pos/step(area));
        float shift=first*step(area)-pos;
        c.save();r.set(left,top,right,bottom);c.clipRect(r);
        if(area==POSTERS)c.translate(shift,0);else c.translate(0,shift);
        return first;
    }
    private void scrollToPosition(float pos){
        travel=Math.max(0,Math.min(limit(motionArea),pos));
        if(motionArea==POSTERS){
            int first=(int)(travel/POSTER_STEP);
            if(first!=boundFirst)bindPosters(first);
        }
        invalidate();
    }
    private void releaseTracker(){
        if(velocity!=null){velocity.recycle();velocity=null;}
    }
    private void stopMotion(){
        releaseTracker();
        if(scroller!=null)scroller.forceFinished(true);
        motionArea=NONE;flinging=false;
    }
    // Do not change the backdrop, accessibility text or selection on every
    // pixel. Commit them once the list comes to rest.
    private void commitMotion(){
        int area=motionArea;
        if(area==NONE)return;
        int n=Math.min(limit(area)/step(area),Math.round(travel/step(area)));
        stopMotion();
        switch(area){
            case POSTERS:
                if(offset!=n){offset=cursor=n;zone=SHELF;}
                bind();break;
            case EPISODES:
                if(epStart!=n*COLS){
                    epStart=n*COLS;epCursor=epStart;zone=GRID;selectionNotice="";
                }
                bind();break;
            case RESULTS:
                resultIndex=n;searchKey=40;searchFocus();break;
            case DATES:calendarOffset=n;bind();break;
        }
    }
    private void settle(){
        if(motionArea==NONE)return;
        flinging=false;
        int unit=step(motionArea);
        float scale=stageScale();
        int start=Math.round(travel*scale);
        int end=Math.round(Math.min(limit(motionArea),Math.round(travel/unit)*unit)*scale);
        if(Math.abs(end-start)<=1){commitMotion();return;}
        scroller.startScroll(start,0,end-start,0,150);
        postInvalidateOnAnimation();
    }
    @Override public void computeScroll(){
        if(motionArea==NONE||velocity!=null||stageScale()<=0)return;
        if(scroller.computeScrollOffset())scrollToPosition(scroller.getCurrX()/stageScale());
        if(!scroller.isFinished())postInvalidateOnAnimation();
        else if(flinging)settle();
        else commitMotion();
    }
    @Override public boolean onTouchEvent(MotionEvent e){
        if(isPhone())return super.onTouchEvent(e);
        float scale=stageScale();
        int action=e.getActionMasked();
        if(scale<=0||action==MotionEvent.ACTION_CANCEL||action==MotionEvent.ACTION_POINTER_DOWN){
            releaseTracker();settle();return true;
        }
        float x=(e.getX()-stageX(scale))/scale,y=(e.getY()-stageY(scale))/scale;
        boolean inside=x>=0&&x<1280&&y>=0&&y<720;
        if(action==MotionEvent.ACTION_DOWN){
            if(!inside)return true;
            touchMode(true);
            if(scroller==null){config=ViewConfiguration.get(activity);scroller=new OverScroller(activity);}
            stopTap=motionArea!=NONE;
            scroller.forceFinished(true);flinging=false;
            dragArea=areaAt(x,y);
            if(motionArea!=NONE&&dragArea!=motionArea)commitMotion();
            origin=position(dragArea);
            downX=x;downY=y;moved=false;
            releaseTracker();velocity=VelocityTracker.obtain();velocity.addMovement(e);
            return true;
        }
        if(velocity==null)return true;
        velocity.addMovement(e);
        float dx=x-downX,dy=y-downY;
        boolean horizontal=dragArea==POSTERS;
        if(!moved&&Math.max(Math.abs(dx),Math.abs(dy))*scale>config.getScaledTouchSlop()){
            moved=true;
            if(limit(dragArea)>0&&horizontal==(Math.abs(dx)>=Math.abs(dy)))motionArea=dragArea;
            else dragArea=NONE;
        }
        if(moved&&dragArea!=NONE)scrollToPosition(origin-(horizontal?dx:dy));
        if(action!=MotionEvent.ACTION_UP)return true;
        float speed=0;
        if(moved&&dragArea!=NONE){
            velocity.computeCurrentVelocity(1000,config.getScaledMaximumFlingVelocity());
            speed=-(horizontal?velocity.getXVelocity():velocity.getYVelocity());
        }
        releaseTracker();
        if(!moved&&!stopTap&&inside){tap(x,y);return true;}
        if(motionArea==NONE)return true;
        if(Math.abs(speed)>=config.getScaledMinimumFlingVelocity()&&
            (speed>0?travel<limit(motionArea):travel>0)){
            flinging=true;
            scroller.fling(Math.round(travel*scale),0,Math.round(speed),0,0,
                Math.round(limit(motionArea)*scale),0,0);
            postInvalidateOnAnimation();
        }else settle();
        return true;
    }
    private void tap(float x,float y){
        if(searching){touchSearch(x,y);return;}
        if(panel!=0){
            if(panel==CALENDAR||x>=1065&&y<127){back();return;}
            int n=(int)((y-127)/48f);
            if(x>775&&x<1200&&y>=127&&n>=0&&n<panelItems().length){pick=n;choose();}else back();
            return;
        }
        if(detail!=null){
            if(x<150&&y>=82&&y<170){back();return;}
            if(y>=655&&x>=180&&x<400){actions.options();return;}
            if(y>=376&&y<648&&x>=174&&x<1229){
                int column=(int)((x-174)/211),line=(int)((y-376+position(EPISODES))/ROW_STEP);
                int idx=column+line*COLS;
                if(column>=0&&column<COLS&&line>=0&&idx<episodes.size()){
                    epCursor=idx;zone=GRID;selectionNotice="";bind();confirm();
                }
            }else if(y>=254&&y<326&&x>=172&&x<760){
                if(x<410)focusPlay();else zone=x<580?RESTART:LISTS;
                confirm();
            }
        }else if(x<156){
            for(int i=0;i<ORDER.length;i++)if(Math.abs(y-menuY(i))<21){zone=NAV;filter(ORDER[i]);if(ORDER[i]>=FIND)confirm();break;}
        }else if(y>377&&y<650&&x>=171){
            int index=(int)((x-171+position(POSTERS))/POSTER_STEP);
            if(index>=0&&index<row.size()){cursor=index;zone=SHELF;bind();confirm();}
        }else if(y>=254&&y<326&&x>=172&&x<=581&&!row.isEmpty()){zone=x<410?PRIMARY:CHOOSE;confirm();}
    }
    // Drawing coordinates use a 1280 × 720 logical stage. Geometry and text
    // scale together on projectors that report a nonstandard density.
    private void fill(int color){p.setStyle(Paint.Style.FILL);p.setColor(color);}
    private void box(Canvas c,float x,float y,float w,float h,float corner,int color){
        fill(color);r.set(x,y,x+w,y+h);c.drawRoundRect(r,corner,corner,p);
    }
    private void fade(Canvas c,float x,float y,float w,float h,boolean horizontal,int a,int b){
        fill(WHITE);p.setShader(new LinearGradient(x,y,horizontal?x+w:x,horizontal?y:y+h,a,b,Shader.TileMode.CLAMP));
        c.drawRect(x,y,x+w,y+h,p);p.setShader(null);
    }
    private void font(float size,boolean bold){
        p.setTypeface(bold?Typeface.DEFAULT_BOLD:Typeface.DEFAULT);
        p.setTextSize(size);
    }
    private String crop(String s,float width){
        if(p.measureText(s)<=width)return s;
        return s.substring(0,p.breakText(s,true,Math.max(0,width-p.measureText("…")),null)).trim()+"…";
    }
    private void text(Canvas c,String s,float x,float y,float size,int color,boolean bold,float width){
        font(size,bold);fill(color);p.setTextAlign(Paint.Align.LEFT);
        c.drawText(crop(s,width),x,y-(p.ascent()+p.descent())*.5f,p);
    }
    private void center(Canvas c,String s,float x,float y,float size,int color,boolean bold,float width){
        font(size,bold);fill(color);p.setTextAlign(Paint.Align.CENTER);
        c.drawText(crop(s,width),x,y-(p.ascent()+p.descent())*.5f,p);
    }
    private void triangle(Canvas c,float x,float y,float size,int color){
        fill(color);path.reset();path.moveTo(x,y-size);path.lineTo(x+size*1.6f,y);path.lineTo(x,y+size);path.close();
        c.drawPath(path,p);
    }
    private void poly(Canvas c,float... pts){
        path.reset();path.moveTo(pts[0],pts[1]);
        for(int i=2;i<pts.length;i+=2)path.lineTo(pts[i],pts[i+1]);
        c.drawPath(path,p);
    }
    private void icon(Canvas c,int type,float x,float y,int color){
        c.save();c.translate(x,y);
        p.setStyle(Paint.Style.STROKE);p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
        p.setColor(color);p.setStrokeWidth(2.1f);
        switch(type){
            case HOME:poly(c,-11,-1,0,-10,11,-1);poly(c,-8,-3,-8,9,-2,9,-2,3,2,3,2,9,8,9,8,-3);break;
            case RECENT:c.drawCircle(0,0,9,p);poly(c,0,-5,0,0,4,3);break;
            case DRAMA:r.set(-10,-6,10,8);c.drawRoundRect(r,3,3,p);poly(c,-5,-11,0,-6,5,-11);triangle(c,-2,1,3,color);break;
            case MOVIE:r.set(-10,-7,10,9);c.drawRoundRect(r,2,2,p);poly(c,-9,-1,9,-1);poly(c,-5,-7,-2,-1);poly(c,2,-7,5,-1);break;
            case ANIME:poly(c,0,-10,3,-3,10,0,3,3,0,10,-3,3,-10,0,-3,-3,0,-10);poly(c,8,-11,8,-6);poly(c,5.5f,-8.5f,10.5f,-8.5f);break;
            case ALL:for(int i=0;i<4;i++){int a=-9+11*(i%2),b=-9+11*(i/2);r.set(a,b,a+7,b+7);c.drawRoundRect(r,1.6f,1.6f,p);}break;
            case FIND:c.drawCircle(-2,-2,7,p);poly(c,3,3,10,10);break;
            case REFRESH:r.set(-9,-9,9,9);c.drawArc(r,35,295,false,p);poly(c,8,-10,8,-4,2,-4);break;
            case USER:c.drawCircle(0,-5,4.5f,p);r.set(-9,2,9,17);c.drawArc(r,180,180,false,p);break;
            case TRACK:poly(c,-7,-10,7,-10,7,10,0,5,-7,10,-7,-10);break;
            case MOOD:poly(c,-10,0,-3,-3,0,-10,3,-3,10,0,3,3,0,10,-3,3,-10,0);break;
            case REMOTE:r.set(-6,-10,6,10);c.drawRoundRect(r,2,2,p);poly(c,-1,6,1,6);break;
            case CHECK:c.drawCircle(0,0,10,p);poly(c,-4,0,-1,3,5,-3);break;
            case SETTINGS:
                poly(c,-10,-6,-7,-6);c.drawCircle(-4,-6,3,p);poly(c,-1,-6,10,-6);
                poly(c,-10,6,1,6);c.drawCircle(4,6,3,p);poly(c,7,6,10,6);break;
        }
        c.restore();p.setStyle(Paint.Style.FILL);
    }
    private void art(Canvas c,Slot slot,float x,float y,float w,float h,float radius){
        Drawable d=slot.getDrawable();
        if(!(d instanceof BitmapDrawable)){box(c,x,y,w,h,radius,TvTone.PANEL);return;}
        Bitmap b=((BitmapDrawable)d).getBitmap();
        if(!slot.identified){slot.identified=true;slot.driveShown=PanArt.fromDrive(b);}
        float scale=Math.max(w/b.getWidth(),h/b.getHeight()),bw=b.getWidth()*scale,bh=b.getHeight()*scale;
        float left=x+(w-bw)*.5f,top=y+(h-bh)*(radius>0?.5f:.26f);
        c.save();r.set(x,y,x+w,y+h);
        if(radius>0){path.reset();path.addRoundRect(r,radius,radius,Path.Direction.CW);c.clipPath(path);}
        else c.clipRect(r);
        fill(WHITE);r.set(left,top,left+bw,top+bh);c.drawBitmap(b,null,r,p);c.restore();
    }
    private void navigation(Canvas c){
        box(c,0,0,149,720,0,BG);
        box(c,148,24,1,672,0,0x18ffffff);
        triangle(c,24,47,12,TvTone.BRAND);triangle(c,24,47,5,BG);
        text(c,"莹莹卫视",50,47,21,WHITE,true,98);
        if(detail!=null){
            p.setStyle(Paint.Style.STROKE);p.setColor(FOCUS);p.setStrokeWidth(2.3f);
            poly(c,51,117,42,126,51,135);
            text(c,"返回",65,126,20,WHITE,true,82);
            return;
        }
        box(c,25,(menuY(8)+menuY(9))/2,98,1,0,0x1effffff);
        for(int j=0;j<ORDER.length;j++){
            int i=ORDER[j],y=menuY(j);boolean focus=zone==NAV&&i==nav,active=i==section;
            int color=focus?TvTone.INK:active?WHITE:j>=9?MUTED:SOFT;
            if(focus||active)box(c,10,y-19,129,38,19,focus?FOCUS:TvTone.TILE);
            icon(c,i,34,y,color);text(c,MENU[i],57,y,MENU[i].length()>2?18:19,color,active||focus,80);
        }
    }
    private static String num(int v){return v<10?"0"+v:""+v;}
    private static String elapsed(int ms){
        int secs=Math.max(ms,0)/1000;
        return (secs>=3600?secs/3600+":":"")+num(secs/60%60)+":"+num(secs%60);
    }
    private void header(Canvas c){
        Calendar now=Calendar.getInstance();
        box(c,1027,21,220,45,23,0xa8141415);
        fill(TvTone.BRAND);c.drawCircle(1050,43.5f,4.4f,p);
        text(c,"百度网盘",1065,44,17,WHITE,false,84);
        box(c,1150,36,1,16,0,0x48ffffff);
        text(c,num(now.get(Calendar.HOUR_OF_DAY))+":"+num(now.get(Calendar.MINUTE)),1168,43,23,WHITE,true,76);
    }
    private String chooseLabel(Library.Show show){return film(show)?"详情":"选集";}
    private static String playLabel(String verb,String title,String fallback){
        if(title==null||!title.startsWith("第 ")||!title.contains(" 集"))return fallback;
        if(title.contains(" 季 · "))title=title.replace("第 ","").replace(" 季 · ","季 ").replace(" 集","集");
        return verb+title;
    }
    private String shelfTarget(Library.Show show){
        String pending=history.pendingTitle(show);
        if(!pending.isEmpty())return pending;
        History.Entry h=played.get(show.path);
        if(h==null)return history.firstTitle(show);
        if(!h.ended()||show.movie)return h.title;
        String next=successors.get(h.path);
        return next==null?"":next.isEmpty()?h.title:next;
    }
    String shelfPlayLabel(Library.Show show){
        String target=shelfTarget(show);
        if(!history.pendingPath(show).isEmpty())return playLabel("重试",target,"重试播放");
        History.Entry h=played.get(show.path);
        if(h==null)return playLabel("播",target,film(show)?"播放电影":"播放首集");
        if(!h.ended())return playLabel("继续",target,"继续观看");
        if(show.movie||"".equals(successors.get(h.path)))return playLabel("重播",target,"重新播放");
        return playLabel("播",target,"播放下一集");
    }
    String detailPlayLabel(){
        Library.Episode current=ep();
        if(current.hasPath(history.pendingPath(detail)))return playLabel("重试",current.title,"重试播放");
        History.Entry h=mark(current);
        if(h!=null&&h.ended())return playLabel("重播",current.title,"重新播放");
        if(h!=null&&h.position>=3000)return playLabel("继续",current.title,"继续观看");
        return playLabel("播",current.title,"播放本片");
    }
    private void action(Canvas c,String label,int x,int w,boolean focus,boolean main){
        if(focus)box(c,x-3,262,w+6,56,28,FOCUS);
        int fg=focus?TvTone.INK:WHITE;
        box(c,x,265,w,50,25,focus?FOCUS:main?0xff343436:TvTone.TILE);
        if(main)triangle(c,x+24,290,8.5f,fg);
        int available=w-(main?60:28);
        font(20,true);float size=Math.max(16,Math.min(20,20f*available/Math.max(1,p.measureText(label))));
        center(c,label,x+w*.5f+(main?11:0),290,size,fg,true,available);
    }
    private void hero(Canvas c,Library.Show s){
        Art.Meta m=info(s);String title=name(s),year=clean(m.year),genre=clean(m.genre),rating=clean(m.rating);
        String kind=animation(s)?"动漫":film(s)?"电影":"剧集";
        box(c,181,39,46,25,7,TvTone.TILE);center(c,kind,204,51,15,FOCUS,true,42);
        String context=detail!=null?"影片详情":section==RECENT?"观看历史":section==MOOD?reasons.get(s.path):"百度网盘";
        if(history.favorite(s))context+="   ·   已收藏";
        if(!history.status(s).isEmpty())context+="   ·   "+history.stateName(s);
        text(c,context,241,51,17,SOFT,false,490);
        Drawable logo=wordmark.getDrawable();
        if(logo instanceof BitmapDrawable){
            Bitmap b=((BitmapDrawable)logo).getBitmap();
            float ratio=Math.min(510f/b.getWidth(),76f/b.getHeight());
            float w=b.getWidth()*ratio,h=b.getHeight()*ratio;
            fill(WHITE);r.set(181,106-h/2,181+w,106+h/2);
            c.drawBitmap(b,null,r,p);
        }else{
            float size=51;font(size,true);
            if(p.measureText(title)>625)size=Math.max(32,size*625/p.measureText(title));
            text(c,title,178,108,size,WHITE,true,660);
        }
        float mx=182;
        if(rating.length()>0){
            String stars="★ "+rating+"  TMDB";
            text(c,stars,mx,162,19,0xffffd589,true,152);
            mx+=Math.min(p.measureText(stars),152)+22;
        }
        String facts=(year.length()>0?year:"")+(genre.length()>0?(year.length()>0?"    ·    ":"")+genre:"");
        if(facts.isEmpty())facts=kind+"    ·    百度网盘";
        text(c,facts,mx,162,19,SOFT,false,780-mx);
        String desc=clean(m.summary);
        if(desc.length()==0)desc=detail==null?"打开查看网盘中的视频和播放进度。":touch?"点击下方视频开始播放。":"按方向键选择视频，按确定开始播放。";
        font(19,false);int end=p.breakText(desc,true,526,null);
        text(c,desc.substring(0,end),182,205,19,NOTE,false,530);
        text(c,desc.substring(end).trim(),182,233,19,NOTE,false,530);
        if(detail!=null){
            History.Entry h=mark(ep());
            boolean resume=h!=null&&!h.ended()&&h.position>=3000;
            String label=detailPlayLabel();
            action(c,label,182,218,zone==PRIMARY,true);
            action(c,"从头播放",420,151,zone==RESTART,false);
            action(c,"追剧与资料",590,160,zone==LISTS,false);
            String selected=resume?"已看到  "+elapsed(h.position):ep().title;
            if(!resume&&label.contains(selected))return;
            font(18,true);float length=Math.min(420,p.measureText(selected)+32);
            box(c,767,270,length,40,20,0xcc101011);
            text(c,selected,783,290,18,WHITE,true,length-30);
        }else{
            History.Entry h=played.get(s.path);
            String pending=history.pendingTitle(s);
            String next=h==null?null:successors.get(h.path);
            boolean replay=h!=null&&h.ended()&&(s.movie||"".equals(next));
            String label=shelfPlayLabel(s);
            action(c,label,182,218,zone==PRIMARY,true);
            action(c,chooseLabel(s),420,151,zone==CHOOSE,false);
            String caption=!pending.isEmpty()?(label.contains(pending)?"":"上次选择   ·   "+pending):h==null?"":
                !h.ended()?"已看到   "+elapsed(h.position):
                next!=null&&!replay?"":h.title+"   ·   已播完";
            if(!caption.isEmpty()){
                font(17,true);float width=Math.min(432,p.measureText(caption)+32);
                box(c,590,270,width,40,20,0xcc101011);
                text(c,caption,606,290,17,WHITE,true,width-30);
            }
        }
    }
    private void progress(Canvas c,History.Entry h,float x,float y,float w){
        if(h==null||h.duration<=0)return;
        box(c,x,y,w,4,2,0x68a0a0a3);
        box(c,x,y,Math.max(3,w*Math.min(1,h.position/(float)h.duration)),4,2,FOCUS);
    }
    private void shelf(Canvas c){
        String label=section==FIND?"搜索  ·  "+query:section==HOME?"我的片库":section==RECENT?"观看历史":section==ALL?"全部影片":section==TRACK?"追剧  ·  "+TRACKS[track]:section==MOOD?"推荐  ·  "+MOODS[mood]:MENU[section];
        text(c,label,181,row.isEmpty()?65:357,24,WHITE,true,800);
        if(row.isEmpty()){
            String empty=section==RECENT?"还没有观看记录":section==FIND?"没有找到匹配的影片":all.isEmpty()?"暂未找到可播放的影片":"这个分类暂时没有影片";
            String tip=all.isEmpty()?"在左侧选择「刷新」重新读取网盘":"按返回回到首页，或在左侧切换分类";
            if(section==MOOD){empty=mood==5?"没有剩余半小时以内的观看记录":"还没有符合条件的影片";tip="在「推荐」中按确定换种心情";}
            if(section==TRACK)tip=track==3||track==4?"首次读取时建立基准，之后的新内容会出现在这里":"在影片详情中选择「追剧与资料」，或在「追剧」里切换分类";
            center(c,empty,710,312,30,WHITE,true,900);
            center(c,tip,710,405,19,MUTED,false,900);
            return;
        }
        text(c,num(cursor+1)+"   /   "+num(row.size()),1125,357,18,SOFT,true,136);
        int first=clipList(c,POSTERS,160,374,1280,654);
        for(int i=0;i<posters.length&&i+first<row.size();i++){
            Library.Show s=row.get(i+first);
            boolean selected=cursor==i+first,focus=zone==SHELF&&selected;
            int x=181+POSTER_STEP*i,y=392,extra=focus?5:0;
            if(focus){
                box(c,x-11,y-11,168,233,16,FOCUS);
                box(c,x-7,y-7,160,225,12,BG);
            }
            art(c,posters[(i+first)%posters.length],x-extra,y-extra,146+2*extra,211+2*extra,10);
            History.Entry h=played.get(s.path);
            Art.Meta m=info(s);
            if(clean(m.poster).isEmpty()){
                fade(c,x-extra,y+105,146+2*extra,106+extra,false,0x0009090a,0xf209090a);
                center(c,name(s),x+73,y+167,19,WHITE,true,138);
            }
            if(h!=null){
                String badge=film(s)?(h.ended()?"已播完":elapsed(h.position)):h.title.replace(" ","");
                if(!film(s)&&badge.length()>8&&badge.contains("季·第"))badge=badge.replace("第","").replace("季·","季 ");
                font(15,true);float badgeWidth=Math.max(54,Math.min(132,p.measureText(badge)+18));
                box(c,x+7,y+8,badgeWidth,25,5,0xe009090a);
                center(c,badge,x+7+badgeWidth/2,y+20,15,WHITE,true,badgeWidth-10);
                progress(c,h,x+8,y+201,130);
            }
            String badge=stats(s).updates>0?"+"+stats(s).updates+" 集":!stats(s).gaps.isEmpty()?"疑似缺集":history.favorite(s)?"收藏":history.status(s).isEmpty()?"":history.stateName(s);
            if(!badge.isEmpty()){
                font(14,true);float w=Math.min(134,p.measureText(badge)+18);
                box(c,x+138-w,y+165,w,24,6,0xed141415);center(c,badge,x+138-w/2,y+177,14,FOCUS,true,w-12);
            }
            text(c,name(s),x,634,19,focus?FOCUS:SOFT,selected,153);
        }
        c.restore();
        fade(c,1220,374,60,290,true,0x0009090a,BG);
        box(c,181,658,1060,1,0,0x22ffffff);
        String hint="上键播放"+(section==HOME&&!played.isEmpty()?"      下键查看观看历史":"");
        if(zone==PRIMARY||zone==CHOOSE)hint="左右切换播放与选集      下键返回海报";
        if(zone==NAV&&nav==TRACK)hint="按确定打开追剧中心和更新日历";
        if(zone==NAV&&nav==MOOD)hint="按确定选择心情，或按观看偏好选片";
        if(touch){
            text(c,row.size()>6?"左右滑动浏览      点击海报查看详情":"点击海报查看详情",181,685,18,SOFT,false,800);
            return;
        }
        text(c,hint,181,685,16,MUTED,false,570);
        String controls=zone==PRIMARY?"确定播放      菜单切换分类":zone==CHOOSE?"确定打开列表      菜单切换分类":
            "左右选片      确定选集      菜单切换分类";
        text(c,controls,905,685,16,MUTED,false,355);
    }
    private void grid(Canvas c){
        text(c,film(detail)?"播放列表":"选集",181,351,23,WHITE,true,160);
        WatchIndex.Info record=stats(detail);
        String check=record.gaps.isEmpty()?"":"疑似缺集  "+record.gaps;
        if(record.duplicates>0)check+=(check.isEmpty()?"":"    ·   ")+record.duplicates+" 个其他版本";
        if(!selectionNotice.isEmpty())check=selectionNotice;
        text(c,check,305,351,17,NOTE,false,766);
        text(c,(epCursor+1)+" / "+episodes.size(),1125,351,18,SOFT,true,141);
        int first=clipList(c,EPISODES,174,376,1229,648)*COLS;
        for(int i=0;i<(ROWS+1)*COLS&&first+i<episodes.size();i++){
            Library.Episode e=episodes.get(first+i);
            int x=181+(i%COLS)*211,y=383+(i/COLS)*ROW_STEP;
            boolean selected=first+i==epCursor,focus=selected&&zone==GRID;
            History.Entry h=mark(e);
            box(c,x,y,197,54,13,focus?FOCUS:selected?0xff444446:TvTone.PANEL);
            center(c,e.title,x+98,y+26,18,focus?BG:selected?FOCUS:WHITE,selected,178);
            if(h!=null&&h.duration>0){
                if(focus)box(c,x+11,y+46,175*Math.min(1,h.position/(float)h.duration),3,2,TvTone.INK);
                else progress(c,h,x+11,y+46,175);
            }
        }
        c.restore();
        if(episodes.size()>COLS*ROWS){
            int lines=(episodes.size()+COLS-1)/COLS;
            float h=Math.max(15,255f*ROWS/lines);
            box(c,1239,383,4,255,2,TvTone.TILE);
            box(c,1239,383+(255-h)*position(EPISODES)/limit(EPISODES),4,h,2,FOCUS);
        }
        box(c,181,656,1060,1,0,0x22ffffff);
        if(touch){
            box(c,181,662,183,46,23,TvTone.TILE);
            center(c,"播放设置",273,685,20,WHITE,true,166);
            text(c,episodes.size()>COLS*ROWS?"上下滑动选集      点击播放":"点击选集播放",400,685,18,SOFT,false,370);
        }else text(c,"方向键选集      确定播放      按菜单键打开播放设置",181,682,17,MUTED,false,590);
        String summary=clean(actions.optionsLabel());
        font(17,false);float available=Math.min(455,p.measureText(summary));
        text(c,summary,1241-available,682,17,SOFT,false,available+1);
    }
    private int count(int tab){return totals!=null?totals[tab]:0;}
    private void overlay(Canvas c){
        box(c,0,0,1280,720,0,0xd1000000);
        box(c,65,49,1150,618,25,TvTone.PANEL);
        if(panel!=CALENDAR)box(c,767,72,1,568,0,0x23ffffff);
        String title=panel==MANAGE?"我的片单":panel==CHOOSE_MOOD?"今晚看什么":panel==CALENDAR?"更新日历":"追剧中心";
        text(c,title,106,106,32,WHITE,true,624);
        if(touch)returnButton(c);
        if(panel==CALENDAR){
            text(c,"按本机首次发现新内容的日期排列",106,155,20,SOFT,false,644);
            if(events.isEmpty())text(c,"尚无新增记录，打开追剧或刷新后再来看。",106,284,22,FOCUS,true,840);
            int first=clipList(c,DATES,100,194,1170,558);
            for(int j=first;j<Math.min(events.size(),first+8);j++){
                int y=219+(j-first)*DATE_STEP;
                box(c,106,y-20,1056,43,10,j==calendarOffset?FOCUS:TvTone.TILE);
                text(c,events.get(j),123,y,20,j==calendarOffset?TvTone.INK:WHITE,j==calendarOffset,1007);
            }
            c.restore();
            text(c,touch?"上下滑动浏览      点击返回追剧中心":"上下翻阅   ·   确定返回追剧中心",106,620,18,MUTED,false,600);return;
        }
        Library.Show s=current();
        if(panel==MANAGE&&s!=null){
            Art.Meta a=info(s);
            text(c,name(s),106,170,28,WHITE,true,625);
            String tags=(history.favorite(s)?"已收藏   ·   ":"")+history.stateName(s)+"    /    "+episodes.size()+" 个视频";
            text(c,tags,106,212,19,FOCUS,true,620);
            if(!clean(a.director).isEmpty())text(c,"导演    "+clean(a.director),106,265,20,SOFT,false,630);
            if(!clean(a.cast).isEmpty())text(c,"主演    "+clean(a.cast),106,301,20,SOFT,false,630);
            History.Entry h=played.get(s.path);
            text(c,"无剧透回顾",106,366,21,WHITE,true,600);
            text(c,h==null?"还未记录观看进度":h.title+"   ·   "+(h.ended()?"本集已看完":"看到 "+elapsed(h.position)),106,408,20,FOCUS,false,620);
            String summary=clean(a.summary);
            font(18,false);
            for(int i=0;i<3&&!summary.isEmpty();i++){
                int n=p.breakText(summary,true,610,null);
                text(c,summary.substring(0,n),106,450+i*30,18,SOFT,false,615);summary=summary.substring(n);
            }
            text(c,"只在本机更改标记，不修改网盘文件。",106,608,17,MUTED,false,630);
        }else{
            String about=panel==CHOOSE_TRACK?"点开剧集建立选集记录，刷新后比对在追内容。":"根据片库类型、收藏和观看记录在本机排序。";
            text(c,about,106,159,20,SOFT,false,637);
            if(previewShow!=null){
                art(c,preview,106,202,609,283,14);
                box(c,120,419,567,52,12,0xcd101011);
                text(c,name(previewShow),140,445,21,WHITE,true,530);
            }
            if(panel==CHOOSE_TRACK){
                text(c,"在追 "+count(0)+" 部     ·     想看 "+count(1)+" 部     ·     有更新 "+count(4)+" 部",106,536,21,FOCUS,true,630);
                text(c,"缺集根据已有集号推算，更新日历记下本机发现的日期。",106,589,17,MUTED,false,630);
            }else{
                text(c,"只从你的片库挑选，已看完和已弃剧的会跳过。",106,536,20,FOCUS,true,624);
                text(c,"「半小时内」只列出已知剩余时长不超过 30 分钟的内容。",106,589,17,MUTED,false,630);
            }
        }
        text(c,touch?"轻触选择":"上下选择     确定进入     返回关闭",798,98,17,MUTED,false,385);
        String[] items=panelItems();
        for(int i=0;i<items.length;i++){
            int y=149+i*48;
            boolean focus=i==pick;
            box(c,796,y-21,382,42,14,focus?FOCUS:TvTone.TILE);
            text(c,items[i],818,y,20,focus?BG:WHITE,true,270);
            if(panel==CHOOSE_TRACK&&i<9)center(c,""+count(i),1137,y,18,focus?BG:SOFT,false,68);
        }
    }
    @Override protected void onDraw(Canvas c){
        super.onDraw(c);if(isPhone())return;
        c.drawColor(BG);c.save();
        float scale=stageScale();
        c.translate(stageX(scale),stageY(scale));c.scale(scale,scale);
        r.set(0,0,1280,720);c.clipRect(r);
        Library.Show s=current();
        if(s!=null){
            art(c,hero,337,0,943,460,0);
            fade(c,337,0,302,462,true,BG,0xc809090a);
            fade(c,639,0,285,462,true,0xc809090a,0x0009090a);
            fade(c,338,0,942,99,false,0x8a09090a,0x0009090a);
            fade(c,337,190,943,238,false,0x0009090a,BG);
            box(c,337,428,943,35,0,BG);
            hero(c,s);
        }
        header(c);navigation(c);
        if(detail!=null)grid(c);else shelf(c);
        if(panel!=0)overlay(c);
        if(searching)searchPanel(c);
        c.restore();
    }
}
