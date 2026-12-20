package cn.yingying.tv;

import java.util.*;
import java.util.regex.*;

/** All changes here are local. Dates are detections on this TV, never release dates. */
abstract class WatchIndex {
    abstract String pref(String key);
    abstract void batch(Map<String,String> changes);
    abstract History.Entry get(Library.Show show);
    private void set(String key,String value){batch(Collections.singletonMap(key,value));}
    private static String key(Library.Show s,String kind){return "list-"+kind+":"+s.path;}
    // An attempted episode may never reach the first playback checkpoint.
    // Keep the requested file separate from actual watch progress until then.
    static String pendingPathKey(Library.Show s){return key(s,"pending");}
    static String pendingTitleKey(Library.Show s){return key(s,"pending-title");}
    String pendingPath(Library.Show s){return pref(pendingPathKey(s));}
    String pendingTitle(Library.Show s){return pref(pendingTitleKey(s));}
    String firstTitle(Library.Show s){return pref(key(s,"first"));}
    void attempt(Library.Show s,Library.Episode ep){
        if(s==null||ep==null)return;
        Map<String,String> updates=new HashMap<>();
        updates.put(pendingPathKey(s),ep.path);
        updates.put(pendingTitleKey(s),ep.title);
        batch(updates);
    }
    // Match a file, never a numeric index. A refreshed listing can change order.
    // Missing files require a new explicit selection, not an automatic first episode.
    int preferred(Library.Show s,List<Library.Episode> entries){
        if(s==null||entries==null||entries.isEmpty())return -1;
        String path=pendingPath(s);
        boolean advance=false;
        if(path.isEmpty()){
            History.Entry last=get(s);
            if(last==null)return 0;
            path=last.path;advance=last.ended();
        }
        for(int i=0;i<entries.size();i++)if(entries.get(i).hasPath(path)){
            return advance&&i+1<entries.size()?i+1:i;
        }
        return -1;
    }
    String status(Library.Show s){return pref(key(s,"state"));}
    void status(Library.Show s,String value){
        if(Arrays.asList("","wish","watching","done","dropped").contains(value))set(key(s,"state"),value);
    }
    boolean favorite(Library.Show s){return "1".equals(pref(key(s,"fav")));}
    void favorite(Library.Show s,boolean on){set(key(s,"fav"),on?"1":"");}
    String stateName(Library.Show s){
        String state=status(s);
        return "wish".equals(state)?"想看":"watching".equals(state)?"在追":"done".equals(state)?"已看完":"dropped".equals(state)?"已弃剧":"未标记";
    }
    private static int num(String s){
        try{return Math.max(0,Integer.parseInt(s));}catch(Exception ignored){return 0;}
    }
    static String today(){
        Calendar c=Calendar.getInstance();
        return String.format(Locale.US,"%04d-%02d-%02d",c.get(Calendar.YEAR),c.get(Calendar.MONTH)+1,c.get(Calendar.DAY_OF_MONTH));
    }
    String added(Library.Show s){return pref(key(s,"added"));}
    synchronized void catalog(List<Library.Show> shows){
        if(shows==null||shows.isEmpty())return;
        Map<String,String> changes=new HashMap<>();
        boolean first=pref("list-init").isEmpty();
        String date=first?"initial":today();
        for(Library.Show s:shows){
            String k=key(s,"added");
            if(pref(k).isEmpty())changes.put(k,date);
        }
        if(first)changes.put("list-init","1");
        if(!changes.isEmpty())batch(changes);
    }
    static final class Info {
        final int count,updates,duplicates;
        final String gaps,date,events,ids,last;
        Info(String raw){
            String[] a=raw.split("\\|",-1);
            if(a.length!=8)a=new String[]{"0","0","0","","","","",""};
            count=num(a[0]);updates=num(a[1]);duplicates=num(a[2]);
            gaps=a[3];date=a[4];events=a[5];ids=a[6];last=a[7];
        }
        String encode(int updates){return count+"|"+updates+"|"+duplicates+"|"+gaps+"|"+date+"|"+events+"|"+ids+"|"+last;}
    }
    Info stats(Library.Show s){return new Info(pref(key(s,"stats")));}
    synchronized void acknowledge(Library.Show s){
        Info t=stats(s);
        if(t.updates>0)set(key(s,"stats"),t.encode(0));
    }
    private static final Pattern EP=Pattern.compile("^(?:第\\s*(\\d{1,4})\\s*季\\s*·\\s*)?第\\s*(\\d{1,5})\\s*集(?:\\s*·\\s*\\d+)?$");
    private static String events(String current,String day,int added){
        if(added==0)return current;
        String[] parts=current.split(",");
        int start=0;
        if(parts[0].startsWith(day+"+")){added+=num(parts[0].substring(day.length()+1));start=1;}
        String text=day+"+"+added;
        for(int i=start;i<parts.length&&i<start+15;i++)if(!parts[i].isEmpty())text+=","+parts[i];
        return text;
    }
    synchronized void indexed(Library.Show s,List<Library.Episode> eps){
        if(s==null||eps==null||eps.isEmpty())return;
        Info prev=stats(s);
        int duplicates=0,season=-1,last=0,missing=0;
        StringBuilder gaps=new StringBuilder(),ids=new StringBuilder();
        boolean complete=true;
        for(Library.Episode e:eps){
            duplicates+=Math.max(0,e.versions.size()-1);
            Matcher m=EP.matcher(e.title);
            if(!m.matches()){complete=false;continue;}
            int ss=m.group(1)==null?1:num(m.group(1)),n=num(m.group(2));
            if(ss!=season){season=ss;last=0;}
            if(n>last+1){
                if(missing<3){
                    if(missing>0)gaps.append("、");
                    if(m.group(1)!=null)gaps.append("S").append(ss).append(" ");
                    gaps.append(last+1);
                    if(n>last+2)gaps.append("–").append(n-1);
                }else if(missing==3)gaps.append("…");
                missing++;
            }
            if(n!=last&&ids.length()<45000)ids.append(ss).append(':').append(n).append(',');
            else complete=false;
            last=n;
        }
        int added=0;
        String parsed=complete?ids.toString():"";
        if(prev.count>0){
            if(!prev.ids.isEmpty()&&!parsed.isEmpty()){
                Set<String> known=new HashSet<>(Arrays.asList(prev.ids.split(",")));
                for(String id:parsed.split(","))if(!known.contains(id))added++;
            }else added=Math.max(0,eps.size()-prev.count);
        }
        String day=today(),date=added>0?day:prev.date;
        String lastPath=eps.get(eps.size()-1).path.replace("|","/");
        String info=eps.size()+"|"+Math.min(eps.size(),prev.updates+added)+"|"+duplicates+"|"+gaps+"|"+date+"|"+
            events(prev.events,day,added)+"|"+parsed+"|"+lastPath;
        Map<String,String> changes=new HashMap<>();
        if(!info.equals(pref(key(s,"stats"))))changes.put(key(s,"stats"),info);
        if(!eps.get(0).title.equals(firstTitle(s)))changes.put(key(s,"first"),eps.get(0).title);
        if(!changes.isEmpty())batch(changes);
    }
    String badge(Library.Show s){
        Info info=stats(s);
        if(info.updates>0)return "新增 "+info.updates+" 集";
        String st=status(s);
        if("done".equals(st)||"dropped".equals(st))return stateName(s);
        if(!info.gaps.isEmpty())return "疑似缺集";
        History.Entry e=get(s);
        if(e!=null&&e.ended()&&e.path.equals(info.last)&&info.count>1)return "已追平";
        if(!st.isEmpty())return stateName(s);
        return favorite(s)?"已收藏":"";
    }
    boolean watching(Library.Show s){
        String state=status(s);
        return "watching".equals(state)||(state.isEmpty()&&!s.movie&&!s.inMovieFolder()&&get(s)!=null);
    }
    List<Library.Show> follow(List<Library.Show> shows){
        ArrayList<Library.Show> result=new ArrayList<>();
        if(shows==null)return result;
        final Map<String,Long> rank=new HashMap<>();
        for(Library.Show s:shows)if(watching(s)){
            History.Entry e=get(s);
            result.add(s);rank.put(s.path,(e==null?0:e.time)+("watching".equals(status(s))?10000000000000L:0L));
        }
        Collections.sort(result,new Comparator<Library.Show>(){
            public int compare(Library.Show a,Library.Show b){return Long.compare(rank.get(b.path),rank.get(a.path));}
        });
        if(result.size()>5){
            int start=num(pref("list-offset"))%result.size();
            Collections.rotate(result,-start);
            set("list-offset",""+((start+5)%result.size()));
            return new ArrayList<>(result.subList(0,5));
        }
        return result;
    }
}
