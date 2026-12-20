package cn.yingying.tv;

import java.net.URI;
import java.net.URL;
import java.util.Locale;
import java.util.regex.Pattern;

/** A bounded diagnostic about a redirect. No network access, DNS lookup or raw URL output. */
public final class RedirectInfo {
    private RedirectInfo(){}
    private static final Pattern LABEL=Pattern.compile("[a-z0-9](?:[a-z0-9-]{0,61}[a-z0-9])?");
    private static final Pattern TLD=Pattern.compile("[a-z]{2,16}");
    // Only explicit public suffixes are allowed a third label.
    private static final Pattern TWO=Pattern.compile(
        "(?:com|net|org|gov|edu|ac|mil)\\.cn|(?:co|org|ac|gov|net)\\.uk|(?:co|ne|or|ac|go)\\.jp|"+
        "(?:com|net|org|edu|gov)\\.(?:au|tw|hk|sg|br|my)|(?:co|net|org|ac|govt)\\.nz|co\\.kr|co\\.in");
    private static final Pattern NUMERIC=Pattern.compile("(?:[0-9]+|0x[0-9a-f]+)(?:\\.(?:[0-9]+|0x[0-9a-f]+))*");
    private static final Pattern RECORD=Pattern.compile(
        "REDIRECT\\|[1-9][0-9]{0,9}\\|-1[1-5]\\|(?:-1|0|[1-9][0-9]{0,4})\\|(?:http|https|other)\\|[a-z0-9.-]{1,50}");

    private static String suffix(String host){
        if(host==null||host.isEmpty()||host.length()>254)return "unknown";
        if(host.indexOf(':')>=0)return "numeric"; // A parsed IPv6 literal, never a DNS lookup.
        if(host.endsWith("."))host=host.substring(0,host.length()-1);
        if(host.length()>253||!host.matches("[A-Za-z0-9.-]+"))return "unknown";
        host=host.toLowerCase(Locale.US);
        if(NUMERIC.matcher(host).matches())return "numeric";
        String[] parts=host.split("\\.",-1);
        int n=parts.length;
        if(n<2||!TLD.matcher(parts[n-1]).matches())return "unknown";
        for(String label:parts)if(!LABEL.matcher(label).matches())return "unknown";
        String tail=parts[n-2]+"."+parts[n-1];
        if(parts[n-2].length()>16)return "unknown";
        if(!TWO.matcher(tail).matches())return tail;
        return n>=3&&parts[n-3].length()<=16?parts[n-3]+"."+tail:"unknown";
    }

    /** Out-of-schema metadata is suppressed, not silently attributed to a different segment. */
    public static String describe(URL current,String location,int detail,int segment){
        if(segment<1||detail< -15||detail> -11)return "";
        String prefix="REDIRECT|"+segment+"|"+detail+"|";
        String unknown=prefix+"-1|other|unknown";
        if(location==null||location.isEmpty()||location.length()>32768)return unknown;
        try{
            URI target=new URI(location);
            if(!target.isAbsolute()){
                if(current==null)return unknown;
                target=current.toURI().resolve(target);
            }
            if(target.isOpaque()||target.getRawUserInfo()!=null||target.getHost()==null||
               target.getPort()>65535||target.getPort()< -1)return unknown;
            String scheme="https".equalsIgnoreCase(target.getScheme())?"https":
                "http".equalsIgnoreCase(target.getScheme())?"http":"other";
            String result=prefix+target.getPort()+"|"+scheme+"|"+suffix(target.getHost());
            return valid(result)?result:unknown;
        }catch(Exception invalid){return unknown;}
    }

    public static boolean valid(String payload){
        if(payload==null||payload.length()>90||!RECORD.matcher(payload).matches())return false;
        String[] fields=payload.split("\\|",-1);
        try{
            if(Integer.parseInt(fields[1])<1||Integer.parseInt(fields[3])>65535)return false;
        }catch(NumberFormatException invalid){return false;}
        String domain=fields[5];
        return domain.equals("numeric")||domain.equals("unknown")||domain.equals(suffix(domain));
    }
}
