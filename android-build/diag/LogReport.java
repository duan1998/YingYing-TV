package cn.yingying.tv;

import java.text.SimpleDateFormat;
import java.util.*;
import java.util.regex.*;

/** Offline formatter for the fixed numeric TV diagnostic schema. No raw values from
 * unrecognized records, paths, exception messages, or session identifiers are printed. */
public final class LogReport {
    private LogReport(){}
    private enum Kind {
        BOOT, OPEN, PLAYLIST, FETCH_FAIL,
        SEG_START, SEG_HTTP, SEG_RETRY, SEG_FAIL, SEG_OK, SEG_CLOSE,
        PREPARED, FRAME, PLAYER_ERROR, STALL, FALLBACK, STOP,
        PAIR_READY, PAIR_ERROR, PAIR_OK, CRASH, IDLE
    }
    private static final String NUM="\\|(-?[0-9]{1,10})";
    private static final Pattern LINE=Pattern.compile(
        "([0-9]{13})\\|([0-9a-f]{16})\\|([1-9][0-9]{0,8})\\|([A-Z_]{2,16})"+NUM+NUM+NUM+NUM);
    private static final class Event {
        final String session;
        final Kind kind;
        final long time,seq;
        final int a,b,c,d,order;
        Event(Matcher m,int order){
            time=Long.parseLong(m.group(1));session=m.group(2);seq=Long.parseLong(m.group(3));
            kind=Kind.valueOf(m.group(4));
            a=Integer.parseInt(m.group(5));b=Integer.parseInt(m.group(6));
            c=Integer.parseInt(m.group(7));d=Integer.parseInt(m.group(8));
            this.order=order;
        }
        boolean after(Event e){
            if(e==null)return true;
            if(session.equals(e.session))return seq>e.seq;
            return time!=e.time?time>e.time:order>e.order;
        }
        boolean problem(){
            return kind==Kind.FETCH_FAIL||kind==Kind.PLAYER_ERROR||kind==Kind.STALL||
                   kind==Kind.SEG_FAIL||kind==Kind.SEG_RETRY||
                   (kind==Kind.SEG_HTTP&&(b<0||b>=400))||(kind==Kind.SEG_CLOSE&&b<0)||
                   kind==Kind.PAIR_ERROR||kind==Kind.CRASH;
        }
    }
    private static Event parse(String line,int order){
        if(line==null||line.length()>105)return null;
        Matcher m=LINE.matcher(line);
        if(!m.matches())return null;
        try{
            return new Event(m,order);
        }catch(IllegalArgumentException invalid){return null;}
    }
    private static String when(Event e){
        return new SimpleDateFormat("MM-dd HH:mm:ss.SSS",Locale.ROOT).format(new Date(e.time));
    }
    private static String quality(int n){return n==0?"原画":n>0?n+"P":"未知画质";}
    private static String episode(int n){return n>0?"第 "+n+" 集":"集序号未知";}
    private static String duration(int n){return n<0?"":"，耗时 "+n+" 毫秒";}
    private static String size(Event e){return e.a>0&&e.b>0?" "+e.a+"×"+e.b:"";}
    private static String reason(int n){
        switch(n){
            case -1:return "超时";
            case -2:return "DNS 解析失败";
            case -3:return "TLS 连接失败";
            case -4:return "连接被拒绝或没有可用路由";
            case -5:return "连接中断或提前结束";
            case -6:return "其他读写错误";
            case -7:return "其他异常";
            case -8:return "地址检查未通过";
            case -9:return "百度授权已过期";
            case -10:return "网盘接口返回错误";
            case -11:return "跳转次数过多";
            case -12:return "没有收到跳转地址";
            case -13:return "跳转地址格式无效";
            case -14:return "跳转协议或端口未获确认";
            case -15:return "跳转域名未获确认";
            default:return "未分类异常";
        }
    }
    private static String segment(Event e,String action){
        String status=e.b<0?"，"+reason(e.b):e.b>=100&&e.b<=599?"，HTTP "+e.b:"";
        String extra=e.kind==Kind.SEG_OK&&e.d>0?"，"+e.d+" 字节":
            e.d>0&&e.kind!=Kind.SEG_OK?"，第 "+e.d+" 次尝试":"";
        return "分片 "+e.a+" "+action+status+duration(e.c)+extra;
    }
    private static String downloaded(Event e){
        return e.d>0?"，已验证原画数据 "+e.d+" KiB":"";
    }
    private static String describe(Event e){
        switch(e.kind){
            case BOOT:return "应用启动，版本号 "+e.a+"，Android API "+e.b;
            case OPEN:return episode(e.b)+"，请求 "+quality(e.a);
            case PLAYLIST:return e.a==0?"已取得网盘原文件播放地址"+duration(e.c):
                    "已取得 "+quality(e.a)+" 清单，共 "+e.b+" 个分片"+duration(e.c);
            case FETCH_FAIL:return (e.b==0?"请求原文件失败，":"请求 "+quality(e.b)+" 播放清单失败，")+reason(e.a)+duration(e.c);
            case SEG_START:return segment(e,"开始请求");
            case SEG_HTTP:return segment(e,"收到响应");
            case SEG_RETRY:return segment(e,"重试");
            case SEG_FAIL:return segment(e,"请求失败");
            case SEG_OK:return segment(e,"已读取");
            case SEG_CLOSE:return segment(e,"连接关闭");
            case PREPARED:return "播放器已准备"+size(e)+duration(e.c)+downloaded(e);
            case FRAME:return "已出首帧"+size(e)+duration(e.c)+downloaded(e);
            case PLAYER_ERROR:return "播放器错误，主码 "+e.a+"，附加码 "+e.b+downloaded(e);
            case STALL:return quality(e.a)+" 播放停滞"+(e.b==1?"，开始时已准备":e.b==0?"，开始时尚未准备":"")+duration(e.c)+downloaded(e);
            case FALLBACK:return "尝试从 "+quality(e.a)+" 切换到 "+quality(e.b);
            case STOP:return "播放停止"+(e.a==1?"，曾出画":e.a==0?"，未出画":"")+
                (e.d>0?"，原画首块 "+e.d+" 毫秒，下载 "+e.b+" KiB，缓存复用 "+e.c+" KiB":"");
            case PAIR_READY:return "手机配对已就绪";
            case PAIR_ERROR:return "手机配对异常，"+reason(e.a);
            case PAIR_OK:return "手机配对成功";
            case CRASH:return "应用崩溃，"+reason(e.a)+(e.b>0?"，代码第 "+e.b+" 行":"");
            case IDLE:return "应用空闲";
            default:return "无效记录";
        }
    }
    public static String explain(String line){
        if(line!=null&&line.contains("|REDIRECT|")&&LogWire.record(line)){
            String[] parts=line.split("\\|");
            String date=new SimpleDateFormat("MM-dd HH:mm:ss.SSS",Locale.ROOT).format(new Date(Long.parseLong(parts[0])));
            return date+"  分片 "+parts[4]+" 跳转  "+parts[7]+"  "+parts[8]+"  "+
                ("-1".equals(parts[6])?"默认端口":"端口 "+parts[6])+"  "+reason(Integer.parseInt(parts[5]));
        }
        Event e=parse(line,0);
        return e==null?"无效记录":when(e)+"  "+describe(e);
    }

