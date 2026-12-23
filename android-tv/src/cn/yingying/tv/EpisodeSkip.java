package cn.yingying.tv;

/** Per playback, using the player's timeline. No network access or extra decoding. */
final class EpisodeSkip {
    static final int MAX_SECONDS=480;
    static final int MIN_AUTO_MS=600000;
    static final int UNDO_MS=6000, WARN_MS=5000;
    static final int NONE=0, UNDO=-1, FINISH=-2, SKIP_CREDITS=-3;

    private int head,tail,headFrom,tailTo,resumeAt;
    private EpisodeMarkers marks;
    private boolean enabled,custom,startPending,keepTail,undo;
    private long undoUntil;
    private int warning;

    static boolean series(Library.Show show,Library.Episode episode,int count,String genre){
        if(show==null||show.movie||MediaTags.film(show,genre))return false;
        // Let a newly started series with just one numbered episode participate.
        if(episode==null)return true;
        String title=episode.title;
        if(title.matches(".*(?:预告|花絮|特典|番外|彩蛋|先导片|制作特辑).*"))return false;
        return count>1||title.matches(".*第\\s*[0-9]+\\s*集.*")||
                title.matches("(?i).*S[0-9]+[ ._-]*E[0-9]+.*");
    }

    EpisodeSkip(PlayRules.Settings settings,boolean fresh){
        configure(settings);
        startPending=fresh&&enabled&&(!custom||head>0);
    }
    EpisodeMarkers detected(){return marks;}
    void detected(EpisodeMarkers m){
        marks=m;
        if(!custom)applyDetected();
    }
    private void applyDetected(){
        head=marks==null?0:marks.headTo;
        headFrom=marks==null?0:marks.headFrom;
        tailTo=marks==null?0:marks.tailTo;
        tail=tailTo==0?0:marks.length-marks.tailFrom;
        if(head==0||resumeAt>0&&resumeAt>=headFrom)startPending=false;
    }
    void configure(PlayRules.Settings s){
        // Temporary viewing suppresses saved progress, not playback controls.
        int prevHead=head,prevTail=tail;
        enabled=s.series&&s.autoSkip;
        custom=s.adjusted();
        if(custom){
            head=bounded(s.intro)*1000;tail=bounded(s.outro)*1000;
            headFrom=tailTo=0;
        }else applyDetected();
        if(head!=prevHead)undo=false;
        if(tail!=prevTail)warning=0;
        if(!enabled){startPending=false;undo=false;warning=0;}
    }
    private static int bounded(int seconds){
        return seconds>=0&&seconds<=MAX_SECONDS?seconds:0;
    }
    private boolean valid(int duration){
        return enabled&&duration>head+tail+30000&&(custom||
            (duration>=MIN_AUTO_MS&&marks!=null&&marks.accepts(duration)));
    }
    void resumed(int position){
        resumeAt=Math.max(0,position);
        if(resumeAt>0&&(custom||marks!=null&&resumeAt>=headFrom))startPending=false;
    }
    // Consume once, after the player has supplied a real length. A late duration
    // update must never jump over a scene the viewer has already started watching.
    int startAt(int position,int duration){
        if(!startPending||duration<=0||head==0||position<headFrom)return 0;
        startPending=false;
        if(!valid(duration)||position>headFrom+3000||position>=head)return 0;
        undo=true;undoUntil=0;
        return head;
    }
    boolean pending(){return startPending;}
    int replayAt(){return headFrom;}
    int afterCredits(){return tailTo;}
    String status(){return "headMs="+head+" tailMs="+tail+" keepTail="+keepTail+" enabled="+enabled+
            " mode="+(custom?"custom":marks==null?"none":"episode")+" headFrom="+headFrom+
            " tailFrom="+(custom||tail==0?0:marks.tailFrom)+" tailTo="+tailTo+" markedMs="+(marks==null?0:marks.length);}
    boolean keepingTail(){return keepTail;}
    void preserveTail(){keepTail=true;warning=0;}
    void manual(int target,int duration){
        startPending=false;undo=false;warning=0;
        if(tail>0&&duration>tail&&target>=(custom?duration-tail:marks.tailFrom))preserveTail();
    }
    // The action is available only when the picture is moving. The first
    // frame after a slow seek gets the same undo window as a cached start.
    int update(int position,int duration,int speed,long now){
        if(!valid(duration)||position<0||position>=duration)return NONE;
        if(undo&&position>head+16000)undo=false;
        if(undo&&position>=head-1800){
            if(undoUntil==0)undoUntil=now+UNDO_MS;
            if(now<undoUntil)return UNDO;
            undo=false;
        }
        if(keepTail||tail==0)return NONE;
        int left=(custom?duration-tail:marks.tailFrom)-position;
        int rate=Math.max(75,Math.min(200,speed));
        if(left>WARN_MS*rate/100){warning=0;return NONE;}
        // A seek/resume inside the credits is an explicit request to see them.
        // If no warning was visible, never silently eject the viewer.
        if(left<=0){
            if(warning==0){preserveTail();return NONE;}
            if(!custom&&tailTo<duration-1000){
                preserveTail();
                return position<tailTo-500?SKIP_CREDITS:NONE;
            }
            return FINISH;
        }
        warning=(left+rate*10-1)/(rate*10);
        return warning;
    }
}
