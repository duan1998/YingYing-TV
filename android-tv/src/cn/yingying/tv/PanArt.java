package cn.yingying.tv;

import android.content.Context;
import android.graphics.*;
import android.os.Handler;
import android.os.Looper;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;

/** Artwork is independent of playback and of the optional public metadata provider. */
final class PanArt {
    private static final ExecutorService WORK=Executors.newSingleThreadExecutor();
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final Map<String,String[]> covers=new HashMap<>();
    private static final Map<String,PanTags> labels=new HashMap<>();
    private static final Map<Bitmap,Boolean> decoded=Collections.synchronizedMap(new WeakHashMap<Bitmap,Boolean>());
    static boolean fromDrive(Bitmap b){return decoded.containsKey(b);}
    private static Future<?> job;
    private static volatile int generation;
    private static String status="idle";

    static synchronized String status(){return status;}
    static synchronized Art.Meta apply(Library.Show show,Art.Meta base){
        String[] pair=covers.get(show.path);
        PanTags tags=labels.get(show.path);
        if(pair==null&&tags==null)return base;
        return new Art.Meta(base,pair==null||pair[0].isEmpty()?base.poster:pair[0],
            pair==null||pair[1].isEmpty()?base.backdrop:pair[1],pair==null?"":pair[2],tags);
    }
    static synchronized void clear(Context app){
        ++generation;
        if(job!=null)job.cancel(true);
        job=null;
        covers.clear();
        labels.clear();
        status="idle";
        WORK.execute(()->{
            new PanArtCache(app.getCacheDir()).clear();
            new PanTags.Disk(app.getCacheDir()).clear();
        });
    }
    static synchronized void sync(Context app,List<Library.Show> shows,String access,Runnable update){
        final int epoch=++generation;
        if(job!=null)job.cancel(true);
        status="loading";
        List<Library.Show> copy=new ArrayList<>(shows);
        job=WORK.submit(()->{
            try{read(app,copy,access,update,epoch);}
            catch(InterruptedException ignored){Thread.currentThread().interrupt();}
            catch(RuntimeException unavailable){
                synchronized(PanArt.class){if(epoch==generation)status="unavailable";}
            }
        });
    }
    private static void check(int epoch)throws InterruptedException{
        if(epoch!=generation||Thread.currentThread().isInterrupted())throw new InterruptedException();
    }
    private static synchronized boolean publish(int epoch,String path,String[] pair)throws InterruptedException{
        check(epoch);
        if(pair[0].isEmpty()&&pair[1].isEmpty()&&pair[2].isEmpty())return covers.remove(path)!=null;
        return !Arrays.equals(covers.put(path,pair),pair);
    }
    private static synchronized boolean publishTags(int epoch,String path,PanTags next)throws InterruptedException{
        check(epoch);
        if(next==null)return labels.remove(path)!=null;
        PanTags old=labels.put(path,next);
        return old==null||!old.revision.equals(next.revision);
    }
    private static void read(Context app,List<Library.Show> shows,String access,Runnable update,int epoch)
            throws InterruptedException{
        check(epoch);
        PanArtCache disk=new PanArtCache(app.getCacheDir());
        PanTags.Disk tagDisk=new PanTags.Disk(app.getCacheDir());
        Map<String,PanTags> local=new HashMap<>();
        List<Library.Show> folders=new ArrayList<>(),others=new ArrayList<>();
        Runnable notify=()->{if(epoch==generation)update.run();};
        boolean changed=false;
        for(Library.Show s:shows){
            if(s.movie||!Library.valid(s.path))continue;
            changed|=publish(epoch,s.path,disk.all(s.path));
            PanTags tags=tagDisk.get(s.path);
            local.put(s.path,tags);
            changed|=publishTags(epoch,s.path,tags);
            Art.Meta meta=Art.get(app,s);
            (meta.poster.isEmpty()||meta.backdrop.isEmpty()?folders:others).add(s);
        }
        folders.addAll(others);
        if(changed)MAIN.post(notify);
        int scanned=0,failed=0;
        if(access!=null)for(Library.Show s:folders){
            check(epoch);
            try{
                PanImages.Listing listing=PanImages.listing(access,s.path);
                check(epoch);
                if(disk.update(s.path,listing.images,access)){
                    publish(epoch,s.path,disk.all(s.path));
                    MAIN.removeCallbacks(notify);
                    MAIN.postDelayed(notify,160);
                }
                check(epoch);
                PanTags fresh=tagDisk.update(s.path,local.get(s.path),listing,access);
                if(publishTags(epoch,s.path,fresh)){
                    MAIN.removeCallbacks(notify);
                    MAIN.postDelayed(notify,160);
                }
                check(epoch);
                if(listing.invalidLogo)disk.logoErrors++;
                else if(disk.updateLogo(s.path,listing.logo,access,PanArt::validLogo)){
                    publish(epoch,s.path,disk.all(s.path));
                    MAIN.removeCallbacks(notify);
                    MAIN.postDelayed(notify,160);
                }
                scanned++;
            }catch(IOException unavailable){failed++;}
            if(failed>=3&&scanned==0)break;
        }
        synchronized(PanArt.class){
            check(epoch);
            if(failed>0||disk.errors>0||disk.logoErrors>0||tagDisk.errors>0)FamilyFaults.note("ART_ERROR");
            int posters=0,backs=0,tagged=0,logos=0;
            for(Library.Show s:folders){
                if(labels.containsKey(s.path))tagged++;
                String[] pair=covers.get(s.path);
                if(pair==null)continue;
                if(!pair[0].isEmpty())posters++;
                if(!pair[1].isEmpty())backs++;
                if(!pair[2].isEmpty())logos++;
            }
            status="folders="+folders.size()+" scanned="+scanned+" posters="+posters+" backdrops="+backs+
                " downloaded="+disk.downloaded+" reused="+disk.reused+" listErrors="+failed+" imageErrors="+disk.errors+
                " tagged="+tagged+" tagDownloads="+tagDisk.downloaded+" tagReuse="+tagDisk.reused+" tagErrors="+tagDisk.errors+tagDisk.diagnostics()+
                " logos="+logos+" logoDownloads="+disk.logoDownloads+" logoReuse="+disk.logoReuse+" logoErrors="+disk.logoErrors;
        }
        // Public metadata only when the user opted in, after checking private covers.
        if(access!=null&&Art.enabled(app))MAIN.post(()->{
            if(epoch==generation)Art.enrich(app,shows,update);
        });
    }

