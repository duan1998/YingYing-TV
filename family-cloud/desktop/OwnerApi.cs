using System;
using System.Collections.Generic;
using System.ComponentModel;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Cache;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Text.RegularExpressions;
using System.Web.Script.Serialization;

namespace YYTV.FamilyOwner
{
    // Only the data used on screen is deserialized into the view model.
    public sealed class OwnerState
    {
        public Device[] devices { get; set; }
        public Release release { get; set; }
        public Notice notice { get; set; }
        public bool supportsFaults { get; set; }
        public bool supportsWatch { get; set; }

    }

    // Keep private link text and PINs out of the notice and invitation fields.
    internal static class PrivateText
    {
        internal static readonly Regex Code = new Regex(@"(?:提取码|提取密码|访问码|密码)\s*[:：]?\s*([A-Za-z0-9]{4})(?![A-Za-z0-9])");
        internal static bool Sensitive(string text)
        {
            return !String.IsNullOrEmpty(text) && (text.IndexOf("pan.baidu.com", StringComparison.OrdinalIgnoreCase) >= 0 ||
                text.IndexOf("?pwd=", StringComparison.OrdinalIgnoreCase) >= 0 || Code.IsMatch(text));
        }
    }


    public sealed class Device : INotifyPropertyChanged
    {
        public long id { get; set; }
        public long profile { get; set; }
        public string member { get; set; }
        public int version { get; set; }
        public long seen { get; set; }
        public Report report { get; set; }
        public long reported { get; set; }
        public Pending request { get; set; }
        public bool? auto { get; set; }
        public Fault[] faults { get; set; }

        public string Label { get { return "#" + id + "  " + member + (profile > 0 ? "  ·  档案 " + profile : ""); } }
        public string Summary { get { return Release.Label(version) + "   ·   " + Clock.When(seen); } }
        public string Description { get { return member + "（设备 " + id + (profile > 0 ? "，亲情档案 " + profile : "") + "）"; } }
        public bool IsWindows { get { return version == Release.WindowsCode; } }
        public bool HasFaults { get { return faults != null && faults.Length > 0; } }
        public bool Online { get; private set; }
        public event PropertyChangedEventHandler PropertyChanged;
        internal bool UpdateOnline(long now)
        {
            bool online = seen > 0 && now >= seen && now - seen <= 180;
            if (online == Online) return false;
            Online = online;
            var notify = PropertyChanged;
            if (notify != null) notify(this, new PropertyChangedEventArgs("Online"));
            return true;
        }
    }

    public sealed class Fault
    {
        public long id { get; set; }
        public long at { get; set; }
        public int sdk { get; set; }
        public int version { get; set; }
        public Dictionary<string, int> counts { get; set; }

        static readonly string[] Categories = {
            "CRASH", "PLAYER_ERROR", "STALL", "FETCH_FAIL", "SEG_FAIL", "ART_ERROR"
        };
        internal bool Valid()
        {
            return id > 0 && at > 0 && at <= 253402300799L && sdk >= 19 && sdk <= 200 &&
                   version > 0 && version <= 1000000 &&
                   counts != null && counts.Count > 0 && counts.Count <= Categories.Length &&
                   counts.All(c => Categories.Contains(c.Key) && c.Value >= 1 && c.Value <= 9999);
        }
        public string Display
        {
            get
            {
                return String.Join("、", Categories.Where(key => counts != null && counts.ContainsKey(key))
                    .Select(key => DiagnosticEvent.Label(key) + " " + counts[key] + " 次"));
            }
        }
        public string Details
        {
            get { return Clock.When(at) + "    ·    " + Release.Label(version) + "    ·    Android API " + sdk; }
        }
    }

    public sealed class Release
    {
        internal const int WindowsCode = 100001;
        public int code { get; set; }
        public string name { get; set; }
        public static string Label(int code)
        {
            if (code <= 0) return "版本未知";
            if (code == WindowsCode) return "Windows 1.0.0";
            return code >= 25 && code <= 38 ? "1.0." + (code - 10) : "版本号 " + code;
        }
    }

