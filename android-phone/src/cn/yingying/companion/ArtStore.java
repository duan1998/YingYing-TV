package cn.yingying.companion;

import android.content.Context;
import android.graphics.*;
import android.util.LruCache;
import android.widget.ImageView;
import org.json.*;
import java.util.*;
import java.io.*;
import java.lang.ref.WeakReference;
import java.util.concurrent.*;

final class ArtStore {
    private final Context c;
    private final RemoteClient client;
    private final Map<String,JSONObject> art=new HashMap<>();
    private final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(16*1024*1024){
        protected int sizeOf(String key,Bitmap b){return b.getByteCount();}
    };
    private final ExecutorService queue=Executors.newSingleThreadExecutor();
    private volatile int generation;
    private final Set<String> failed=Collections.synchronizedSet(new HashSet<String>());
    ArtStore(Context context,RemoteClient remote){
        c=context.getApplicationContext();client=remote;
        try(InputStream in=c.getAssets().open("art/index.json")){
            ByteArrayOutputStream bytes=new ByteArrayOutputStream();byte[] b=new byte[4096];
            for(int n;(n=in.read(b))!=-1;)bytes.write(b,0,n);
            JSONArray list=new JSONArray(bytes.toString("UTF-8"));
            for(int i=0;i<list.length();i++){
                JSONObject o=list.getJSONObject(i);
                art.put(o.optString("folder"),o);
                art.put(o.optString("title")+"|"+o.optString("year"),o);
            }
        }catch(Exception ignored){}
    }
    void clear(){generation++;cache.evictAll();failed.clear();}
    void stop(){clear();queue.shutdownNow();}
    void retry(){failed.clear();}
    void bind(ImageView v,final Catalog.Show s,final boolean wide){
        JSONObject data=art.get(s.folder);
        if(data==null&&!s.year.isEmpty())data=art.get(s.title+"|"+s.year);
        final String filename=data==null?"":data.optString(wide?"backdrop":"poster");
        final String key=filename.isEmpty()?"remote:"+s.id:"asset:"+filename;
        v.setTag(key);v.setScaleType(ImageView.ScaleType.CENTER_CROP);
        Bitmap hit=cache.get(key);
        if(hit!=null){v.setImageBitmap(hit);return;}
        if(failed.contains(key)||queue.isShutdown())return;
        final WeakReference<ImageView> ref=new WeakReference<>(v);
        final int session=generation;
        queue.execute(new Runnable(){public void run(){
            if(ref.get()==null||generation!=session||failed.contains(key))return;
            Bitmap b=cache.get(key);
            try{
                if(b==null&&!filename.isEmpty()){
                    BitmapFactory.Options opt=new BitmapFactory.Options();
                    opt.inPreferredConfig=Bitmap.Config.RGB_565;
                    opt.inSampleSize=wide?1:2;
                    try(InputStream input=c.getAssets().open("art/"+filename)){b=BitmapFactory.decodeStream(input,null,opt);}
                }
                if(b==null)b=client.poster(s.id);
            }catch(Exception ignored){}
            if(generation!=session)return;
            if(b==null){failed.add(key);return;}
            cache.put(key,b);
            final Bitmap ready=b;
            ImageView target=ref.get();
            if(target!=null)target.post(new Runnable(){public void run(){
                ImageView image=ref.get();if(image!=null&&session==generation&&key.equals(image.getTag()))image.setImageBitmap(ready);
            }});
        }});
    }
}
