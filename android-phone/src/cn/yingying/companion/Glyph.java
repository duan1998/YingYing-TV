package cn.yingying.companion;

import android.content.Context;
import android.graphics.*;
import android.view.View;

/** Vector marks stay crisp on both small handsets and high density screens. */
final class Glyph extends View {
    static final int LOGO=0, LIBRARY=1, REMOTE=2, SAVED=3, TV=4, PLAY=5, PAUSE=6,
            BACK=7, CLOSE=8, SEARCH=9, SYNC=10, MORE=11, LEFT=12, RIGHT=13, UP=14, DOWN=15,
            PREV=16, NEXT=17, REW=18, FWD=19, MINUS=20, PLUS=21, MENU=22, RETURN=23,
            BOOKMARK=24, CHECK=25, CAST=26, SPARK=27, VOL=28, CLOCK=29;
    private final int kind;
    private final int color;
    private final int size;
    private final Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path q=new Path();
    private final RectF rect=new RectF();

    Glyph(Context c,int kind,int tint,int pixels){
        super(c);this.kind=kind;this.color=tint;size=pixels;
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
        p.setStrokeCap(Paint.Cap.ROUND);p.setStrokeJoin(Paint.Join.ROUND);
    }
    void line(Canvas c,float x,float y,float u,float v){c.drawLine(x,y,u,v,p);}
    void arc(Canvas c,float x,float y,float u,float v,float a,float b){
        rect.set(x,y,u,v);c.drawArc(rect,a,b,false,p);
    }
    void box(Canvas c,float x,float y,float u,float v,float r){rect.set(x,y,u,v);c.drawRoundRect(rect,r,r,p);}
    void path(Canvas c,boolean fill,float... points){
        q.reset();q.moveTo(points[0],points[1]);
        for(int i=2;i<points.length;i+=2)q.lineTo(points[i],points[i+1]);
        if(fill){q.close();p.setStyle(Paint.Style.FILL);}
        c.drawPath(q,p);p.setStyle(Paint.Style.STROKE);
    }
    @Override protected void onDraw(Canvas c){
        float k=Math.min(size,Math.min(getWidth(),getHeight()))/24f;
        c.save();c.translate(getWidth()/2f-12*k,getHeight()/2f-12*k);c.scale(k,k);
        p.setStyle(Paint.Style.STROKE);p.setStrokeWidth(1.85f);p.setColor(color);
        switch(kind){
            case LOGO:path(c,true,3,1,22,12,3,23,3,16,11,12,3,8);break;
            case LIBRARY:box(c,2,4,20,18,3);line(c,6,21,17,21);path(c,true,9,7.5f,15,11,9,14.5f);break;
            case REMOTE:box(c,5,1.5f,19,22.5f,5);c.drawCircle(12,9,3,p);line(c,10,16,14,16);break;
            case SAVED:case BOOKMARK:path(c,kind==BOOKMARK,5,21,5,3,19,3,19,21,12,16,5,21);break;
            case TV:box(c,2,4,22,17,3);line(c,8,20,16,20);break;
            case PLAY:path(c,true,6,3,21,12,6,21);break;
            case PAUSE:p.setStyle(Paint.Style.FILL);box(c,5.5f,4,10,20,1.3f);box(c,14,4,18.5f,20,1.3f);break;
            case BACK:path(c,false,14,4,6,12,14,20);break;
            case CLOSE:line(c,5,5,19,19);line(c,19,5,5,19);break;
            case SEARCH:c.drawCircle(10,10,7,p);line(c,15,15,21,21);break;
            case SYNC:arc(c,4,4,20,20,-135,255);path(c,false,3,10,3,4,9,4);break;
            case MORE:for(int i=5;i<21;i+=7)c.drawCircle(i,12,0.9f,p);break;
            case LEFT:case RIGHT:case UP:case DOWN:
                c.rotate(kind==LEFT?270:kind==RIGHT?90:kind==DOWN?180:0,12,12);
                path(c,false,5,15,12,8,19,15);break;
            case PREV:case NEXT:
                if(kind==PREV)c.scale(-1,1,12,12);
                path(c,true,4,4,16,12,4,20);p.setStrokeWidth(2.7f);line(c,19,5,19,19);break;
            case REW:case FWD:
                if(kind==FWD)c.scale(-1,1,12,12);
                arc(c,3,4,21,22,-115,286);path(c,false,4,8,4,2,10,2);
                if(kind==FWD)c.scale(-1,1,12,12);
                p.setTextAlign(Paint.Align.CENTER);p.setStyle(Paint.Style.FILL);p.setTypeface(Typeface.DEFAULT_BOLD);p.setTextSize(9);
                c.drawText("15",12,16,p);break;
            case PLUS:line(c,12,5,12,19);line(c,5,12,19,12);break;
            case MINUS:line(c,5,12,19,12);break;
            case MENU:for(int i=5;i<20;i+=7)line(c,4,i,20,i);break;
            case RETURN:path(c,false,8,4,2,10,8,16);line(c,2,10,15,10);arc(c,10,10,20,20,-90,180);line(c,12,20,15,20);break;
            case CHECK:path(c,false,4,12,9,17,20,6);break;
            case CAST:path(c,false,2,9,2,4,22,4,22,19,14,19);arc(c,-3,14,7,24,-90,90);arc(c,-7,10,11,28,-90,90);c.drawCircle(2,19,.5f,p);break;
            case SPARK:path(c,true,11,3,14,11,21,14,14,17,11,24,8,17,1,14,8,11);line(c,19,1,19,7);line(c,16,4,22,4);break;
            case VOL:path(c,false,3,9,7,9,12,5,12,19,7,15,3,15,3,9);arc(c,10,8,18,16,-65,130);arc(c,6,4,22,20,-60,120);break;
            case CLOCK:c.drawCircle(12,12,9,p);path(c,false,12,7,12,12,16,14);break;
        }
        c.restore();
    }

