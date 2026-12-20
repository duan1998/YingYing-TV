package cn.yingying.tv;

import android.annotation.TargetApi;
import android.graphics.*;
import android.graphics.drawable.ClipDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.os.*;
import android.view.*;
import android.widget.*;
import android.util.TypedValue;
import java.util.Locale;

/** Seek preview shows the decoded surface after the seek, when the device allows surface copies.
 * No images are saved, and no separate media requests are made. */
final class PlayScrub {
    private final VideoView player;
    private final LinearLayout pane;
    private final TextView text;
    private final ImageView image;
    private final ProgressBar bar;
    private final Handler handler;
    private final int width,height;
    private final Runnable hide=new Runnable(){public void run(){pane.setVisibility(View.INVISIBLE);image.setImageDrawable(null);}};
    private boolean closed,inFlight;
    private int generation,target;
    PlayScrub(FrameLayout root,VideoView view,float unit,Handler main){
        player=view;handler=main;
        width=Math.round(186*unit);height=Math.round(105*unit);
        pane=new LinearLayout(root.getContext());pane.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable panel=round(0xf0101011,11*unit);
        panel.setStroke(Math.max(1,Math.round(unit)),TvTone.EDGE);
        pane.setGravity(Gravity.CENTER);pane.setBackground(panel);
        int gap=Math.round(9*unit);pane.setPadding(gap,gap,gap,gap);
        FrameLayout.LayoutParams lp=new FrameLayout.LayoutParams(-2,-2,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL);lp.bottomMargin=gap*3;
        root.addView(pane,lp);
        image=new ImageView(root.getContext());image.setScaleType(ImageView.ScaleType.FIT_CENTER);
        pane.addView(image,width,height);
        text=new TextView(root.getContext());text.setGravity(Gravity.CENTER);text.setTextColor(TvTone.WHITE);text.setTextSize(TypedValue.COMPLEX_UNIT_PX,15*unit);
        pane.addView(text,width,Math.round(30*unit));
        bar=new ProgressBar(root.getContext(),null,android.R.attr.progressBarStyleHorizontal);
        LayerDrawable track=new LayerDrawable(new Drawable[]{
            round(TvTone.EDGE,2*unit),new ClipDrawable(round(TvTone.FOCUS,2*unit),Gravity.LEFT,ClipDrawable.HORIZONTAL)
        });
        track.setId(0,android.R.id.background);track.setId(1,android.R.id.progress);
        bar.setProgressDrawable(track);bar.setPadding(0,0,0,0);bar.setMax(1000);
        pane.addView(bar,width,Math.max(2,Math.round(4*unit)));
        pane.setVisibility(View.INVISIBLE);
    }
    private static GradientDrawable round(int color,float radius){
        GradientDrawable shape=new GradientDrawable();shape.setColor(color);shape.setCornerRadius(radius);return shape;
    }
    private String stamp(int n){return String.format(Locale.US,"%02d:%02d",n/60000,n/1000%60);}
    void show(int pos,int duration){
        if(closed)return;
        target=pos;generation++;
        pane.setVisibility(View.VISIBLE);image.setVisibility(View.GONE);image.setImageDrawable(null);
        text.setText(stamp(pos)+(duration>0?"   /   "+stamp(duration):""));
        bar.setVisibility(duration>0?View.VISIBLE:View.GONE);
        if(duration>0)bar.setProgress((int)(1000L*pos/duration));
        handler.removeCallbacks(hide);handler.postDelayed(hide,3300);
    }
    void settled(){
        if(closed||Build.VERSION.SDK_INT<24||pane.getVisibility()!=View.VISIBLE)return;
        final int request=generation;
        handler.postDelayed(()->{
            if(!closed&&generation==request&&!inFlight&&pane.getVisibility()==View.VISIBLE&&Math.abs(player.getCurrentPosition()-target)<7500)capture(request);
        },180);
    }
    @TargetApi(24)
    private void capture(final int request){
        try{
            float aspect=player.getWidth()/(float)Math.max(1,player.getHeight());
            int w=Math.max(1,Math.min(width,Math.round(height*aspect)));
            int h=Math.max(1,Math.min(height,Math.round(width/Math.max(.01f,aspect))));
            final Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888);
            inFlight=true;
            PixelCopy.request(player,b,status->{
                inFlight=false;
                if(closed||request!=generation||status!=PixelCopy.SUCCESS||pane.getVisibility()!=View.VISIBLE)return;
                image.setImageBitmap(b);image.setVisibility(View.VISIBLE);
            },handler);
        }catch(RuntimeException unavailable){inFlight=false;}
    }
    void close(){closed=true;generation++;handler.removeCallbacks(hide);hide.run();}
}
