package cn.yingying.tv;

import java.io.*;
import java.util.*;

/** Local catalog corrections are independent of posters and optional online matching. */
final class MediaTags {
    private static volatile Map<String,String> byTitle=Collections.emptyMap();

    static void load(InputStream input)throws IOException{
        Map<String,String> entries=new HashMap<>();
        BufferedReader reader=new BufferedReader(new InputStreamReader(input,"UTF-8"));
        for(String line;(line=reader.readLine())!=null;){
            if(line.trim().isEmpty()||line.startsWith("#"))continue;
            String[] fields=line.split("\\t",-1);
            if(fields.length!=3||fields[0].trim().isEmpty()||!fields[1].matches("[0-9]{4}")||
               fields[2].trim().isEmpty())throw new IOException("Invalid genre row");
            String title=fields[0].trim(),tags=fields[2].trim();
            if(entries.put(title+"\n"+fields[1],tags)!=null)throw new IOException("Duplicate genre row");
            // With no year, only use an unambiguous match.
            entries.put(title,entries.containsKey(title)?"":tags);
        }
        byTitle=entries;
    }
    static String genre(String title,String year,String existingGenre){
        String key=title.trim();
        if(year!=null&&!year.trim().isEmpty())key+="\n"+year.trim();
        String tags=byTitle.get(key);
        return tags!=null&&!tags.isEmpty()?tags:existingGenre;
    }
    static boolean anime(Library.Show show,String genre){
        if(show.inAnimeFolder())return true;
        String label=genre+" "+show.title;
        return label.contains("动漫")||label.contains("动画")||label.contains("番剧")||label.contains("国漫");
    }
    static boolean film(Library.Show show,String genre){
        return show.inMovieFolder()||(genre!=null&&genre.contains("电影"))||(show.movie&&!anime(show,genre));
    }
}
