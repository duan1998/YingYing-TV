package cn.yingying.tv;

import java.io.IOException;
import java.net.InetAddress;
import java.net.URL;
import java.net.URLDecoder;
import java.util.Locale;
import java.util.regex.Pattern;

/** A single HTTPS hop from an already authenticated video segment response.
 * Never used for manifests, API calls, arbitrary input or redirect chains. */
final class SegmentCdn {
    private SegmentCdn(){}
    interface Resolver { InetAddress[] lookup(String host)throws IOException; }
    private static final Pattern HOST=Pattern.compile(
        "[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?(?:\\.[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?)+");
    private static boolean httpsHost(URL url,int port){
        if(url==null||!"https".equals(url.getProtocol())||url.getUserInfo()!=null||
                url.getRef()!=null||url.getPort()!=port)return false;
        String host=url.getHost().toLowerCase(Locale.US);
        return host.length()<=253&&HOST.matcher(host).matches()&&
            (host+(port==-1?"":":"+port)).equalsIgnoreCase(url.getAuthority());
    }
    static boolean edge(URL url){
        if(!httpsHost(url,19001))return false;
        String host=url.getHost().toLowerCase(Locale.US);
        return host.equals("antpcdn.com")||host.endsWith(".antpcdn.com");
    }
    static boolean allowed(URL from,URL to,String location,int hop){
        if(hop!=1||!edge(to)||!(httpsHost(from,-1)||httpsHost(from,443)))return false;
        String host=from.getHost().toLowerCase(Locale.US);
        if(!(host.equals("baidupcs.com")||host.endsWith(".baidupcs.com")||
             host.endsWith(".baidu.com")||host.endsWith(".baidubce.com")||host.endsWith(".bcebos.com")))return false;
        if(location==null||location.length()>16384||!location.regionMatches(true,0,"https://",0,8)
                ||location.indexOf('\\')>=0||location.matches("(?s).*[\\p{Cntrl}\\s].*"))return false;
        try{
            if(to.toURI().getHost()==null)return false;
            String query=to.getQuery();
            if(query!=null){
                for(String field:query.split("[&;]")){
                    int eq=field.indexOf('=');
                    String name=URLDecoder.decode(eq<0?field:field.substring(0,eq),"UTF-8");
                    if("access_token".equalsIgnoreCase(name)||"refresh_token".equalsIgnoreCase(name)
                        ||"client_secret".equalsIgnoreCase(name))return false;
                }
            }
            return true;
        }catch(Exception malformed){return false;}
    }
    // Preflight all answers. HTTPS still connects by hostname with normal TLS validation.
    static void checkAddress(URL url,Resolver resolver)throws IOException{
        if(!edge(url))throw new IOException();
        InetAddress[] answers=resolver.lookup(url.getHost());
        if(answers==null||answers.length==0)throw new IOException();
        for(InetAddress ip:answers){
            if(ip==null||ip.isAnyLocalAddress()||ip.isLoopbackAddress()||ip.isLinkLocalAddress()||
                    ip.isSiteLocalAddress()||ip.isMulticastAddress())throw new IOException();
            byte[] bytes=ip.getAddress();
            int a=bytes[0]&255,b=bytes[1]&255;
            if(bytes.length==4){
                if(a==0||a>=224||a==100&&b>=64&&b<=127||a==198&&(b==18||b==19))
                    throw new IOException();
            }else if(bytes.length!=16||(a&0xe0)!=0x20)throw new IOException();
        }
    }
}