    static final class Pairing extends View{
        final Paint paint=new Paint(Paint.ANTI_ALIAS_FLAG);
        Pairing(Context c){super(c);setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);}
        private void r(Canvas c,float x,float y,float w,float h,float rad,int color){
            paint.setColor(color);c.drawRoundRect(x,y,x+w,y+h,rad,rad,paint);
        }
        @Override protected void onDraw(Canvas c){
            float k=Math.min(getWidth()/320f,getHeight()/156f);
            c.save();c.translate((getWidth()-320*k)/2f,0);c.scale(k,k);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(new RadialGradient(164,72,133,0x4431d4bb,0x00229f97,Shader.TileMode.CLAMP));c.drawRect(0,0,320,156,paint);paint.setShader(null);
            r(c,123,123,75,5,3,0xff32556a);
            r(c,66,20,188,97,11,0xff47768a);r(c,68,22,184,93,9,0xff122636);
            paint.setShader(new LinearGradient(80,28,232,112,0xff236067,0xff14314c,Shader.TileMode.CLAMP));
            c.drawRoundRect(73,27,247,110,6,6,paint);paint.setShader(null);
            Path path=new Path();path.moveTo(146,45);path.lineTo(185,68);path.lineTo(146,91);path.lineTo(146,76);path.lineTo(162,68);path.lineTo(146,60);path.close();
            paint.setColor(0xff8af1d7);c.drawPath(path,paint);
            r(c,215,61,50,84,10,0xff8eb1c1);r(c,217,63,46,80,9,0xff0c1b2b);r(c,231,67,18,3,2,0xff4e7184);
            r(c,222,76,36,23,4,0xff216866);r(c,222,103,16,23,3,0xff6799a4);r(c,242,103,16,23,3,0xff406485);
            r(c,230,135,20,2,1,0xffc2d7dc);
            paint.setColor(0xff87efcf);paint.setStrokeWidth(3);paint.setStyle(Paint.Style.STROKE);paint.setStrokeCap(Paint.Cap.ROUND);
            for(int i=0;i<3;i++){int s=10+8*i;c.drawArc(212-s,56-s,212+s,56+s,191,68,false,paint);}
            c.restore();
        }
    }
}
