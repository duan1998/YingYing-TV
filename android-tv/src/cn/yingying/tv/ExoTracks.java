package cn.yingying.tv;

import androidx.media3.common.C;
import androidx.media3.common.Format;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.WeakHashMap;

/** Media3 adapter for the existing playback menu. Called on the player's application thread. */
final class ExoTracks {
    private ExoTracks(){}

    // Keep the group from the menu snapshot. A refreshed manifest may reorder the groups.
    private static final Map<Player,List<Choice>> menus=new WeakHashMap<>();
    private static final Map<Player,CaptionPreference> captions=new WeakHashMap<>();
    private static final class Choice {
        final TrackGroup group;
        final int index;
        Choice(Tracks.Group group,int index){this.group=group.getMediaTrackGroup();this.index=index;}
        String key(){
            Format f=group.getFormat(index);
            return group.id+"\n"+index+"\n"+f.id+"\n"+f.language+"\n"+f.label+"\n"+f.sampleMimeType;
        }
    }

    static void prepare(Player player,CaptionPreference preference,boolean external){
        captions.put(player,preference);
        if(external||preference.off()){
            apply(player,PlayTracks.DEFAULT,PlayTracks.FILE);
            return;
        }
        // Choose once, after extractor formats and decoder support become known.
        // Remove before applying so later user changes never trigger another auto-selection.
        player.addListener(new Player.Listener(){
            @Override public void onTracksChanged(Tracks tracks){
                if(!tracks.containsType(C.TRACK_TYPE_TEXT))return;
                player.removeListener(this);
                int best=0;
                TrackSelectionOverride replacement=null;
                for(Tracks.Group g:tracks.getGroups()){
                    if(g.getType()!=C.TRACK_TYPE_TEXT)continue;
                    for(int i=0;i<g.length;i++){
                        if(!g.isTrackSupported(i))continue;
                        Format f=g.getTrackFormat(i);
                        int score=preference.score(new Choice(g,i).key(),f.language,f.label,
                            (f.selectionFlags&C.SELECTION_FLAG_FORCED)!=0,
                            (f.roleFlags&C.ROLE_FLAG_COMMENTARY)!=0,
                            (f.selectionFlags&C.SELECTION_FLAG_DEFAULT)!=0);
                        if(score<=best)continue;
                        best=score;
                        replacement=g.isTrackSelected(i)?null:new TrackSelectionOverride(g.getMediaTrackGroup(),i);
                    }
                }
                if(replacement!=null)player.setTrackSelectionParameters(player.getTrackSelectionParameters()
                    .buildUpon().setTrackTypeDisabled(C.TRACK_TYPE_TEXT,false).setOverrideForType(replacement).build());
            }
        });
    }

    static PlayTracks list(Player player,boolean external){
        PlayTracks menu=new PlayTracks(null,external);
        if(external)menu.sub=PlayTracks.FILE;
        if(player==null)return menu;
        List<Choice> choices=new ArrayList<>();
        for(Tracks.Group group:player.getCurrentTracks().getGroups()){
            boolean sound=group.getType()==C.TRACK_TYPE_AUDIO;
            if(!sound&&group.getType()!=C.TRACK_TYPE_TEXT)continue;
            List<PlayTracks.Track> target=sound?menu.audio:menu.captions;
            int start=sound?0:(external?2:1);
            for(int i=0;i<group.length;i++){
                if(!group.isTrackSupported(i))continue;
                int id=choices.size();
                choices.add(new Choice(group,i));
                String name=(sound?"音轨 ":"字幕 ")+(target.size()-start+1);
                Format f=group.getTrackFormat(i);
                name+=language(f.language);
                if(sound){
                    name+=audio(f);
                    if((f.roleFlags&C.ROLE_FLAG_COMMENTARY)!=0)name+="  解说";
                    else if((f.roleFlags&C.ROLE_FLAG_DUB)!=0)name+="  配音";
                }else if((f.selectionFlags&C.SELECTION_FLAG_FORCED)!=0)name+="  强制字幕";
                target.add(new PlayTracks.Track(id,name));
                if(group.isTrackSelected(i)){
                    if(sound)menu.sound=id;
                    else if(!external)menu.sub=id;
                }
            }
        }
        synchronized(menus){menus.put(player,choices);}
        return menu;
    }
    private static String language(String language){
        if(language==null||language.length()>32)return "";
        String tag=language.toLowerCase(Locale.US).replace('_','-');
        String code=tag.split("-",2)[0];
        if("yue".equals(code))return "  粤语";
        if("zh".equals(code)||"chi".equals(code)||"zho".equals(code)||"cmn".equals(code)){
            if(tag.contains("-hant")||tag.endsWith("-tw")||tag.endsWith("-hk")||tag.endsWith("-mo"))return "  繁体中文";
            if(tag.contains("-hans")||tag.endsWith("-cn")||tag.endsWith("-sg"))return "  简体中文";
            return "  中文";
        }
        if(!code.matches("[a-z]{2,3}")||"und".equals(code))return "";
        String local=new Locale(code).getDisplayLanguage(Locale.CHINESE);
        return local.isEmpty()||local.equalsIgnoreCase(code)?"":"  "+local;
    }

