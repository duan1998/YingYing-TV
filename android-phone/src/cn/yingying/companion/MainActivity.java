package cn.yingying.companion;

import android.app.*;
import android.content.*;
import android.content.ClipboardManager;
import android.content.res.ColorStateList;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.text.*;
import android.util.TypedValue;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import java.util.*;
import java.util.concurrent.*;
import org.json.*;

/** Native handset companion. Only the projector opens Baidu URLs or holds drive login details. */
public final class MainActivity extends Activity {
    private static final int BG=0xff09121b, PANEL=0xff132331, ALT=0xff1b3040, EDGE=0xff284050,
        INK=0xff092421, FG=0xfff2f7fb, SUB=0xffa2b6c8, MINT=0xff79ecd0, GOLD=0xffffcd72, HOT=0xffffad91;
    private static final int HOME=0, REMOTE=1, LIST=2, DEVICE=3, DETAIL=4, PICK_UPDATE=70;
    private final ExecutorService io=Executors.newSingleThreadExecutor();
    private final Handler handler=new Handler(Looper.getMainLooper());
    private final Random random=new Random();
    private RemoteClient client;
    private ArtStore arts;
    private JSONObject state=new JSONObject();
    private Catalog catalog=new Catalog(null);
    private String address="",detailId="",query="",error="";
    private volatile int session;
    private int page=HOME, prior=HOME, filter, listFilter, epoch, w, margin, columns, pending, scrollY, discovery;
    private boolean live,connecting,alive,foreground,first=true,loadingState,sending;
    private LinearLayout root,body,grid;
    private ScrollView scroll;
    private TextView alert,now,progress,playKey,quickStatus;
    private EditText ip,code,search;

    private String rememberedIp="";
    private Toast toast;
    private ProgressDialog wait;
    private final Runnable poll=new Runnable(){public void run(){
        if(!alive||!foreground||page!=REMOTE||!live)return;
        if(!loadingState&&pending==0)sync(false);
        handler.postDelayed(this,4500);
    }};

