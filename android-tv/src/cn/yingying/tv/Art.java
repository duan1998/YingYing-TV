package cn.yingying.tv;

import android.content.Context;
import android.graphics.*;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.widget.ImageView;
import org.json.*;
import java.io.*;
import java.lang.ref.WeakReference;
import java.util.*;
import java.util.concurrent.*;
import java.util.regex.*;

/** Keep catalog metadata intact. Private sidecars override artwork per folder and role. */
final class Art {
    static final class Meta {
        private static final Pattern YEAR=Pattern.compile("[（(]\\s*((?:19|20)\\d\\d)\\s*[）)]");
        final String title,year,genre,rating,summary,poster,backdrop,logo,director,cast,initials;
        Meta(Meta base,String poster,String backdrop,PanTags tags){
            this(base,poster,backdrop,"",tags);
        }
        Meta(Meta base,String poster,String backdrop,String logo,PanTags tags){
            if(tags!=null&&!base.year.isEmpty()&&!base.year.equals(tags.year))tags=null;
            title=base.title;year=tags==null?base.year:tags.year;
            genre=tags==null?base.genre:tags.correctedGenre();rating=base.rating;summary=base.summary;
            director=base.director;cast=base.cast;initials=base.initials;
            this.poster=poster;this.backdrop=backdrop;this.logo=logo;
        }
        Meta(String name,JSONObject obj){
            Matcher m=YEAR.matcher(name);
            String y=m.find()?m.group(1):"";
            String t=name.replaceFirst("(?i)\\.(mp4|mkv|mov|avi|flv|m4v|ts|webm)$","").replaceFirst("\\s*[（(]\\s*(19|20)\\d\\d\\s*[）)]\\s*$","").trim();
            title=field(obj,"title",t.length()>0?t:name);
            year=field(obj,"year",y);
            genre=MediaTags.genre(t,y.isEmpty()?year:y,field(obj,"genre",""));
            rating=field(obj,"rating","");
            summary=field(obj,"summary","");
            director=field(obj,"director","");cast=field(obj,"cast","");initials=field(obj,"initials","");
            poster=image(field(obj,"poster",""));backdrop=image(field(obj,"backdrop",""));
            logo="";
        }
        static String image(String name){return name.matches("(?i)[a-z0-9_.-]+\\.(jpg|png|webp|jpeg)")?name:"";}
        static String field(JSONObject obj,String key,String fallback){
            if(obj==null||obj.isNull(key))return fallback;
            String s=obj.optString(key,"").trim();
            return s.length()>0?s:fallback;
        }
    }
    private static final LinkedHashMap<String,Meta> map=new LinkedHashMap<String,Meta>();
    private static boolean loaded;
    private static final Handler MAIN=new Handler(Looper.getMainLooper());
    private static final ExecutorService IO=Executors.newFixedThreadPool(2);
    private static final ExecutorService MATCH=Executors.newSingleThreadExecutor();
    private static final Set<String> pending=Collections.synchronizedSet(new HashSet<String>());
    private static final Map<String,Meta> extra=new HashMap<String,Meta>();
    private static final WeakHashMap<ImageView,String> current=new WeakHashMap<ImageView,String>();
    private static final LruCache<String,Bitmap> cache=new LruCache<String,Bitmap>(20*1024*1024){
        protected int sizeOf(String key,Bitmap value){return value.getByteCount();}
    };
    static synchronized void init(Context context){
        if(loaded)return;
        try(InputStream tags=context.getAssets().open("art/genres.tsv")){
            MediaTags.load(tags);
        }catch(IOException missing){/* Preserve folder classification on an older asset set. */}
        try(InputStream in=context.getAssets().open("art/index.json")){
            ByteArrayOutputStream raw=new ByteArrayOutputStream();byte[] b=new byte[8192];
            for(int n;(n=in.read(b))!=-1;)raw.write(b,0,n);
            JSONArray list=new JSONArray(raw.toString("UTF-8").replaceFirst("^\uFEFF",""));
            for(int i=0;i<list.length();i++){
                JSONObject j=list.optJSONObject(i);if(j==null)continue;
                String name=j.optString("folder","").trim();
                if(name.length()>0&&!name.contains("/")&&!name.contains("\\"))map.put(name,new Meta(name,j));
            }
        }catch(Exception ignored){}
        loaded=true;
    }
    static Meta get(Context c,Library.Show show){
        return PanArt.apply(show,base(c,show));
    }
    private static synchronized Meta base(Context c,Library.Show show){
        init(c);
        String name=show.path.substring(show.path.lastIndexOf('/')+1);
        Meta meta=map.get(name);
        if(meta==null)meta=map.get(show.title);
        if(meta==null)meta=extra.get(name);
        if(meta==null){
            Meta want=new Meta(show.title,null);
            for(Meta candidate:map.values()){
                if(candidate.title.replace(" ","").equalsIgnoreCase(want.title.replace(" ",""))
                    &&(want.year.length()==0||want.year.equals(candidate.year)))return candidate;
            }
            try{
                String cached=settings(c).getString("m:"+name,null);
                if(cached!=null){
                    Meta m=new Meta(name,new JSONObject(cached));
                    if(artFile(c,m.poster).isFile()&&artFile(c,m.backdrop).isFile()){
                        extra.put(name,m);return m;
                    }
                }
            }catch(Exception ignored){}
            return want;
        }
        return meta;
    }
    static synchronized List<Library.Show> snapshot(Context c){
        init(c);
        List<Library.Show> shows=new ArrayList<Library.Show>();
        for(String name:map.keySet())shows.add(new Library.Show(name,"/莹莹卫视/"+name,false));
        return shows;
    }
    static void trim(){cache.evictAll();}
    private static android.content.SharedPreferences settings(Context c){
        return c.getSharedPreferences("yy_media",Context.MODE_PRIVATE);
    }
    static boolean enabled(Context c){return settings(c).getBoolean("online",false);}
    static void enable(Context c,boolean on){settings(c).edit().putBoolean("online",on).apply();}
    private static File artFile(Context c,String name){return new File(c.getCacheDir(),"yyart_"+name);}
    private static void storeImage(Context c,String filename,byte[] data)throws IOException{
        if(filename.isEmpty()||data==null||data.length>3500000)throw new IOException();
        BitmapFactory.Options o=new BitmapFactory.Options();o.inJustDecodeBounds=true;
        BitmapFactory.decodeByteArray(data,0,data.length,o);
        if(o.outWidth<10||o.outHeight<10||o.outWidth>2400||o.outHeight>2400)throw new IOException();
        File dest=artFile(c,filename);
        android.util.AtomicFile f=new android.util.AtomicFile(dest);
        FileOutputStream out=f.startWrite();
        try{out.write(data);f.finishWrite(out);}catch(IOException e){f.failWrite(out);throw e;}
    }
    static void enrich(final Context c,List<Library.Show> shows,final Runnable update){
        if(!enabled(c))return;
        int count=0;
        for(final Library.Show show:shows){
            final Meta m=get(c,show);
            if(!m.poster.isEmpty()||!m.backdrop.isEmpty()||m.title.length()>48||m.title.length()<1||
               !m.title.matches("[\\p{L}\\p{N} .·：:！!，、,（）()《》-]+")||m.title.matches(".*[A-Za-z0-9]{24,}.*"))continue;
            final String name=show.path.substring(show.path.lastIndexOf('/')+1);
            if(settings(c).getLong("retry:"+name,0)>System.currentTimeMillis()||!pending.add(name))continue;
            MATCH.execute(new Runnable(){public void run(){
                try{
                    if(!enabled(c))return;
                    JSONObject data=OnlineArt.lookup(m.title,m.year);
                    Meta fresh=new Meta(name,data);
                    if(fresh.poster.isEmpty()||fresh.backdrop.isEmpty()||!enabled(c))throw new IOException();
                    storeImage(c,fresh.poster,OnlineArt.download(fresh.poster,false));
                    storeImage(c,fresh.backdrop,OnlineArt.download(fresh.backdrop,true));
                    if(!enabled(c))return;
                    settings(c).edit().putString("m:"+name,data.toString()).remove("retry:"+name).apply();
                    synchronized(Art.class){extra.put(name,fresh);}
                    cache.remove("p:"+show.path);cache.remove("b:"+show.path);
                    MAIN.post(update);
                }catch(Exception e){
                    settings(c).edit().putLong("retry:"+name,System.currentTimeMillis()+3600000L).apply();
                }finally{pending.remove(name);}
            }});
            if(++count==12)break;
        }
    }
    // Scenic gradient with an individually placed sun and mountain silhouettes for uncatalogued titles.
    private static Bitmap painted(String title,boolean wide){
        int w=wide?960:360,h=540;
        Bitmap b=Bitmap.createBitmap(w,h,Bitmap.Config.RGB_565);
        Canvas canvas=new Canvas(b);
        int seed=title.hashCode()&0x7fffffff;
        float hue=(seed%233+147)%360;
        int top=Color.HSVToColor(new float[]{hue,.6f,.3f}),bottom=Color.HSVToColor(new float[]{(hue+32)%360,.53f,.88f});
        Paint p=new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new LinearGradient(0,0,w*.48f,h*.89f,top,bottom,Shader.TileMode.CLAMP));
        canvas.drawRect(0,0,w,h,p);p.setShader(null);
        p.setColor(0xffffe4b5);
        canvas.drawCircle(w*(wide?.72f:.56f),h*.33f,w*(wide?.085f:.20f),p);
        for(int i=0;i<4;i++){
            Path path=new Path();path.moveTo(0,h);
            for(int x=0;x<=w;x+=4){
                double f=x*1.0/w;
                path.lineTo(x,(float)(h*(.46+.116*i+.088*Math.sin(6*f+seed%10+i)+.043*Math.cos(14*f+i)+.01*Math.sin(31*f+seed))));
            }
            path.lineTo(w,h);path.close();p.setColor(0x75102136);canvas.drawPath(path,p);
        }
        return b;
    }
    private static Bitmap decode(Context c,String name){
        if(name.length()==0)return null;
        if(name.startsWith("pan_")){
            try{return PanArt.decode(artFile(c,name));}catch(RuntimeException invalid){return null;}
        }
        try(InputStream in=artFile(c,name).isFile()?new FileInputStream(artFile(c,name)):c.getAssets().open("art/"+name)){
            BitmapFactory.Options opt=new BitmapFactory.Options();opt.inPreferredConfig=Bitmap.Config.RGB_565;
            return BitmapFactory.decodeStream(in,null,opt);
        }catch(Exception e){return null;}
    }
    static void load(final ImageView target,Library.Show show,final boolean wide){
        load(target,show,wide,false);
    }
    static void loadLogo(ImageView target,Library.Show show){
        load(target,show,false,true);
    }
    private static void load(final ImageView target,Library.Show show,final boolean wide,final boolean logo){
        if(show==null){current.remove(target);target.setImageDrawable(null);return;}
        final Context c=target.getContext().getApplicationContext();
        final Meta meta=get(c,show);
        if(logo&&meta.logo.isEmpty()){current.remove(target);target.setImageDrawable(null);return;}
        final String id=logo?"l:"+show.path+"|"+meta.logo:(wide?"b:":"p:")+show.path+"|"+meta.poster+"|"+meta.backdrop;
        current.put(target,id);
        Bitmap old=cache.get(id);
        if(old!=null){target.setImageBitmap(old);return;}
        target.setImageDrawable(null);
        final WeakReference<ImageView> ref=new WeakReference<ImageView>(target);
        IO.execute(new Runnable(){public void run(){
            if(ref.get()==null)return;
            Bitmap b=cache.get(id);
            if(b==null){
                if(logo){
                    b=decode(c,meta.logo);
                    if(b==null)return;
                }else{
                    b=decode(c,wide?meta.backdrop:meta.poster);
                    if(b==null)b=decode(c,wide?meta.poster:meta.backdrop);
                    if(b==null)b=painted(meta.title,wide);
                }
                cache.put(id,b);
            }
            final Bitmap ready=b;
            MAIN.post(new Runnable(){public void run(){
                ImageView v=ref.get();if(v!=null&&id.equals(current.get(v)))v.setImageBitmap(ready);
            }});
        }});
    }
}
