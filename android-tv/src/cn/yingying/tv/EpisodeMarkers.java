package cn.yingying.tv;

import java.security.MessageDigest;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Strict, bounded v1 sidecar. The filename and the payload must agree with
 * the current video. Neither display labels nor episode order identify a file. */
final class EpisodeMarkers {
    static final String FOLDER="YYTV-首尾";
    private static final String N="(0|[1-9][0-9]{0,7})";
    private static final Pattern DOC=Pattern.compile(
        "\\{\"v\":1,\"key\":\"([a-f0-9]{24})\",\"durationMs\":"+N+
        "(?:,\"intro\":\\["+N+","+N+"\\])?(?:,\"credits\":\\["+N+","+N+"\\])?\\}");
    final String key;
    final int length,headFrom,headTo,tailFrom,tailTo;
    private EpisodeMarkers(String key,int length,int a,int b,int c,int d){
        this.key=key;this.length=length;headFrom=a;headTo=b;tailFrom=c;tailTo=d;
    }
    static String key(long fileId,long bytes)throws Exception{
        if(fileId<=0||bytes<=0)throw new IllegalArgumentException();
        byte[] digest=MessageDigest.getInstance("SHA-256").digest(("yycut1/"+fileId+"/"+bytes).getBytes("UTF-8"));
        StringBuilder s=new StringBuilder(24);
        String hex="0123456789abcdef";
        for(int i=0;i<12;i++)s.append(hex.charAt((digest[i]&255)>>>4)).append(hex.charAt(digest[i]&15));
        return s.toString();
    }
    static String name(String key,int mask){return "v1-"+key+"-"+mask+".json";}
    static EpisodeMarkers parse(String body,String key,int mask){
        if(body==null||body.length()>512||mask<1||mask>3)return null;
        Matcher m=DOC.matcher(body);
        if(!m.matches()||!m.group(1).equals(key))return null;
        int n=Integer.parseInt(m.group(2));
        if(n<600000||n>14400000||((m.group(3)!=null?1:0)|(m.group(5)!=null?2:0))!=mask)return null;
        int a=0,b=0,c=0,d=0;
        if((mask&1)!=0){
            a=Integer.parseInt(m.group(3));b=Integer.parseInt(m.group(4));
            if(a>245000||b>320000||b>n*4/10||b-a<11000||b-a>185000)return null;
        }
        if((mask&2)!=0){
            c=Integer.parseInt(m.group(5));d=Integer.parseInt(m.group(6));
            if(c<n-320000||c<n*6/10||d>n||d-c<17000||d-c>227000)return null;
        }
        return new EpisodeMarkers(key,n,a,b,c,d);
    }
    static EpisodeMarkers merge(EpisodeMarkers a,EpisodeMarkers b){
        if(a==null||b==null)return a==null?b:a;
        if(a.headTo==0)return b.headTo==0?null:merge(b,a);
        if(!a.key.equals(b.key)||Math.abs(a.length-b.length)>500||a.tailTo>0||b.headTo>0||b.tailTo==0)return null;
        return new EpisodeMarkers(a.key,b.length,a.headFrom,a.headTo,b.tailFrom,b.tailTo);
    }
    boolean accepts(int duration){return duration>0&&Math.abs((long)duration-length)<=2500;}
}
