package cn.yingying.tv;

import java.io.*;
import java.util.*;
import java.util.regex.*;
import java.nio.charset.Charset;

/** Plain local SRT / WebVTT cues only. Never open links or execute markup. */
final class PlaySubtitles {
    private static final Pattern TIME=Pattern.compile("(?:(\\d{1,2}):)?(\\d\\d):(\\d\\d)[.,](\\d{1,3})");
    private static final Pattern FORMAT=Pattern.compile("<[^>\\n]{1,96}>|\\{\\\\[^}\\n]{1,96}\\}");
    private static final class Cue implements Comparable<Cue>{
        final int begin,end;
        final String text;
        Cue(int t,int to,String s){begin=t;end=to;text=s;}
        public int compareTo(Cue c){return begin-c.begin;}
    }
    private final List<Cue> list=new ArrayList<Cue>();
    static PlaySubtitles load(InputStream in)throws IOException{
        ByteArrayOutputStream bytes=new ByteArrayOutputStream();
        byte[] buf=new byte[8192];int n;
        while((n=in.read(buf))!=-1){
            if(Thread.currentThread().isInterrupted()||bytes.size()+n>2*1024*1024)throw new IOException();
            bytes.write(buf,0,n);
        }
        byte[] b=bytes.toByteArray();
        boolean wide=b.length>=2&&((b[0]==-1&&b[1]==-2)||(b[0]==-2&&b[1]==-1));
        String text=new String(b,wide?"UTF-16":"UTF-8");
        if(!wide&&text.indexOf('\uFFFD')>=0&&Charset.isSupported("GB18030"))text=new String(b,"GB18030");
        return parse(text);
    }
    private static int ms(String field){
        Matcher m=TIME.matcher(field.trim());
        if(!m.lookingAt())return -1;
        int h=m.group(1)==null?0:Integer.parseInt(m.group(1));
        int min=Integer.parseInt(m.group(2)),sec=Integer.parseInt(m.group(3));
        if(min>59||sec>59)return -1;
        return ((h*60+min)*60+sec)*1000+Integer.parseInt((m.group(4)+"00").substring(0,3));
    }
    static PlaySubtitles parse(String text)throws IOException{
        PlaySubtitles track=new PlaySubtitles();
        BufferedReader in=new BufferedReader(new StringReader(text.replace("\uFEFF","")));
        String line;
        while((line=in.readLine())!=null){
            int arrow=line.indexOf("-->");
            if(arrow<0||line.length()>256)continue;
            int t=ms(line.substring(0,arrow)),end=ms(line.substring(arrow+3));
            if(t<0||end<=t)continue;
            StringBuilder value=new StringBuilder();
            while((line=in.readLine())!=null&&line.trim().length()>0){
                if(value.length()+line.length()>1024)continue;
                if(value.length()>0)value.append('\n');
                value.append(line.trim());
            }
            String s=FORMAT.matcher(value).replaceAll("").replace("&amp;","&").replace("&lt;","<").replace("&gt;",">").trim();
            if(!s.isEmpty())track.list.add(new Cue(t,end,s));
            if(track.list.size()>20000)throw new IOException();
        }
        if(track.list.isEmpty())throw new IOException();
        Collections.sort(track.list);
        return track;
    }
    String at(int position){
        int low=0,high=list.size();
        while(low<high){
            int mid=(low+high)>>>1;
            if(list.get(mid).begin<=position)low=mid+1;else high=mid;
        }
        for(int i=low-1;i>=0&&i>=low-5;i--){
            Cue c=list.get(i);if(position<c.end)return c.text;
        }
        return "";
    }
}
