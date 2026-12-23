using System;
using System.IO;
using System.Linq;
using System.Net;
using System.Net.Security;
using System.Security.Cryptography;
using System.Security.Cryptography.X509Certificates;
using System.Text;
using System.Web.Script.Serialization;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Media;
using System.Windows.Media.Imaging;

namespace YYTV.FamilyOwner
{
    internal sealed partial class Owner
    {
        // Runs before Start(): no window, owner.json, network I/O or user account secrets.
        int Check(bool preview)
        {
            int phase = 10;
            try
            {
                Uri origin = OwnerApi.ParseOrigin("https://127.0.0.1:443/example");
                Uri target = new Uri(origin, "admin/state");
                if (target.AbsolutePath != "/example/admin/state" || target.Host != "127.0.0.1" ||
                    new Uri(OwnerApi.ParseOrigin("https://127.0.0.1:8080"), "admin/state").AbsolutePath != "/admin/state") return 10;
                foreach (var url in new [] { "https://127.0.0.1:8080/", "https://127.0.0.1", "http://127.0.0.1", "https://example.org", "https://abc@127.0.0.1",
                                             "https://127.0.0.1/?x", "https://127.0.0.1/#test", "https://127.0.0.1/path/../" })
                {
                    try { OwnerApi.ParseOrigin(url); return 11; }
                    catch (InvalidDataException) { }
                }
                phase = 12;
                using (var key = new RSACng(2048))
                {
                    var issue = new CertificateRequest("CN=Offline Test", key, HashAlgorithmName.SHA256, RSASignaturePadding.Pkcs1);
                    using (var cert = issue.CreateSelfSigned(DateTimeOffset.UtcNow.AddMinutes(-1), DateTimeOffset.UtcNow.AddMinutes(1)))
                    {
                        var pin = cert.GetRawCertData();
                        string dummy = Guid.NewGuid().ToString("N");
                        byte[] encrypted = ProtectedData.Protect(Encoding.UTF8.GetBytes(dummy), null, DataProtectionScope.CurrentUser);
                        string config = new JavaScriptSerializer().Serialize(new {
                            @base = "https://127.0.0.1:443/example", certificate = Convert.ToBase64String(pin),
                            protectedToken = Convert.ToBase64String(encrypted)
                        });
                        var api = new OwnerApi(config);
                        HttpWebRequest req = api.Prepare("state");
                        if (req.RequestUri != target || req.Headers[HttpRequestHeader.Authorization] != "Bearer " + dummy ||
                            req.AllowAutoRedirect || req.Proxy != null || req.KeepAlive ||
                            !req.ServerCertificateValidationCallback(req, cert, null, SslPolicyErrors.RemoteCertificateChainErrors)) return 12;
                        pin[pin.Length - 1] ^= 1;
                        if (OwnerApi.AcceptLeaf(pin, cert) ||
                            req.ServerCertificateValidationCallback(req, null, null, SslPolicyErrors.None)) return 13;
                        try { api.Prepare("../bad"); return 14; } catch (InvalidDataException) { }
                    }
                }

                phase = 20;
                if (Button("Send").IsEnabled || Button("Revoke").IsEnabled || Button("Invite").IsEnabled) return 20;
                Render(OwnerApi.Decode<OwnerState>(@"{""devices"":[],""notice"":null,""release"":null}"));
                if (Selected != null || Button("Diagnose").IsEnabled || Button("Refresh").IsEnabled) return 21;
                Feedback(SyncHint);
                Layout(984, 698, preview ? "empty" : null);

                phase = 30;
                OwnerState state1 = OwnerApi.Decode<OwnerState>(@"{
                    ""devices"":[
                        {""id"":4,""member"":""成员乙"",""version"":24,""seen"":3,""report"":null,""reported"":0,
                         ""request"":{""id"":7,""action"":""refresh"",""expires"":5}},
                        {""id"":1,""member"":""成员甲"",""version"":25,""seen"":3,""reported"":4,""request"":null,
                         ""report"":{""sdk"":28,""width"":1920,""height"":1080,""errors"":1,
                         ""events"":[{""event"":""FRAME"",""a"":1920,""b"":1080,""c"":621,""d"":1223},
                                     {""event"":""STALL"",""a"":1080,""b"":1,""c"":23000,""d"":2223},
                                     {""event"":""/private/path"",""a"":0,""b"":0,""c"":0,""d"":0}]}}],
                    ""release"":{""code"":25,""name"":""1.0.15"",""size"":12345,""sha256"":""unused""},
                    ""notice"":{""id"":8,""text"":""今晚更新两集，记得来看！""}}");
                state1.devices[0].seen = Clock.Now - 3452;
                state1.devices[1].seen = Clock.Now - 32;
                state1.devices[1].reported = Clock.Now - 80;
                Render(OwnerApi.Validate(state1));
                if (!Selected.Online || Selected.auto.HasValue || Selected.HasFaults || state.supportsFaults ||
                    !Text("Reporting").Text.Contains("尚未支持") || !Text("Count").Text.Contains("1 台在线")) return 29;
                if (Selected.id != 1 || !Button("Diagnose").IsEnabled || !Button("Withdraw").IsEnabled ||
                    !Text("EventText").Text.Contains("FRAME") || Text("EventText").Text.Contains("private")) return 30;
                Button("FirstPreset").RaiseEvent(new RoutedEventArgs(System.Windows.Controls.Button.ClickEvent));
                if (member.Text != "成员甲" || !Button("Invite").IsEnabled || Button("Kin").IsEnabled ||
                    Button("ReuseKin").IsEnabled || !Text("KinHint").Text.Contains("升级服务")) return 31;
                Layout(984, 698, preview ? "devices" : null);

                phase = 32;
                devices.SelectedIndex = 1;
                Render(state1);
                if (Selected.id != 4 || Button("Refresh").IsEnabled || Button("Diagnose").IsEnabled ||
                    !Button("Revoke").IsEnabled || !Text("Consent").Text.Contains("刷新")) return 32;
                draft.Text = "来看新一集吧！";
                if (!Button("Send").IsEnabled || ValidText("  ") || ValidText("abc\nz")) return 33;

                phase = 40;
                var invitation = OwnerApi.Decode<Invite>(@"{""code"":""01234567"",""expires"":12345}");
                if (!invitation.Valid(12344) || invitation.Valid(12345) ||
                    new Invite { code = "1234test", expires = 10 }.Valid(9)) return 40;
                long now = Clock.Now;
                invitation.expires = now + 600;
                DisplayCode(invitation, "成员乙");
                UpdateCountdown(now + 12);
                if (Text("Code").Text != "0123 4567" || Text("Remaining").Text != "还剩 09:48") return 41;
                Layout(984, 698, preview ? "code" : null);
                Layout(819, 485, preview ? "small" : null);
                UpdateCountdown(now + 600);
                if (Text("Code").Text != "" || activeCode != null) return 42;

                phase = 50;
                devices.SelectedIndex = 0;
                state1.devices[1].member = "一二三四五六七八九十甲乙";
                state1.notice.text = new String('新', 80);
                draft.Text = new String('剧', 80);
                Feedback(SyncHint);
                expanded = true;
                Render(state1);
                Layout(819, 730, preview ? "long" : null);
                if (Find<Border>("EventPane").Visibility != Visibility.Visible || Text("Code").Text != "") return 50;

                phase = 60;
                var boundary = new Device { seen = now - 180 };
                if (!boundary.UpdateOnline(now) || !boundary.Online || !boundary.UpdateOnline(now + 1) || boundary.Online) return 60;
                const string demo = @"{
                    ""supportsFaults"":true,
                    ""release"":{""code"":34,""name"":""1.0.24""},
                    ""notice"":{""id"":10,""text"":""今晚有新剧集，记得来看！""},
                    ""devices"":[
                        {""id"":1,""member"":""客厅投影"",""version"":34,""auto"":true,
                          ""faults"":[{""id"":101,""at"":11,""sdk"":28,""version"":34,""counts"":{""ART_ERROR"":1}}]},
                        {""id"":4,""member"":""成员甲的电视"",""version"":26},
                        {""id"":5,""member"":""成员乙的平板"",""version"":31,""faults"":[]},
                        {""id"":6,""member"":""我的手机"",""version"":34,""auto"":false,""faults"":[]}
                    ]}";
                var initial = OwnerApi.Validate(OwnerApi.Decode<OwnerState>(demo));
                initial.devices[0].faults[0].at = now - 3600;
                initial.devices[0].seen = initial.devices[3].seen = now - 6;
                initial.devices[1].seen = now - 6800;
                initial.devices[2].seen = now - 2450;
                expanded = false;
                draft.Clear();
                member.Clear();
                Render(OwnerApi.Validate(initial));
                if (unread.Count != 0 || !Selected.HasFaults || Selected.auto != true || !Text("FaultSummary").Text.Contains("片库图文") ||
                    !Text("Versions").Text.Contains("1.0.24 × 2") || !Text("VersionHint").Text.Contains("3 个版本") ||
                    !Text("Count").Text.Contains("2 台在线")) return 61;
                devices.SelectedIndex = 1;
                if (!Text("Reporting").Text.Contains("未知") || !Text("DeviceStatus").Text.Contains("1.0.16（可更新）")) return 62;
                devices.SelectedIndex = 3;
                if (Selected.auto != false || !Text("Reporting").Text.Contains("已关闭")) return 63;

                phase = 64;
                var latest = OwnerApi.Decode<OwnerState>(demo);
                for (int i = 0; i < latest.devices.Length; i++) latest.devices[i].seen = initial.devices[i].seen;
                Device first = latest.devices[0];
                first.faults = new [] { initial.devices[0].faults[0], OwnerApi.Decode<Fault>(
                    @"{""id"":5000000000,""at"":21,""sdk"":28,""version"":34,""counts"":{""PLAYER_ERROR"":1,""STALL"":3}}") };
                first.faults[1].at = now;
                first.report = state1.devices[1].report;
                first.reported = now - 6300;
                Render(OwnerApi.Validate(latest));
                Render(OwnerApi.Validate(latest));
                if (Selected.id != 6 || unread.Count != 1 || alertDevice.id != 1 || !Text("AlertText").Text.Contains("播放卡顿 3 次") ||
                    Text("AlertText").Text.Contains("STALL") || !window.Title.Contains("1 批新故障")) return 64;
                Layout(984, 826, preview ? "alert" : null);
                Button("Review").RaiseEvent(new RoutedEventArgs(System.Windows.Controls.Button.ClickEvent));
                Render(latest);
                if (Selected.id != 1 || Selected.faults[0].id != 5000000000L || unread.Count != 0 || alertDevice != null ||
                    !showBatches || expanded || !Text("Errors").Text.Contains("1 次") || Find<ItemsControl>("FaultRows").Items.Count != 2)
                    return 65;
                Layout(984, 862, preview ? "faults" : null);
                Button("FaultToggle").RaiseEvent(new RoutedEventArgs(System.Windows.Controls.Button.ClickEvent));
                if (showBatches || !Text("FaultSummary").Text.Contains("播放器错误")) return 66;
                Layout(984, 822, preview ? "overview" : null);

                phase = 70;
                var codec = new JavaScriptSerializer();
                var packed = new {
                    supportsFaults = true,
                    devices = Enumerable.Range(1, 24).Select(i => new {
                        id = i, member = "家庭设备 " + i, seen = now, version = 34, auto = true,
                        faults = Enumerable.Range(1, 12).Select(j => new {
                            id = 10000 + i * 100 + j, at = now - 12 + j, version = 34, sdk = 28,
                            counts = new { STALL = 9999, CRASH = 1, PLAYER_ERROR = 2, FETCH_FAIL = 3, SEG_FAIL = 4, ART_ERROR = 5 }
                        })
                    })
                };
                var data = codec.Serialize(packed);
                var full = OwnerApi.Validate(OwnerApi.Decode<OwnerState>(data));
                Render(full);
                if (unread.Count != 288 || full.devices[23].faults.Length != 12 || Text("VersionHint").Text != "版本一致") return 70;
                Button("Review").RaiseEvent(new RoutedEventArgs(System.Windows.Controls.Button.ClickEvent));
                if (unread.Count != 276) return 71;
                Layout(819, 660, preview ? "full" : null);
                Render(initial);
                if (unread.Count != 1) return 72;
                foreach (string bad in new [] { data.Replace("9999", "10000"), data.Replace("9999", "0"), data.Replace("STALL", "PRIVATE") })
                {
                    try { OwnerApi.Validate(OwnerApi.Decode<OwnerState>(bad)); return 73; }
                    catch (InvalidDataException) { }
                }
                full.devices[0].faults = full.devices[0].faults.Concat(new [] { first.faults[0] }).ToArray();
                try { OwnerApi.Validate(full); return 74; } catch (InvalidDataException) { }
                full.devices[0].faults = null;
                full.devices = full.devices.Concat(new [] { new Device { id = 25, member = "多余设备" } }).ToArray();
                try { OwnerApi.Validate(full); return 75; } catch (InvalidDataException) { }
                phase = 80;
                if (ValidText("地址 pan.baidu.com") || ValidText("提取码: Ab12")) return 80;
                if (Release.Label(34) != "1.0.24" || Release.Label(33) != "1.0.23") return 81;
                phase = 82;
                if (Release.Label(38) != "1.0.28" || Release.Label(36) != "1.0.26" || Release.Label(35) != "1.0.25" ||
                    Release.Label(100001) != "Windows 1.0.0") return 82;
                if (codec.Serialize(OwnerApi.InviteBody("成员丙", false, 0)) != @"{""member"":""成员丙""}" ||
                    codec.Serialize(OwnerApi.InviteBody("成员丙", true, 0)) != @"{""member"":""成员丙"",""kin"":true}" ||
                    codec.Serialize(OwnerApi.InviteBody("成员丙", true, 42)) != @"{""member"":""成员丙"",""kin"":true,""reuse"":42}") return 83;
                try { OwnerApi.InviteBody("成员丙", false, 1); return 84; } catch (InvalidDataException) { }
                try { OwnerApi.InviteBody("成员丙", true, -1); return 85; } catch (InvalidDataException) { }
                phase = 86;
                var watch = OwnerApi.Validate(OwnerApi.Decode<OwnerState>(@"{
                    ""supportsWatch"":true, ""supportsFaults"":true, ""devices"":[],
                    ""release"":{""code"":36,""name"":""1.0.26""}}"));
                Render(watch);
                member.Text = "成员丙";
                if (!Button("Kin").IsEnabled || !Button("Invite").IsEnabled || Button("ReuseKin").IsEnabled) return 86;
                Layout(819, 698, preview ? "watch-empty" : null);
                DisplayCode(invitation, "成员丙", true);
                var family = Enumerable.Range(42, 6).Select(i => new Device {
                    id = i, profile = 9, member = "成员丙", version = i == 43 ? 100001 : 36, seen = now - 45
                }).ToArray();
                Device other = new Device { id = 10, profile = 15, member = "成员丙", version = 36, seen = now - 5400 };
                Device ordinary = new Device { id = 11, member = "成员丙", version = 35, seen = now - 3600 };
                var mixed = new OwnerState {
                    supportsWatch = true, supportsFaults = true, release = watch.release,
                    devices = new [] { other, ordinary, family[0], family[1] }
                };
                Render(OwnerApi.Validate(mixed));
                if (activeCode == null || !kinCode || !Text("CodeHint").Text.Contains("独立") ||
                    Button("ReuseKin").IsEnabled || family[0].Label == family[1].Label) return 87;
                UpdateCountdown(now + 600);
                if (activeCode != null || !Text("Feedback").Text.Contains("续播")) return 88;
                devices.SelectedItem = ordinary;
                if (Button("ReuseKin").IsEnabled || !Text("ProfileText").Text.Contains("普通")) return 89;
                phase = 90;
                Feedback(SyncHint);
                devices.SelectedItem = family[0];
                if (!Button("ReuseKin").IsEnabled || !Text("ProfileText").Text.Contains("2 / 6") ||
                    Find<StackPanel>("AndroidPanel").Visibility != Visibility.Visible || !Button("Diagnose").IsEnabled) return 90;
                Layout(984, 822, preview ? "watch" : null);
                devices.SelectedItem = family[1];
                if (!Button("ReuseKin").IsEnabled || Button("Diagnose").IsEnabled || Button("Refresh").IsEnabled ||
                    !Button("Revoke").IsEnabled || Find<StackPanel>("AndroidPanel").Visibility != Visibility.Collapsed ||
                    !Text("DeviceStatus").Text.Contains("Windows 1.0.0") || Text("DeviceStatus").Text.Contains("高于")) return 91;
                Layout(819, 730, preview ? "watch-pc" : null);
                DisplayCode(invitation, Selected.member, true, Selected.profile);
                devices.SelectedItem = other;
                Render(mixed);
                if (activeCode == null || !Text("CodeHint").Text.Contains("亲情档案 9") || Selected.profile != 15) return 92;
                devices.SelectedItem = family[0];
                Layout(819, 740, preview ? "watch-reuse" : null);
                var filled = new OwnerState { supportsWatch = true, devices = family };
                Render(OwnerApi.Validate(filled));
                if (activeCode != null || Button("ReuseKin").IsEnabled || !Text("ProfileText").Text.Contains("已满")) return 93;
                Render(mixed);
                DisplayCode(invitation, ordinary.member);
                Render(filled);
                if (activeCode == null) return 94;
                Render(mixed);
                if (activeCode != null || Selected.id != ordinary.id) return 95;
                DisplayCode(invitation, "成员丙", true);
                Render(initial);
                if (activeCode != null || Button("Kin").IsEnabled || !Text("KinHint").Text.Contains("升级")) return 96;
                var invalid = new OwnerState { supportsWatch = true, devices = new [] { new Device { id = 1, profile = -1, member = "测试" } } };
                try { OwnerApi.Validate(invalid); return 97; } catch (InvalidDataException) { }
                return 0;
            }
            catch (Exception ex)
            {
                if (preview) Console.Error.WriteLine(ex);
                return phase;
            }
        }