    private static final class Attempt {
        final Event open;
        Event playlist,prepared,frame,stop,error,fallback,recovered,crash;
        Attempt(Event open){this.open=open;}
        void accept(Event e){
            if(e.problem()){
                error=e;recovered=null;
            }
            switch(e.kind){
                case PLAYLIST:playlist=e;break;
                case PREPARED:prepared=e;break;
                case FRAME:frame=e;break;
                case SEG_OK:
                    if(error!=null&&error.a==e.a&&(error.kind==Kind.SEG_HTTP||error.kind==Kind.SEG_CLOSE||
                        error.kind==Kind.SEG_RETRY||error.kind==Kind.SEG_FAIL))recovered=e;
                    break;
                case STOP:stop=e;break;
                case CRASH:crash=e;break;
                case FALLBACK:fallback=e;break;
                default:break;
            }
        }
        String state(){
            String end=stop!=null?"已停止，":crash!=null?"应用已崩溃，":"";
            if(frame!=null){
                String label=error==null?"已出画":frame.after(error)?"异常后已出画":"出画后发生异常";
                return end+label+size(frame)+(frame.c<0?"":"，首帧耗时 "+frame.c+" 毫秒");
            }
            if(stop!=null&&stop.a==1)return end+"曾出画";
            if(stop!=null&&stop.a==0)return end+"未出画";
            String step=prepared!=null?"播放器已准备，":playlist!=null?"已取得播放清单，":"";
            return end+step+"未记录首帧";
        }
        String latest(){
            String qualityInfo=playlist==null?"":"，实际 "+quality(playlist.a);
            if(fallback!=null&&fallback.after(playlist))qualityInfo+="，尝试切换到 "+quality(fallback.b);
            return "最近播放  "+when(open)+"  "+describe(open)+qualityInfo+"\n"+state();
        }
        String issue(boolean current){
            String label=current?"本次异常":"此前播放异常";
            String context=current?"":episode(open.b)+"，";
            String recovery=recovered==null?"":"，该分片随后已读取";
            if(!current){
                if(frame!=null&&frame.after(error))recovery+="，随后已出画";
                else if(stop!=null&&stop.a==0&&frame==null)recovery+="，停止前未出画";
                else if(frame!=null)recovery+="，异常前曾出画";
            }
            return label+"  "+when(error)+"  "+context+describe(error)+recovery;
        }
    }

