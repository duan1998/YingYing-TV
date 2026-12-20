using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Text;
using System.Threading;
using System.Web.Script.Serialization;

namespace YYTV.FamilyOwner
{
    // Only numeric IDs go into the receipt file. No names, account data or raw reports.
    internal static class FaultInbox
    {
        static readonly JavaScriptSerializer Json = new JavaScriptSerializer();
        static readonly string FileName = Path.Combine(AppDomain.CurrentDomain.BaseDirectory, "alert-receipts.json");
        static readonly UTF8Encoding Utf8 = new UTF8Encoding(false);

        static string Pending(OwnerState state, HashSet<long> seen)
        {
            if (!state.supportsFaults) throw new InvalidDataException();
            var items = state.devices.Where(d => d.auto == true).SelectMany(d =>
                (d.faults ?? new Fault[0]).Where(f => f.Valid() && !seen.Contains(f.id))
                .Select(f => new { id = f.id, device = d.id, at = f.at, version = Release.Label(f.version),
                                   counts = f.counts, summary = f.Display })).OrderBy(f => f.id).ToArray();
            return Json.Serialize(new { items });
        }

        static HashSet<long> Read(string file)
        {
            if (!File.Exists(file)) return new HashSet<long>();
            if (new FileInfo(file).Length > 100000) throw new InvalidDataException();
            var data = Json.Deserialize<long[]>(File.ReadAllText(file, Utf8));
            if (data == null || data.Length > 4096 || data.Any(x => x <= 0)) throw new InvalidDataException();
            return new HashSet<long>(data);
        }

        static int Ack(string file, string csv)
        {
            var ids = csv.Split(',');
            long value;
            if (ids.Length > 288 || ids.Any(id => !Int64.TryParse(id, out value) || value <= 0 || value.ToString() != id))
                throw new InvalidDataException();
            var data = Read(file);
            data.UnionWith(ids.Select(Int64.Parse));
            string tmp = file + "." + Guid.NewGuid().ToString("N");
            try {
                File.WriteAllText(tmp, Json.Serialize(data.OrderByDescending(x => x).Take(4096).ToArray()), Utf8);
                if (File.Exists(file)) File.Replace(tmp, file, null);
                else File.Move(tmp, file);
            } finally { if (File.Exists(tmp)) File.Delete(tmp); }
            return ids.Length;
        }

        static void Test()
        {
            string tmp = Path.Combine(Path.GetTempPath(), Guid.NewGuid().ToString("N") + ".json");
            try {
                var issue = new Fault { id=12, sdk=28, at=1700000000, version=32, counts=new Dictionary<string,int>{{"STALL",2}} };
                var d = new Device { id=44, member="never included", auto=false, faults=new[]{ issue } };
                var state = new OwnerState { supportsFaults=true, devices=new[]{ d } };
                string empty = "{\"items\":[]}";
                if (Pending(state,Read(tmp)) != empty) throw new Exception();
                d.auto = true;
                string peek = Pending(state,Read(tmp));
                if (!peek.Contains("STALL") || peek.Contains(d.member) || peek != Pending(state,Read(tmp))) throw new Exception();
                Ack(tmp,"11,13");
                if (Pending(state,Read(tmp)) != peek) throw new Exception();
                Ack(tmp,"12");
                if (Pending(state,Read(tmp)) != empty || Read(tmp).Count != 3) throw new Exception();
                try { Ack(tmp,"14,x"); throw new Exception(); } catch(InvalidDataException) {}
                if (Read(tmp).Contains(14)) throw new Exception();
            } finally { if (File.Exists(tmp)) File.Delete(tmp); }
        }

        static int Main(string[] args)
        {
            try {
                Console.OutputEncoding = Utf8;
                ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
                if (args.Length == 1 && args[0] == "--check") { Test(); Console.WriteLine("PASS inbox"); return 0; }
                using (var gate = new Mutex(false, @"Local\YYTV-FaultInbox-Receipts")) {
                    if (!gate.WaitOne(2000)) return 3;
                    try {
                        if (args.Length == 1 && args[0] == "--peek")
                            Console.WriteLine(Pending(OwnerApi.Load().State(),Read(FileName)));
                        else if (args.Length == 2 && args[0] == "--ack")
                            Console.WriteLine(Json.Serialize(new { acknowledged=Ack(FileName,args[1]) }));
                        else return 1;
                    } finally { gate.ReleaseMutex(); }
                }
                return 0;
            } catch { Console.Error.WriteLine("Family alert check unavailable"); return 3; }
        }
    }
}
