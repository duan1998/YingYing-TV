package cn.yingying.wire;

import java.io.*;
import java.net.*;
import java.security.*;
import java.security.cert.*;
import java.util.*;
import javax.net.ssl.*;
import org.json.JSONObject;

/** Small bounded protocol used only by the two native apps. All commands require TLS. */
public final class Lan {
    public static final int PORT=37941, MAX_UPDATE=32*1024*1024;
    private static final String PROBE="YYTV-FIND-1", ANSWER="YYTV-READY-1";
    public static boolean local(InetAddress ip){
        return ip instanceof Inet4Address && (ip.isSiteLocalAddress()||ip.isLinkLocalAddress()||ip.isLoopbackAddress())&&!ip.isAnyLocalAddress();
    }
    public static String address(String raw)throws IOException{
        if(raw==null)throw new IOException();
        String s=raw.trim();
        if(s.endsWith(":"+PORT))s=s.substring(0,s.lastIndexOf(':'));
        if(!s.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}"))throw new IOException();
        String[] f=s.split("\\.");
        for(String v:f)if(Integer.parseInt(v)>255||v.length()>1&&v.startsWith("0"))throw new IOException();
        InetAddress ip=InetAddress.getByName(s);
        if(!local(ip)||!ip.getHostAddress().equals(s))throw new IOException();
        return s;
    }
    public static String localIP(){
        String candidate="";
        try{
            for(NetworkInterface ni:Collections.list(NetworkInterface.getNetworkInterfaces())){
                if(!ni.isUp()||ni.isLoopback())continue;
                for(InetAddress ip:Collections.list(ni.getInetAddresses())){
                    if(!local(ip)||ip.isLoopbackAddress())continue;
                    candidate=ip.getHostAddress();
                    if(ni.getName().startsWith("wlan")||ni.getName().startsWith("eth"))return candidate;
                }
            }
        }catch(Exception ignored){}
        return candidate;
    }
    private static byte[] bytes(String text)throws IOException{return text.getBytes("UTF-8");}
    public static void advertise(DatagramSocket socket)throws IOException{
        byte[] b=new byte[50];DatagramPacket pkt=new DatagramPacket(b,b.length);socket.receive(pkt);
        if(!local(pkt.getAddress())||!PROBE.equals(new String(b,0,pkt.getLength(),"UTF-8")))return;
        byte[] answer=bytes(ANSWER);
        socket.send(new DatagramPacket(answer,answer.length,pkt.getAddress(),pkt.getPort()));
    }
    public static String discover()throws IOException{
        try(DatagramSocket s=new DatagramSocket()){
            s.setBroadcast(true);s.setSoTimeout(800);
            Set<InetAddress> targets=new LinkedHashSet<InetAddress>();
            targets.add(InetAddress.getByName("255.255.255.255"));
            for(NetworkInterface ni:Collections.list(NetworkInterface.getNetworkInterfaces())){
                if(!ni.isUp()||ni.isLoopback())continue;
                for(InterfaceAddress a:ni.getInterfaceAddresses()){
                    if(local(a.getAddress())&&a.getBroadcast()!=null)targets.add(a.getBroadcast());
                }
            }
            byte[] probe=bytes(PROBE),incoming=new byte[50];
            for(int attempt=0;attempt<3;attempt++){
                for(InetAddress target:targets)try{s.send(new DatagramPacket(probe,probe.length,target,PORT));}catch(IOException ignored){}
                try{DatagramPacket p=new DatagramPacket(incoming,incoming.length);s.receive(p);
                    if(p.getPort()==PORT&&local(p.getAddress())&&ANSWER.equals(new String(incoming,0,p.getLength(),"UTF-8")))
                        return p.getAddress().getHostAddress()+":"+PORT;
                }catch(SocketTimeoutException ignored){}
            }
        }
        throw new IOException();
    }
    public static String hex(byte[] b){
        StringBuilder s=new StringBuilder();
        for(byte v:b){s.append(Character.forDigit((v>>4)&15,16));s.append(Character.forDigit(v&15,16));}
        return s.toString();
    }
    public static String digest(byte[] b)throws GeneralSecurityException{return hex(MessageDigest.getInstance("SHA-256").digest(b));}
    public static String pin(X509Certificate c)throws GeneralSecurityException{return digest(c.getEncoded());}
    public static String display(String pin){
        return String.format(Locale.US,"%08d",Long.parseLong(pin.substring(0,12),16)%100000000L);
    }
    public static boolean same(String a,String b)throws IOException{
        return a!=null&&b!=null&&MessageDigest.isEqual(bytes(a),bytes(b));
    }
    public static String randomToken(){
        byte[] token=new byte[32];new SecureRandom().nextBytes(token);return hex(token);
    }
    public static String read(DataInputStream in,int max)throws IOException{
        int n=in.readInt();if(n<2||n>max)throw new IOException();
        byte[] b=new byte[n];in.readFully(b);return new String(b,"UTF-8");
    }
    public static void write(DataOutputStream out,JSONObject obj)throws IOException{
        byte[] b=bytes(obj.toString());if(b.length>4194304)throw new IOException();
        out.writeInt(b.length);out.write(b);out.flush();
    }
    public static void transfer(InputStream input,OutputStream output,int length)throws IOException{
        if(length<=0||length>MAX_UPDATE)throw new IOException();
        byte[] b=new byte[32768];
        while(length>0){
            int n=input.read(b,0,Math.min(length,b.length));
            if(n<=0)throw new EOFException();
            output.write(b,0,n);length-=n;
        }
        output.flush();
    }
    public static final class IdentityError extends CertificateException {
        IdentityError(String reason){super(reason);}
    }
    public static final class Channel implements Closeable {
        public final SSLSocket socket;
        public final String pin;
        public final DataInputStream in;
        public final DataOutputStream out;
        public Channel(String ip,final String expectedPin,final String matchCode,int timeout)throws Exception{
            if(expectedPin.isEmpty()&&!matchCode.matches("[0-9]{8}"))throw new IdentityError("请填写电视显示的 8 位数字");
            final String[] actual={""};
            final IdentityError[] rejection={null};
            SSLContext tls=SSLContext.getInstance("TLS");
            tls.init(null,new TrustManager[]{new X509TrustManager(){
                public X509Certificate[] getAcceptedIssuers(){return new X509Certificate[0];}
                public void checkClientTrusted(X509Certificate[] chain,String type)throws CertificateException{throw new CertificateException();}
                public void checkServerTrusted(X509Certificate[] chain,String type)throws CertificateException{
                    try{
                        if(chain==null||chain.length==0||chain[0]==null)throw new IdentityError("未收到电视证书，请更新电视端");
                        chain[0].checkValidity();
                        String id=Lan.pin(chain[0]);
                        if(expectedPin.isEmpty()){
                            if(!same(matchCode,display(id)))throw new IdentityError("配对码不匹配，请核对电视地址及当前显示的 8 位数字");
                        }else if(!same(expectedPin,id))throw new IdentityError("电视身份已变化，请核对设备后解除手机旧配对，再用电视新码配对");
                        actual[0]=id;
                    }catch(IdentityError e){rejection[0]=e;throw e;}
                    catch(CertificateExpiredException|CertificateNotYetValidException e){
                        throw rejection[0]=new IdentityError("电视证书不在有效期内，请检查手机和电视的日期");
                    }catch(Exception e){throw rejection[0]=new IdentityError("无法核验电视证书，请更新电视端");}
                }
            }},new SecureRandom());
            socket=(SSLSocket)tls.getSocketFactory().createSocket();
            try{
                socket.setUseClientMode(true);
                socket.setEnabledProtocols(new String[]{"TLSv1.2"});
                socket.setSoTimeout(Math.min(timeout,6500));
                socket.connect(new InetSocketAddress(address(ip),PORT),2800);
                try{socket.startHandshake();}
                catch(IOException e){
                    if(rejection[0]!=null)throw rejection[0];
                    throw new SSLException(actual[0].isEmpty()?"电视加密连接未建立，尚未核对身份。请更新电视端并重开「手机遥控」":"电视身份已核对，但加密连接中断，请重开「手机遥控」",e);
                }
                pin=actual[0];
                if(pin.isEmpty())throw new IdentityError("未收到电视证书，请检查电视端版本");
                socket.setSoTimeout(timeout);
                in=new DataInputStream(socket.getInputStream());out=new DataOutputStream(socket.getOutputStream());
            }catch(Exception error){close();if(rejection[0]!=null)throw rejection[0];throw error;}
        }
        public void close(){try{socket.close();}catch(IOException ignored){}}
    }
    private Lan(){}
}
