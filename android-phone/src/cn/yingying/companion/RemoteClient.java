package cn.yingying.companion;
import android.content.*;
import android.graphics.*;
import android.net.Uri;
import android.os.Build;
import cn.yingying.wire.Lan;
import java.io.*;
import javax.net.ssl.SSLException;
import org.json.JSONObject;

/** All I/O is called from the companion's worker threads. The mobile app never needs a Baidu grant. */
public final class RemoteClient {
    private final Context app;
    private final SharedPreferences store;
    public RemoteClient(Context c){app=c.getApplicationContext();store=app.getSharedPreferences("yy_pair",Context.MODE_PRIVATE);}
    public String address(){return store.getString("host","");}
    public boolean paired(){return !address().isEmpty()&&!store.getString("token","").isEmpty();}
    public synchronized void forget(){store.edit().clear().apply();}
    public String discover()throws Exception{
        try{return Lan.discover();}catch(Exception e){throw new Exception("未发现电视，请打开电视端「手机遥控」并手动输入屏幕上的局域网 IP");}
    }
    private static String host(String value)throws Exception{
        try{return Lan.address(value)+":"+Lan.PORT;}catch(Exception e){throw new Exception("请填写电视上显示的局域网 IPv4 地址");}
    }
    public synchronized void useAddress(String value)throws Exception{store.edit().putString("host",host(value)).apply();}
    private static class Notice extends Exception {Notice(String s){super(s);}}
    private static JSONObject response(Lan.Channel channel)throws Exception{
        JSONObject json=new JSONObject(Lan.read(channel.in,4194304));
        if(!json.optBoolean("ok",false)){
            String m=json.optString("error","电视没有完成操作");
            throw new Notice(m.length()>100?"电视没有完成操作":m);
        }
        return json;
    }
    private static Exception friendly(Exception e){
        if(e instanceof Notice)return e;
        if(e instanceof Lan.IdentityError)return new Exception(e.getMessage());
        if(e instanceof SSLException&&e.getMessage()!=null&&e.getMessage().startsWith("电视"))return new Exception(e.getMessage());
        if(e instanceof SSLException||e instanceof java.security.cert.CertificateException)
            return new Exception("电视加密连接失败，请检查电视端的连接自检结果");
        if(e instanceof java.net.ConnectException)return new Exception("电视遥控服务未开启，请在电视端打开「手机遥控」并保持窗口打开");
        if(e instanceof EOFException)return new Exception("电视已断开连接，请确认莹莹卫视仍在前台");
        if(e instanceof java.net.SocketTimeoutException)return new Exception("电视没有及时响应，请稍后重试");
        return new Exception("未连上电视，请检查同一局域网和电视端莹莹卫视");
    }
    public void pair(String value,String code)throws Exception{
        String server=host(value);
        if(code==null||!code.trim().matches("[0-9]{8}"))throw new Exception("请输入电视上的 8 位数字");
        try(Lan.Channel c=new Lan.Channel(server,"",code.trim(),38000)){
            Lan.write(c.out,new JSONObject().put("op","pair").put("model",Build.MODEL));
            String token=response(c).getString("token");
            if(!token.matches("[a-f0-9]{64}"))throw new IOException();
            synchronized(this){
                if(!store.edit().putString("host",server).putString("pin",c.pin).putString("token",token).commit())
                    throw new Notice("手机无法保存配对，请检查存储空间");
            }
        }catch(Exception e){throw friendly(e);}
    }
    private JSONObject request(String op,String id,int n,byte[] upload)throws Exception{
        final String ip,token,pin;
        synchronized(this){
            if(!paired())throw new Notice("请先在电视端确认配对");
            ip=address();token=store.getString("token","");pin=store.getString("pin","");
        }
        if(!pin.matches("[a-f0-9]{64}"))throw new Notice("配对记录不完整，请重新配对");
        int timeout=op.equals("episodes")||op.equals("diag")||upload!=null?42000:7500;
        try(Lan.Channel c=new Lan.Channel(ip,pin,"",timeout)){
            Lan.write(c.out,new JSONObject().put("op",op).put("id",id==null?"":id).put("n",n).put("token",token));
            if(upload!=null){
                response(c);
                Lan.transfer(new ByteArrayInputStream(upload),c.out,upload.length);
            }
            return response(c);
        }catch(Exception error){throw friendly(error);}
    }
    public JSONObject call(String op,String id,int n)throws Exception{return request(op,id,n,null);}
    public Bitmap poster(String id)throws Exception{
        String s=call("poster",id,0).getString("jpeg");
        byte[] data=android.util.Base64.decode(s,android.util.Base64.NO_WRAP);
        BitmapFactory.Options opt=new BitmapFactory.Options();opt.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(data,0,data.length,opt);
        if(opt.outWidth<=0||opt.outHeight<=0||opt.outWidth>2400||opt.outHeight>2400)throw new Notice("封面不可用");
        opt.inJustDecodeBounds=false;opt.inSampleSize=1;opt.inPreferredConfig=Bitmap.Config.RGB_565;
        while(opt.outWidth/opt.inSampleSize>720)opt.inSampleSize*=2;
        return BitmapFactory.decodeByteArray(data,0,data.length,opt);
    }
    public void sendUpdate(Uri file)throws Exception{
        if(file==null||!"content".equals(file.getScheme()))throw new Notice("请使用系统文件选择器选择安装包");
        byte[] data;
        try(InputStream input=app.getContentResolver().openInputStream(file);ByteArrayOutputStream out=new ByteArrayOutputStream()){
            byte[] block=new byte[32768];int n;
            while((n=input.read(block))!=-1){
                if(out.size()+n>Lan.MAX_UPDATE)throw new Notice("文件过大，请选择 32 MB 以内的电视升级包");
                out.write(block,0,n);
            }
            data=out.toByteArray();
        }catch(Exception e){throw new Notice("请重新选择不超过 32 MB 的莹莹卫视 APK");}
        try{
            if(data.length<4096||data[0]!=80||data[1]!=75)throw new Notice("请选择电视端 APK 或 .apk.1 文件");
            request("update","",data.length,data);
        }finally{java.util.Arrays.fill(data,(byte)0);}
    }
}
