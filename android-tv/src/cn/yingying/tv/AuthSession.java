package cn.yingying.tv;

import java.io.*;

/** Immutable. Never write the encoded representation outside the encrypted vault. */
final class AuthSession {
    final String key, secret, access, refresh;
    final long expiresAt;

    AuthSession(String key,String secret){this(key,secret,"","",0);}
    AuthSession(String key,String secret,String access,String refresh,long expiresAt){
        if(!valid(key)||!valid(secret)||access==null||refresh==null||
           access.length()>8192||refresh.length()>8192||expiresAt<0||
           (access.length()==0&&(refresh.length()!=0||expiresAt!=0)))
            throw new IllegalArgumentException();
        this.key=key;this.secret=secret;this.access=access;
        this.refresh=refresh;this.expiresAt=expiresAt;
    }
    private static boolean valid(String s){return s!=null&&s.trim().length()>0&&s.length()<=160;}
    boolean signedIn(){return access.length()>0;}
    boolean canRenew(){return signedIn()&&refresh.length()>0;}
    boolean due(long nowMs){return signedIn()&&expiresAt-300000L<=nowMs;}
    AuthSession keysOnly(){return new AuthSession(key,secret);}
    AuthSession accessOnly(){return new AuthSession(key,secret,access,"",expiresAt);}
    static boolean expiredCode(int code){return code==110||code==20016;}
    static boolean scanCode(int code){return code==-6||code==20017||code==31045;}
    AuthSession updated(String tk,String next,long seconds,long nowMs){
        if(tk==null||tk.trim().length()==0||seconds<=0||seconds>315360000L||
           nowMs<0||Long.MAX_VALUE-nowMs<seconds*1000L)throw new IllegalArgumentException();
        // A rotated refresh token is single-use. Discard a missing or repeated value.
        if(next==null||next.trim().length()==0||next.equals(refresh)) next="";
        return new AuthSession(key,secret,tk,next,nowMs+seconds*1000L);
    }
    byte[] encode()throws IOException{
        ByteArrayOutputStream buf=new ByteArrayOutputStream();
        DataOutputStream out=new DataOutputStream(buf);
        out.writeInt(1);out.writeUTF(key);out.writeUTF(secret);
        out.writeUTF(access);out.writeUTF(refresh);out.writeLong(expiresAt);
        out.flush();return buf.toByteArray();
    }
    static AuthSession decode(byte[] bytes)throws IOException{
        if(bytes==null||bytes.length>65536)throw new IOException();
        DataInputStream input=new DataInputStream(new ByteArrayInputStream(bytes));
        if(input.readInt()!=1)throw new IOException();
        try{
            AuthSession s=new AuthSession(input.readUTF(),input.readUTF(),input.readUTF(),input.readUTF(),input.readLong());
            if(input.read()!=-1)throw new IOException();
            return s;
        }catch(IllegalArgumentException bad){throw new IOException();}
    }
}
