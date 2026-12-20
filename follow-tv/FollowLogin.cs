using System;
using System.Diagnostics;
using System.IO;
using System.Reflection;
using System.Text;
using System.Threading;

[assembly: AssemblyTitle("莹莹卫视 · 登录追剧")]
[assembly: AssemblyProduct("YYTV.FollowLogin")]

internal static class FollowLogin
{
    private static readonly string CindyPath = Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.ProgramFiles), "Cindy", "Cindy.exe");

    private static bool CindyRunning()
    {
        int session;
        using (var self = Process.GetCurrentProcess()) session = self.SessionId;
        var candidates = Process.GetProcessesByName("Cindy");
        try
        {
            foreach (var proc in candidates)
            {
                try { if (proc.SessionId == session && !proc.HasExited) return true; }
                catch (InvalidOperationException) { } // Process exited during enumeration.
            }
            return false;
        }
        finally { foreach (var proc in candidates) proc.Dispose(); }
    }

    private static void StartCindy()
    {
        if (!File.Exists(CindyPath)) return;
        var info = new ProcessStartInfo(CindyPath) {
            UseShellExecute = true,
            WorkingDirectory = Path.GetDirectoryName(CindyPath),
            WindowStyle = ProcessWindowStyle.Minimized
        };
        using (var started = Process.Start(info)) { }
    }

    private static void Mark(string directory)
    {
        Directory.CreateDirectory(directory);
        string flag = Path.Combine(directory, "login.flag");
        string id = Guid.NewGuid().ToString("N");
        string temp = Path.Combine(directory, "login." + id + ".tmp");
        try
        {
            File.WriteAllText(temp, id, new UTF8Encoding(false));
            if (File.Exists(flag)) File.Replace(temp, flag, null);
            else File.Move(temp, flag);
        }
        finally { if (File.Exists(temp)) File.Delete(temp); }
    }

    internal static void Run(string directory, Func<bool> running, Action pause, Action launch)
    {
        Mark(directory);
        // Let the user's existing login items run first. Never alter Cindy's own settings.
        for (int i = 0; i < 15; i++)
        {
            if (running()) return;
            pause();
        }
        if (!running()) launch();
    }

    private static int Main()
    {
        try
        {
            bool first;
            using (var guard = new Mutex(false, @"Local\YYTV.FollowLogin", out first))
            {
                if (!first) return 0;
                string root = Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData);
                if (String.IsNullOrEmpty(root)) return 1;
                Run(Path.Combine(root, "YingYingTV-Community", "追剧"), CindyRunning, () => Thread.Sleep(1000), StartCindy);
            }
            return 0;
        }
        catch (Exception) { return 1; }
    }
}
