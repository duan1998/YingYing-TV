package cn.yingying.tv;

import java.util.*;
import java.util.regex.*;

/** Read-only catalogue. Titles are for display only. Never rebuild a playback path from a title. */
final class Library {
    static final String ROOT="/莹莹卫视";
    static final int LIMIT=200;

    static final class Show {
        final String title,path;
        // movie marks a single file. A film in a directory still needs enumeration.
        final boolean movie;
        Show(String title,String path,boolean movie){this.title=title;this.path=path;this.movie=movie;}
        boolean inMovieFolder(){return MOVIE_FOLDER.matcher(path).find();}
        boolean inAnimeFolder(){return ANIME_FOLDER.matcher(path).find();}
    }
    static final class Episode {
        final String title,path;
        final List<String> versions;
        Episode(String title,String path){this(title,Collections.singletonList(path),0);}
        private Episode(String title,List<String> versions,int n){
            this.title=title;this.versions=versions;this.path=versions.get(n);
        }
        boolean hasPath(String candidate){return versions.contains(candidate);}
        Episode withVersion(int n){return new Episode(title,versions,n);}
    }

    // LIST enumerates direct children. VIDEOS and TREE include only files.
    static final int LIST=0, VIDEOS=1, TREE=2;
    static final class Page {
        final ArrayList<String> paths=new ArrayList<String>();
        final Set<String> folders=new HashSet<String>();
        int count,more=-1;
        long cursor;
        void add(String path,boolean directory,boolean video){
            count++;
            if(!valid(path)||!(directory||video||isVideo(path)))return;
            paths.add(path);
            if(directory)folders.add(path);
        }
    }
    /** Only unsupported or permission-limited enumeration methods can fall back.
     * Authentication, network, quota and server errors propagate unchanged. */
    static final class UnsupportedListing extends Exception {}
    interface Source {
        Page get(String parent,int kind,int page,long cursor)throws Exception;
    }
    private static Source source(final String token){
        return new Source(){
            public Page get(String parent,int kind,int page,long cursor)throws Exception {
                return Baidu.listPage(token,parent,kind,page,cursor);
            }
        };
    }
    static List<Show> shows(String token)throws Exception{return shows(source(token));}
    static List<Episode> episodes(String token,Show show)throws Exception{return episodes(source(token),show);}

    private static final Pattern CATEGORY=Pattern.compile(
        "(?:电影|影片|电影库|电视剧|电视剧集|剧集|连续剧|影视剧|影视|电视|动漫|动画|番剧|动画片|综艺|纪录片|短剧|美剧|日剧|韩剧|港剧|台剧|国产剧|国产|欧美剧|日韩剧|英剧|国漫|MOVIES?|TV(?: SHOWS?)?|SERIES|ANIME)",
        Pattern.CASE_INSENSITIVE);
    private static final Pattern MOVIE_FOLDER=Pattern.compile("(?i)/\\s*(?:电影|影片|电影库|MOVIES?)\\s*/");
    private static final Pattern ANIME_FOLDER=Pattern.compile("(?i)/\\s*(?:动漫|动画|动画片|番剧|国漫|ANIME)\\s*/");
    private static final Pattern VIDEO=Pattern.compile(
        "\\.(?:mp4|m4v|mkv|avi|wmv|ts|mts|m2ts|webm|mov|flv|f4v|rmvb?|rm|mpg|mpeg|vob|3gp|asf|divx|ogv|mxf|mod)$",Pattern.CASE_INSENSITIVE);
    private static final Pattern BAD_PATH=Pattern.compile("(?:/\\.{1,2}(?:/|$)|//|[\\x00-\\x1f\\x7f\\\\])");
    static boolean valid(String path){
        return path!=null && path.length()<=4096 && path.startsWith(ROOT+"/") && !path.endsWith("/") &&
               !BAD_PATH.matcher(path).find();
    }
    private static boolean isVideo(String path){return VIDEO.matcher(path).find();}
    private static String base(String path){return path.substring(path.lastIndexOf('/')+1);}
    private static String strip(String name){int i=name.lastIndexOf('.');return i>0?name.substring(0,i):name;}
    private static boolean category(String folder){return CATEGORY.matcher(base(folder).trim()).matches();}
    private static void alive()throws InterruptedException{
        if(Thread.currentThread().isInterrupted())throw new InterruptedException();
    }
    private static Map<String,Boolean> list(Source api,String dir,int kind)throws Exception{
        if(!ROOT.equals(dir)&&!valid(dir))throw new MainActivity.Problem("目录不在莹莹卫视片库内。");
        Map<String,Boolean> files=new LinkedHashMap<String,Boolean>();
        long cursor=0;
        String prefix=dir+"/";
        for(int page=1;page<=200;page++){
            alive();
            Page data=api.get(dir,kind,page,cursor);
            alive();
            int size=files.size();
            for(String path:data.paths){
                if(!valid(path)||!path.startsWith(prefix))continue;
                if(kind!=TREE&&path.indexOf('/',prefix.length())>=0)continue;
                boolean folder=data.folders.contains(path);
                if(kind==LIST||!folder)files.put(path,folder);
            }
            if(data.more==0 || (data.more<0 && data.count<LIMIT))return files;
            // A full page of non-video files is legal in a regular directory.
            if(data.count==0 || (page>1 && files.size()==size && kind!=LIST))
                throw new MainActivity.Problem("网盘没有返回新的分页结果，请稍后刷新。");
            cursor=data.cursor;
        }
        throw new MainActivity.Problem("目录内容过多，请按剧名或季整理后重试。");
    }