    @Override public void onCreate(Bundle data){
        super.onCreate(null);
        w=(int)(getResources().getDisplayMetrics().widthPixels/getResources().getDisplayMetrics().density);
        margin=w<355?14:18;columns=w>=560?5:w>=440?4:3;
        client=new RemoteClient(getApplicationContext());
        arts=new ArtStore(this,client);
        alive=true;
        root=column();root.setBackgroundColor(BG);
        setContentView(root);
        address=clean(client.address());receive(getIntent());
        if(client.paired())connect();else pairPage(true);
    }
    @Override protected void onResume(){
        super.onResume();foreground=true;
        if(!first&&live&&page!=DEVICE)sync(false);
        else if(!first&&!live&&client.paired()&&!connecting&&page!=DEVICE)connect();
        first=false;
        startPolling();
    }
    @Override protected void onPause(){
        foreground=false;handler.removeCallbacks(poll);super.onPause();
    }
    @Override protected void onDestroy(){
        alive=false;session++;handler.removeCallbacksAndMessages(null);
        if(wait!=null)wait.dismiss();if(toast!=null)toast.cancel();
        if(arts!=null)arts.stop();io.shutdownNow();
        super.onDestroy();
    }
    @Override public void onBackPressed(){
        if(page==DETAIL&&live){returnToShelf();return;}
        if(page==DEVICE&&live){go(HOME);return;}
        if(page==HOME&&!query.isEmpty()){search.setText("");hideKeyboard();return;}
        if(page!=HOME&&live){go(HOME);return;}
        super.onBackPressed();
    }
    private static String clean(String s){return s==null?"":s.trim();}
    private static String problem(Exception e){
        String s=clean(e.getMessage());return s.isEmpty()?"连接未完成，请在电视上检查莹莹卫视。":s;
    }
    private int d(int dp){return Math.round(dp*getResources().getDisplayMetrics().density);}
    private int dim(int dp){return dp<0?dp:d(dp);}
    private LinearLayout column(){LinearLayout l=new LinearLayout(this);l.setOrientation(LinearLayout.VERTICAL);return l;}
    private LinearLayout row(){LinearLayout l=new LinearLayout(this);l.setGravity(Gravity.CENTER_VERTICAL);return l;}
    private void pad(View v,int x,int y){v.setPadding(d(x),d(y),d(x),d(y));}
    private void add(LinearLayout l,View v,int width,int height){l.addView(v,new LinearLayout.LayoutParams(dim(width),dim(height)));}
    private void flex(LinearLayout l,View v,int height){l.addView(v,new LinearLayout.LayoutParams(0,dim(height),1));}
    private void layer(FrameLayout f,View v,int width,int height,int gravity){f.addView(v,new FrameLayout.LayoutParams(dim(width),dim(height),gravity));}
    private void gap(LinearLayout l,int n){add(l,new Space(this),n,n);}
    private TextView label(String s,int size,int color,boolean bold){
        TextView t=new TextView(this);t.setText(s);t.setTextSize(TypedValue.COMPLEX_UNIT_SP,size);t.setTextColor(color);t.setIncludeFontPadding(false);
        t.setGravity(Gravity.CENTER_VERTICAL);t.setLineSpacing(d(2),1);if(bold)t.setTypeface(Typeface.DEFAULT,Typeface.BOLD);return t;
    }
    private TextView single(String s,int size,int color,boolean bold){
        TextView t=label(s,size,color,bold);t.setSingleLine(true);t.setEllipsize(TextUtils.TruncateAt.END);return t;
    }
    private GradientDrawable shape(int color,int radius){
        GradientDrawable g=new GradientDrawable();g.setColor(color);g.setCornerRadius(d(radius));return g;
    }
    private GradientDrawable gradient(int a,int b,int radius){
        GradientDrawable g=new GradientDrawable(GradientDrawable.Orientation.TL_BR,new int[]{a,b});
        g.setCornerRadius(d(radius));return g;
    }
    private void tap(View v,String title,Runnable fn){
        v.setContentDescription(title);
        v.setOnClickListener(x->fn.run());v.setFocusable(true);
        v.setForeground(new RippleDrawable(ColorStateList.valueOf(0x4879ecd0),null,shape(Color.WHITE,13)));
    }
    private Glyph icon(int which,int color,int size){return new Glyph(this,which,color,d(size));}
    private Glyph action(int glyph,String title,int color,int bg,Runnable fn){
        Glyph g=icon(glyph,color,22);g.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
        if(bg!=0)g.setBackground(shape(bg,30));tap(g,title,fn);return g;
    }
    private TextView button(String s,boolean primary,Runnable fn){
        TextView t=single(s,15,primary?INK:FG,true);t.setGravity(Gravity.CENTER);pad(t,10,0);
        t.setBackground(shape(primary?MINT:ALT,14));tap(t,s,fn);return t;
    }
    private void hint(String s){
        if(toast!=null)toast.cancel();
        toast=Toast.makeText(this,s,Toast.LENGTH_SHORT);toast.show();
    }
    private void hideKeyboard(){((InputMethodManager)getSystemService(INPUT_METHOD_SERVICE)).hideSoftInputFromWindow(root.getWindowToken(),0);}
    private EditText input(String placeholder,boolean digits){
        EditText t=digits?new EditText(this){
            @Override public boolean onTextContextMenuItem(int id){
                if(id==android.R.id.copy||id==android.R.id.cut||id==android.R.id.shareText)return false;
                return super.onTextContextMenuItem(id);
            }
        }:new EditText(this);
        t.setSaveEnabled(false);t.setSingleLine(true);
        t.setTextColor(FG);t.setTextSize(16);t.setHintTextColor(SUB);t.setHint(placeholder);t.setBackground(shape(PANEL,13));pad(t,14,0);
        t.setInputType(digits?InputType.TYPE_CLASS_NUMBER:InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        t.setFilters(new InputFilter[]{new InputFilter.LengthFilter(digits?8:96)});
        t.setImeOptions(EditorInfo.IME_ACTION_DONE);return t;
    }
    private void header(String name,boolean back){
        LinearLayout h=row();pad(h,Math.max(2,margin-6),0);
        if(back)add(h,action(Glyph.BACK,"返回",FG,0,this::onBackPressed),42,46);
        else add(h,icon(Glyph.LOGO,MINT,25),37,46);
        flex(h,single(name,20,FG,true),50);
        if(live&&page!=DEVICE){
            LinearLayout b=row();b.setBackground(shape(0xff143532,20));pad(b,12,0);
            add(b,icon(Glyph.CAST,MINT,17),20,30);gap(b,5);
            add(b,single("电视端",12,MINT,true),-2,33);
            tap(b,"已连接电视端，管理设备",()->go(DEVICE));add(h,b,-2,35);
        }
        add(root,h,-1,59);
    }
    private void screen(String name,boolean back,boolean nav){
        epoch++;discovery++;handler.removeCallbacks(poll);root.removeAllViews();root.requestFocus();
        search=null;ip=null;code=null;alert=null;now=null;progress=null;playKey=null;quickStatus=null;
        header(name,back);scroll=new ScrollView(this);scroll.setFillViewport(true);scroll.setVerticalScrollBarEnabled(false);
        body=column();body.setPadding(d(margin),d(4),d(margin),d(24));
        body.setFocusableInTouchMode(true);body.requestFocus();
        scroll.addView(body,new ScrollView.LayoutParams(-1,-2));root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        if(nav){
            LinearLayout tabs=row();tabs.setBackgroundColor(0xff0d1824);
            String[] titles={"片库","遥控","片单","设备"};
            int[] glyphs={Glyph.LIBRARY,Glyph.REMOTE,Glyph.SAVED,Glyph.TV};
            for(int i=0;i<titles.length;i++){
                final int index=i;boolean active=page==i;
                LinearLayout item=column();item.setGravity(Gravity.CENTER);int color=active?MINT:SUB;
                add(item,icon(glyphs[i],color,22),32,27);gap(item,3);
                TextView nameView=label(titles[i],11,color,active);nameView.setGravity(Gravity.CENTER);
                add(item,nameView,-1,16);tap(item,titles[i],()->go(index));item.setSelected(active);
                flex(tabs,item,62);
            }
            add(root,tabs,-1,62);
        }
    }
    private void go(int target){
        if(!live){pairPage(false);return;}
        hideKeyboard();page=target;
        switch(target){
            case DEVICE:devices();break;
            case REMOTE:remote();break;
            case LIST:saved();break;
            case DETAIL:details();break;
            default:home();
        }
    }
    private void startPolling(){
        handler.removeCallbacks(poll);
        if(foreground&&live&&page==REMOTE)handler.postDelayed(poll,4500);
    }
    private void connect(){
        if(connecting)return;
        connecting=true;live=false;page=HOME;
        screen("莹莹遥控",false,false);
        gap(body,40);add(body,new Glyph.Pairing(this),-1,155);
        TextView t=label("正在连接已配对的电视…",16,SUB,false);t.setGravity(Gravity.CENTER);add(body,t,-1,54);
        add(body,button("改用手动连接",false,()->{session++;connecting=false;pairPage(false);}),-1,48);
        final int ticket=session;
        io.execute(()->{
            try{
                JSONObject data;
                try{data=client.call("state","",0);}
                catch(Exception ex){
                    String found;
                    try{found=client.discover();}catch(Exception notFound){throw ex;}
                    if(clean(found).isEmpty()||found.equals(client.address()))throw ex;
                    if(ticket!=session)return;
                    data=tryAddress(found);
                }
                final JSONObject snapshot=data;
                post(ticket,()->connected(snapshot));
            }catch(Exception e){post(ticket,()->{connecting=false;error=problem(e);pairPage(false);});}
        });
    }
    private void post(int ticket,Runnable fn){
        handler.post(()->{if(alive&&ticket==session&&!isFinishing())fn.run();});
    }
    private void connected(JSONObject snapshot){
        connecting=false;live=true;error="";address=clean(client.address());rememberedIp="";
        state=snapshot;catalog=new Catalog(state.optJSONArray("shows"));arts.retry();
        go(HOME);
    }
    private JSONObject tryAddress(String candidate)throws Exception{
        String previous=client.address();
        client.useAddress(candidate);
        try{return client.call("state","",0);}
        catch(Exception failure){
            // Keep the last working address if a discovery or a manual edit fails.
            if(!previous.isEmpty()&&client.paired()&&!previous.equals(client.address())){
                try{client.useAddress(previous);}catch(Exception ignored){}
            }
            throw failure;
        }
    }
    private void pairPage(boolean discover){
        live=false;page=DEVICE;screen("莹莹遥控",false,false);boolean paired=client.paired();
        add(body,new Glyph.Pairing(this),-1,w<350?88:108);gap(body,8);
        add(body,label(paired?"重新连接电视":"把影库握在手里",25,FG,true),-1,-2);gap(body,10);
        add(body,label(paired?"先在电视上打开「莹莹卫视」。如果地址变了，可以重新查找。":"在电视打开「莹莹卫视 → 手机遥控」，保持配对窗口打开。手机和电视要连接同一个家庭网络。",14,SUB,false),-1,-2);
        gap(body,19);add(body,label("电视地址",13,SUB,true),-1,23);gap(body,4);
        LinearLayout line=row();ip=input("电视的局域网 IP",false);
        ip.setText(!rememberedIp.isEmpty()?rememberedIp:clean(client.address()));
        ip.setInputType(InputType.TYPE_CLASS_TEXT|InputType.TYPE_TEXT_VARIATION_URI|InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        ip.setTextDirection(View.TEXT_DIRECTION_LTR);
        ip.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){discovery++;}
            public void afterTextChanged(Editable s){}
        });
        flex(line,ip,50);gap(line,9);
        add(line,action(Glyph.SYNC,"查找电视",MINT,ALT,()->discover()),48,48);add(body,line,-1,52);
        if(!paired){
            gap(body,10);add(body,label("电视上的 8 位配对码",13,SUB,true),-1,23);gap(body,4);
            code=input("输入配对码",true);
            code.setTextDirection(View.TEXT_DIRECTION_LTR);code.setTypeface(Typeface.MONOSPACE,Typeface.BOLD);
            code.setGravity(Gravity.CENTER);code.setTextSize(TypedValue.COMPLEX_UNIT_DIP,w<350?24:27);
            code.setLetterSpacing(.16f);code.setLongClickable(false);code.setSaveFromParentEnabled(false);
            if(Build.VERSION.SDK_INT>=26){
                code.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
                code.setImeOptions(EditorInfo.IME_ACTION_DONE|EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
            }
            ip.setImeOptions(EditorInfo.IME_ACTION_NEXT);
            code.setOnEditorActionListener((v,k,e)->{pair();return true;});
            add(body,code,-1,56);
        }
        gap(body,10);alert=label(error,14,HOT,false);alert.setMinLines(2);
        alert.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        add(body,alert,-1,-2);gap(body,8);
        add(body,button(paired?"连接电视":"配对并连接",true,this::pair),-1,52);gap(body,9);
        TextView scan=button("重新查找",false,this::discover);add(body,scan,-1,45);
        if(paired){gap(body,9);add(body,button("解除本机配对",false,this::forget),-1,45);}
        if(!error.isEmpty())status(error,true);else if(discover)discover();
    }
    private void status(String text,boolean bad){
        final TextView line=alert;
        if(line==null)return;
        line.setText(text);line.setTextColor(bad?HOT:MINT);
        if(bad)line.post(()->{
            if(line==alert&&line.getParent()!=null)
                line.requestRectangleOnScreen(new Rect(0,0,line.getWidth(),line.getHeight()),true);
        });
    }
    private void discover(){
        if(connecting||ip==null)return;
        final int ticket=session,attempt=++discovery;final EditText field=ip;
        status("正在局域网中查找电视…",false);
        io.execute(()->{
            try{
                String a=clean(client.discover());
                post(ticket,()->{
                    if(ip!=field||connecting||discovery!=attempt)return;
                    if(!a.isEmpty()){field.setText(a);rememberedIp=a;}
                    status(a.isEmpty()?"未发现电视，可手动输入电视显示的地址。":"已发现设备，请核对电视显示的地址。",a.isEmpty());
                });
            }catch(Exception ex){
                post(ticket,()->{if(ip==field&&!connecting&&discovery==attempt)status(problem(ex),true);});
            }
        });
    }
    private void pair(){
        if(connecting||ip==null)return;
        discovery++;
        final String a=ip.getText().toString().trim(),pin=code==null?"":code.getText().toString();
        final boolean known=client.paired();
        if(a.isEmpty()){status("请填写电视上显示的局域网地址。",true);ip.requestFocus();return;}
        if(!known&&!pin.matches("[0-9]{8}")){status("请输入电视上显示的 8 位数字。",true);if(code!=null)code.requestFocus();return;}
        hideKeyboard();rememberedIp=a;connecting=true;final int ticket=session;
        status(known?"正在重新连接…":"请在电视上确认配对，首次连接可能需要半分钟。",false);
        io.execute(()->{
            try{
                JSONObject data;
                if(known)data=tryAddress(a);
                else{client.pair(a,pin);data=client.call("state","",0);}
                post(ticket,()->connected(data));
            }catch(Exception e){post(ticket,()->{
                connecting=false;error=problem(e);
                if(client.paired()!=known){
                    error="手机已配对。"+error;
                    pairPage(false);
                }else status(error,true);
            });}
        });
    }
    private void forget(){
        if(connecting||sending)return;
        new AlertDialog.Builder(this).setTitle("解除配对？").setMessage("移除这台手机记住的连接。电视的网盘登录不会改变。")
            .setPositiveButton("解除",(dialog,which)->{
                session++;client.forget();arts.clear();state=new JSONObject();catalog=new Catalog(null);
                address=rememberedIp=query=detailId=error="";live=false;pending=0;loadingState=false;filter=listFilter=0;pairPage(true);
            }).setNegativeButton("取消",null).show();
    }
    private void sync(boolean refresh){
        if(!live||loadingState){if(refresh)hint("正在同步影库");return;}
        loadingState=true;final int ticket=session;
        io.execute(()->{
            try{
                JSONObject snapshot=client.call("state","",0);
                post(ticket,()->{
                    loadingState=false;state=snapshot;
                    if(snapshot.has("shows"))catalog=new Catalog(snapshot.optJSONArray("shows"));
                    if(page==REMOTE)paintRemote();
                    else if(refresh&&page!=DETAIL){
                        arts.retry();go(page);hint("已同步电视上的片库");
                    }
                });
            }catch(Exception e){post(ticket,()->{
                loadingState=false;
                if(refresh){error=problem(e);pairPage(false);}
                else if(page==REMOTE){error=problem(e);connect();}
            });}
        });
    }
    private void command(String op,String id,int n,String ok){
        if(!live||pending>10)return;
        final boolean sendPlay=op.equals("play")||op.equals("play30");
        if(sendPlay){
            if(sending)return;
            sending=true;hint("正在发送到电视…");
        }
        final int ticket=session;
        pending++;
        io.execute(()->{
            try{
                client.call(op,id,n);
                post(ticket,()->{
                    pending--;
                    if(sendPlay){
                        sending=false;
                        if(page==DETAIL||page==HOME)go(REMOTE);
                    }
                    if(!ok.isEmpty())hint(ok);
                    if(op.equals("refresh")){
                        handler.postDelayed(()->{if(live&&ticket==session)sync(true);},2200);
                    }
                    if(op.equals("tag")||op.equals("favorite")){
                        Catalog.Show show=catalog.byId.get(id);
                        if(show!=null){
                            JSONArray list=state.optJSONArray("shows");
                            for(int i=0;list!=null&&i<list.length();i++){
                                JSONObject obj=list.optJSONObject(i);
                                if(obj!=null&&id.equals(obj.optString("id")))try{
                                    if(op.equals("tag"))obj.put("tag",Catalog.TAGS[n]);
                                    else obj.put("favorite",n==1);
                                }catch(JSONException ignored){}
                            }
                            catalog=new Catalog(list);
                            if(page==DETAIL)details();else if(page==HOME||page==LIST)go(page);
                        }
                    }
                    if(page==REMOTE&&pending==0)handler.postDelayed(()->{if(page==REMOTE&&live)sync(false);},450);
                });
            }catch(Exception e){post(ticket,()->{
                pending--;if(sendPlay)sending=false;
                hint(problem(e));if(page==REMOTE&&pending==0)sync(false);
            });}
        });
    }
    private void key(int key){command("key","",key,"");}
    private void section(LinearLayout box,String title,String link,Runnable fn){
        gap(box,15);LinearLayout h=row();flex(h,single(title,18,FG,true),42);
        if(link!=null){
            TextView t=single(link,13,MINT,false);pad(t,7,0);tap(t,link,fn);add(h,t,-2,42);
        }
        add(box,h,-1,42);gap(box,3);
    }
    private void note(LinearLayout box,String s){
        TextView t=label(s,14,SUB,false);pad(t,15,17);t.setBackground(shape(PANEL,15));add(box,t,-1,-2);
    }
    private LinearLayout horizontal(LinearLayout target){
        HorizontalScrollView hs=new HorizontalScrollView(this);hs.setHorizontalScrollBarEnabled(false);
        LinearLayout line=row();hs.addView(line,new FrameLayout.LayoutParams(-2,-2));add(target,hs,-1,-2);
        return line;
    }
    private void chips(LinearLayout target,String[] entries,boolean saved){
        LinearLayout line=horizontal(target);
        for(int i=0;i<entries.length;i++){
            final int index=i;boolean chosen=(saved?listFilter:filter)==index;
            TextView v=single(entries[i],13,chosen?INK:SUB,chosen);
            v.setBackground(shape(chosen?MINT:PANEL,19));pad(v,14,0);v.setGravity(Gravity.CENTER);v.setSelected(chosen);
            tap(v,entries[i],()->{
                if(saved){listFilter=index;saved();}
                else{filter=index;home();}
            });
            add(line,v,-2,37);gap(line,8);
            if(chosen)v.post(()->{HorizontalScrollView parent=(HorizontalScrollView)line.getParent();parent.scrollTo(Math.max(0,v.getLeft()-d(40)),0);});
        }
    }
    private void home(){
        screen("莹莹卫视",false,true);
        LinearLayout inputRow=row();inputRow.setBackground(shape(PANEL,15));pad(inputRow,8,0);
        add(inputRow,icon(Glyph.SEARCH,SUB,20),29,42);search=input("片名、首字母、演员",false);search.setText(query);
        search.setTextSize(14);search.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        search.setPadding(d(6),0,0,0);flex(inputRow,search,45);
        search.setOnEditorActionListener((v,k,e)->{hideKeyboard();return true;});
        Glyph clear=action(Glyph.CLOSE,"清空搜索",SUB,0,()->search.setText(""));
        clear.setVisibility(query.isEmpty()?View.GONE:View.VISIBLE);add(inputRow,clear,38,42);
        add(inputRow,action(Glyph.SYNC,"同步片库",MINT,0,()->sync(true)),39,42);add(body,inputRow,-1,46);gap(body,13);
        chips(body,Catalog.FILTERS,false);
        grid=column();add(body,grid,-1,-2);renderHome();
        search.addTextChangedListener(new TextWatcher(){
            public void beforeTextChanged(CharSequence s,int start,int count,int after){}
            public void onTextChanged(CharSequence s,int start,int before,int count){}
            public void afterTextChanged(Editable e){
                if(page!=HOME||search==null)return;
                query=e.toString().trim();clear.setVisibility(e.length()==0?View.GONE:View.VISIBLE);
                renderHome();
            }
        });
    }
    private void renderHome(){
        grid.removeAllViews();gap(grid,13);
        if(catalog.all.isEmpty()){
            note(grid,"已连接电视。请先在电视上登录莹莹卫视并打开片库，再点右上角同步。");
            gap(grid,10);add(grid,button("打开遥控器",true,()->go(REMOTE)),-1,46);return;
        }
        if(filter==0&&query.isEmpty()){
            Catalog.Show s=!catalog.recent.isEmpty()?catalog.recent.get(0):!catalog.picks.isEmpty()?catalog.picks.get(0):catalog.all.get(0);
            hero(grid,s,false);
            gap(grid,13);
            LinearLayout moods=horizontal(grid);
            for(int i=0;i<Catalog.MOODS.length;i++){
                final int choice=i;
                TextView chip=single(Catalog.MOODS[i],13,i<2?MINT:FG,true);
                chip.setBackground(shape(i<2?0xff153833:ALT,13));pad(chip,13,0);
                tap(chip,Catalog.MOODS[i],()->mood(choice));add(moods,chip,-2,42);gap(moods,8);
            }
            if(catalog.recent.size()>1){
                section(grid,"最近看过",null,null);strip(grid,catalog.recent);
            }
            if(!catalog.picks.isEmpty()){
                section(grid,"今晚推荐","帮我挑一部",()->open(catalog.picks.get(random.nextInt(Math.min(6,catalog.picks.size())))));
                Catalog.Show first=catalog.picks.get(0);
                add(grid,single(first.title+"  ·  "+catalog.reason(first),12,SUB,false),-1,24);gap(grid,6);
                strip(grid,catalog.picks);
            }
        }
        ArrayList<Catalog.Show> shows=catalog.filter(filter,query);
        section(grid,(query.isEmpty()?"我的片库":"搜索结果")+"  "+shows.size(),null,null);
        tiles(grid,shows,query.isEmpty()?"这个分类暂时没有影片。":"没有匹配的影片，试试其他关键词。");
    }
    private void mood(int index){
        List<Catalog.Show> candidates=catalog.mood(index);
        if(candidates.isEmpty()){
            hint(index<2?"没有适合自动播放的片子，请从片库里选一部。":"未找到符合这个心情的影片，换一个试试。");return;
        }
        Catalog.Show chosen=candidates.get(random.nextInt(candidates.size()));
        if(index==1){command("play",chosen.id,-1,"已发送 · "+chosen.title);return;}
        if(index==0){
            new AlertDialog.Builder(this).setTitle("只有半小时")
                .setMessage("《"+chosen.title+"》\n"+catalog.reason(chosen)+"\n\n影片可能超过半小时。30 分钟后自动停播并保留进度，电视保持开启。")
                .setPositiveButton("定时 30 分钟并播放",(dialog,n)->command("play30",chosen.id,-1,"已发送 · 30 分钟后停止"))
                .setNeutralButton("换一部",(dialog,n)->mood(index)).setNegativeButton("取消",null).show();return;
        }
        String[] names=new String[candidates.size()];
        for(int i=0;i<names.length;i++)names[i]=candidates.get(i).title;
        new AlertDialog.Builder(this).setTitle(Catalog.MOODS[index]).setItems(names,(dlg,n)->open(candidates.get(n)))
            .setNegativeButton("取消",null).show();
    }
    private void askCindy(Catalog.Show show,String selected){
        String ep=Catalog.episode(selected);
        String[] labels={"无剧透回顾","找相似的片子","查询后续更新"};
        new AlertDialog.Builder(this).setTitle("问 Cindy"+(ep.isEmpty()?"":"  ·  "+ep))
            .setItems(labels,(dialog,n)->{
                String prompt=Catalog.ask(show,n,ep);
                if(prompt.isEmpty()){hint("片名可能包含文件名或私人信息，请到 Cindy 手动输入。");return;}
                new AlertDialog.Builder(this).setTitle("复制后，请回到 Cindy 粘贴发送")
                    .setMessage(prompt+"\n\n仅复制上方问题，不会自动发送。")
                    .setPositiveButton("复制问题",(d,k)->{
                        ClipboardManager clipboard=(ClipboardManager)getSystemService(CLIPBOARD_SERVICE);
                        try{
                            clipboard.setPrimaryClip(ClipData.newPlainText("问 Cindy",prompt));
                            hint("已复制，请到 Cindy 粘贴发送");
                        }catch(RuntimeException denied){hint("剪贴板不可用，请稍后再试。");}
                    }).setNegativeButton("取消",null).show();
            }).setNegativeButton("取消",null).show();
    }
    private void saved(){
        screen("我的片单",false,true);
        chips(body,new String[]{"全部","想看","在追","看完","弃剧","收藏"},true);gap(body,16);
        tiles(body,catalog.tagged(listFilter),"在影片详情点「加入片单」，给喜欢的片子做个标记。标记会同步到电视。");
    }
    private void strip(LinearLayout root,List<Catalog.Show> items){
        LinearLayout h=horizontal(root);int width=Math.min(135,(w-2*margin)/3);
        for(int i=0;i<Math.min(10,items.size());i++){
            add(h,tile(items.get(i),width),width,-2);gap(h,11);
        }
    }
    private void tiles(LinearLayout box,List<Catalog.Show> items,String empty){
        if(items.isEmpty()){note(box,empty);return;}
        batch(box,items,0);
    }
    private void batch(LinearLayout box,List<Catalog.Show> items,int first){
        int width=(w-2*margin-(columns-1)*10)/columns;
        int end=Math.min(items.size(),first+12*columns);
        for(int i=first;i<end;i+=columns){
            LinearLayout line=row();
            for(int j=i;j<Math.min(i+columns,end);j++){
                if(j>i)gap(line,10);add(line,tile(items.get(j),width),width,-2);
            }
            add(box,line,-1,-2);gap(box,13);
        }
        if(end<items.size()){
            TextView more=button("查看更多",false,()->{});more.setOnClickListener(v->{box.removeView(v);batch(box,items,end);});
            add(box,more,-1,46);
        }
    }
    private View tile(Catalog.Show s,int width){
        LinearLayout tile=column();FrameLayout card=art(s,false);
        String badge=s.status();if(!badge.isEmpty()&&!badge.equals(s.year)){
            TextView tag=single(badge,10,MINT,true);tag.setBackground(shape(0xe30b1c27,6));pad(tag,6,3);tag.setMaxWidth(d(width-10));
            FrameLayout.LayoutParams p=new FrameLayout.LayoutParams(-2,-2,Gravity.TOP|Gravity.LEFT);p.topMargin=p.leftMargin=d(5);card.addView(tag,p);
        }
        if(s.progress>0&&s.progress<100){
            View stripe=new View(this);stripe.setBackgroundColor(MINT);layer(card,stripe,Math.max(3,width*s.progress/100),4,Gravity.BOTTOM|Gravity.LEFT);
        }
        add(tile,card,-1,width*14/10);gap(tile,5);
        add(tile,single(s.title,13,FG,true),-1,21);
        add(tile,single(Catalog.join(s.year,s.rating.isEmpty()?"":s.rating+" 分"),11,SUB,false),-1,17);
        tap(tile,s.title+" "+s.status(),()->open(s));return tile;
    }
    private FrameLayout art(Catalog.Show s,boolean wide){
        FrameLayout f=new FrameLayout(this);f.setBackground(gradient(0xff224553,0xff18263e,wide?21:11));f.setClipToOutline(true);
        if(!wide){
            TextView t=label(s.title,15,FG,true);t.setGravity(Gravity.CENTER);pad(t,7,7);t.setMaxLines(4);layer(f,t,-1,-1,Gravity.CENTER);
        }
        ImageView img=new ImageView(this);layer(f,img,-1,-1,Gravity.CENTER);arts.bind(img,s,wide);
        return f;
    }
    private void hero(LinearLayout target,Catalog.Show s,boolean detail){
        FrameLayout card=art(s,true);
        View shade=new View(this);shade.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            new int[]{0x1105101e,0x36051120,0xe9091724,0xfe0e1f2d}));layer(card,shade,-1,-1,Gravity.CENTER);
        LinearLayout copy=column();pad(copy,15,15);
        String tag=s.active()?Catalog.join("继续观看",s.last,s.progress>0&&s.progress<100?s.progress+"%":""):
                !s.status().equals(s.year)?s.status():detail?"":catalog.picks.contains(s)?"为你推荐":"片库精选";
        if(!tag.isEmpty())add(copy,single(tag,12,MINT,true),-1,23);
        add(copy,single(s.title,w<355?21:25,FG,true),-1,37);
        add(copy,single(Catalog.join(s.rating.isEmpty()?"":"★ "+s.rating,s.info()),12,0xffdde6ec,false),-1,22);
        gap(copy,13);LinearLayout actions=row();
        String play=s.active()&&s.progress<100?"继续播放":"在电视播放";
        LinearLayout cast=row();cast.setGravity(Gravity.CENTER);cast.setBackground(shape(MINT,14));add(cast,icon(Glyph.PLAY,INK,19),21,26);
        gap(cast,5);add(cast,single(play,14,INK,true),-2,26);
        tap(cast,play,()->command("play",s.id,-1,"已发送到电视"));flex(actions,cast,44);gap(actions,8);
        if(detail){add(actions,button(s.tag.isEmpty()?"加片单":s.tag,false,()->tag(s)),w<355?76:91,44);gap(actions,8);}
        add(actions,action(s.favorite?Glyph.BOOKMARK:Glyph.SAVED,s.favorite?"取消收藏":"收藏影片",MINT,ALT,
            ()->command("favorite",s.id,s.favorite?0:1,s.favorite?"已取消收藏":"已收藏")),44,44);
        add(copy,actions,-1,44);layer(card,copy,-1,-2,Gravity.BOTTOM);
        if(!detail){card.setOnClickListener(v->open(s));card.setContentDescription("查看"+s.title+"详情");}
        add(target,card,-1,Math.max(226,Math.min(310,(w-2*margin)*72/100)));
    }
    private void tag(Catalog.Show s){
        String[] labels={"清除标记","想看","在追","看完","弃剧"};
        int selected=Arrays.asList(Catalog.TAGS).indexOf(s.tag);
        new AlertDialog.Builder(this).setTitle("我的片单 · "+s.title)
            .setSingleChoiceItems(labels,selected,(dialog,n)->{
                dialog.dismiss();command("tag",s.id,n,n==0?"标记已清除":"已标记为"+labels[n]);
            }).setNegativeButton("取消",null).show();
    }
    private void open(Catalog.Show show){
        prior=page;scrollY=scroll.getScrollY();detailId=show.id;go(DETAIL);
    }
    private void returnToShelf(){
        go(prior);final ScrollView current=scroll;current.post(()->current.scrollTo(0,scrollY));
    }
    private void details(){
        Catalog.Show show=catalog.byId.get(detailId);if(show==null){go(HOME);return;}
        screen("影片详情",true,false);hero(body,show,true);
        String why=catalog.reason(show);
        if(!why.isEmpty()){gap(body,10);add(body,single(why,13,MINT,false),-1,24);}
        if(!show.director.isEmpty()){gap(body,12);add(body,label("导演    "+show.director,13,SUB,false),-1,-2);}
        if(!show.cast.isEmpty()){gap(body,8);add(body,label("主演    "+show.cast,13,SUB,false),-1,-2);}
        if(!show.summary.isEmpty()){
            gap(body,16);TextView bio=label(show.summary,14,0xffbfceda,false);bio.setLineSpacing(d(4),1);add(body,bio,-1,-2);
        }
        gap(body,13);add(body,button("问 Cindy  ·  回顾、找片、追更",false,()->askCindy(show,show.last)),-1,45);
        if(!show.movie){gap(body,7);add(body,label("长按下方集数可指定回顾范围",12,SUB,false),-1,-2);}
        section(body,show.movie?"播放列表":"选集","遥控器",()->go(REMOTE));
        note(body,"正在从电视获取列表…");
        final int ticket=session,view=epoch;
        io.execute(()->{
            try{
                JSONObject response=client.call("episodes",show.id,0);
                post(ticket,()->{
                    if(epoch!=view)return;
                    body.removeViewAt(body.getChildCount()-1);
                    JSONArray eps=response.optJSONArray("items");int selected=response.optInt("selected",-1);
                    if(eps==null||eps.length()==0){note(body,"未找到可播放的视频。");return;}
                    episodeBatch(show,eps,selected,0);
                });
            }catch(Exception e){post(ticket,()->{
                if(epoch!=view)return;body.removeViewAt(body.getChildCount()-1);note(body,problem(e));gap(body,10);
                add(body,button("重试读取",false,this::details),-1,47);
            });}
        });
    }
    private void episodeBatch(Catalog.Show s,JSONArray eps,int focus,int start){
        int cols=w>=480?3:2,end=Math.min(eps.length(),start+cols*40);
        for(int i=start;i<end;i+=cols){
            LinearLayout line=row();
            for(int j=i;j<i+cols;j++){
                if(j>i)gap(line,8);
                final int n=j;
                JSONObject ep=eps.optJSONObject(n);
                if(ep==null){flex(line,new Space(this),46);continue;}
                String title=ep.optString("title","第 "+(n+1)+" 集");
                int pct=ep.optInt("progress");
                LinearLayout element=column();element.setBackground(shape(n==focus?0xff19433e:PANEL,12));element.setGravity(Gravity.CENTER);
                TextView t=single(title,13,n==focus?MINT:FG,true);t.setGravity(Gravity.CENTER);pad(t,6,0);add(element,t,-1,23);
                if(pct>0){
                    TextView sub=single(pct>=100?"已看完":"看到 "+pct+"%",10,SUB,false);sub.setGravity(Gravity.CENTER);add(element,sub,-1,15);
                }
                tap(element,title,()->command("play",s.id,n,"已发送到电视"));
                element.setOnLongClickListener(v->{askCindy(s,title);return true;});flex(line,element,50);
            }
            add(body,line,-1,50);gap(body,8);
        }
        if(end<eps.length()){
            TextView b=button("更多剧集",false,()->{});b.setOnClickListener(v->{body.removeView(v);episodeBatch(s,eps,focus,end);});add(body,b,-1,45);
        }
    }
    private void remote(){
        screen("遥控器",false,true);
        LinearLayout card=column();card.setBackground(gradient(0xff193a40,0xff14293a,18));pad(card,16,14);
        quickStatus=single("",12,MINT,true);add(card,quickStatus,-1,22);
        now=single("",18,FG,true);add(card,now,-1,34);
        progress=single("",12,SUB,false);add(card,progress,-1,19);
        add(body,card,-1,-2);gap(body,14);
        LinearLayout middle=row();middle.setGravity(Gravity.CENTER);
        int padSize=Math.min(w-2*margin,244),arm=(padSize-76)/2;
        FrameLayout pad=new FrameLayout(this);pad.setBackground(gradient(ALT,PANEL,padSize));
        int[] glyphs={Glyph.UP,Glyph.DOWN,Glyph.LEFT,Glyph.RIGHT};
        int[] arrows={19,20,21,22};String[] strings={"上","下","左","右"};
        int[] align={Gravity.TOP|Gravity.CENTER_HORIZONTAL,Gravity.BOTTOM|Gravity.CENTER_HORIZONTAL,
                Gravity.LEFT|Gravity.CENTER_VERTICAL,Gravity.RIGHT|Gravity.CENTER_VERTICAL};
        for(int i=0;i<4;i++){
            final int k=arrows[i];layer(pad,action(glyphs[i],strings[i],FG,0,()->key(k)),i<2?104:arm,i<2?arm:88,align[i]);
        }
        TextView ok=button("确定",true,()->key(KeyEvent.KEYCODE_DPAD_CENTER));ok.setBackground(shape(MINT,44));
        layer(pad,ok,76,76,Gravity.CENTER);add(middle,pad,padSize,padSize);
        add(body,middle,-1,-2);gap(body,13);
        LinearLayout controls=row();controls.setGravity(Gravity.CENTER);
        flex(controls,action(Glyph.PREV,"上一集",FG,0,()->key(88)),50);
        flex(controls,action(Glyph.REW,"后退 15 秒",FG,0,()->key(89)),50);
        playKey=button("播放",true,()->key(85));playKey.setBackground(shape(MINT,28));add(controls,playKey,74,49);
        flex(controls,action(Glyph.FWD,"快进 15 秒",FG,0,()->key(90)),50);
        flex(controls,action(Glyph.NEXT,"下一集",FG,0,()->key(87)),50);add(body,controls,-1,50);gap(body,10);
        LinearLayout keys=row();
        add(keys,action(Glyph.RETURN,"返回",FG,PANEL,()->key(4)),50,50);gap(keys,9);
        LinearLayout sound=row();sound.setBackground(shape(PANEL,25));flex(sound,action(Glyph.MINUS,"音量减",FG,0,()->key(25)),50);
        add(sound,icon(Glyph.VOL,SUB,21),25,38);flex(sound,action(Glyph.PLUS,"音量加",FG,0,()->key(24)),50);
        flex(keys,sound,50);gap(keys,9);add(keys,action(Glyph.MENU,"菜单",FG,PANEL,()->key(82)),50,50);
        add(body,keys,-1,50);gap(body,14);
        LinearLayout prefs=row();flex(prefs,button("画质",false,()->options("画质","quality",new String[]{"1080P","720P"},new int[]{1080,720})),44);
        gap(prefs,7);flex(prefs,button("连播",false,()->options("自动连播","auto",new String[]{"开","关"},new int[]{1,0})),44);
        gap(prefs,7);flex(prefs,button("定时",false,()->options("定时停止播放","sleep",
            new String[]{"播完本集停止","30 分钟","60 分钟","90 分钟","取消定时"},new int[]{-1,30,60,90,0})),44);
        add(body,prefs,-1,44);paintRemote();startPolling();sync(false);
    }
    private void options(String name,String op,String[] labels,int[] values){
        new AlertDialog.Builder(this).setTitle(name).setItems(labels,(dlg,i)->command(op,"",values[i],name+" · "+labels[i]))
            .setNegativeButton("返回",null).show();
    }
    private void paintRemote(){
        if(now==null)return;
        boolean active=state.optBoolean("playing"),paused=state.optBoolean("paused");
        String title=clean(state.optString("now"));
        quickStatus.setText(Catalog.join(paused?"已暂停":active?"正在播放":"已连接",state.optInt("quality",1080)+"P",state.optBoolean("auto")?"自动连播":"单集播放"));
        playKey.setText(active&&!paused?"暂停":"播放");playKey.setContentDescription(playKey.getText());
        now.setText(title.isEmpty()?"电视端":title);
        long duration=state.optLong("duration");
        String status=state.optString("status","");
        progress.setText(duration>0?clock(state.optLong("position"))+"  /  "+clock(duration):
                status.isEmpty()?"使用方向键和确定键操作电视":status);
    }
    private static String clock(long value){
        long sec=Math.max(0,value/1000);return String.format(Locale.US,"%02d:%02d",sec/60,sec%60);
    }
    private void devices(){
        screen("我的设备",false,true);
        LinearLayout panel=column();panel.setBackground(gradient(0xff174440,0xff192a3c,19));pad(panel,18,16);
        add(panel,icon(Glyph.TV,MINT,29),34,34);gap(panel,9);
        add(panel,label("电视端",22,FG,true),-1,34);
        add(panel,single("已配对  ·  "+address,13,SUB,false),-1,27);add(body,panel,-1,-2);
        section(body,"设备管理",null,null);
        add(body,button("同步电视片库",false,()->sync(true)),-1,48);gap(body,9);
        add(body,button("让电视刷新网盘目录",false,()->{
            new AlertDialog.Builder(this).setTitle("刷新网盘目录？").setMessage("请先让电视端回到莹莹卫视首页，再开始刷新。")
                .setNegativeButton("取消",null).setPositiveButton("刷新",(dlg,n)->command("refresh","",0,"已请求刷新，稍后可再次同步")).show();
        }),-1,48);gap(body,9);
        add(body,button("一键检测",false,this::diagnose),-1,48);gap(body,9);
        add(body,button("给电视传升级包",true,this::choosePackage),-1,48);gap(body,10);
        note(body,"只选择你自己的莹莹卫视电视版 APK 或 .apk.1，文件不超过 32 MB。传输后在电视上确认安装。");
        gap(body,20);add(body,button("更改连接地址",false,()->{error="";pairPage(false);}),-1,48);gap(body,10);
        add(body,button("解除本机配对",false,this::forget),-1,48);
    }
    private void choosePackage(){
        if(sending)return;
        Intent picker=new Intent(Intent.ACTION_OPEN_DOCUMENT);
        picker.addCategory(Intent.CATEGORY_OPENABLE);picker.setType("*/*");
        try{startActivityForResult(picker,PICK_UPDATE);}catch(ActivityNotFoundException ex){hint("未找到系统文件选择器");}
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        if(request!=PICK_UPDATE||result!=RESULT_OK||data==null||data.getData()==null||!live)return;
        final Uri uri=data.getData();
        new AlertDialog.Builder(this).setTitle("发送给电视端？")
            .setMessage("仅发送已核对来源的电视升级包。电视端会检查签名和版本，安装需要在电视上确认。")
            .setPositiveButton("发送升级包",(d,n)->maintenance(uri)).setNegativeButton("取消",null).show();
    }
    private void diagnose(){maintenance(null);}
    private void maintenance(Uri file){
        if(sending)return;
        final int ticket=session;sending=true;
        wait=ProgressDialog.show(this,null,file==null?"正在检测，可能需要半分钟…":"正在发送升级包…",true,false);
        io.execute(()->{
            String message;
            try{
                if(file==null)message=client.call("diag","",0).optString("text","检测完成");
                else{client.sendUpdate(file);message="已发送，请在电视上确认升级。";}
            }catch(Exception e){message=problem(e);}
            final String result=message;
            post(ticket,()->{
                sending=false;if(wait!=null){wait.dismiss();wait=null;}
                if(!isFinishing())new AlertDialog.Builder(this).setTitle(file==null?"设备检测":"电视升级")
                    .setMessage(result).setPositiveButton("知道了",null).show();
            });
        });
    }
    private void receive(Intent intent){
        if(intent==null||!Intent.ACTION_SEND.equals(intent.getAction())||!"text/plain".equals(intent.getType()))return;
        CharSequence input=intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if(input==null)return;
        String title=input.subSequence(0,Math.min(96,input.length())).toString().split("[\\r\\n]")[0].trim();
        int open=title.indexOf('《'),close=title.indexOf('》');
        if(open>=0&&close>open+1)title=title.substring(open+1,close);
        if(title.isEmpty())return;
        query=title;filter=0;if(live)go(HOME);
    }
    @Override protected void onNewIntent(Intent intent){
        super.onNewIntent(intent);setIntent(intent);receive(intent);
    }
}
