package cn.yingying.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.Toast;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.json.JSONObject;
import static android.content.DialogInterface.*;

/** Local consent and presentation for a single opt-in household. No service runs in the background. */
final class FamilyCenter {
    private static final long PERIOD=75000L;
    // Also serialize a new activity with a previous activity's last network operation.
    private static final ExecutorService IO=Executors.newSingleThreadExecutor(r->new Thread(r,"yy-family"));
    private final MainActivity owner;
    private final FamilyCloud cloud;
    final FamilyWatch watch;
    private final SharedPreferences seen;
    private final Handler ui=new Handler(Looper.getMainLooper());
    private final Runnable heartbeat=this::tick,prompt=this::present;
    private final int version;
    private final String installed;
    private volatile int cycle;
    private boolean active,refreshReports;
    private TvSheet sheet,menu;
    private String working="",bound="";
    private JSONObject state;

    FamilyCenter(MainActivity activity){
        owner=activity;
        cloud=new FamilyCloud(owner);
        watch=new FamilyWatch(cloud,owner.history);
        seen=owner.getSharedPreferences("yy_family_seen_v1",Context.MODE_PRIVATE);
        PackageInfo p=null;
        try{p=owner.getPackageManager().getPackageInfo(owner.getPackageName(),0);}catch(Exception ignored){}
        version=p==null?Integer.MAX_VALUE:p.versionCode;
        installed=p==null?"版本未知":p.versionName;
    }
    String label(){return "家庭管理";}
    void start(){
        active=true;
        schedule(1500);
    }
    void stop(){
        active=false;cycle++;refreshReports=false;
        ui.removeCallbacksAndMessages(null);
        state=null;bound="";working="";
        if(sheet!=null)sheet.dismiss();
        sheet=menu=null;
    }
    void libraryReady(){
        ui.removeCallbacks(prompt);
        if(active&&state!=null)ui.postDelayed(prompt,1200);
    }
    private boolean live(){return active&&!owner.isFinishing()&&!owner.isDestroyed();}
    private boolean same(String id){return !id.isEmpty()&&id.equals(cloud.binding());}
    private void schedule(long delay){
        ui.removeCallbacks(heartbeat);
        if(live()&&!cloud.binding().isEmpty())ui.postDelayed(heartbeat,delay);
    }
    private void tick(){
        if(!live()||cloud.binding().isEmpty())return;
        if(sheet!=menu||!working.isEmpty())schedule(15000);
        else check();
    }
    private void toast(String text){
        if(live()&&owner.inLibrary())Toast.makeText(owner,text,Toast.LENGTH_LONG).show();
    }
    private void open(TvSheet d){
        sheet=d;
        d.setOnDismissListener(ignored->{
            if(menu==d)menu=null;
            if(sheet==d){sheet=null;libraryReady();}
        });
        d.show();
    }

    private interface Task { JSONObject run() throws Exception; }
    private interface Result { void done(JSONObject data,String error); }
    private void run(String title,Task task,Result result){
        if(!live()||!working.isEmpty())return;
        working=title;
        final int pass=cycle;
        final String device=cloud.binding();
        IO.execute(()->{
            if(pass!=cycle)return;
            JSONObject value=null;
            String message="";
            try{
                if(!device.equals(cloud.binding()))throw new FamilyCloud.Failure("设备配对已变化，请重新进入家庭管理");
                value=task.run();
            }catch(FamilyCloud.Failure e){message=e.getMessage();}
            catch(Exception ignored){message="家庭服务暂时不可用，请稍后再试";}
            final JSONObject data=value;
            final String error=message;
            ui.post(()->{
                if(!live())return;
                if(pass!=cycle){schedule(1500);return;}
                working="";
                schedule(refreshReports?500:PERIOD);
                refreshReports=false;
                if(owner.inLibrary()&&watch.select())owner.refreshWatch(true);
                if(!device.isEmpty()&&!same(device)){
                    state=null;
                    boolean visible=sheet!=null||owner.familyReady();
                    if(sheet!=null)sheet.dismiss();
                    if(visible&&cloud.binding().isEmpty())toast("家庭配对已失效，可在「家庭管理」重新加入");
                    return;
                }
                result.done(data,error);
                libraryReady();
            });
        });
    }

