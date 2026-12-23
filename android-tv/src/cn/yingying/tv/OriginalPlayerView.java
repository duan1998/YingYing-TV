package cn.yingying.tv;

import android.content.Context;
import android.media.MediaPlayer;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.widget.VideoView;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.Tracks;
import androidx.media3.common.VideoSize;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;
import androidx.media3.exoplayer.DecoderCounters;
import androidx.media3.exoplayer.DefaultLoadControl;
import androidx.media3.exoplayer.DefaultRenderersFactory;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;

/** Uses the same SurfaceView and transport controls as the system player.
 * No URI is ever given to the framework VideoView on this path. */
final class OriginalPlayerView extends VideoView {
    interface Events {
        void subtitle(String text,CueGroup group);
        void settled();
        void tracks(String description);
    }
    private final Handler main=new Handler(Looper.getMainLooper());
    private final CaptionPreference captions;
    private ExoPlayer player;
    private Events events;
    private MediaPlayer.OnPreparedListener prepared;
    private MediaPlayer.OnInfoListener info;
    private MediaPlayer.OnErrorListener error;
    private MediaPlayer.OnCompletionListener completion;
    private boolean ready,rendered,reported,buffering,seeking,failed,closed;
    private int width,height;
    private float aspect;
    private int cueBatches,hanBatches;
    private boolean ffmpegAudio;
    OriginalPlayerView(Context context,CaptionPreference preference){
        super(context);
        captions=preference;
    }
    @Override public void setOnPreparedListener(MediaPlayer.OnPreparedListener v){prepared=v;}
    @Override public void setOnInfoListener(MediaPlayer.OnInfoListener v){info=v;}
    @Override public void setOnErrorListener(MediaPlayer.OnErrorListener v){error=v;}
    @Override public void setOnCompletionListener(MediaPlayer.OnCompletionListener v){completion=v;}

