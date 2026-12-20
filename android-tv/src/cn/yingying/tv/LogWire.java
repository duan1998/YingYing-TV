package cn.yingying.tv;

import java.io.*;
import java.net.*;
import java.security.*;
import java.util.*;
import java.util.regex.Pattern;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/** Read-only diagnostics and a separate, bounded snapshot of manually followed IDs. */
public final class LogWire {
    static final int PORT=37942, MAX=1200, WINDOW=192, BATCH=9;
    static final Pattern EVENT=Pattern.compile("BOOT|OPEN|PLAYLIST|FETCH_FAIL|SEG_START|SEG_HTTP|SEG_RETRY|SEG_FAIL|SEG_OK|SEG_CLOSE|PREPARED|FRAME|PLAYER_ERROR|STALL|FALLBACK|STOP|PAIR_READY|PAIR_ERROR|PAIR_OK|CRASH|IDLE");
    private static final Pattern RECORD=Pattern.compile("[0-9]{13}\\|[0-9a-f]{16}\\|[1-9][0-9]{0,8}\\|[A-Z_]{2,16}(?:\\|-?[0-9]{1,10}){4}");
    private static final Pattern REQUEST=Pattern.compile("[0-9a-f]{32}:(?:-|[0-9a-f]{16}:[1-9][0-9]{0,8})");
    static final int FOLLOW_LIMIT=30;
    private static final Pattern FOLLOW=Pattern.compile("FOLLOW1:[0-9a-f]{32}");
    private static final Pattern ID=Pattern.compile("[0-9a-f]{32}");
    private static final SecureRandom RNG=new SecureRandom();
    private final SecretKeySpec requestKey,answerKey;
    LogWire(byte[] key) {
        if(key.length!=32)throw new IllegalArgumentException();
        requestKey=new SecretKeySpec(key,0,16,"AES");
        answerKey=new SecretKeySpec(key,16,16,"AES");
    }
    static String randomId(int bytes){
        byte[] x=new byte[bytes];RNG.nextBytes(x);
        StringBuilder id=new StringBuilder();
        for(byte b:x)id.append(Character.forDigit((b>>4)&15,16)).append(Character.forDigit(b&15,16));
        return id.toString();
    }
    static boolean record(String line){
        if(line!=null&&line.length()<=119&&line.matches("[0-9]{13}\\|[0-9a-f]{16}\\|[1-9][0-9]{0,8}\\|REDIRECT\\|.*"))
            return RedirectInfo.valid(line.substring(line.indexOf("REDIRECT|")));
        if(line==null||line.length()>105||!RECORD.matcher(line).matches())return false;
        String[] fields=line.split("\\|");
        if(!EVENT.matcher(fields[3]).matches())return false;
        try{for(int i=4;i<8;i++)Integer.parseInt(fields[i]);}catch(NumberFormatException e){return false;}
        return true;
    }
    static String cursor(String line){
        String[] parts=line.split("\\|");return parts[1]+":"+parts[2];
    }
    static int errorKind(Throwable e){
        if(e instanceof SocketTimeoutException)return -1;
        if(e instanceof UnknownHostException)return -2;
        if(e instanceof javax.net.ssl.SSLException || e instanceof GeneralSecurityException)return -3;
        if(e instanceof ConnectException||e instanceof NoRouteToHostException)return -4;
        if(e instanceof SocketException||e instanceof EOFException)return -5;
        if(e instanceof IOException)return -6;
        return -7;
    }
    private byte[] seal(String text,SecretKeySpec key)throws Exception{
        byte[] iv=new byte[12];RNG.nextBytes(iv);
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.ENCRYPT_MODE,key,new GCMParameterSpec(128,iv));
        byte[] body=c.doFinal(text.getBytes("US-ASCII"));
        if(body.length+12>MAX)throw new IOException();
        byte[] packet=Arrays.copyOf(iv,12+body.length);System.arraycopy(body,0,packet,12,body.length);
        return packet;
    }
    private String open(DatagramPacket data,SecretKeySpec key)throws Exception{
        if(data.getLength()<29||data.getLength()>MAX)throw new IOException();
        Cipher c=Cipher.getInstance("AES/GCM/NoPadding");
        c.init(Cipher.DECRYPT_MODE,key,new GCMParameterSpec(128,data.getData(),data.getOffset(),12));
        return new String(c.doFinal(data.getData(),data.getOffset()+12,data.getLength()-12),"US-ASCII");
    }
    byte[] ask(String query)throws Exception{
        if(!REQUEST.matcher(query).matches())throw new IOException();
        return seal(query,requestKey);
    }
    String query(DatagramPacket data)throws Exception{
        if(data.getLength()>100)throw new IOException();
        String s=open(data,requestKey);
        if(!REQUEST.matcher(s).matches()&&!FOLLOW.matcher(s).matches())throw new IOException();
        return s;
    }
    static String followQuery(){return "FOLLOW1:"+randomId(16);}
    byte[] askFollow(String query)throws Exception{
        if(!FOLLOW.matcher(query).matches())throw new IOException();
        return seal(query,requestKey);
    }
    private static void checkIds(List<String> ids)throws IOException{
        if(ids==null||ids.size()>FOLLOW_LIMIT)throw new IOException();
        Set<String> unique=new HashSet<>();
        for(String id:ids)if(id==null||!ID.matcher(id).matches()||!unique.add(id))throw new IOException();
    }
    // One authenticated datagram or none. An unavailable or oversized catalogue
    // must not be mistaken for a complete, intentionally empty list.
    byte[] followAnswer(String query,List<String> ids)throws Exception{
        if(!FOLLOW.matcher(query).matches())throw new IOException();
        checkIds(ids);
        StringBuilder out=new StringBuilder(query).append(':').append(ids.size());
        for(String id:ids)out.append(':').append(id);
        return seal(out.toString(),answerKey);
    }
    List<String> followIds(String query,DatagramPacket data)throws Exception{
        if(!FOLLOW.matcher(query).matches())throw new IOException();
        String message=open(data,answerKey);
        if(!message.startsWith(query+":"))throw new IOException();
        String[] fields=message.substring(query.length()+1).split(":",-1);
        if(!fields[0].equals(Integer.toString(fields.length-1)))throw new IOException();
        List<String> ids=Arrays.asList(fields).subList(1,fields.length);
        checkIds(ids);
        return ids;
    }
    byte[] answer(String query,List<String> log)throws Exception{
        if(!REQUEST.matcher(query).matches())throw new IOException();
        String id=query.substring(33);
        int begin=0;
        if(!id.equals("-"))for(int i=log.size()-1;i>=0;i--){
            if(record(log.get(i))&&id.equals(cursor(log.get(i)))){begin=i+1;break;}
        }
        StringBuilder out=new StringBuilder(query);
        for(int i=begin;i<log.size()&&i<begin+BATCH;i++){
            if(!record(log.get(i)))throw new IOException();
            out.append('\n').append(log.get(i));
        }
        return seal(out.toString(),answerKey);
    }
    List<String> rows(String query,DatagramPacket data)throws Exception{
        String[] lines=open(data,answerKey).split("\n",-1);
        if(lines.length>BATCH+1||!lines[0].equals(query))throw new IOException();
        List<String> list=new ArrayList<>();
        for(int i=1;i<lines.length;i++){
            if(!record(lines[i]))throw new IOException();
            list.add(lines[i]);
        }
        return list;
    }
    interface Records {
        List<String> read();
        void seen(String id);
        default List<String> follows(){return null;}
    }
    /** Starts and stops with the TV Activity. Packet handling is read-only. */
    static final class Endpoint implements Closeable,Runnable {
        private final LogWire wire;
        private final Records records;
        private final DatagramSocket socket;
        private final LinkedHashSet<String> recent=new LinkedHashSet<>();
        private final boolean test;
        Endpoint(LogWire wire,Records records,boolean test)throws IOException{
            this.wire=wire;this.records=records;this.test=test;
            socket=new DatagramSocket(test?0:PORT,InetAddress.getByName(test?"127.0.0.1":"0.0.0.0"));
        }
        int port(){return socket.getLocalPort();}
        public void close(){socket.close();}
        public void run(){
            byte[] buf=new byte[110];
            while(!socket.isClosed()){
                try{
                    DatagramPacket p=new DatagramPacket(buf,buf.length);
                    socket.receive(p);
                    InetAddress peer=p.getAddress();
                    if(!(peer instanceof Inet4Address)||!(test?peer.isLoopbackAddress():peer.isSiteLocalAddress()))continue;
                    String q=wire.query(p);
                    if(!recent.add(q))continue;
                    if(recent.size()>128)recent.remove(recent.iterator().next());
                    if(FOLLOW.matcher(q).matches()){
                        List<String> ids=records.follows();
                        if(ids==null)continue;
                        byte[] reply=wire.followAnswer(q,ids);
                        socket.send(new DatagramPacket(reply,reply.length,peer,p.getPort()));
                        continue;
                    }
                    List<String> snapshot=records.read();
                    if(!q.startsWith("a104d1a60001")){
                        snapshot=new ArrayList<>(snapshot);
                        for(Iterator<String> it=snapshot.iterator();it.hasNext();)
                            if(it.next().contains("|REDIRECT|"))it.remove();
                    }
                    byte[] data=wire.answer(q,snapshot);
                    socket.send(new DatagramPacket(data,data.length,peer,p.getPort()));
                    if(!snapshot.isEmpty()&&q.substring(33).equals(cursor(snapshot.get(snapshot.size()-1))))
                        records.seen(q.substring(33));
                }catch(Exception rejected){if(socket.isClosed())return;}
            }
        }
    }
}
