package cn.yingying.tv;

import java.io.*;
import java.net.*;
import java.util.*;
import java.util.concurrent.TimeUnit;

/** One read-only request to a configured TV. Never print the key, paths or exceptions. */
public final class FollowRead {
    private FollowRead(){}

    private static InetAddress address(String literal)throws IOException{
        String[] fields=literal.split("\\.",-1);
        if(fields.length!=4)throw new IOException();
        byte[] raw=new byte[4];
        for(int i=0;i<4;i++){
            if(!fields[i].matches("0|[1-9][0-9]{0,2}"))throw new IOException();
            int n=Integer.parseInt(fields[i]);
            if(n>255)throw new IOException();
            raw[i]=(byte)n;
        }
        InetAddress target=InetAddress.getByAddress(raw);
        if(!target.isSiteLocalAddress()&&!target.isLoopbackAddress())throw new IOException();
        return target;
    }
    private static LogWire load(File config)throws IOException{
        byte[] key=new byte[32];
        try(DataInputStream input=new DataInputStream(new FileInputStream(config))){
            input.readFully(key);
            if(input.read()!=-1)throw new IOException();
            return new LogWire(key);
        }finally{Arrays.fill(key,(byte)0);}
    }
    private static List<String> pull(LogWire wire,InetAddress target,int port,int timeoutMs)throws Exception{
        long start=System.nanoTime(),budget=TimeUnit.MILLISECONDS.toNanos(timeoutMs);
        byte[] buf=new byte[LogWire.MAX+1];
        try(DatagramSocket socket=new DatagramSocket(0,target.isLoopbackAddress()?target:null)){
            socket.setBroadcast(false);
            socket.connect(target,port);
            for(int attempt=1;attempt<=3&&System.nanoTime()-start<budget;attempt++){
                String query=LogWire.followQuery();
                byte[] ask=wire.askFollow(query);
                socket.send(new DatagramPacket(ask,ask.length,target,port));
                long until=start+budget*attempt/3;
                for(;;){
                    long left=until-System.nanoTime();
                    if(left<=0)break;
                    socket.setSoTimeout((int)Math.max(1,TimeUnit.NANOSECONDS.toMillis(left)));
                    DatagramPacket p=new DatagramPacket(buf,buf.length);
                    try{socket.receive(p);}
                    catch(SocketTimeoutException expired){break;}
                    catch(PortUnreachableException offline){break;}
                    try{return wire.followIds(query,p);}
                    catch(Exception badReply){/* Wrong key, stale or malformed. Keep waiting within the same budget. */}
                }
            }
        }
        throw new SocketTimeoutException();
    }
    static int run(String[] args,int port,int timeoutMs,PrintStream output){
        if(args==null||args.length!=2)return 2;
        try{
            InetAddress target=address(args[1]);
            LogWire wire=load(new File(args[0]));
            List<String> ids=pull(wire,target,port,timeoutMs);
            StringBuilder json=new StringBuilder("{\"v\":1,\"ids\":[");
            for(int i=0;i<ids.size();i++){
                if(i>0)json.append(',');
                json.append('"').append(ids.get(i)).append('"');
            }
            output.println(json.append("]}"));
            return output.checkError()?4:0;
        }catch(Exception unavailable){return 3;}
    }
    public static void main(String[] args){
        int status=run(args,LogWire.PORT,2550,System.out);
        if(status!=0)System.exit(status);
    }
}