    void show(){
        if(!live()||sheet!=null)return;
        if(!owner.inLibrary()){Toast.makeText(owner,"请先回到片库",Toast.LENGTH_SHORT).show();return;}
        if(!cloud.available()){
            String why=Build.VERSION.SDK_INT<21?"家庭管理需要 Android 5.0 或更高版本。":
                "当前安装包没有配置家庭服务。请向家人索取带有家庭配置的安装包。";
            open(new TvSheet(owner,label()).setMessage(why+"\n\n本机仍可照常使用片库。")
                .action(BUTTON_NEGATIVE,"返回",null));
            return;
        }
        if(!working.isEmpty()&&!CHECKING.equals(working)){toast(working);return;}
        if(cloud.binding().isEmpty()){
            open(new TvSheet(owner,label())
                .setMessage("请在电脑生成 8 位配对码，10 分钟内有效。普通成员码限一台设备，进度仅保存在本机。"
                    +"\n\n用同一亲情码加入的设备共享观看进度。仅同步作品和视频的哈希标识、播放位置与时长，原有本机历史不会上传。"
                    +"\n\n管理员可查看成员名、在线时间和版本。家庭服务不会收到百度账号或登录凭据。"
                    +"\n\n自动故障报告默认关闭。发送单次诊断、刷新片库和安装更新都需要你确认。")
                .action(BUTTON_NEGATIVE,"返回",null)
                .action(BUTTON_POSITIVE,"输入配对码",(d,w)->enterCode()));
            return;
        }
        final String device=cloud.binding();
        menu=new TvSheet(owner,label())
            .action(BUTTON_NEGATIVE,"返回",null)
            .action(BUTTON_NEUTRAL,"报告与关联",(d,w)->reportSettings(device))
            .action(BUTTON_POSITIVE,"检查更新",null);
        menu.getButton(BUTTON_POSITIVE).setOnClickListener(v->{
            if(!same(device)||!working.isEmpty())return;
            JSONObject next=upgrade();
            if(next==null)check();
            else{menu.dismiss();news(device,"",next);}
        });
        open(menu);
        if(working.isEmpty())check();else render("");
    }
    private void enterCode(){
        EditText digits=new EditText(owner);
        digits.setSingleLine(true);
        digits.setInputType(InputType.TYPE_CLASS_NUMBER);
        digits.setFilters(new InputFilter[]{new InputFilter.LengthFilter(8)});
        digits.setSaveEnabled(false);
        digits.setHint("8 位数字配对码");
        digits.setImeOptions(EditorInfo.IME_ACTION_DONE|EditorInfo.IME_FLAG_NO_EXTRACT_UI|EditorInfo.IME_FLAG_NO_FULLSCREEN);
        TvSheet d=new TvSheet(owner,"加入家庭").setMessage("输入普通成员码或亲情码\n").numberField(digits)
            .action(BUTTON_NEGATIVE,"取消",null).action(BUTTON_POSITIVE,"确认加入",null);
        Button join=d.getButton(BUTTON_POSITIVE);
        join.setId(View.generateViewId());digits.setNextFocusDownId(join.getId());
        join.setOnClickListener(v->{
            if(!d.isShowing()||!working.isEmpty()||!cloud.binding().isEmpty())return;
            String code=digits.getText().toString();
            if(!code.matches("[0-9]{8}")){digits.setError("请输入完整的 8 位数字");digits.requestFocus();return;}
            digits.setText("");digits.setEnabled(false);join.setEnabled(false);
            d.getButton(BUTTON_NEGATIVE).setText("返回");
            d.setMessage("正在加入家庭…\n");
            run("正在加入家庭…",()->{cloud.pair(code);return null;},(data,error)->{
                if(!error.isEmpty()){
                    if(!d.isShowing()){toast(error);return;}
                    d.setMessage(error+"\n");digits.setEnabled(true);join.setEnabled(true);
                    digits.requestFocus();return;
                }
                if(d.isShowing())d.dismiss();
                toast("已加入家庭    "+cloud.member()+(cloud.watchScope().isEmpty()?"":"    ·    已开启跨端续播"));
                check();
            });
        });
        digits.setOnEditorActionListener((v,id,event)->{
            if(id!=EditorInfo.IME_ACTION_DONE&&id!=EditorInfo.IME_ACTION_GO&&
                (event==null||event.getKeyCode()!=KeyEvent.KEYCODE_ENTER))return false;
            if(event==null||event.getAction()==KeyEvent.ACTION_UP)join.performClick();
            return true;
        });
        d.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE|
            WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_VISIBLE);
        open(d);
        digits.post(()->{
            InputMethodManager ime=(InputMethodManager)owner.getSystemService(Context.INPUT_METHOD_SERVICE);
            if(ime!=null&&d.isShowing()&&digits.hasFocus())ime.showSoftInput(digits,InputMethodManager.SHOW_IMPLICIT);
        });
    }
    private void reportSettings(String device){
        if(!same(device))return;
        boolean enabled=FamilyFaults.enabled(device);
        String intro=enabled?"本机已开启。关闭后将清空本机待发次数，已发送的报告不受影响。":
            "本机已关闭。开启后，应用打开时会随家庭同步发送故障次数。";
        open(new TvSheet(owner,"自动故障报告")
            .setMessage(intro+"\n\n统计播放请求失败、分片失败、播放器错误、卡顿、应用崩溃、封面或标签加载失败。"
                +"崩溃次数在下次打开时发送。家庭管理员能看到这些次数、系统和应用版本。"
                +"\n\n不含片名、网盘账号、路径、播放链接或异常原文。单次诊断仍需你另行确认。")
            .action(BUTTON_NEGATIVE,"返回",null)
            .action(BUTTON_NEUTRAL,"解除关联",(d,w)->confirmUnlink(device))
            .action(BUTTON_POSITIVE,enabled?"关闭并清除":"开启报告",(d,w)->{
                if(!live()||!same(device)||enabled!=FamilyFaults.enabled(device))return;
                boolean saved=cloud.autoReports(device,!enabled);
                toast(!saved?"未能保存设置，请检查本机存储":enabled?"自动报告已关闭，待发次数已清空":"已开启自动故障报告");
                if(working.isEmpty())schedule(300);else refreshReports=true;
            }));
    }
    private void confirmUnlink(String device){
        open(new TvSheet(owner,"解除本机关联？")
            .setMessage("本机将停止向家庭管理员发送在线状态和版本，也不再接收家庭通知、更新和协助请求。"
                +"\n\n停止共享观看进度，恢复原本机记录。待发故障次数将清空，百度网盘登录会保留。下次加入需要新的配对码。")
            .action(BUTTON_NEGATIVE,"取消",null)
            .action(BUTTON_POSITIVE,"解除关联",(d,w)->{
                if(!same(device))return;
                cycle++;working="";state=null;bound="";
                ui.removeCallbacksAndMessages(null);
                cloud.unlink();
                if(watch.select())owner.refreshWatch(true);
                toast("已解除本机关联");
            }));
    }

    private static final String CHECKING="正在检查家庭通知和版本…";
    private JSONObject poll(String device)throws Exception{
        JSONObject data=cloud.poll();
        if(!same(device)||!cloud.member().equals(data.optString("member")))
            throw new FamilyCloud.Failure("成员信息已变化，请重新检查家庭配对");
        return data;
    }
    private void check(){
        String device=cloud.binding();
        if(device.isEmpty()||!working.isEmpty())return;
        final int pass=cycle;
        run(CHECKING,()->{
            JSONObject response=poll(device);
            JSONObject request=response.optJSONObject("request");
            // A lost acknowledgment may be retried only for the exact prior decision.
            int id=request==null?0:request.optInt("id");
            if(pass==cycle&&id>0&&last("ack:"+device)==id)ack(device,id);
            return response;
        },(data,error)->{
            bound=device;state=data;
            render(error);
        });
        render("");
    }
    private JSONObject upgrade(){
        JSONObject release=state==null?null:state.optJSONObject("release");
        return release!=null&&release.optInt("code",0)>version?release:null;
    }
    private static String versionLabel(JSONObject release){
        return release.optString("name",String.valueOf(release.optInt("code")))+"    ·    "+
            String.format(Locale.CHINA,"%.1f MB",release.optLong("size")/1048576.0);
    }
    private int last(String key){return seen.getInt(key,0);}
    private void mark(String key,int id){if(id>last(key))seen.edit().putInt(key,id).apply();}
    private void render(String error){
        if(menu==null||!menu.isShowing())return;
        boolean pending=!working.isEmpty();
        JSONObject next=upgrade();
        String status=pending?working:!error.isEmpty()?error:next!=null?"新版可用    "+versionLabel(next):"已是最新版本";
        if(!pending&&next!=null)mark("upgrade:"+cloud.household(),next.optInt("code"));
        String text="成员    "+cloud.member()+"\n本机    莹莹卫视 "+installed+"\n"+status;
        JSONObject notice=state==null?null:state.optJSONObject("notice");
        if(!pending&&notice!=null&&!notice.optString("text").trim().isEmpty()){
            text+="\n\n家庭通知\n"+notice.optString("text");
            mark("notice:"+cloud.household(),notice.optInt("id"));
        }
        String reports=FamilyFaults.enabled(cloud.binding())?"已开启":"已关闭";
        if(!pending&&state!=null&&!Boolean.TRUE.equals(state.opt("supportsFaults")))reports+=" · 家庭服务暂不支持";
        menu.setMessage(text+"\n自动故障报告    "+reports+"\n观看进度    "+
            (cloud.watchScope().isEmpty()?"仅本机保存":"同一亲情码的设备共享")+"\n\n家庭管理员可查看成员名、最近在线时间和版本。");
        Button update=menu.getButton(BUTTON_POSITIVE);
        update.setText(!pending&&next!=null?"查看新版":"检查更新");
        update.setEnabled(!pending);
    }

    // Only the foreground library may open a sheet without a tap. A player, loading screen or
    // another dialog keeps pending items unread until the library has regained window focus.
    private void present(){
        if(!live()||sheet!=null||!working.isEmpty()||state==null||!same(bound)||!owner.inLibrary())return;
        JSONObject request=state.optJSONObject("request");
        int id=request==null?0:request.optInt("id");
        String action=request==null?"":request.optString("action");
        boolean help=id>last("request:"+bound)&&("diagnose".equals(action)||"refresh".equals(action));
        JSONObject notice=state.optJSONObject("notice"),release=upgrade();
        String key="notice:"+cloud.household();
        String text=notice!=null&&notice.optInt("id")>last(key)?notice.optString("text").trim():"";
        if(release!=null&&release.optInt("code")<=last("upgrade:"+cloud.household()))release=null;
        if(!help&&text.isEmpty()&&release==null)return;
        if(!owner.familyReady()){ui.postDelayed(prompt,2000);return;}
        if(help){support(bound,id,action);return;}
        news(bound,text,release);
        if(!text.isEmpty())mark(key,notice.optInt("id"));
    }
    private void news(String device,String text,JSONObject next){
        TvSheet d=new TvSheet(owner,text.isEmpty()?"发现新版本":"家庭通知")
            .action(BUTTON_NEGATIVE,next==null?"知道了":"稍后",null);
        if(next!=null){
            text+=(text.isEmpty()?"":"\n\n")+"莹莹卫视    "+installed+"    →    "+versionLabel(next)
                +"\n\n下载后会校验安装包和签名，再交给系统确认安装。请停留在片库。";
            d.action(BUTTON_POSITIVE,"下载更新",(dialog,w)->{
                if(!same(device)||!owner.inLibrary())return;
                toast("正在下载并校验安装包，请停留在片库");
                run("正在下载更新…",()->{cloud.download(owner,next);return null;},
                    (data,error)->{if(!error.isEmpty())toast(error);});
            });
        }
        open(d.setMessage(text));
        if(next!=null)mark("upgrade:"+cloud.household(),next.optInt("code"));
    }

    private void support(String device,int id,String action){
        boolean report="diagnose".equals(action);
        String question=report?"家人请求查看本机诊断":"家人请求刷新片库";
        String detail=report?"仅这一次发送 Android 版本、屏幕分辨率、错误统计和最近的播放事件数据。不含账号、片名、路径或播放链接。":
            "仅这一次重新读取百度网盘中的片库，不会修改网盘文件或清除观看记录。";
        TvSheet d=new TvSheet(owner,question).setMessage("成员    "+cloud.member()+"\n\n"+detail)
            .action(BUTTON_NEGATIVE,"拒绝",(dialog,w)->answer(device,id,action,false))
            .action(BUTTON_POSITIVE,report?"发送一次":"刷新一次",(dialog,w)->answer(device,id,action,true));
        d.setOnCancelListener(dialog->answer(device,id,action,false));
        open(d);
    }
    private void ack(String device,int id)throws Exception{
        if(!same(device))return;
        String key="ack:"+device;
        seen.edit().putInt(key,id).apply();
        cloud.ack(id);
        seen.edit().remove(key).apply();
    }
    private void answer(String device,int id,String action,boolean yes){
        String key="request:"+device;
        if(!live()||!same(device)||!working.isEmpty()||id<=last(key)||!owner.inLibrary())return;
        final int pass=cycle;
        final boolean diagnose="diagnose".equals(action);
        final JSONObject report=yes&&diagnose?owner.familyReport():null;
        // Never repeat a decision or re-upload data after an ambiguous network failure.
        mark(key,id);
        run("正在处理家庭请求…",()->{
            if(yes){
                JSONObject current=poll(device).optJSONObject("request");
                if(pass!=cycle||!same(device)||current==null||current.optInt("id")!=id||
                    !action.equals(current.optString("action")))throw new FamilyCloud.Failure("这条家庭请求已失效");
                if(diagnose)cloud.report(report.put("requestId",id));
            }
            if(pass==cycle)ack(device,id);
            return null;
        },(data,error)->{
            if(!yes)return;
            if(!error.isEmpty()){toast(error);return;}
            if(diagnose)toast("已发送本次诊断");
            else if(owner.familyReady())owner.familyRefresh();
            else toast("片库状态已变化，未执行刷新");
        });
    }
}
