package cn.yingying.tv;

import android.content.SharedPreferences;

/** Main-thread playback preferences. The timer belongs to this foreground session only. */
final class PlayRules {
    static final int ORIGINAL=0;
    private static final int[] QUALITIES={ORIGINAL,1080,720};
    private final SharedPreferences prefs;
    int quality;
    boolean autoplay,autoSkip;
    boolean preview,night,recap;
    int speed,guard,font,color,vertical;
    private int silentEpisodes;
    static final int[] RATES={75,100,125,150,175,200};
    static final int[] FONT={17,21,25,30,35};
    static final int[] COLORS={0xffffffff,0xffffe385,0xff96f4e4};
    static final String[] COLOR_NAMES={"白色","暖黄","薄荷绿"};
    static final int[] BOTTOM={25,58,95,140};
    static int value(String text,int fallback,int min,int max){
        try{int n=Integer.parseInt(text);return n>=min&&n<=max?n:fallback;}
        catch(RuntimeException ex){return fallback;}
    }
    int saved(String key,int def,int low,int high){return value(prefs.getString(key,""),def,low,high);}
    static int rate(int percent){for(int r:RATES)if(percent==r)return r;return 100;}
    static String speedLabel(int n){return n==100?"原速":Float.toString(n/100f)+" 倍";}
    private int timer;
    private long until;
    static String qualityName(int q){return q==ORIGINAL?"原画":q==720?"720P":"1080P";}
    static String qualityOption(int q){return q==ORIGINAL?"原画优先":qualityName(q);}
    static int nextQuality(int current,int direction){
        for(int i=0;i<QUALITIES.length;i++)if(QUALITIES[i]==current)
            return QUALITIES[(i+(direction<0?-1:1)+QUALITIES.length)%QUALITIES.length];
        return ORIGINAL;
    }
    private static int validQuality(int q){return q==ORIGINAL||q==720?q:1080;}
    // Callers limited to transcoded streams keep their existing default.
    PlayRules(SharedPreferences prefs){this(prefs,1080);}
    PlayRules(SharedPreferences prefs,int defaultQuality){
        this.prefs=prefs;
        String savedQuality=prefs.getString("quality",null);
        quality=savedQuality==null?validQuality(defaultQuality):
                "0".equals(savedQuality)?ORIGINAL:"720".equals(savedQuality)?720:1080;
        autoplay=!"off".equals(prefs.getString("autoplay","on"));
        autoSkip=!"off".equals(prefs.getString("autoSkip","on"));
        speed=rate(saved("speed",100,75,200));guard=saved("guard",3,0,6);
        night=saved("night",0,0,1)!=0;recap=saved("recap",0,0,1)!=0;
        font=saved("font",1,0,FONT.length-1);color=saved("color",0,0,COLORS.length-1);
        vertical=saved("vertical",1,0,BOTTOM.length-1);
    }
    static final class Settings {
        int quality,speed,guard,font,color,vertical,intro,outro,timer=-2,version,audio=-2,subtitle=-2,delay;
        boolean autoplay,night,recap,preview,bookmark,pickFile,autoSkip;
        final boolean series;
        boolean manualSkip;
        EpisodeMarkers detected;
        final String show;
        PlayMarks.Mark jump;
        Settings(PlayRules rules,String selected){
            this(rules,selected,selected!=null,false);
        }
        Settings(PlayRules rules,String selected,boolean episodic,boolean anime){
            show=selected;quality=rules.quality;speed=rules.speed;guard=rules.guard;
            font=rules.font;color=rules.color;vertical=rules.vertical;
            autoplay=rules.autoplay;night=rules.night;recap=rules.recap;preview=rules.preview;
            autoSkip=rules.autoSkip;series=episodic&&show!=null;
            if(series){
                intro=rules.skip(show,true);outro=rules.skip(show,false);
                // Older builds wrote two zeros even when only a subtitle option changed.
                manualSkip=intro!=0||outro!=0||"1".equals(rules.prefs.getString("customSkip:"+show,""));
            }
        }
        boolean adjusted(){return series&&(manualSkip||intro!=0||outro!=0);}
        void resetSkip(){manualSkip=false;intro=outro=0;}
    }
    void apply(Settings s){
        save(s.quality,s.autoplay);
        speed=rate(s.speed);guard=s.guard;font=s.font;color=s.color;vertical=s.vertical;
        night=s.night;recap=s.recap;preview=s.preview;autoSkip=s.autoSkip;
        SharedPreferences.Editor e=prefs.edit();
        e.putString("speed",""+speed).putString("guard",""+guard).putString("font",""+font);
        e.putString("color",""+color).putString("vertical",""+vertical);
        e.putString("night",night?"1":"0").putString("recap",recap?"1":"0");
        e.putString("autoSkip",autoSkip?"on":"off");
        if(s.series){
            if(s.adjusted())e.putString("head:"+s.show,""+s.intro).putString("tail:"+s.show,""+s.outro)
                    .putString("customSkip:"+s.show,"1");
            else e.remove("head:"+s.show).remove("tail:"+s.show).remove("customSkip:"+s.show);
        }
        e.apply();
    }
    int skip(String show,boolean head){return show==null?0:saved((head?"head:":"tail:")+show,0,0,EpisodeSkip.MAX_SECONDS);}
    // Only restore an explicit position. EpisodeSkip waits for the real duration.
    int initial(int resume,int manual,boolean fromStart){
        if(manual>=0)return manual;
        if(fromStart||preview)return 0;
        if(resume>=3000)return recap?Math.max(0,resume-15000):resume;
        return 0;
    }
    static int seekStep(int count){
        return count<4?15:count<12?30:count<26?60:120;
    }
    void interaction(){silentEpisodes=0;}
    boolean askBeforeNext(){return guard>0&&++silentEpisodes>=guard;}
    void save(int resolution,boolean next){
        int selected=validQuality(resolution);
        if(selected!=quality)newEpisode();
        quality=selected;
        autoplay=next;
        prefs.edit().putString("quality",Integer.toString(quality)).putString("autoplay",autoplay?"on":"off").apply();
    }
    String label(){return qualityOption(quality)+" · "+(timer==-1?"本集后停":autoplay?"自动连播":"单集播放");}
    int timer(){return timer;}
    void timer(int duration,long now){
        timer=(duration==-1||duration==30||duration==60||duration==90)?duration:0;
        until=timer>0?now+timer*60000L:0L;
    }
    long left(long now){return until==0?-1:Math.max(0L,until-now);}
    boolean advance(long now){
        if(timer==-1||left(now)==0){timer(0,now);return false;}
        return autoplay;
    }
    static int position(boolean restart,int resume,int manual){
        if(manual>=0)return manual;
        return restart?0:Math.max(0,resume);
    }
    static boolean premature(int pos,int duration){
        return pos>0 && duration>0 && duration-pos>Math.max(5000,Math.min(15000,duration/40));
    }
    private int reconnects;
    private long lastRecovery;
    private int alternate=-1;
    void newEpisode(){reconnects=0;lastRecovery=0;alternate=-1;}
    int streamQuality(){return alternate<0?quality:alternate;}
    boolean tryHD(){
        if(streamQuality()!=ORIGINAL)return false;
        alternate=1080;
        return true;
    }
    boolean try720(){
        if(streamQuality()!=1080)return false;
        alternate=720;
        return true;
    }
    boolean retry(long now){
        if(now-lastRecovery>90000L)reconnects=0;
        if(reconnects>=2)return false;
        reconnects++;lastRecovery=now;return true;
    }
    int backoff(){return reconnects==1?1250:3500;}
}
