package cn.yingying.tv;

import java.io.*;
import java.net.*;
import java.security.GeneralSecurityException;
import java.nio.channels.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;

/** Private Windows companion. Only outbound requests, no account access or remote commands. */
public final class Collector {
    static final long RETENTION=7L*86400000;
    private static final String REPORT="最新诊断.txt", STATE="连接状态.txt";
    private static final String WAIT="等待投影仪打开莹莹卫视，收到电视记录后将自动生成诊断。";
    private static final String DISABLED="已暂停接收。使用 --enable 可恢复接收。";
    private static InetAddress configuredTarget()throws IOException{
        String input=System.getenv("YY_TV_IP");
        if(input==null||!input.matches("(?:[0-9]{1,3}[.]){3}[0-9]{1,3}"))throw new IOException("Set YY_TV_IP to the local TV's IPv4 address");
        for(String part:input.split("[.]"))if(Integer.parseInt(part)>255)throw new IOException("Invalid address");
        InetAddress ip=InetAddress.getByName(input);
        if(!(ip instanceof Inet4Address)||!ip.isSiteLocalAddress()||!input.equals(ip.getHostAddress()))
            throw new IOException("Use a private IPv4 address");
        return ip;
    }
    static void write(Path path,String text,boolean readable)throws IOException{
        Path tmp=Files.createTempFile(path.getParent(),".yy-",".tmp");
        try{
            String s=readable?"\uFEFF"+text.replace("\r\n","\n").replace("\n","\r\n")+"\r\n":text;
            Files.write(tmp,s.getBytes(StandardCharsets.UTF_8));
            try{Files.move(tmp,path,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);}
            catch(AtomicMoveNotSupportedException e){Files.move(tmp,path,StandardCopyOption.REPLACE_EXISTING);}
        }finally{Files.deleteIfExists(tmp);}
    }
    private static String stamp(long at){
        return new SimpleDateFormat("yyyy-MM-dd HH:mm:ss",Locale.CHINA).format(new Date(at));
    }
    static final class Archive {
        private final Path raw,report;
        private LinkedHashMap<String,String> rows=new LinkedHashMap<>();
        private String cursor="-";
        private boolean dirty;
        Archive(Path root)throws IOException{
            Files.createDirectories(root);
            raw=root.resolve("events.txt");report=root.resolve(REPORT);
            if(Files.isRegularFile(raw)){
                try(BufferedReader in=Files.newBufferedReader(raw,StandardCharsets.UTF_8)){
                    String line;
                    while((line=in.readLine())!=null){
                        if(LogWire.record(line))put(rows,line);else dirty=true;
                    }
                }
            }
            dirty=true;merge(Collections.emptyList());
        }
        String cursor(){return cursor;}
        List<String> entries(){return new ArrayList<>(rows.values());}
        private static void put(LinkedHashMap<String,String> out,String line){
            out.putIfAbsent(LogWire.cursor(line),line);
            while(out.size()>2000)out.remove(out.keySet().iterator().next());
        }
        synchronized void merge(List<String> incoming)throws IOException{
            LinkedHashMap<String,String> next=new LinkedHashMap<>();
            long now=System.currentTimeMillis();
            for(List<String> items:Arrays.asList(entries(),incoming)){
                for(String line:items){
                    if(!LogWire.record(line))continue;
                    long age=now-Long.parseLong(line.substring(0,13));
                    if(age<RETENTION&&age>=-86400000L)put(next,line);
                }
            }
            String tail="-";
            for(String id:next.keySet())tail=id;
            if(dirty||!rows.equals(next)||!Files.exists(raw)||!Files.exists(report)){
                dirty=true;
                List<String> data=new ArrayList<>(next.values());
                StringBuilder out=new StringBuilder("莹莹卫视  /  电视播放诊断\n\n");
                if(data.isEmpty())out.append(WAIT);
                else{
                    out.append(LogReport.summary(data)).append("\n\n最近的电视记录（按发生顺序）\n");
                    for(int i=Math.max(0,data.size()-100);i<data.size();i++)
                        out.append(LogReport.explain(data.get(i))).append('\n');
                }
                out.append("\n连接情况见「连接状态」。记录保留 7 天，最多 2000 条。");
                write(raw,data.isEmpty()?"":String.join("\n",data)+"\n",false);
                write(report,out.toString(),true);
                dirty=false;
            }
            rows=next;cursor=tail;
        }
    }
    private static final class Page {
        final InetAddress address;
        final List<String> rows;
        Page(InetAddress address,List<String> rows){this.address=address;this.rows=rows;}
    }
    private static Page page(LogWire wire,String cursor,InetAddress local,InetAddress target,int port,int timeout,boolean discovery)throws Exception{
        String query="a104d1a60001"+LogWire.randomId(10)+":"+cursor;
        byte[] req=wire.ask(query);
        try(DatagramSocket socket=new DatagramSocket(0,local)){
            socket.setBroadcast(discovery);
            if(!discovery)socket.connect(target,port);
            socket.send(new DatagramPacket(req,req.length,target,port));
            long end=System.nanoTime()+timeout*1000000L;
            byte[] buf=new byte[LogWire.MAX+1];
            for(int tries=0;tries<12;tries++){
                long left=end-System.nanoTime();
                if(left<=0)break;
                socket.setSoTimeout((int)Math.max(1,left/1000000L));
                DatagramPacket packet=new DatagramPacket(buf,buf.length);
                socket.receive(packet);
                if(packet.getPort()!=port||!(packet.getAddress() instanceof Inet4Address))continue;
                if(discovery&&(!packet.getAddress().isSiteLocalAddress()||!sameSubnet(local,packet.getAddress())))continue;
                try{return new Page(packet.getAddress(),wire.rows(query,packet));}
                catch(Exception invalid){/* Ignore packets not authenticated for this particular request. */}
            }
            throw new SocketTimeoutException();
        }
    }
    static int pull(LogWire wire,Archive archive,InetAddress local,InetAddress target,int port,int timeout)throws Exception{
        int count=0;
        String cursor=archive.cursor();
        for(int i=0;i<LogWire.WINDOW/LogWire.BATCH+4;i++){
            Page received=page(wire,cursor,local,target,port,timeout,false);
            List<String> data=received.rows;
            if(data.isEmpty())break;
            archive.merge(data);
            count+=data.size();
            String last=LogWire.cursor(data.get(data.size()-1));
            if(last.equals(cursor))break;
            cursor=last; // Follow up only after the page is durable, including a final acknowledgement.
        }
        return count;
    }
    private static boolean sameSubnet(InetAddress local,InetAddress target){
        byte[] a=local.getAddress(),b=target.getAddress();
        return a[0]==b[0]&&a[1]==b[1]&&a[2]==b[2];
    }
    private static InterfaceAddress home(InetAddress target)throws SocketException{
        Enumeration<NetworkInterface> interfaces=NetworkInterface.getNetworkInterfaces();
        while(interfaces!=null&&interfaces.hasMoreElements()){
            NetworkInterface n=interfaces.nextElement();
            if(n.isLoopback()||!n.isUp()||n.isVirtual())continue;
            for(InterfaceAddress a:n.getInterfaceAddresses())
                if(a.getAddress() instanceof Inet4Address&&a.getNetworkPrefixLength()==24&&
                   a.getAddress().isSiteLocalAddress()&&sameSubnet(a.getAddress(),target))return a;
        }
        return null;
    }
    private static void status(Path root,String state,long last)throws IOException{
        write(root.resolve(STATE),"莹莹卫视  /  电视日志\n\n"+state+"\n检查时间  "+stamp(System.currentTimeMillis())+
            (last>0?"\n本次运行最近连接  "+stamp(last):"")+
            "\n\n电视应用在前台时自动同步，电脑离线时由电视暂存。\n无需打开手机遥控，也无需输入配对码。",true);
    }
    private static void run(Path svc,Path root,boolean once)throws Exception{
        Path pause=svc.resolve("paused");
        Archive archive=new Archive(root);
        byte[] config=Files.readAllBytes(svc.resolve("link.bin"));
        LogWire wire=new LogWire(config);
        Arrays.fill(config,(byte)0);
        InetAddress target=configuredTarget();
        int missed=0;
        long last=0,search=0,written=0,pruned=0;
        String old="";
        do{
            if(Files.exists(pause)){status(root,DISABLED,last);return;}
            String state;
            boolean connected=false;
            long now=System.currentTimeMillis();
            try{
                if(now-pruned>=3600000L||now<pruned){
                    archive.merge(Collections.emptyList());
                    pruned=now;
                }
                InterfaceAddress a=home(target);
                if(a==null)state="未连接家庭局域网，已停止发送请求。";
                else{
                    InetAddress local=a.getAddress();
                    try{
                        // An authenticated local broadcast only after repeated misses, for DHCP address changes.
                        if(!once&&missed>=3&&a.getBroadcast()!=null&&now-search>=180000L){
                            search=now;
                            target=page(wire,archive.cursor(),local,a.getBroadcast(),LogWire.PORT,1600,true).address;
                        }
                        pull(wire,archive,local,target,LogWire.PORT,1600);
                        connected=true;last=System.currentTimeMillis();missed=0;
                        state="已连接投影仪，正在同步电视记录。";
                    }catch(GeneralSecurityException|SocketException|SocketTimeoutException e){
                        missed++;
                        state="接收器运行中，等待电视应用连接。";
                    }
                }
            }catch(IOException e){
                state="写入记录或访问网络失败，将自动重试。";
            }catch(Exception e){state="本次同步未完成，将自动重试。";}
            if(!old.equals(state)||now-written>=60000L||now<written||once){
                try{status(root,state,last);old=state;written=now;}catch(IOException busy){old="";}
            }
            if(once){System.out.println(connected?"ONLINE":"WAITING");break;}
            for(int i=0;i<(connected?5:15)&&!Files.exists(pause);i++)Thread.sleep(1000);
        }while(true);
    }
    public static void main(String[] args)throws Exception{
        Path home=Paths.get(System.getenv("LOCALAPPDATA"),"YingYing-TV");
        Path svc=home.resolve("diagnostics"),root=home.resolve("logs");
        Files.createDirectories(svc);
        Files.createDirectories(root);
        Path pause=svc.resolve("paused");
        String action=args.length==0?"":args[0];
        if("--disable".equals(action)){
            write(pause,"paused",false);status(root,DISABLED,0);return;
        }
        if("--enable".equals(action))Files.deleteIfExists(pause);
        if(Files.exists(pause)){status(root,DISABLED,0);return;}
        try(FileChannel f=FileChannel.open(svc.resolve("receiver.lock"),StandardOpenOption.CREATE,StandardOpenOption.WRITE);
            FileLock lock=f.tryLock()){
            if(lock!=null){
                try{run(svc,root,"--once".equals(action));}
                catch(Exception ex){status(root,"未能启动接收器，请检查本机配置和日志文件。",0);throw ex;}
            }
        }
    }
}