    static List<Show> shows(Source api)throws Exception{
        final LinkedHashMap<String,Show> shows=new LinkedHashMap<String,Show>();
        try{
            collectShows(api,ROOT,0,shows);
        }catch(UnsupportedListing restricted){
            // An authorized video-only list may be available even without a general file list.
            try{
                for(String path:list(api,ROOT,TREE).keySet()){
                    String[] parts=path.substring(ROOT.length()+1).split("/");
                    int i=0;String parent=ROOT;
                    while(i<parts.length-1 && i<2 && category(parts[i]))parent+="/"+parts[i++];
                    String location=parent+"/"+parts[i];
                    boolean movie=i==parts.length-1;
                    shows.put(location,new Show(movie?strip(parts[i]):parts[i],location,movie));
                }
            }catch(UnsupportedListing denied){
                throw new MainActivity.Problem("百度未开放片库目录列表，请检查「莹莹卫视」的网盘访问范围。");
            }
        }
        return new ArrayList<Show>(shows.values());
    }
    private static void collectShows(Source api,String dir,int depth,Map<String,Show> out)throws Exception{
        for(Map.Entry<String,Boolean> item:list(api,dir,LIST).entrySet()){
            String path=item.getKey();
            if(item.getValue()){
                if(depth<2&&category(path))collectShows(api,path,depth+1,out);
                else out.put(path,new Show(base(path),path,false));
            }else out.put(path,new Show(strip(base(path)),path,true));
        }
    }

