package cn.yingying.tv;

import java.util.Locale;

/** In-memory choice for the current file. Track menu indexes do not survive a reopen. */
final class CaptionPreference {
    private String path, selected;
    private boolean manual;

    void episode(String next){
        if(next==null||!next.equals(path)){
            path=next;
            selected=null;
            manual=false;
        }
    }

    void remember(String key){manual=true;selected=key;}
    boolean off(){return manual&&selected==null;}

    // Zero leaves Media3's existing selection alone when no Chinese track is available.
    int score(String key,String language,String label,boolean forced,boolean commentary,boolean preferred){
        if(manual)return selected!=null&&selected.equals(key)?100:0;
        String tag=language==null?"":language.toLowerCase(Locale.US).replace('_','-');
        String name=label==null?"":label.toLowerCase(Locale.US);
        boolean simpleName=name.matches(".*[简簡][体體中英].*")||name.equals("chs");
        boolean tradName=name.matches(".*繁[体體中英].*")||name.equals("cht");
        if(!tag.matches("(?:zh|zho|chi|cmn|yue|chs|cht)(?:-.*)?")&&!simpleName&&!tradName&&
            !name.contains("中文")&&!name.contains("中字")&&!name.contains("中英")&&!name.contains("chinese"))return 0;
        boolean simplified=simpleName||tag.equals("chs")||tag.matches(".*-(?:hans|cn|sg)(?:-.*)?")||
            name.contains("simplified");
        boolean traditional=tradName||tag.equals("cht")||tag.matches(".*-(?:hant|tw|hk|mo)(?:-.*)?")||
            name.contains("traditional");
        return (forced?0:20)+(commentary?0:10)+(simplified?6:traditional?2:4)+(preferred?1:0);
    }
}