    public sealed class Notice
    {
        public long id { get; set; }
        public string text { get; set; }
    }

    public sealed class Pending
    {
        public string action { get; set; }
    }

    public sealed class Report
    {
        public int sdk { get; set; }
        public int width { get; set; }
        public int height { get; set; }
        public int errors { get; set; }
        public DiagnosticEvent[] events { get; set; }
    }

    public sealed class DiagnosticEvent
    {
        public string @event { get; set; }
        public int a { get; set; }
        public int b { get; set; }
        public int c { get; set; }
        public int d { get; set; }

        // The UI never shows arbitrary labels from a remote device.
        static readonly Dictionary<string, string> Names = new Dictionary<string, string> {
            {"BOOT","应用启动"}, {"OPEN","打开播放"}, {"PLAYLIST","获取播放列表"},
            {"FETCH_FAIL","视频请求失败"}, {"SEG_START","请求分片"}, {"SEG_HTTP","分片响应"},
            {"SEG_RETRY","重试分片"}, {"SEG_FAIL","分片请求失败"}, {"SEG_OK","分片加载成功"},
            {"SEG_CLOSE","关闭分片"}, {"PREPARED","准备就绪"}, {"FRAME","首帧显示"},
            {"PLAYER_ERROR","播放器错误"}, {"STALL","播放卡顿"}, {"FALLBACK","切换播放方案"},
            {"STOP","播放停止"}, {"PAIR_READY","等待配对"}, {"PAIR_ERROR","配对失败"},
            {"PAIR_OK","已配对"}, {"CRASH","应用异常退出"}, {"IDLE","空闲"},
            {"ART_ERROR","片库图文加载失败"}
        };

        internal static string Label(string key) { return Names[key]; }
        public string Display
        {
            get
            {
                string label;
                if (@event == null || !Names.TryGetValue(@event, out label)) return null;
                return String.Format("{0}  ·  {1}      {2} / {3} / {4} / {5}", label, @event, a, b, c, d);
            }
        }
    }

    public sealed class Invite
    {
        public string code { get; set; }
        public long expires { get; set; }

        public bool Valid(long now)
        {
            return code != null && Regex.IsMatch(code, @"\A[0-9]{8}\z") && expires > now;
        }
    }

    internal static class Clock
    {
        static readonly DateTime Epoch = new DateTime(1970, 1, 1, 0, 0, 0, DateTimeKind.Utc);
        public static long Now { get { return (long)(DateTime.UtcNow - Epoch).TotalSeconds; } }
        public static string When(long seconds)
        {
            if (seconds <= 0 || seconds > 253402300799L) return "时间未知";
            DateTime local = Epoch.AddSeconds(seconds).ToLocalTime();
            return local.ToString(local.Date == DateTime.Today ? "今天 HH:mm" : "yyyy/MM/dd HH:mm");
        }
    }

    public sealed class OwnerApi
    {
        internal sealed class ConfigError : Exception { }

        sealed class Config
        {
            public string @base { get; set; }
            public string certificate { get; set; }
            public string protectedToken { get; set; }
        }

        sealed class Result { public bool ok { get; set; } }

        const int MaxResponse = 2 * 1024 * 1024;
        static readonly UTF8Encoding Utf8 = new UTF8Encoding(false, true);
        readonly Uri origin;
        readonly byte[] expected;
        readonly byte[] encrypted;

        internal OwnerApi(string json)
        {
            var config = Decode<Config>(json);
            origin = ParseOrigin(config.@base);
            expected = Convert.FromBase64String(config.certificate);
            encrypted = Convert.FromBase64String(config.protectedToken);
            if (encrypted.Length == 0 || expected.Length == 0) throw new InvalidDataException();
        }