    void open(PlaybackSource source,int start,boolean external,Events sink){
        events=sink;
        Context context=getContext().getApplicationContext();
        DefaultLoadControl load=new DefaultLoadControl.Builder()
            .setBufferDurationsMs(8000,22000,1200,2500)
            .setTargetBufferBytes(24*1024*1024)
            .setPrioritizeTimeOverSizeThresholds(false).build();
        // Keep platform codecs first. The bundled extension only supplies audio.
        DefaultRenderersFactory renderers=new DefaultRenderersFactory(context).setEnableDecoderFallback(true);
        if(Build.VERSION.SDK_INT>=21)
            renderers.setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON);
        player=new ExoPlayer.Builder(context)
            .setRenderersFactory(renderers)
            .setLoadControl(load).build();
        player.setAudioAttributes(AudioAttributes.DEFAULT,true);
        player.addListener(listener);
        player.setVideoSurfaceView(this);
        player.addAnalyticsListener(new AnalyticsListener(){
            @Override public void onAudioDecoderInitialized(EventTime event,String name,long time,long duration){
                ffmpegAudio=name.startsWith("ffmpeg");
            }
        });
        ExoTracks.prepare(player,captions,external);
        player.setMediaSource(new ProgressiveMediaSource.Factory(OriginalDataSource.factory(source))
            .createMediaSource(MediaItem.fromUri(OriginalDataSource.uri(source))),Math.max(0,start));
        player.prepare();
    }
    private void fail(int code){
        if(failed||closed)return;
        failed=true;
        // Release/replacement must occur outside the current listener dispatch.
        main.post(()->{if(!closed&&error!=null)error.onError(null,code,0);});
    }
    private void firstFrame(){
        if(!ready||!rendered||reported||failed||closed)return;
        reported=true;
        if(info!=null)info.onInfo(null,MediaPlayer.MEDIA_INFO_VIDEO_RENDERING_START,0);
    }
    private void inspect(){if(!closed&&events!=null)events.tracks(ExoTracks.summary(player));}
    private final Player.Listener listener=new Player.Listener(){
        @Override public void onPlayerError(PlaybackException ex){fail(ex.errorCode);}
        @Override public void onPlaybackStateChanged(int state){
            if(closed||failed)return;
            if(state==Player.STATE_READY){
                Tracks tracks=player.getCurrentTracks();
                if(!tracks.isTypeSelected(C.TRACK_TYPE_VIDEO)){
                    fail(PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED);return;
                }
                if(tracks.containsType(C.TRACK_TYPE_AUDIO)&&!tracks.isTypeSelected(C.TRACK_TYPE_AUDIO)){
                    fail(PlaybackException.ERROR_CODE_AUDIO_TRACK_INIT_FAILED);return;
                }
                if(!ready){ready=true;if(prepared!=null)prepared.onPrepared(null);}
                if(buffering){buffering=false;if(info!=null)info.onInfo(null,MediaPlayer.MEDIA_INFO_BUFFERING_END,0);}
                if(seeking){seeking=false;if(events!=null)events.settled();}
                firstFrame();
            }else if(state==Player.STATE_BUFFERING&&ready&&!buffering){
                buffering=true;if(info!=null)info.onInfo(null,MediaPlayer.MEDIA_INFO_BUFFERING_START,0);
            }else if(state==Player.STATE_ENDED){
                main.post(()->{if(!closed&&!failed&&completion!=null)completion.onCompletion(null);});
            }
        }
        @Override public void onIsPlayingChanged(boolean playing){if(!closed)setKeepScreenOn(playing);}
        @Override public void onVideoSizeChanged(VideoSize v){
            if(closed||v.width<=0||v.height<=0)return;
            width=v.width;height=v.height;aspect=width*v.pixelWidthHeightRatio/height;
            if(v.unappliedRotationDegrees==90||v.unappliedRotationDegrees==270)aspect=1f/aspect;
            requestLayout();inspect();
        }
        @Override public void onTracksChanged(Tracks tracks){inspect();}
        @Override public void onRenderedFirstFrame(){rendered=true;firstFrame();}
        @Override public void onCues(CueGroup group){
            if(closed||events==null)return;
            StringBuilder text=new StringBuilder();
            for(Cue c:group.cues)if(c.text!=null){
                if(text.length()>0)text.append('\n');
                text.append(c.text);
            }
            if(!group.cues.isEmpty()){
                cueBatches++;
                for(int i=0;i<text.length();i++){
                    char ch=text.charAt(i);
                    if(ch>=0x3400&&ch<=0x9fff){hanBatches++;break;}
                }
            }
            events.subtitle(text.toString(),group);
        }
    };
    @Override protected void onMeasure(int wSpec,int hSpec){
        int w=MeasureSpec.getSize(wSpec),h=MeasureSpec.getSize(hSpec);
        if(aspect>0&&w>0&&h>0){
            if(w>h*aspect)w=Math.round(h*aspect);else h=Math.round(w/aspect);
        }
        setMeasuredDimension(w,h);
    }
    int width(){return width;}
    int height(){return height;}
    PlayTracks choices(boolean external){return ExoTracks.list(player,external);}
    void choose(int audio,int subtitle){ExoTracks.apply(player,audio,subtitle);}
    void speed(int rate){if(player!=null)player.setPlaybackSpeed(rate/100f);}
    @Override public void start(){if(player!=null&&!failed)player.play();}
    @Override public void pause(){if(player!=null)player.pause();}
    @Override public boolean isPlaying(){return player!=null&&player.isPlaying();}
    @Override public int getDuration(){return player==null?0:millis(player.getDuration());}
    @Override public int getCurrentPosition(){return player==null?0:millis(player.getCurrentPosition());}
    private static int millis(long time){return (int)Math.max(0,Math.min(Integer.MAX_VALUE,time));}
    @Override public void seekTo(int pos){
        if(player!=null&&!failed){
            seeking=true;
            player.seekTo(Math.max(0,pos));
            if(player.getPlaybackState()==Player.STATE_READY&&seeking){seeking=false;events.settled();}
        }
    }
    String counters(){
        if(player==null)return "idle";
        DecoderCounters v=player.getVideoDecoderCounters(),a=player.getAudioDecoderCounters();
        if(v!=null)v.ensureUpdated();
        if(a!=null)a.ensureUpdated();
        int subs=0;
        String selected="none";
        for(Tracks.Group g:player.getCurrentTracks().getGroups()){
            if(g.getType()!=C.TRACK_TYPE_TEXT)continue;
            subs+=g.length;
            for(int i=0;i<g.length;i++)if(g.isTrackSelected(i)){
                String tag=g.getTrackFormat(i).language;
                selected=tag!=null&&tag.matches("[A-Za-z]{2,3}(-[a-zA-Z]{2,4}){0,2}")?tag:"und";
            }
        }
        return "state="+player.getPlaybackState()+" frames="+(v==null?0:v.renderedOutputBufferCount)
            +" dropped="+(v==null?0:v.droppedBufferCount)+" audio="+(a==null?0:a.renderedOutputBufferCount)
            +" ffmpegAudio="+ffmpegAudio+" subCount="+subs+" selectedSub="+selected
            +" cues="+cueBatches+" hanCues="+hanBatches
            +" buffered="+player.getTotalBufferedDuration()+" speed="+player.getPlaybackParameters().speed;
    }
    @Override public void stopPlayback(){
        if(closed)return;
        closed=true;main.removeCallbacksAndMessages(null);events=null;
        setKeepScreenOn(false);
        if(player!=null){
            player.removeListener(listener);
            player.clearVideoSurfaceView(this);
            player.release();
            player=null;
        }
    }
}