    static List<Episode> episodes(Source api,Show show)throws Exception{
        if(show==null||!valid(show.path))throw new MainActivity.Problem("所选影片不在莹莹卫视片库内。");
        if(show.movie)return Collections.singletonList(new Episode(show.title,show.path));
        Set<String> videos=new LinkedHashSet<String>();
        // One recursive video request includes the top level as well. A trailer
        // next to season folders must not suppress the season folders.
        boolean noTree=false;
        try{
            videos.addAll(list(api,show.path,TREE).keySet());
        }catch(UnsupportedListing ignored){noTree=true;}
        if(!noTree&&videos.isEmpty()){
            try{
                videos.addAll(list(api,show.path,VIDEOS).keySet());
            }catch(UnsupportedListing ignored){}
        }
        if(videos.isEmpty()){
            try{
                ArrayDeque<String> pending=new ArrayDeque<String>();
                pending.add(show.path);
                for(int n=0;!pending.isEmpty();n++){
                    if(n>=120)throw new MainActivity.Problem("子目录过多，请选择单独剧集文件夹。");
                    String dir=pending.remove();
                    for(Map.Entry<String,Boolean> entry:list(api,dir,LIST).entrySet()){
                        if(entry.getValue())pending.add(entry.getKey());else videos.add(entry.getKey());
                    }
                }
            }catch(UnsupportedListing denied){
                if(!noTree)throw new MainActivity.Problem("无法列出当前剧集，请检查目录授权或稍后刷新。");
                // Do not mix a partially enumerated tree with a fallback result.
                videos.clear();
            }
            if(noTree&&videos.isEmpty()){
                try{videos.addAll(list(api,show.path,VIDEOS).keySet());}
                catch(UnsupportedListing unavailable){
                    throw new MainActivity.Problem("无法列出当前剧集，请检查目录授权或稍后刷新。");
                }
            }
        }
        ArrayList<Ordered> ordered=new ArrayList<Ordered>();
        ArrayList<Ordered> extras=new ArrayList<Ordered>();
        for(String path:videos){
            alive();
            Ordered item=new Ordered(path,show.path);
            (item.extra?extras:ordered).add(item);
        }
        // A folder dedicated to extras is playable in its own right.
        if(ordered.isEmpty())ordered=extras;
        Collections.sort(ordered);
        ArrayList<Episode> result=new ArrayList<Episode>();
        for(int i=0;i<ordered.size();){
            Ordered first=ordered.get(i++);
            if(i==ordered.size()||!first.sameEpisode(ordered.get(i))){
                result.add(new Episode(first.label,first.path));
                continue;
            }
            ArrayList<String> versions=new ArrayList<String>();
            versions.add(first.path);
            while(i<ordered.size()&&first.sameEpisode(ordered.get(i)))versions.add(ordered.get(i++).path);
            result.add(new Episode(first.label,Collections.unmodifiableList(versions),0));
        }
        return result;
    }