    public static String summary(List<String> lines){
        Map<String,TreeMap<Long,Event>> sessions=new LinkedHashMap<>();
        int order=0;
        if(lines!=null)for(String line:lines){
            Event e=parse(line,order++);
            if(e!=null)sessions.computeIfAbsent(e.session,k->new TreeMap<>()).putIfAbsent(e.seq,e);
        }
        if(sessions.isEmpty())return "暂无有效诊断记录";
        List<Attempt> attempts=new ArrayList<>();
        Attempt latest=null,previous=null;
        Event pairing=null,pairIssue=null,crash=null,unassigned=null;
        for(TreeMap<Long,Event> session:sessions.values()){
            Attempt current=null;
            for(Event e:session.values()){
                switch(e.kind){
                    case BOOT:current=null;break;
                    case OPEN:
                        current=new Attempt(e);
                        attempts.add(current);
                        if(latest==null||e.after(latest.open))latest=current;
                        break;
                    case PAIR_READY:case PAIR_OK:case PAIR_ERROR:
                        if(e.after(pairing))pairing=e;
                        if(e.kind==Kind.PAIR_ERROR&&e.after(pairIssue))pairIssue=e;
                        break;
                    case CRASH:
                        if(e.after(crash))crash=e;
                        if(current!=null)current.accept(e);
                        current=null;break;
                    default:
                        if(current!=null){
                            current.accept(e);
                            if(e.kind==Kind.STOP)current=null;
                        }else if(e.problem()&&e.after(unassigned))unassigned=e;
                        break;
                }
            }
        }
        // A STOP, new OPEN, crash or application restart ends an attempt. Never
        // treat a first frame from another attempt as recovery from this one's error.
        for(Attempt attempt:attempts)if(attempt!=latest&&attempt.error!=null&&
            (previous==null||attempt.error.after(previous.error)))previous=attempt;
        List<String> result=new ArrayList<>();
        result.add(latest==null?"未记录播放请求":latest.latest());
        if(latest!=null&&latest.error!=null)result.add(latest.issue(true));
        if(previous!=null)result.add(previous.issue(false));
        if(unassigned!=null&&(latest==null||unassigned.after(latest.open)))
            result.add("未关联播放的异常  "+when(unassigned)+"  "+describe(unassigned));
        if(pairIssue!=null&&pairIssue!=pairing)result.add(when(pairIssue)+"  "+describe(pairIssue));
        if(pairing!=null)result.add(when(pairing)+"  "+describe(pairing));
        if(crash!=null&&(latest==null||crash!=latest.crash)&&(previous==null||crash!=previous.crash))
            result.add(when(crash)+"  "+describe(crash));
        return String.join("\n",result);
    }
}