    static void apply(Player player,int audio,int subtitle){
        if(player==null||audio==PlayTracks.DEFAULT&&subtitle==PlayTracks.DEFAULT)return;
        TrackSelectionParameters.Builder builder=player.getTrackSelectionParameters().buildUpon();
        String selected=null;
        if(audio>=0)select(player,builder,C.TRACK_TYPE_AUDIO,audio);
        if(subtitle==PlayTracks.OFF||subtitle==PlayTracks.FILE){
            // Local subtitle files are rendered by the TV's overlay, never on top of a second cue.
            builder.clearOverridesOfType(C.TRACK_TYPE_TEXT).setTrackTypeDisabled(C.TRACK_TYPE_TEXT,true);
        }else if(subtitle>=0)selected=select(player,builder,C.TRACK_TYPE_TEXT,subtitle).key();
        player.setTrackSelectionParameters(builder.build());
        CaptionPreference preference=captions.get(player);
        if(preference!=null&&(subtitle==PlayTracks.OFF||subtitle>=0))preference.remember(selected);
    }
    private static Choice select(Player player,TrackSelectionParameters.Builder builder,int type,int id){
        List<Choice> choices;
        synchronized(menus){choices=menus.get(player);}
        if(choices!=null&&id<choices.size()){
            Choice selected=choices.get(id);
            for(Tracks.Group group:player.getCurrentTracks().getGroups()){
                if(group.getType()!=type||!selected.group.equals(group.getMediaTrackGroup())||
                        !group.isTrackSupported(selected.index))continue;
                builder.setTrackTypeDisabled(type,false).setOverrideForType(
                    new TrackSelectionOverride(group.getMediaTrackGroup(),selected.index));
                return selected;
            }
        }
        throw new IllegalStateException("轨道已变化，请重新选择");
    }

    // The diagnostic text uses only fixed codec names and numeric media properties.
    private static String codec(Format f){
        if(f==null||f.sampleMimeType==null)return "";
        switch(f.sampleMimeType){
            case "video/avc":return "  H.264";
            case "video/hevc":return "  H.265";
            case "video/dolby-vision":return "  Dolby Vision";
            case "video/av01":return "  AV1";
            case "video/x-vnd.on2.vp9":return "  VP9";
            case "video/x-vnd.on2.vp8":return "  VP8";
            case "video/mp4v-es":return "  MPEG-4";
            case "audio/mp4a-latm":return "  AAC";
            case "audio/mpeg":return "  MP3";
            case "audio/ac3":return "  AC-3";
            case "audio/eac3":case "audio/eac3-joc":return "  E-AC-3";
            case "audio/vnd.dts":return "  DTS";
            case "audio/vnd.dts.hd":return "  DTS-HD";
            case "audio/true-hd":return "  TrueHD";
            case "audio/flac":return "  FLAC";
            case "audio/opus":return "  Opus";
            case "audio/vorbis":return "  Vorbis";
            default:return "";
        }
    }
    private static String audio(Format f){
        if(f==null)return "";
        return codec(f)+(f.channelCount>0&&f.channelCount<=32?"  "+f.channelCount+" 声道":"");
    }
    static String summary(Player player){
        if(player==null)return "当前播放器未报告轨道信息";
        try{
            int sounds=0,texts=0;
            Format video=null,sound=null;
            for(Tracks.Group group:player.getCurrentTracks().getGroups()){
                int type=group.getType();
                for(int i=0;i<group.length;i++){
                    if(type==C.TRACK_TYPE_AUDIO)sounds++;
                    else if(type==C.TRACK_TYPE_TEXT)texts++;
                    if(!group.isTrackSelected(i))continue;
                    if(type==C.TRACK_TYPE_VIDEO)video=group.getTrackFormat(i);
                    else if(type==C.TRACK_TYPE_AUDIO)sound=group.getTrackFormat(i);
                }
            }
            VideoSize size=player.getVideoSize();
            int w=size.width,h=size.height;
            if((w<=0||h<=0)&&video!=null){w=video.width;h=video.height;}
            return "最近播放流    "+(w>0&&h>0?w+"×"+h:"分辨率未报告")+codec(video)
                +"    音轨 "+sounds+audio(sound)+"    独立字幕轨 "+texts;
        }catch(RuntimeException unavailable){return "当前播放器未报告轨道信息";}
    }
}
