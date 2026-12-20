package cn.yingying.tv;
import java.io.*;
import java.util.Arrays;

/** Private parent pipe only; no grant in argv, config files, status or logs. */
final class DeskToken {
    static synchronized String get() throws IOException {
        byte[] plain=new byte[8192]; int n=0;
        try{
            System.out.println("REQUEST_GRANT");System.out.flush();
            for(int c;(c=System.in.read())!=-1&&c!='\n';){
                if(c=='\r')continue;
                if(c<33||c>126||n==plain.length)throw new IOException("desktop_login");
                plain[n++]=(byte)c;
            }
            if(n==0)throw new IOException("desktop_login");
            return new String(plain,0,n,"US-ASCII");
        }finally{Arrays.fill(plain,(byte)0);}
    }
}
