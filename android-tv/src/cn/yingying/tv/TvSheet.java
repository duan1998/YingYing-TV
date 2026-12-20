package cn.yingying.tv;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.InputFilter;
import android.text.InputType;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.*;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.*;
import static cn.yingying.tv.TvTone.*;

/** TV dialogs share a fixed action row. Reading a long report never moves focus onto an approval. */
final class TvSheet extends Dialog {
    interface Submit { void accept(String value); }
    private static final int SOFT=0xffd6d6d8;
    private static final int[] FOCUSED={android.R.attr.state_focused},PRESSED={android.R.attr.state_pressed},
        DISABLED={-android.R.attr.state_enabled},NORMAL={};
    private final float unit;
    private final boolean phone,portrait;
    private final TextView message,hint;
    private final LinearLayout body,actions;
    private final ScrollView scroll;
    private EditText editor;

    // Use the short side so that playing a video in landscape keeps phone-sized controls.
    static boolean handset(Activity owner){
        Configuration c=owner.getResources().getConfiguration();
        DisplayMetrics m=owner.getResources().getDisplayMetrics();
        int shortDp=c.smallestScreenWidthDp>0?c.smallestScreenWidthDp:
            Math.round(Math.min(m.widthPixels,m.heightPixels)/m.density);
        return shortDp<600&&(c.uiMode&Configuration.UI_MODE_TYPE_MASK)!=Configuration.UI_MODE_TYPE_TELEVISION&&
            (c.touchscreen==Configuration.TOUCHSCREEN_FINGER||owner.getPackageManager().hasSystemFeature("android.hardware.touchscreen"));
    }