    private static BitmapFactory.Options options(BitmapFactory.Options b,boolean wide){
        if(b.outWidth<10||b.outHeight<10||b.outWidth>8192||b.outHeight>8192||
            (long)b.outWidth*b.outHeight>32000000L)return null;
        BitmapFactory.Options o=new BitmapFactory.Options();
        o.inPreferredConfig=Bitmap.Config.RGB_565;
        o.inSampleSize=1;
        int limit=wide?1920:1024;
        while(Math.max(b.outWidth,b.outHeight)>limit*o.inSampleSize)o.inSampleSize*=2;
        return o;
    }
    static boolean valid(byte[] bytes,boolean wide){
        BitmapFactory.Options b=new BitmapFactory.Options();b.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,b);
        BitmapFactory.Options o=options(b,wide);
        if(o==null)return false;
        Bitmap test=BitmapFactory.decodeByteArray(bytes,0,bytes.length,o);
        if(test==null)return false;
        test.recycle();
        return true;
    }
    private static BitmapFactory.Options logoOptions(BitmapFactory.Options bounds){
        if(!"image/png".equalsIgnoreCase(bounds.outMimeType)||(long)bounds.outWidth*bounds.outHeight>8388608L)return null;
        BitmapFactory.Options result=options(bounds,false);
        if(result!=null)result.inPreferredConfig=Bitmap.Config.ARGB_8888;
        return result;
    }
    private static boolean validLogo(byte[] bytes){
        BitmapFactory.Options bounds=new BitmapFactory.Options();
        bounds.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(bytes,0,bytes.length,bounds);
        BitmapFactory.Options opts=logoOptions(bounds);
        if(opts==null)return false;
        Bitmap image=BitmapFactory.decodeByteArray(bytes,0,bytes.length,opts);
        if(image==null)return false;
        try{return image.hasAlpha();}finally{image.recycle();}
    }
    static Bitmap decode(File file){
        BitmapFactory.Options b=new BitmapFactory.Options();b.inJustDecodeBounds=true;
        String path=file.getAbsolutePath();
        BitmapFactory.decodeFile(path,b);
        BitmapFactory.Options o=file.getName().contains("_l_")?logoOptions(b):options(b,file.getName().contains("_b_"));
        Bitmap bmap=o==null?null:BitmapFactory.decodeFile(path,o);
        if(bmap!=null)decoded.put(bmap,true);
        return bmap;
    }
}
