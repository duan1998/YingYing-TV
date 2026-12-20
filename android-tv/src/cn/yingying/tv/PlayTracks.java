package cn.yingying.tv;

import android.media.MediaPlayer;
import android.os.Build;
import java.util.*;

final class PlayTracks {
    static final class Track{
        int id;
        String name;
        Track(int id,String name){this.id=id;this.name=name;}
    }
    static final int OFF=-1,FILE=-3,DEFAULT=-2;
    final List<Track> audio=new ArrayList<Track>(),captions=new ArrayList<Track>();
    int sound=DEFAULT,sub=OFF;
    static String title(List<Track> list,int id){
        for(Track t:list)if(t.id==id)return t.name;
        return "默认";
    }
    static int next(List<Track> list,int id,int direction){
        if(list.isEmpty())return id;
        for(int i=0;i<list.size();i++)if(list.get(i).id==id)return list.get((i+list.size()+direction)%list.size()).id;
        return list.get(0).id;
    }
    static boolean caption(int type){
        return type==MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE||type==MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT;
    }
    PlayTracks(MediaPlayer media,boolean external){
        captions.add(new Track(OFF,"关闭"));
        if(external)captions.add(new Track(FILE,"本地外挂"));
        if(media==null||Build.VERSION.SDK_INT<21)return;
        try{
            MediaPlayer.TrackInfo[] info=media.getTrackInfo();
            for(int i=0;info!=null&&i<info.length;i++){
                int type=info[i].getTrackType();
                boolean audioTrack=type==MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO;
                if(!audioTrack&&!caption(type))continue;
                String lang=info[i].getLanguage();
                String text=lang==null||lang.length()==0||lang.equals("und")?"":new Locale(lang).getDisplayLanguage(Locale.CHINESE);
                List<Track> list=audioTrack?audio:captions;
                list.add(new Track(i,(audioTrack?"音轨 ":"字幕 ")+(i+1)+"  "+text));
                if(media.getSelectedTrack(type)==i){if(audioTrack)sound=i;else sub=i;}
            }
        }catch(RuntimeException ignored){}
        if(external)sub=FILE;
    }
    static void apply(MediaPlayer media,int audio,int subtitle){
        if(media==null||Build.VERSION.SDK_INT<21)return;
        if(audio>=0&&media.getSelectedTrack(MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_AUDIO)!=audio)media.selectTrack(audio);
        if(subtitle==DEFAULT)return;
        for(int type:new int[]{MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_TIMEDTEXT,MediaPlayer.TrackInfo.MEDIA_TRACK_TYPE_SUBTITLE}){
            int id=media.getSelectedTrack(type);
            if(id>=0&&id!=subtitle)media.deselectTrack(id);
        }
        if(subtitle>=0)media.selectTrack(subtitle);
    }
}
