using System;
using System.Diagnostics;
using System.IO;
using System.Net;
using System.Threading;
using System.Threading.Tasks;
internal sealed class DeskAccess {
    static string Grant(){
        try {
            var store=new LoginStore();
            var state=store.Load();
            if(state==null)return "";
            var session=new LoginSession(state, s=>{try{store.Save(s);return true;}catch{return false;}});
            if(!session.CanPlay)return "";
            if(session.HasAccess && !session.Expired)return state.Access;
            using(var stop=new CancellationTokenSource(13000))
            using(var api=new Probe(stop.Token)){
                return session.Read(api,t=>Task.FromResult(t),stop.Token).GetAwaiter().GetResult();
            }
        }catch{return "";}
    }
    static int Main(string[] args) {
        if(args.Length>1||args.Length==1&&args[0]!="--enable"&&args[0]!="--disable"&&args[0]!="--check")return 2;
        try {
            ServicePointManager.SecurityProtocol=SecurityProtocolType.Tls12;
            string dir=AppDomain.CurrentDomain.BaseDirectory;
            string home=Environment.GetEnvironmentVariable("JAVA_HOME");
            if(String.IsNullOrEmpty(home)||!Path.IsPathRooted(home))return 2;
            string exe=Path.Combine(home,"bin","java.exe");
            var psi=new ProcessStartInfo(exe,"-Xms8m -Xmx96m -XX:+UseSerialGC -Dfile.encoding=UTF-8 -cp desk.jar cn.yingying.tv.DeskLink "+String.Join(" ",args)){
                WorkingDirectory=dir,UseShellExecute=false,CreateNoWindow=true,WindowStyle=ProcessWindowStyle.Hidden,
                RedirectStandardInput=true,RedirectStandardOutput=true,RedirectStandardError=true
            };
            foreach(string key in new[]{"JAVA_TOOL_OPTIONS","_JAVA_OPTIONS","JDK_JAVA_OPTIONS","CLASSPATH"})psi.EnvironmentVariables.Remove(key);
            using(var p=Process.Start(psi)){
                p.BeginErrorReadLine();
                for(string line;(line=p.StandardOutput.ReadLine())!=null;){
                    if(line=="REQUEST_GRANT"&&Array.IndexOf(args,"--check")<0){p.StandardInput.WriteLine(Grant());p.StandardInput.Flush();}
                }
                p.WaitForExit();return p.ExitCode;
            }
        }catch{return 1;}
    }
}
