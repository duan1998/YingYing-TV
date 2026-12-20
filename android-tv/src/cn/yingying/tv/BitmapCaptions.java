package cn.yingying.tv;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import androidx.media3.common.text.Cue;
import androidx.media3.common.text.CueGroup;

/** Bitmap subtitles share the bounds of the video sibling, excluding letterboxing. */
final class BitmapCaptions extends View {
    private final View video;
    private final Paint paint=new Paint(Paint.FILTER_BITMAP_FLAG);
    private final RectF dst=new RectF();
    private final OnLayoutChangeListener resize=(v,l,t,r,b,ol,ot,or,ob)->invalidate();
    private CueGroup current;

    BitmapCaptions(Context context,View video){
        super(context);
        this.video=video;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
    }
    @Override protected void onAttachedToWindow(){
        super.onAttachedToWindow();
        video.addOnLayoutChangeListener(resize);
    }
    @Override protected void onDetachedFromWindow(){
        video.removeOnLayoutChangeListener(resize);
        current=null;
        super.onDetachedFromWindow();
    }
    void show(CueGroup group){
        CueGroup next=null;
        if(group!=null)for(Cue c:group.cues)if(c.bitmap!=null){next=group;break;}
        if(current==next)return;
        current=next;
        invalidate();
    }
    private static float anchor(int type){
        return type==Cue.ANCHOR_TYPE_END?1f:type==Cue.ANCHOR_TYPE_MIDDLE?.5f:0f;
    }
    private static boolean finite(float n){return !Float.isNaN(n)&&!Float.isInfinite(n);}

    @Override protected void onDraw(Canvas canvas){
        if(current==null||video.getVisibility()!=VISIBLE)return;
        float w=video.getWidth(),h=video.getHeight();
        if(w<=0||h<=0)return;
        int saved=canvas.save();
        try{
            canvas.translate(video.getLeft()-getLeft(),video.getTop()-getTop());
            if(!canvas.clipRect(0f,0f,w,h))return;
            for(Cue c:current.cues){
                Bitmap image=c.bitmap;
                if(image==null||image.isRecycled())continue;
                float bw=image.getWidth(),bh=image.getHeight();
                if(bw<=0||bh<=0)continue;
                boolean hasWidth=c.size!=Cue.DIMEN_UNSET,hasHeight=c.bitmapHeight!=Cue.DIMEN_UNSET;
                // Use the supplied box as upper bounds, never stretch the bitmap.
                float scale=hasWidth?w*c.size/bw:hasHeight?h*c.bitmapHeight/bh:Math.min(1f,Math.min(w/bw,h/bh));
                if(hasWidth&&hasHeight)scale=Math.min(scale,h*c.bitmapHeight/bh);
                if(!finite(scale)||scale<=0)continue;
                float width=bw*scale,height=bh*scale;
                float x=c.position==Cue.DIMEN_UNSET?(w-width)/2:w*c.position-anchor(c.positionAnchor)*width;
                float y;
                if(c.line==Cue.DIMEN_UNSET)y=h*.92f-height;
                else if(c.lineType==Cue.LINE_TYPE_NUMBER)y=c.line<0?h+c.line*height:c.line*height;
                else y=h*c.line-anchor(c.lineAnchor)*height;
                if(!finite(x)||!finite(y)||!finite(width)||!finite(height))continue;
                if(x>=w||y>=h||x+width<=0||y+height<=0)continue;
                dst.set(x,y,x+width,y+height);
                canvas.drawBitmap(image,null,dst,paint);
            }
        }finally{canvas.restoreToCount(saved);}
    }
}