    private static final Pattern SE=Pattern.compile("(?i)s([0-9]{1,3})[ ._-]*(?:ep?|x)([0-9]{1,5})(?![0-9])");
    private static final String CN_NUM="[零〇一二两三四五六七八九十百千]{1,9}";
    private static final Pattern SEASON=Pattern.compile("(?i)(?:^|[ /._-])(?:s|season)[ ._-]*([0-9]{1,3})(?![0-9])|第\\s*([0-9]{1,3}|"+CN_NUM+")\\s*季");
    private static final Pattern EP=Pattern.compile("(?i)(?:第\\s*([0-9]{1,5}|"+CN_NUM+")\\s*[集话話回期]|(?:^|[ ._\\-\\[])ep?[ ._-]*([0-9]{1,5})(?![0-9]))");
    private static final Pattern SIMPLE=Pattern.compile("^(?:\\[)?([0-9]{1,3})(?:$|[ ._\\-\\]])");
    private static final Pattern TAIL=Pattern.compile("(?:^|[^a-zA-Z0-9])([0-9]{1,3})$");
    private static final Pattern EXTRA=Pattern.compile("(?i)预告|預告|花絮|制作特辑|幕[后後]特[辑輯]|先导片|宣传片|片头曲|片尾曲|(?:^|[^a-z0-9])(?:trailers?|teasers?|extras?|behind[ ._-]the[ ._-]scenes)(?![a-z0-9])");
    private static final Pattern PART=Pattern.compile("(?i)[（(【\\[]([上中下])[）)】\\]]|([上中下])(?:半集|半部|篇)?(?:$|[ ._-])|(?:^|[ ._-])(?:cd|part|pt)[ ._-]*([1-9][0-9]?)(?![0-9])");
    private static final Pattern QUALITY=Pattern.compile("(?i)(?<![0-9])(4320|2160|1440|1080|720|576|540|480|360)[pi](?![0-9])|(?<![0-9])([842])k(?![a-z0-9])");
    private static int resolution(String rel){
        Matcher pixels=QUALITY.matcher(rel);
        int height=0;
        while(pixels.find()){
            if(pixels.group(1)!=null)height=Integer.parseInt(pixels.group(1));
            else{int k=Integer.parseInt(pixels.group(2));height=k==2?1440:k*540;}
        }
        return height;
    }
    private static int number(String text){
        if(digit(text.charAt(0)))return Integer.parseInt(text);
        int sum=0,part=0;
        for(char ch:text.replace('两','二').replace('〇','零').toCharArray()){
            int d="零一二三四五六七八九".indexOf(ch);
            if(d>=0)part=part*10+d;
            else{
                int scale=ch=='十'?10:ch=='百'?100:1000;
                sum+=Math.max(1,part)*scale;
                part=0;
            }
            if(sum+part>99999)return -1;
        }
        return sum+part;
    }
    private static int matched(Matcher match){
        for(int i=1;i<=match.groupCount();i++)if(match.group(i)!=null)return number(match.group(i));
        return -1;
    }
    private static final class Ordered implements Comparable<Ordered>{
        final String path,label,series;
        final int season,index,quality,part;
        final boolean extra;
        Ordered(String path,String folder){
            this.path=path;
            String name=strip(base(path));
            String rel=path.substring(folder.length()+1);
            extra=EXTRA.matcher(rel).find();
            quality=resolution(rel);
            int s=-1,e=-1;
            String stem="";
            Matcher pair=SE.matcher(name);
            if(pair.find()){s=Integer.parseInt(pair.group(1));e=Integer.parseInt(pair.group(2));}
            else{
                Matcher seasonMatch=SEASON.matcher(rel);
                if(seasonMatch.find())s=matched(seasonMatch);
                for(Pattern p:new Pattern[]{EP,SIMPLE,TAIL}){
                    Matcher num=p.matcher(name);
                    if(!num.find())continue;
                    if(p==TAIL){
                        // A bare trailing numeral can be a sequel or codec rather
                        // than an episode. Never collapse unrelated titles on it.
                        if(name.matches("(?i).*[hx][ ._-]26[45]$"))continue;
                        stem=name.substring(0,num.start(1)).replaceFirst("[ ._-]+$","").trim().toLowerCase(Locale.ROOT);
                    }
                    e=matched(num);break;
                }
            }
            series=stem;
            season=s<0?1:s;index=e<0?Integer.MAX_VALUE:e;
            Matcher segment=PART.matcher(name);
            if(e>=0&&segment.find()){
                String split=segment.group(1)!=null?segment.group(1):segment.group(2);
                part=split==null?Integer.parseInt(segment.group(3)):"上中下".indexOf(split)+1;
            }else part=0;
            label=e<0||extra||(s<0&&!series.isEmpty())?name:(s>=0?"第 "+s+" 季 · ":"")+"第 "+e+" 集"+(part>0?" · "+part:"");
        }
        boolean sameEpisode(Ordered b){
            return !extra&&!b.extra&&index!=Integer.MAX_VALUE&&season==b.season&&index==b.index&&part==b.part&&series.equals(b.series);
        }
        public int compareTo(Ordered b){
            if(season!=b.season)return season<b.season?-1:1;
            if(index!=b.index)return index<b.index?-1:1;
            if(part!=b.part)return part-b.part;
            int stem=series.compareTo(b.series);
            if(stem!=0)return stem;
            if(sameEpisode(b)&&quality!=b.quality)return b.quality-quality;
            return natural(path,b.path);
        }
    }
    private static boolean digit(char c){return c>='0'&&c<='9';}
    static int natural(String a,String b){
        int i=0,j=0;
        while(i<a.length()&&j<b.length()){
            char x=a.charAt(i),y=b.charAt(j);
            if(digit(x)&&digit(y)){
                int u=i,v=j;
                while(i<a.length()&&digit(a.charAt(i)))i++;
                while(j<b.length()&&digit(b.charAt(j)))j++;
                while(u<i-1&&a.charAt(u)=='0')u++;
                while(v<j-1&&b.charAt(v)=='0')v++;
                if(i-u!=j-v)return (i-u)-(j-v);
                while(u<i){int cmp=a.charAt(u++)-b.charAt(v++);if(cmp!=0)return cmp;}
                continue;
            }
            int cmp=Character.toLowerCase(x)-Character.toLowerCase(y);
            if(cmp!=0)return cmp;
            i++;j++;
        }
        int remaining=(a.length()-i)-(b.length()-j);
        return remaining==0?a.compareTo(b):remaining;
    }
    private Library(){}
}
