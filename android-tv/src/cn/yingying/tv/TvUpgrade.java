package cn.yingying.tv;

import android.app.*;
import android.content.*;
import android.content.pm.*;
import android.os.*;
import android.widget.Toast;
import java.io.*;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;
import cn.yingying.wire.Lan;

/** Staged updates stay in app-private storage. The owner approves twice, including system installer UI. */
public final class TvUpgrade extends BroadcastReceiver {
    private static final AtomicBoolean pending=new AtomicBoolean();
    static boolean matches(String local,int current,byte[] oldCert,String candidate,int next,byte[] newCert){
        return local!=null&&local.equals(candidate)&&next>current&&oldCert!=null&&oldCert.length>0&&Arrays.equals(oldCert,newCert);
    }
    static void receive(final Activity owner,InputStream in,int count)throws Exception{
        receive(owner,in,count,false);
    }
    static void receiveCloud(final Activity owner,InputStream in,int count)throws Exception{
        receive(owner,in,count,true);
    }
    private static void receive(final Activity owner,InputStream in,int count,final boolean cloud)throws Exception{
        if(!pending.compareAndSet(false,true))throw new LanServer.Notice("请先在电视上处理上一个升级请求");
        final File part=new File(owner.getCacheDir(),"pending-tv-update.apk");
        try{
            try(FileOutputStream out=new FileOutputStream(part)){Lan.transfer(in,out,count);out.getFD().sync();}
            PackageManager pm=owner.getPackageManager();
            PackageInfo a=pm.getPackageInfo(owner.getPackageName(),PackageManager.GET_SIGNATURES);
            final PackageInfo b=pm.getPackageArchiveInfo(part.getAbsolutePath(),PackageManager.GET_SIGNATURES);
            if(b==null||a.signatures==null||b.signatures==null||a.signatures.length!=1||b.signatures.length!=1||
              !matches(a.packageName,a.versionCode,a.signatures[0].toByteArray(),b.packageName,b.versionCode,b.signatures[0].toByteArray()))
                throw new LanServer.Notice("只接受同一签名、版本更高的莹莹卫视电视安装包");
            owner.runOnUiThread(new Runnable(){public void run(){
                if(owner.isFinishing()||owner.isDestroyed()||!owner.hasWindowFocus()||
                        (cloud&&(!(owner instanceof MainActivity)||!((MainActivity)owner).familyReady()))){discard(part);return;}
                final boolean[] installing={false};
                TvSheet d=new TvSheet(owner,"更新莹莹卫视")
                    .setMessage((cloud?"家庭服务提供的新版本":"已配对的手机发来新版本")+"，签名验证通过。\n版本号    "+a.versionCode+"    →    "+b.versionCode+
                        "\n\n安装会中断播放。请确认进度已保存，再到系统安装页确认。")
                    .action(DialogInterface.BUTTON_NEGATIVE,"稍后",null)
                    .action(DialogInterface.BUTTON_POSITIVE,"交给系统安装",new DialogInterface.OnClickListener(){public void onClick(DialogInterface dialog,int which){
                        installing[0]=true;
                        new Thread("yy-package"){public void run(){install(owner.getApplicationContext(),part);}}.start();
                    }});
                d.setOnDismissListener(new DialogInterface.OnDismissListener(){public void onDismiss(DialogInterface dialog){if(!installing[0])discard(part);}});
                d.show();
            }});
        }catch(Exception e){discard(part);throw e;}
    }
    private static void discard(File temp){temp.delete();pending.set(false);}
    private static void install(Context c,File file){
        int id=-1;PackageInstaller installer=null;
        try{
            installer=c.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams p=new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            p.setAppPackageName(c.getPackageName());p.setSize(file.length());
            id=installer.createSession(p);
            try(PackageInstaller.Session s=installer.openSession(id)){
                try(InputStream in=new FileInputStream(file);OutputStream out=s.openWrite("base.apk",0,file.length())){
                    Lan.transfer(in,out,(int)file.length());s.fsync(out);
                }
                Intent reply=new Intent(c,TvUpgrade.class).setAction(c.getPackageName()+".UPDATE");
                PendingIntent status=PendingIntent.getBroadcast(c,id,reply,PendingIntent.FLAG_UPDATE_CURRENT|(Build.VERSION.SDK_INT>=31?0x02000000:0));
                s.commit(status.getIntentSender());
            }
        }catch(Exception e){
            if(id>=0&&installer!=null)try{installer.abandonSession(id);}catch(Exception ignored){}
            say(c,"系统未能启动安装，请用文件管理器覆盖安装");
        }finally{discard(file);}
    }
    static void say(final Context c,final String message){
        new Handler(Looper.getMainLooper()).post(new Runnable(){public void run(){Toast.makeText(c,message,Toast.LENGTH_LONG).show();}});
    }
    @Override public void onReceive(Context c,Intent i){
        if(!(c.getPackageName()+".UPDATE").equals(i.getAction()))return;
        int code=i.getIntExtra(PackageInstaller.EXTRA_STATUS,-1);
        if(code==PackageInstaller.STATUS_PENDING_USER_ACTION){
            Intent action=i.getParcelableExtra(Intent.EXTRA_INTENT);
            try{c.startActivity(action.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));return;}catch(Exception ignored){}
        }
        say(c,code==PackageInstaller.STATUS_SUCCESS?"升级完成":"系统没有完成安装，可使用文件管理器");
    }
}
