package cn.yingying.companion;

import org.json.*;
import java.util.*;

final class Catalog {
    static final String[] TAGS={"","想看","在追","看完","弃剧"};
    static final String[] FILTERS={"全部","剧集","电影","动漫","有更新","高分"};
    static final class Show{
        final String id,title,genre,folder,summary,year,rating,last,tag,badge,cast,director,initials;
        final boolean movie,favorite;
        final int progress;
        final long time;
        final String text;
        Show(JSONObject o){
            id=o.optString("id");title=o.optString("title");genre=o.optString("genre");
            folder=o.optString("folder");summary=o.optString("summary");year=o.optString("year");
            String r=o.optString("rating");rating="0".equals(r)||"0.0".equals(r)?"":r;
            last=o.optString("last");tag=o.optString("tag");badge=o.optString("badge");
            progress=Math.max(0,Math.min(100,o.optInt("progress")));
            time=o.optLong("time");movie=o.optBoolean("movie")||genre.contains("电影");
            cast=o.optString("cast");director=o.optString("director");initials=o.optString("initials");
            favorite=o.optBoolean("favorite");
            text=normalized(title+" "+year+" "+genre+" "+folder+" "+cast+" "+director+" "+initials);
        }
        boolean active(){return (!last.isEmpty()||progress>0||time>0)&&!tag.equals("弃剧")&&!tag.equals("看完");}
        boolean updated(){return badge.startsWith("新增")||badge.startsWith("更新");}
        boolean anime(){return contains(genre+" "+folder,"动漫","动画","番剧","国漫");}
        String info(){return join(year,genre);}
        double score(){try{double d=Double.parseDouble(rating);return d>=0&&d<=10?d:0;}catch(Exception e){return 0;}}
        String status(){
            if(updated()||badge.equals("疑似缺集")||badge.equals("已追平"))return badge;
            if(!tag.isEmpty())return tag;
            if(favorite)return "已收藏";
            if(active())return last;
            return year;
        }
        boolean match(int category,String search){
            if(!text.contains(normalized(search)))return false;
            switch(category){
                case 1:return !movie&&!anime();
                case 2:return movie;
                case 3:return anime();
                case 4:return updated();
                case 5:return score()>=8;
            }
            return true;
        }
    }
    static String normalized(String s){return s.toLowerCase(Locale.ROOT).replaceAll("[\\s·()（）]+","");}
    static boolean contains(String s,String... values){for(String t:values)if(s.contains(t))return true;return false;}
    static String join(String... parts){
        StringBuilder b=new StringBuilder();
        for(String s:parts)if(s!=null&&!s.trim().isEmpty()){
            if(b.length()>0)b.append("  ·  ");b.append(s);
        }
        return b.toString();
    }
    final ArrayList<Show> all=new ArrayList<>(),recent=new ArrayList<>(),picks=new ArrayList<>();
    final Map<String,Show> byId=new HashMap<>();
    final Map<String,String> reasons=new HashMap<>();
    static final String[] MOODS={"只有半小时","随便放一个","轻松一点","热血上头","心动时刻","古装世界"};
    private static final String[][] CUES={{},{},{"喜剧","轻松","欢喜","美食","治愈","温暖","日常"},
        {"热血","逆袭","动作","冒险","竞技","战斗","成长"},{"爱情","浪漫","恋爱","心动","相爱"},{"古装","王宫","江湖","古代","宫廷","武侠"}};
    String reason(Show show){String r=reasons.get(show.id);return r==null?"":r;}
    List<Show> mood(int choice){
        List<Show> result=new ArrayList<>();
        if(choice<0||choice>=CUES.length)return result;
        for(Show s:picks)if(choice<2||contains(s.genre+" "+s.summary,CUES[choice]))result.add(s);
        return result;
    }
    // Learn from the household's own choices. No network calls, model downloads or persistent profile.
    static final class Features{
        final Set<String> keys=new LinkedHashSet<>();
        final int signal;
        Features(Show s){
            signal=s.tag.equals("弃剧")?-5:(s.favorite?4:0)+(s.tag.equals("在追")?3:s.tag.equals("想看")?2:
                s.active()||s.tag.equals("看完")?1:0);
            for(String actor:s.cast.split("[、,，/|;；]+")){
                actor=actor.trim();
                if(!actor.isEmpty()&&!actor.equals("未知")&&actor.length()<=48)keys.add("a"+actor);
            }
            for(String g:s.genre.split("[ ·、，,/]+"))if(!g.isEmpty()&&!g.equals("电影"))keys.add("g"+g);
            String bio=s.summary.substring(0,Math.min(s.summary.length(),240)).toLowerCase(Locale.ROOT);
            for(int i=1;i<bio.length();i++)if(Character.isLetter(bio.charAt(i-1))&&Character.isLetter(bio.charAt(i)))
                keys.add("b"+bio.substring(i-1,i+1));
        }
    }
    static String episode(String raw){
        String t=raw==null?"":raw.trim();
        java.util.regex.Matcher m=java.util.regex.Pattern.compile("(?i)(?:第\\s*(\\d{1,3})\\s*季\\s*[·-]?\\s*)?第\\s*(\\d{1,5})\\s*集|S(\\d{1,3})E(\\d{1,5})").matcher(t);
        if(!m.matches())return "";
        String season=m.group(3)!=null?m.group(3):m.group(1),n=m.group(4)!=null?m.group(4):m.group(2);
        return (season==null?"":"第"+Integer.parseInt(season)+"季")+"第"+Integer.parseInt(n)+"集";
    }
    static String ask(Show s,int action,String chosen){
        String title=s.title.trim();
        if(title.length()>80||title.isEmpty()||!title.matches("[\\p{L}\\p{N} ·：:!?！？‘’'，,。（）()…+&._—-]+")||
           title.matches("(?i).+\\.(mp4|mkv|ts|avi|mov|webm)$")||title.matches(".*[0-9]{8,}.*"))return "";
        String name="《"+title+"》",e=episode(chosen);
        if(action==0)return "我正在看"+name+(e.isEmpty()?"":e)+"。"+
            (e.isEmpty()?"请先询问我看到了哪一集。":"请只回顾这一集开始之前已经发生的剧情，不要透露本集和后面的内容。")+
            "如果版本、集数或剧情无法确认，请先问我，别猜。";
        if(action==1)return "帮我找和"+name+"风格相近的片子。请简短说明推荐理由和可用的正版观看渠道，不要剧透。";
        if(action==2)return "请帮我查一下"+name+"的官方更新时间和最新集数"+(e.isEmpty()?"":"，我目前看到"+e)+"。列出后续追更计划，先别创建提醒，不要剧透。";
        return "";
    }
    Catalog(JSONArray list){
        for(int i=0;list!=null&&i<list.length();i++){
            JSONObject o=list.optJSONObject(i);if(o==null)continue;
            Show s=new Show(o);if(s.id.isEmpty()||s.title.isEmpty()||byId.containsKey(s.id))continue;
            byId.put(s.id,s);all.add(s);if(s.active())recent.add(s);
        }
        Collections.sort(recent,new Comparator<Show>(){
            public int compare(Show a,Show b){return Long.compare(b.time,a.time);}
        });
        final Map<String,Integer> profile=new HashMap<>();
        Map<Show,Features> features=new HashMap<>();
        for(Show s:all){
            Features f=new Features(s);features.put(s,f);
            if(f.signal!=0)for(String k:f.keys)profile.put(k,(profile.containsKey(k)?profile.get(k):0)+f.signal);
        }
        final Map<Show,Double> scores=new HashMap<>();
        for(Show s:all){
            if(s.tag.equals("弃剧")||s.tag.equals("看完")||s.badge.equals("已追平")||s.progress>=100&&!s.updated())continue;
            Features f=features.get(s);
            double score=(s.score()>0?s.score()*.45:2.8)+(s.updated()?1:0)+(s.tag.equals("想看")?1.8:0)+(s.favorite?.8:0)-(s.active()?9:0);
            int bio=0,genre=0,cast=0,strong=0;String reason="";
            for(String k:f.keys){
                int signal=(profile.containsKey(k)?profile.get(k):0)-f.signal;
                signal=Math.max(-6,Math.min(6,signal));
                if(k.charAt(0)=='b'){bio+=signal;continue;}
                boolean actor=k.charAt(0)=='a';if(actor)cast+=signal;else genre+=signal;
                int value=signal*(actor?2:1);
                if(value>strong){strong=value;reason=actor?"你关注的演员也在这里 · "+k.substring(1):"与你的片单同类型 · "+k.substring(1);}
            }
            score+=Math.max(-4,Math.min(4,cast*.58))+Math.max(-3,Math.min(3,genre*.42))+Math.max(-2,Math.min(2,bio*.08));
            if(reason.isEmpty())reason=bio>=6?"与片单里的故事有相似情节":s.tag.equals("想看")?"来自你的想看片单":
                s.updated()?s.badge:s.favorite?"已加入收藏":s.score()>=8?"片库高分佳作":"从片库里换个口味";
            reasons.put(s.id,reason);
            picks.add(s);scores.put(s,score);
        }
        boolean unseen=false;
        for(Show s:picks)if(!s.active()){unseen=true;break;}
        if(unseen)for(int i=picks.size()-1;i>=0;i--)if(picks.get(i).active()&&!picks.get(i).updated())picks.remove(i);
        Collections.sort(picks,new Comparator<Show>(){
            public int compare(Show a,Show b){return Double.compare(scores.get(b),scores.get(a));}
        });
    }
    ArrayList<Show> filter(int category,String search){
        ArrayList<Show> row=new ArrayList<>();
        for(Show s:all)if(s.match(category,search))row.add(s);
        return row;
    }
    ArrayList<Show> tagged(int index){
        ArrayList<Show> row=new ArrayList<>();
        for(Show s:all)if(index==0?!s.tag.isEmpty()||s.favorite:index==5?s.favorite:s.tag.equals(TAGS[index]))row.add(s);
        return row;
    }
}