        internal static Uri ParseOrigin(string url)
        {
            Uri origin;
            if (!Uri.TryCreate(url, UriKind.Absolute, out origin) || origin.Scheme != Uri.UriSchemeHttps ||
                (origin.HostNameType != UriHostNameType.IPv4 && origin.HostNameType != UriHostNameType.IPv6) ||
                origin.UserInfo.Length > 0 || origin.Port == 0 || origin.Query.Length > 0 || origin.Fragment.Length > 0 ||
                !Regex.IsMatch(url, @"\Ahttps://(?:[0-9]{1,3}(?:\.[0-9]{1,3}){3}|\[[0-9a-fA-F:]+\]):[0-9]{1,5}(?:/[A-Za-z0-9_-]+)*\z"))
                throw new InvalidDataException();
            // Resolve relative endpoints under the deployment prefix, including on a shared port.
            return new Uri(origin.AbsoluteUri.TrimEnd('/') + "/");
        }

        public static OwnerApi Load()
        {
            return Load(AppDomain.CurrentDomain.BaseDirectory);
        }

        // Add-Type hosts have their own base directory. Pass the installed tool's directory explicitly.
        public static OwnerApi Load(string directory)
        {
            try
            {
                if (String.IsNullOrWhiteSpace(directory) || !Path.IsPathRooted(directory))
                    throw new InvalidDataException();
                string path = Path.Combine(directory, "owner.json");
                if (new FileInfo(path).Length > 65536) throw new InvalidDataException();
                return new OwnerApi(File.ReadAllText(path, Utf8));
            }
            catch { throw new ConfigError(); }
        }

        internal static T Decode<T>(string json) where T : class
        {
            var codec = new JavaScriptSerializer { MaxJsonLength = MaxResponse, RecursionLimit = 16 };
            var result = codec.Deserialize<T>(json);
            if (result == null) throw new InvalidDataException();
            return result;
        }

        internal static bool AcceptLeaf(byte[] expected, X509Certificate certificate)
        {
            if (certificate == null || expected == null || expected.Length == 0) return false;
            // This dedicated service uses a pinned self-signed leaf, independent of the OS trust store.
            byte[] raw = certificate.GetRawCertData();
            if (!expected.SequenceEqual(raw)) return false;
            using (var leaf = new X509Certificate2(raw))
            {
                DateTime now = DateTime.UtcNow;
                return leaf.NotBefore.ToUniversalTime() <= now && now <= leaf.NotAfter.ToUniversalTime();
            }
        }

        internal HttpWebRequest Prepare(string operation)
        {
            switch (operation)
            {
                case "state": case "request": case "revoke": case "notice": case "invite": break;
                default: throw new InvalidDataException();
            }
            Uri url = new Uri(origin, "admin/" + operation);
            var request = WebRequest.CreateHttp(url);
            request.AllowAutoRedirect = false;
            request.Proxy = null;
            request.UseDefaultCredentials = false;
            request.KeepAlive = false;
            request.Timeout = 10000;
            request.ReadWriteTimeout = 10000;
            request.CachePolicy = new RequestCachePolicy(RequestCacheLevel.NoCacheNoStore);
            request.Accept = "application/json";
            request.ServerCertificateValidationCallback = (sender, cert, chain, errors) => AcceptLeaf(expected, cert);
            Authenticate(request);
            return request;
        }

        void Authenticate(HttpWebRequest request)
        {
            byte[] clear = ProtectedData.Unprotect(encrypted, null, DataProtectionScope.CurrentUser);
            try
            {
                string token = Utf8.GetString(clear);
                if (!Regex.IsMatch(token, @"\A[A-Za-z0-9._~+/\-]+=*\z")) throw new InvalidDataException();
                request.Headers[HttpRequestHeader.Authorization] = "Bearer " + token;
            }
            finally { Array.Clear(clear, 0, clear.Length); }
        }

