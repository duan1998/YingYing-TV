package cn.yingying.tv;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URL;
import java.net.URLEncoder;
import java.text.Normalizer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;
import org.json.JSONArray;
import org.json.JSONObject;

/** Public-title lookup, called only when the user opts into online artwork.
 * No account API, referrer, device identifiers, media links or local storage. */
final class OnlineArt {
    private OnlineArt(){}
    private static final String SITE="https://www.themoviedb.org";
    private static final String CDN="https://image.tmdb.org/t/p/";
    private static final String JPG="[A-Za-z0-9_-]{5,72}\\.jpg";
    private static final Pattern LINK=Pattern.compile("href=\"/((?:tv|movie)/[0-9]{1,10}(?:-[a-zA-Z0-9_-]{1,240})?)(?:\\?language=zh-CN)?\"");
    private static final Pattern NAME=Pattern.compile("<h2\\b[^>]*><span>([^<]{1,180})</span>");
    private static final Pattern DATE=Pattern.compile("class=\"release_date[^\"]*\">\\s*([0-9]{4})");
    private static final Pattern YEAR=Pattern.compile("<title>[^<]{0,360}?\\([^()]{0,80}?([0-9]{4})\\) ");
    private static final Pattern POSTER=Pattern.compile("^https://image\\.tmdb\\.org/t/p/w500/("+JPG+")$");
    private static final Pattern WIDE=Pattern.compile("background-image: url\\('https://media\\.themoviedb\\.org/t/p/w1920_and_h800_multi_faces/("+JPG+")'\\)");
    private static final String LD="<script type=\"application/ld+json\">";
    private static String find(Pattern pattern,String value){
        Matcher m=pattern.matcher(value);
        return m.find()?m.group(1):"";
    }
    private static String clean(String value){
        return value.replace("&amp;","&").replace("&#39;","'").replace("&quot;","\"").replace("&#x27;","'");
    }
    private static String norm(String value){
        return Normalizer.normalize(clean(value),Normalizer.Form.NFKC).toLowerCase(Locale.ROOT)
            .replaceAll("[\\s:·_-]","");
    }
    private static void check(boolean ok)throws IOException{if(!ok)throw new IOException("No verified catalog match");}
    private static void validate(String title,String year)throws IOException{
        check(title!=null&&title.length()<=90&&!norm(title).isEmpty()&&year!=null&&year.matches("(?:[0-9]{4})?"));
        String t=Normalizer.normalize(title,Normalizer.Form.NFKC).toLowerCase(Locale.ROOT);
        check(!Pattern.compile("[/\\\\\\p{Cntrl}?=#@%]|https?:|access[_-]?token|refresh[_-]?token|secret[_-]?key|[a-z0-9_]{25,}").matcher(t).find());
    }
    private static void active()throws InterruptedException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
    }
    // Some search results link only to a numeric ID. Its canonical URL may
    // append a readable slug. Never accept a different path, host, ID or query.
    static String canonical(String source,String target)throws IOException{
        final String path="((?:movie|tv)/[0-9]{1,10})(?:-[a-zA-Z0-9_-]{1,240})?\\?language=zh-CN";
        final Pattern allowed=Pattern.compile("^https://www\\.themoviedb\\.org/"+path+"\\z");
        check(target!=null);
        if(target.startsWith("/")&&!target.startsWith("//"))target=SITE+target;
        Matcher old=allowed.matcher(source),next=allowed.matcher(target);
        check(old.matches()&&next.matches()&&old.group(1).equals(next.group(1))&&!source.equals(target));
        return target;
    }
    private static byte[] get(String address,int limit,boolean image)throws Exception{
        return get(address,limit,image,false);
    }
    private static byte[] get(String address,int limit,boolean image,boolean redirected)throws Exception{
        active();
        URL url=new URL(address);
        check("https".equals(url.getProtocol())&&url.getPort()==-1&&url.getUserInfo()==null&&url.getRef()==null
            &&(image?"image.tmdb.org":"www.themoviedb.org").equals(url.getHost()));
        HttpsURLConnection c=(HttpsURLConnection)url.openConnection();
        long start=System.nanoTime();
        try{
            c.setConnectTimeout(6500);c.setReadTimeout(6500);
            c.setUseCaches(false);c.setInstanceFollowRedirects(false);
            c.setRequestProperty("User-Agent","YYTV/1.0");
            c.setRequestProperty("Accept",image?"image/jpeg":"text/html");
            c.setRequestProperty("Accept-Encoding","identity");
            int status=c.getResponseCode();
            if(!image&&!redirected&&(status==301||status==308)){
                String target=canonical(address,c.getHeaderField("Location"));
                c.disconnect();
                return get(target,limit,false,true);
            }
            check(status==200&&c.getContentLength()<=limit);
            String type=c.getContentType();
            check(type!=null&&type.toLowerCase(Locale.ROOT).startsWith(image?"image/jpeg":"text/html"));
            InputStream in=c.getInputStream();
            try{
                ByteArrayOutputStream out=new ByteArrayOutputStream(16384);
                byte[] temp=new byte[16384];
                int n;
                while((n=in.read(temp))!=-1){
                    active();check(out.size()+n<=limit&&System.nanoTime()-start<15000000000L);
                    out.write(temp,0,n);
                }
                return out.toByteArray();
            }finally{in.close();}
        }finally{c.disconnect();}
    }
    private static String html(String url)throws Exception{return new String(get(url,1600000,false),"UTF-8");}

    static String select(String html,String title,String year)throws IOException{
        validate(title,year);
        Set<String> hits=new HashSet<String>();
        String expected=norm(title),marker="class=\"comp:media-card ";
        for(int pos=html.indexOf(marker);pos>=0;){
            int next=html.indexOf(marker,pos+marker.length());
            String card=html.substring(pos,Math.min(pos+8192,next<0?html.length():next));
            pos=next;
            String link=find(LINK,card);
            if(link.isEmpty()||!expected.equals(norm(find(NAME,card))))continue;
            if(!year.isEmpty()&&!year.equals(find(DATE,card)))continue;
            hits.add(link);
        }
        check(hits.size()==1);
        return hits.iterator().next();
    }

    static JSONObject parse(String page,String title,String year)throws Exception{
        validate(title,year);
        String actual=find(YEAR,page);
        check(!actual.isEmpty()&&(year.isEmpty()||year.equals(actual)));
        JSONObject facts=null;
        for(int pos=page.indexOf(LD);pos>=0;){
            int end=page.indexOf("</script>",pos+LD.length());
            check(end>pos&&end-pos<300000);
            JSONObject j=new JSONObject(page.substring(pos+LD.length(),end));
            String kind=j.optString("@type","");
            if(("TVSeries".equals(kind)||"Movie".equals(kind))&&norm(title).equals(norm(j.optString("name","")))){
                facts=j;break;
            }
            pos=page.indexOf(LD,end+9);
        }
        check(facts!=null);
        String poster=find(POSTER,facts.optString("image","")),wide=find(WIDE,page);
        check(!poster.isEmpty()&&!wide.isEmpty());
        String score="";
        JSONObject rating=facts.optJSONObject("aggregateRating");
        if(rating!=null&&rating.optInt("bestRating",0)==10&&rating.optInt("ratingCount",0)>0){
            double value=rating.optDouble("ratingValue",0);
            if(value>0&&value<=10)score=String.format(Locale.ROOT,"%.1f",value);
        }
        String genre="Movie".equals(facts.optString("@type",""))?"电影":"剧集";
        String extra="";
        JSONArray genres=facts.optJSONArray("genre");
        if(genres!=null)for(int i=0;i<genres.length();i++){
            String tag=genres.optString(i,"");
            if("动画".equals(tag)||"Animation".equals(tag)){genre="动漫";continue;}
            if("Sci-Fi & Fantasy".equals(tag))tag="奇幻";
            if(extra.isEmpty()&&tag.length()>0&&tag.length()<=10)extra=tag;
        }
        if(!extra.isEmpty())genre+=" · "+extra;
        String summary=clean(facts.optString("description","")).replaceAll("\\s+"," ").trim();
        if(summary.length()>56)summary=summary.substring(0,55)+"…";
        return new JSONObject().put("title",facts.getString("name")).put("year",actual).put("genre",genre)
           .put("rating",score).put("summary",summary).put("poster",poster).put("backdrop",wide)
           .put("cast",credits(facts,"actor",4)).put("director",credits(facts,"director",2));
    }
    private static String credits(JSONObject obj,String key,int max){
        JSONArray people=obj.optJSONArray(key);
        if(people==null){
            JSONObject p=obj.optJSONObject(key);
            if(p==null)return "";
            people=new JSONArray().put(p);
        }
        String names="";
        for(int i=0;i<Math.min(max,people.length());i++){
            JSONObject p=people.optJSONObject(i);
            if(p==null)continue;
            String name=p.optString("name","").trim();
            if(!name.matches("[\\p{L} .·’'-]{1,28}"))continue;
            names+=(names.isEmpty()?"":"、")+name;
        }
        return names;
    }
    static JSONObject lookup(String title,String year)throws Exception{
        if(year==null)year="";
        validate(title,year);
        String link=select(html(SITE+"/search?language=zh-CN&query="+URLEncoder.encode(title,"UTF-8")),title,year);
        return parse(html(SITE+"/"+link+"?language=zh-CN"),title,year);
    }
    static byte[] download(String filename,boolean wide)throws Exception{
        check(filename!=null&&filename.matches(JPG));
        byte[] bytes=get(CDN+(wide?"w1280/":"w342/")+filename,wide?2500000:800000,true);
        int n=bytes.length;
        check(n>2000&&bytes[0]==(byte)0xff&&bytes[1]==(byte)0xd8&&bytes[n-2]==(byte)0xff&&bytes[n-1]==(byte)0xd9);
        return bytes;
    }
}