    TvSheet(Activity owner,String title){
        super(owner,android.R.style.Theme_Translucent_NoTitleBar);
        setOwnerActivity(owner);
        DisplayMetrics m=owner.getResources().getDisplayMetrics();
        phone=handset(owner);portrait=phone&&m.heightPixels>m.widthPixels;
        unit=phone?m.density:Math.min(m.widthPixels/960f,m.heightPixels/540f);
        Window window=getWindow();
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        window.getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_LAYOUT_STABLE|
            View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN|
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION|View.SYSTEM_UI_FLAG_FULLSCREEN|View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        FrameLayout shade=new FrameLayout(owner);
        shade.setBackgroundColor(0xc0000000);
        int gutter=px(phone?(portrait?12:24):0),inset=px(phone?(portrait?28:12):34);
        shade.setPadding(gutter,inset,gutter,inset);
        LinearLayout panel=column();
        if(phone)panel.setPadding(px(16),px(16),px(16),px(16));
        else panel.setPadding(px(28),px(22),px(28),px(24));
        panel.setBackground(round(PANEL,20,EDGE));
        int width=phone?(m.widthPixels-2*gutter>px(480)?px(480):-1):px(612);
        shade.addView(panel,new FrameLayout.LayoutParams(width,-2,Gravity.CENTER));
        LinearLayout header=new LinearLayout(owner);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.addView(label(title,phone?19:23,WHITE,true),new LinearLayout.LayoutParams(0,-2,1));
        hint=label("",phone?12:14,SUB,false);
        header.addView(hint,-2,-2);
        panel.addView(header,-1,-2);
        scroll=new ScrollView(owner);
        scroll.setFocusable(false);
        scroll.setVerticalScrollBarEnabled(true);
        scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        body=column();
        scroll.addView(body,new ScrollView.LayoutParams(-1,-2));
        message=label("",phone?15:17,SOFT,false);
        message.setLineSpacing(px(4),1f);
        message.setPadding(0,0,px(8),0);
        body.addView(message,-1,-2);
        LinearLayout.LayoutParams viewport=new LinearLayout.LayoutParams(-1,-2,1);
        viewport.topMargin=px(phone?12:15);viewport.bottomMargin=px(phone?16:22);
        panel.addView(scroll,viewport);
        actions=new LinearLayout(owner);
        panel.addView(actions,-1,px(48));
        scroll.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->updateHint());
        body.addOnLayoutChangeListener((v,l,t,r,b,ol,ot,or,ob)->updateHint());
        setContentView(shade);
        window.setLayout(-1,-1);
    }
    private void updateHint(){
        String text=body.getHeight()>scroll.getHeight()?(phone?"滑动查看":"上下键滚动"):"";
        if(!text.contentEquals(hint.getText()))hint.setText(text);
    }
    private int px(int n){return Math.round(n*unit);}
    private LinearLayout column(){
        LinearLayout box=new LinearLayout(getContext());box.setOrientation(LinearLayout.VERTICAL);return box;
    }
    private static GradientDrawable shape(int color,int radiusPx,int border,int strokePx){
        GradientDrawable d=new GradientDrawable();d.setColor(color);d.setCornerRadius(radiusPx);
        if(border!=0)d.setStroke(Math.max(1,strokePx),border);
        return d;
    }
    private GradientDrawable round(int color,int radius,int border){
        return shape(color,px(radius),border,px(1));
    }
    // The account screen and modal controls use the same high-contrast remote focus.
    private static ColorStateList colors(int idle,int active){
        return new ColorStateList(new int[][]{DISABLED,PRESSED,FOCUSED,NORMAL},
            new int[]{DIM,active,active,idle});
    }
    static void styleButton(Button button,int radiusPx,boolean primary){
        button.setTextColor(colors(WHITE,BLACK));
        StateListDrawable bg=new StateListDrawable();
        bg.addState(DISABLED,shape(INK,radiusPx,0,0));
        bg.addState(PRESSED,shape(0xffdcdcdf,radiusPx,0,0));
        bg.addState(FOCUSED,shape(FOCUS,radiusPx,0,0));
        bg.addState(NORMAL,shape(primary?EDGE:TILE,radiusPx,0,0));
        button.setBackground(bg);
    }
    static void styleInput(EditText field,int radiusPx,int strokePx){
        field.setTextColor(colors(WHITE,BLACK));
        field.setHintTextColor(colors(SUB,0xff505054));
        field.setHighlightColor(0x39000000);
        StateListDrawable bg=new StateListDrawable();
        bg.addState(PRESSED,shape(FOCUS,radiusPx,0,0));
        bg.addState(FOCUSED,shape(FOCUS,radiusPx,0,0));
        bg.addState(NORMAL,shape(INK,radiusPx,EDGE,strokePx));
        field.setBackground(bg);
    }
    private TextView label(String text,int size,int color,boolean bold){
        TextView v=new TextView(getContext());
        v.setText(text);v.setTextColor(color);v.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(size));
        if(bold)v.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        return v;
    }
    TvSheet setMessage(String text){
        message.setText(text);
        scroll.scrollTo(0,0);
        return this;
    }
    TvSheet pairing(String code,String address){
        LinearLayout row=new LinearLayout(getContext());
        row.setBackground(round(TILE,12,EDGE));
        row.setPadding(px(17),px(11),px(14),px(11));
        LinearLayout left=column(),right=column();
        left.addView(label("配对码",14,SOFT,false));
        left.addView(label(code,30,WHITE,true));
        right.addView(label(phone?"本机 IP":"电视 IP",14,SOFT,false));
        right.addView(label(address,phone?20:24,WHITE,true));
        row.setGravity(Gravity.CENTER_VERTICAL);
        if(portrait){
            row.setOrientation(LinearLayout.VERTICAL);
            right.setPadding(0,px(8),0,0);
            row.addView(left,-1,-2);row.addView(right,-1,-2);
        }else{
            row.addView(left,new LinearLayout.LayoutParams(0,-2,1));
            row.addView(right,new LinearLayout.LayoutParams(0,-2,1));
        }
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
        lp.bottomMargin=px(14);body.addView(row,0,lp);
        return this;
    }
    TvSheet numberField(EditText field){
        editor=field;
        styleInput(field,px(12),px(1));
        field.setPadding(px(15),0,px(15),0);
        field.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(phone?19:22));
        body.addView(field,-1,px(56));
        return this;
    }
    TvSheet action(int which,String text,DialogInterface.OnClickListener listener){
        Button button=new Button(getContext());
        button.setTag(which);button.setText(text);button.setAllCaps(false);
        button.setTextSize(TypedValue.COMPLEX_UNIT_PX,px(phone?15:17));
        button.setTypeface(Typeface.DEFAULT,Typeface.BOLD);
        button.setFocusable(true);button.setGravity(Gravity.CENTER);
        styleButton(button,px(24),false);
        int pad=px(phone?3:6);
        button.setPadding(pad,0,pad,0);
        button.setOnClickListener(v->{
            if(!isShowing()||!v.isEnabled())return;
            if(listener!=null)listener.onClick(this,which);
            dismiss();
        });
        LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(0,-1,phone?Math.max(4,text.length()):1);
        if(actions.getChildCount()>0)lp.leftMargin=px(phone?6:12);
        actions.addView(button,lp);
        return this;
    }
    Button getButton(int which){return (Button)actions.findViewWithTag(which);}
    @Override protected void onStart(){
        super.onStart();
        if(editor!=null)editor.requestFocus();
        else if(getButton(BUTTON_NEGATIVE)!=null)getButton(BUTTON_NEGATIVE).requestFocus();
    }
    @Override public boolean dispatchKeyEvent(KeyEvent e){
        int k=e.getKeyCode();
        if(editor==null&&(k==KeyEvent.KEYCODE_DPAD_UP||k==KeyEvent.KEYCODE_DPAD_DOWN)){
            if(e.getAction()==KeyEvent.ACTION_DOWN)scroll.smoothScrollBy(0,k==KeyEvent.KEYCODE_DPAD_UP?-px(88):px(88));
            return true;
        }
        return super.dispatchKeyEvent(e);
    }
    static void input(Activity activity,String initial,Submit callback){
        TvSheet d=new TvSheet(activity,"搜索片库");
        d.message.setVisibility(View.GONE);
        EditText field=d.editor=new EditText(activity);
        field.setSingleLine(true);
        field.setInputType(InputType.TYPE_CLASS_TEXT);
        field.setFilters(new InputFilter[]{new InputFilter.LengthFilter(48)});
        field.setImeOptions(EditorInfo.IME_ACTION_SEARCH|EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_FULLSCREEN);
        field.setTextSize(TypedValue.COMPLEX_UNIT_PX,d.px(d.phone?16:18));
        field.setHint(d.phone?"片名、演员、导演或首字母":"片名、演员、导演、类型或拼音首字母");
        styleInput(field,d.px(12),d.px(1));
        field.setText(initial==null?"":initial);field.setSelectAllOnFocus(true);
        field.setPadding(d.px(15),0,d.px(15),0);
        d.body.addView(field,-1,d.px(56));
        d.action(BUTTON_NEGATIVE,"返回",null)
            .action(BUTTON_POSITIVE,"搜索",(dialog,which)->callback.accept(field.getText().toString()));
        Button search=d.getButton(BUTTON_POSITIVE);
        search.setId(View.generateViewId());field.setNextFocusDownId(search.getId());
        field.setOnEditorActionListener((v,id,event)->{
            if(id!=EditorInfo.IME_ACTION_SEARCH&&id!=EditorInfo.IME_ACTION_DONE&&id!=EditorInfo.IME_ACTION_GO&&
                (event==null||event.getKeyCode()!=KeyEvent.KEYCODE_ENTER))return false;
            if(event==null||event.getAction()==KeyEvent.ACTION_UP)search.performClick();
            return true;
        });
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        d.show();
        field.post(()->{
            InputMethodManager ime=(InputMethodManager)activity.getSystemService(Context.INPUT_METHOD_SERVICE);
            if(ime!=null&&d.isShowing()&&field.hasFocus())ime.showSoftInput(field,InputMethodManager.SHOW_IMPLICIT);
        });
    }
}