        // Only fixed local operation names are passed to this method. Never follow URLs in replies.
        T Call<T>(string operation, object data = null) where T : class
        {
            var request = Prepare(operation);
            try
            {
                if (data != null)
                {
                    request.Method = "POST";
                    request.ContentType = "application/json; charset=utf-8";
                    byte[] bytes = Utf8.GetBytes(new JavaScriptSerializer().Serialize(data));
                    request.ContentLength = bytes.Length;
                    try { using (Stream upload = request.GetRequestStream()) upload.Write(bytes, 0, bytes.Length); }
                    finally { Array.Clear(bytes, 0, bytes.Length); }
                }
                using (var response = (HttpWebResponse)request.GetResponse())
                {
                    int status = (int)response.StatusCode;
                    if (status < 200 || status >= 300 || response.ContentLength > MaxResponse) throw new InvalidDataException();
                    using (Stream stream = response.GetResponseStream())
                    using (var result = new MemoryStream())
                    {
                        int count;
                        byte[] buffer = new byte[8192];
                        while ((count = stream.Read(buffer, 0, buffer.Length)) > 0)
                        {
                            if (result.Length + count > MaxResponse) throw new InvalidDataException();
                            result.Write(buffer, 0, count);
                        }
                        return Decode<T>(Utf8.GetString(result.ToArray()));
                    }
                }
            }
            catch (WebException ex)
            {

                if (ex.Response != null) ex.Response.Close();

                throw;
            }
        }

        public OwnerState State()
        {
            return Validate(Call<OwnerState>("state"));
        }


        internal static OwnerState Validate(OwnerState result)
        {
            if (result.devices == null || result.devices.Length > 24 ||
                result.devices.Any(d => d == null || d.id < 1 || String.IsNullOrWhiteSpace(d.member)) ||
                result.devices.Select(d => d.id).Distinct().Count() != result.devices.Length)
                throw new InvalidDataException();
            long now = Clock.Now;
            foreach (var d in result.devices)
            {
                d.UpdateOnline(now);
                if (!result.supportsWatch) d.profile = 0;
                if (d.profile < 0) throw new InvalidDataException();
                if (!result.supportsFaults) { d.auto = null; d.faults = null; }
                var batches = d.faults ?? new Fault[0];
                if (batches.Length > 12 || batches.Any(f => f == null || !f.Valid()) ||
                    batches.Select(f => f.id).Distinct().Count() != batches.Length)
                    throw new InvalidDataException();
                d.faults = batches.OrderByDescending(f => f.at).ThenByDescending(f => f.id).ToArray();
            }
            return result;
        }

        internal static object InviteBody(string member, bool kin, long reuse)
        {
            if (String.IsNullOrWhiteSpace(member) || member.Length > 12 || reuse < 0 || (!kin && reuse != 0))
                throw new InvalidDataException();
            if (!kin) return new { member };
            // The server resolves the selected device to its profile. Never send a profile id as reuse.
            if (reuse != 0) return new { member, kin, reuse };
            return new { member, kin };
        }

        public Invite Issue(string member) { return Issue(member, false, 0); }

        public Invite Issue(string member, bool kin, long reuse)
        {
            var result = Call<Invite>("invite", InviteBody(member, kin, reuse));
            if (!result.Valid(Clock.Now)) throw new InvalidDataException();
            return result;
        }

        void Apply(string command, object data)
        {
            if (!Call<Result>(command, data).ok) throw new InvalidDataException();
        }

        public void Revoke(long id) { Apply("revoke", new { id }); }

        public void Request(long id, string action)
        {
            if (action != "diagnose" && action != "refresh") throw new InvalidDataException();
            Apply("request", new { id, action });
        }

        public void Publish(string text)
        {
            if (text == null || text.Length > 80 || PrivateText.Sensitive(text)) throw new InvalidDataException();
            Apply("notice", new { text });
        }
        // Called only by the local follow worker after it verifies the saved episodes.
        // No credentials or private paths are ever passed on the command line.
        public void EpisodeNotice(string batch,string text)
        {
            if (String.IsNullOrWhiteSpace(text) || text.Length>80 || PrivateText.Sensitive(text) ||
                !Regex.IsMatch(batch, @"\A[0-9a-f]{64}\z") || !text.StartsWith("片库更新 · ",StringComparison.Ordinal))
                throw new InvalidDataException();
            Apply("notice",new { batch,text });
        }
    }
}