        // Detached trees do not get the layout pass a visible window gets on each frame.
        static void Invalidate(DependencyObject item)
        {
            var ui = item as UIElement;
            if (ui != null) { ui.InvalidateMeasure(); ui.InvalidateArrange(); }
            for (int i = 0; i < VisualTreeHelper.GetChildrenCount(item); i++)
                Invalidate(VisualTreeHelper.GetChild(item, i));
        }

        void Layout(int width, int height, string preview)
        {
            var root = Find<DockPanel>("Root");
            Invalidate(root);
            root.Measure(new Size(width, height));
            root.Arrange(new Rect(0, 0, width, height));
            root.UpdateLayout();
            if (Find<Grid>("Body").ActualWidth < 700 || Button("Send").ActualWidth < 100 ||
                Find<ScrollViewer>("Scroll").ScrollableWidth > 0 || draft.ActualWidth < 350)
                throw new InvalidDataException("Unexpected content width.");
            SavePreview(root, width, height, preview);
        }

        static void SavePreview(FrameworkElement root, int width, int height, string preview)
        {
            if (preview == null) return;
            var bitmap = new RenderTargetBitmap(width, height, 96, 96, PixelFormats.Pbgra32);
            bitmap.Render(root);
            var encoder = new PngBitmapEncoder();
            encoder.Frames.Add(BitmapFrame.Create(bitmap));
            using (var output = File.Create(Path.Combine(AppDomain.CurrentDomain.BaseDirectory, preview + ".check.png")))
                encoder.Save(output);
        }
    }

}
