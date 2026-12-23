using System;
using System.Collections.Generic;
using System.IO;
using System.Linq;
using System.Net;
using System.Reflection;
using System.Security.Cryptography;
using System.Text.RegularExpressions;
using System.Threading.Tasks;
using System.Windows;
using System.Windows.Controls;
using System.Windows.Markup;
using System.Windows.Media;
using System.Windows.Threading;

[assembly: AssemblyFileVersion("1.0.26.36")]
[assembly: AssemblyInformationalVersion("1.0.26")]

namespace YYTV.FamilyOwner
{
    internal sealed partial class Owner
    {
        readonly Window window;
        readonly ListBox devices;
        readonly TextBox member, draft;
        readonly DispatcherTimer timer = new DispatcherTimer { Interval = TimeSpan.FromSeconds(1) };
        OwnerApi service;
        OwnerState state;
        Invite activeCode;
        string recipient;
        bool kinCode;
        long reusedProfile;
        const int ProfileLimit = 6;
        bool connected, busy, rendering, expanded, showBatches;
        const string SyncHint = "窗口打开时每 30 秒同步一次，最小化后仍会同步。";
        readonly HashSet<Tuple<long, long>> unread = new HashSet<Tuple<long, long>>();
        Device alertDevice;
        long nextSync;
        Device Selected { get { return devices.SelectedItem as Device; } }

        T Find<T>(string name) where T : FrameworkElement
        {
            var element = window.FindName(name) as T;
            if (element == null) throw new InvalidDataException(name);
            return element;
        }
        Button Button(string name) { return Find<Button>(name); }
        TextBlock Text(string name) { return Find<TextBlock>(name); }
        Brush Color(string key) { return (Brush)window.FindResource(key); }
        void Show(string name, bool visible)
        {
            Find<FrameworkElement>(name).Visibility = visible ? Visibility.Visible : Visibility.Collapsed;
        }
        void Feedback(string message, bool warning = false)
        {
            Text("Feedback").Text = message;
            Text("Feedback").Foreground = Color(warning ? "Warn" : "Muted");
        }

        Owner()
        {
            using (var file = Assembly.GetExecutingAssembly().GetManifestResourceStream("Owner.xaml"))
                window = (Window)XamlReader.Load(file);
            window.Height = Math.Min(window.Height, SystemParameters.WorkArea.Height - 8);
            devices = Find<ListBox>("Devices");
            member = Find<TextBox>("Member");
            draft = Find<TextBox>("Draft");
            GuardPaste(member);
            GuardPaste(draft);

            devices.SelectionChanged += delegate {
                if (!rendering) { expanded = showBatches = false; RenderDetails(); EnableActions(); }
            };
            foreach (string name in new [] { "FirstPreset", "SecondPreset", "ThirdPreset", "Myself" })
                Button(name).Click += (sender, e) => {
                    member.Text = (string)((Button)sender).Content;
                    member.Focus();
                    member.SelectAll();
                };
            member.TextChanged += delegate { EnableActions(); };
            draft.TextChanged += delegate { EnableActions(); };
            Button("Reload").Click += async delegate { await Sync(true); };
            Button("FaultToggle").Click += delegate { showBatches = !showBatches; RenderFaults(Selected); };
            Button("Review").Click += delegate {
                Device current = alertDevice;
                if (current == null) return;
                devices.SelectedItem = current;
                devices.ScrollIntoView(current);
                showBatches = true;
                RenderFaults(current);
                Find<ScrollViewer>("FaultScroll").ScrollToHome();
                Find<StackPanel>("FaultPanel").BringIntoView();
                unread.RemoveWhere(key => key.Item1 == current.id);
                UpdateAlert();
            };
            Button("Invite").Click += async delegate { await CreateInvitation(); };
            Button("Kin").Click += async delegate { await CreateInvitation(true); };
            Button("ReuseKin").Click += async delegate {
                Device selected = Selected;
                if (CanReuse(selected)) await CreateInvitation(true, selected);
            };
            Button("Done").Click += delegate {
                HideCode();
                member.Clear();
                member.Focus();
                Feedback("收起不会撤销配对码。要加入已有亲情档案，请选中已绑定的设备，点「续发同档码」。");
            };
            Button("EventToggle").Click += delegate {
                expanded = !expanded;
                RenderDetails();
                if (expanded) Find<Border>("EventPane").BringIntoView();
            };
            Button("Diagnose").Click += async delegate { await Ask("diagnose"); };
            Button("Refresh").Click += async delegate { await Ask("refresh"); };
            Button("Revoke").Click += async delegate { await Revoke(); };
            Button("Send").Click += async delegate { await Publish(false); };
            Button("Withdraw").Click += async delegate { await Publish(true); };
            EnableActions();
        }

        void Start()
        {
            window.Loaded += async delegate { await Sync(true); };
            window.Closed += delegate { timer.Stop(); };
            timer.Tick += async delegate {
                long now = Clock.Now;
                UpdateCountdown(now);
                if (state != null)
                {
                    bool changed = false;
                    foreach (var d in state.devices) changed |= d.UpdateOnline(now);
                    if (changed) RenderPresence();
                }
                if (!busy && now >= nextSync) await Sync(false);
            };
            timer.Start();
        }

        static bool ValidText(string text)
        {
            return !String.IsNullOrWhiteSpace(text) && !PrivateText.Sensitive(text) && !Regex.IsMatch(text, @"[\p{Cc}\p{Cf}]");
        }

        static void GuardPaste(TextBox input)
        {
            input.AllowDrop = false;
            DataObject.AddPastingHandler(input, (sender, e) => {
                string text = e.DataObject.GetData(DataFormats.UnicodeText) as string;
                if (text == null || PrivateText.Sensitive(text)) e.CancelCommand();
            });
        }

        int ProfileCount(long profile)
        {
            return state.devices.Count(d => d.profile == profile);
        }

        bool CanReuse(Device d)
        {
            return state != null && state.supportsWatch && d != null && d.profile > 0 &&
                ProfileCount(d.profile) < ProfileLimit && ValidText(d.member);
        }

        void EnableActions()
        {
            Device d = Selected;
            bool ready = connected && !busy;
            bool available = ready && d != null && !d.IsWindows && d.request == null;
            Button("Reload").IsEnabled = !busy;
            bool canInvite = ready && activeCode == null && ValidText(member.Text);
            Button("Invite").IsEnabled = canInvite;
            Button("Kin").IsEnabled = canInvite && state.supportsWatch;
            Button("ReuseKin").IsEnabled = ready && activeCode == null && CanReuse(d);
            Button("Diagnose").IsEnabled = available;
            Button("Refresh").IsEnabled = available;
            Button("Revoke").IsEnabled = ready && d != null;
            Button("Send").IsEnabled = ready && state.devices.Length != 0 && ValidText(draft.Text);
            Button("Withdraw").IsEnabled = ready && state.notice != null;
            Text("Length").Text = draft.Text.Length + " / 80";
            Show("MemberHint", member.Text.Length == 0);
            Show("DraftHint", draft.Text.Length == 0);
        }

        void Render(OwnerState fresh)
        {
            long previous = Selected == null ? 0 : Selected.id;
            var sorted = fresh.devices.OrderBy(d => d.id).ToArray();
            Device selected = sorted.FirstOrDefault(d => d.id == previous) ?? sorted.FirstOrDefault();
            if (activeCode != null && state != null)
            {
                // An invite response has no profile id. A new kin code may be used repeatedly,
                // so never match a newly created profile to a device by display name.
                if (kinCode)
                {
                    int count = sorted.Count(d => d.profile == reusedProfile);
                    if (!fresh.supportsWatch || (reusedProfile > 0 && (count == 0 || count >= ProfileLimit)))
                    {
                        HideCode();
                        Feedback(!fresh.supportsWatch ? "家庭服务暂不支持亲情码。" :
                            count == 0 ? "此档案没有已绑定设备，已收起亲情码。" : "此亲情档案已绑定 6 台设备，已收起亲情码。");
                    }
                }
                else
                {
                    Device joined = sorted.FirstOrDefault(d => d.profile == 0 && d.member == recipient &&
                        !state.devices.Any(old => old.id == d.id));
                    if (joined != null)
                    {
                        HideCode();
                        selected = joined;
                        Feedback(joined.Description + " 已加入家庭。");
                    }
                }
            }
            // First synchronization is a baseline. Later batches stay visible until reviewed,
            // revoked, or removed by the server's retention window. Never interrupt typing.
            var current = Batches(fresh);
            unread.IntersectWith(current);
            if (state != null && state.supportsFaults) unread.UnionWith(current.Except(Batches(state)));
            state = fresh;
            UpdateAlert();
            connected = true;
            rendering = true;
            devices.ItemsSource = sorted;
            devices.SelectedItem = selected;
            rendering = false;
            if (selected == null || selected.id != previous) expanded = showBatches = false;
            else if (devices.IsKeyboardFocusWithin) devices.ScrollIntoView(selected);
            var versions = sorted.GroupBy(d => d.version).OrderByDescending(g => g.Key).ToArray();
            Show("VersionPanel", sorted.Length > 0);
            Text("Versions").Text = String.Join("  ", versions.Select(g => VersionName(g.Key) + " × " + g.Count()));
            Text("VersionHint").Text = versions.Length > 1 ? "共 " + versions.Length + " 个版本" : "版本一致";
            Text("VersionHint").Foreground = Color(versions.Length > 1 ? "Warn" : "Mint");
            Text("ListHint").Text = "还没有绑定设备";
            Show("EmptyList", sorted.Length == 0);
            Show("WatchGuide", state.supportsWatch);
            Text("KinHint").Text = state.supportsWatch ?
                "一次码限 1 台。新建亲情码会独立建档，同码最多 6 台共享进度，过期后仍可续播。" :
                "家庭服务暂不支持亲情码，请升级服务。一次码仍可绑定 1 台设备。";
            Text("KinHint").Foreground = Color(state.supportsWatch ? "Muted" : "Warn");
            Text("Link").Text = "已同步  " + DateTime.Now.ToString("HH:mm:ss");
            Find<System.Windows.Shapes.Ellipse>("LinkLamp").Fill = Color("Mint");
            Text("Release").Text = state.release == null ? "暂无已发布的家庭版" :
                String.Format("已发布  {0}  ·  版本号 {1}", state.release.name, state.release.code);
            Text("Notice").Text = state.notice == null ? "尚未发布通知" : "当前通知  ·  " + state.notice.text;
            Text("Notice").ToolTip = state.notice == null ? null : state.notice.text;
            RenderDetails();
            EnableActions();
            if (selected != null && selected.id != previous) devices.ScrollIntoView(selected);
        }

        string VersionName(int version)
        {
            return state.release != null && state.release.code == version && !String.IsNullOrEmpty(state.release.name)
                ? state.release.name : Release.Label(version);
        }

        static IEnumerable<Tuple<long, long>> Batches(OwnerState snapshot)
        {
            return snapshot.devices.SelectMany(d => (d.faults ?? new Fault[0]).Select(f => Tuple.Create(d.id, f.id)));
        }

        void UpdateAlert()
        {
            var latest = state.devices.SelectMany(d => (d.faults ?? new Fault[0])
                .Where(f => unread.Contains(Tuple.Create(d.id, f.id))).Select(f => new { device = d, fault = f }))
                .OrderByDescending(batch => batch.fault.at).ThenByDescending(batch => batch.fault.id).FirstOrDefault();
            alertDevice = latest == null ? null : latest.device;
            Show("AlertBar", alertDevice != null);
            window.Title = (alertDevice == null ? "" : "（" + unread.Count + " 批新故障）") + "莹莹卫视 · 家庭管理";
            if (latest == null) return;
            Text("AlertCount").Text = unread.Count + " 批新故障";
            Text("AlertText").Text = alertDevice.Description + "    ·    " + latest.fault.Display;
            Text("AlertText").ToolTip = Text("AlertText").Text;
        }

        void RenderPresence()
        {
            Text("Count").Text = state.devices.Count(item => item.Online) + " 台在线  /  共 " + state.devices.Length + " 台";
            Device d = Selected;
            if (d == null) return;
            Text("Presence").Text = d.seen <= 0 ? "状态未知" : (d.Online ? "在线" : "离线");
            Text("Presence").Foreground = Color(d.Online ? "Mint" : "Muted");
            var published = state.release;
            string version = VersionName(d.version);
            if (!d.IsWindows && published != null && d.version > 0 && d.version != published.code)
                version += d.version < published.code ? "（可更新）" : "（高于发布版）";
            Text("DeviceStatus").Text = version + "    ·    最近联系  " + Clock.When(d.seen);
        }

        void RenderFaults(Device d)
        {
            Text("Reporting").Text = !state.supportsFaults ? "家庭服务尚未支持" :
                !d.auto.HasValue ? "上报状态未知（可能为旧版）" : d.auto.Value ? "自动上报已开启" : "自动上报已关闭";
            Text("Reporting").Foreground = Color(d.auto == true ? "Mint" : "Muted");
            Show("FaultToggle", d.HasFaults);
            Show("FaultScroll", d.HasFaults && showBatches);
            Show("FaultSummary", !d.HasFaults || !showBatches);
            var scroll = Find<ScrollViewer>("FaultScroll");
            if (!showBatches) scroll.ScrollToHome();
            Text("FaultSummary").Foreground = Color(d.HasFaults ? "Warn" : "Muted");
            if (!d.HasFaults)
            {
                Text("FaultSummary").Text = !state.supportsFaults ? "可通过下方的手动诊断了解设备情况。" :
                    d.auto == true ? "近 7 天未收到故障记录。" : "暂无记录，仍可向家人请求诊断。";
                Find<ItemsControl>("FaultRows").ItemsSource = null;
                return;
            }
            Text("FaultSummary").Text = Clock.When(d.faults[0].at) + "    ·    " + d.faults[0].Display;
            Button("FaultToggle").Content = showBatches ? "收起记录  −" : "查看全部 " + d.faults.Length + " 批  +";
            Find<ItemsControl>("FaultRows").ItemsSource = d.faults;
        }

        void RenderDetails()
        {
            Device d = Selected;
            Show("Guide", d == null);
            Show("Details", d != null);
            RenderPresence();
            if (d == null) return;
            Text("Title").Text = d.member;
            Text("Title").ToolTip = d.member;
            Text("DeviceId").Text = "设备 " + d.id;
            Show("WatchPanel", state.supportsWatch);
            Show("ReuseKin", d.profile > 0);
            Text("ProfileText").Foreground = Color(d.profile > 0 ? "Mint" : "Muted");
            int count = d.profile > 0 ? ProfileCount(d.profile) : 0;
            Text("ProfileText").Text = d.profile > 0 ?
                "亲情档案 " + d.profile + "   ·   " + count + " / " + ProfileLimit +
                " 台   ·   " + (count >= ProfileLimit ? "已满" : "共享观看进度") :
                "普通绑定   ·   这台设备未加入亲情档案";
            Show("WindowsPanel", d.IsWindows);
            Show("AndroidPanel", !d.IsWindows);
            if (d.IsWindows) return;
            RenderFaults(d);
            Text("Consent").Text = d.request == null ? "请求发出后，需要家人在设备上确认。" :
                (d.request.action == "diagnose" ? "已请求诊断" : "已请求刷新片库") + "，正在等待家人确认。";
            Text("Consent").Foreground = Color(d.request == null ? "Muted" : "Mint");

            Report report = d.report;
            Show("NoReport", report == null);
            Show("Report", report != null);
            Text("ReportTime").Text = report == null ? "" : "最近诊断  " + Clock.When(d.reported);
            if (report == null) { expanded = false; return; }
            Text("Api").Text = report.sdk > 0 ? report.sdk.ToString() : "未知";
            Text("Dimensions").Text = report.width > 0 && report.height > 0 ?
                report.width + " × " + report.height : "未知";
            Text("Errors").Text = report.errors + " 次";
            Text("Errors").Foreground = Color(report.errors == 0 ? "Mint" : "Warn");
            string[] rows = (report.events ?? new DiagnosticEvent[0]).Where(e => e != null)
                .Select(e => e.Display).Where(line => line != null).ToArray();
            Show("EventToggle", rows.Length > 0);
            Button("EventToggle").Content = expanded ? "收起诊断记录  −" : "查看 " + rows.Length + " 条诊断记录  +";
            Show("EventPane", expanded && rows.Length > 0);
            Text("EventText").Text = String.Join(Environment.NewLine, rows);
            if (!expanded) Find<ScrollViewer>("EventScroll").ScrollToHome();
        }

        void DisplayCode(Invite result, string name, bool kin = false, long profile = 0)
        {
            activeCode = result;
            recipient = name;
            kinCode = kin;
            reusedProfile = profile;
            Text("InviteTitle").Text = !kin ? "一次性成员码" : profile > 0 ? "同档亲情码" : "新档亲情码";
            Text("CodeHint").Text = !kin ? "只发给这位家人，绑定一次后失效。" :
                (profile > 0 ? "加入亲情档案 " + profile : "此码新建独立档案") +
                "，最多 6 台共享进度。码过期后，已绑定设备仍可续播。";
            Text("Code").Text = result.code.Insert(4, " ");
            Text("ForMember").Text = name;
            Show("InviteEntry", false);
            Show("Invitation", true);
            EnableActions();
            UpdateCountdown(Clock.Now);
        }

        void HideCode()
        {
            activeCode = null;
            recipient = null;
            kinCode = false;
            reusedProfile = 0;
            Text("InviteTitle").Text = "邀请家人";
            Text("Code").Text = "";
            Text("ForMember").Text = "";
            Show("Invitation", false);
            Show("InviteEntry", true);
            EnableActions();
        }

        void UpdateCountdown(long now)
        {
            if (activeCode == null) return;
            long remaining = activeCode.expires - now;
            if (remaining <= 0)
            {
                bool wasKin = kinCode;
                HideCode();
                Feedback(wasKin ? "亲情码已过期，已绑定设备仍能续播。添加新设备请选中原设备，点「续发同档码」。" :
                    "成员码已过期。如有需要，请重新生成。");
                return;
            }
            Text("Remaining").Text = String.Format("还剩 {0:00}:{1:00}", remaining / 60, remaining % 60);
        }

        static string Error(Exception ex)
        {
            if (ex is OwnerApi.ConfigError || ex is CryptographicException)
                return "无法读取本机管理配置。请使用原来的 Windows 账户，确认管理程序旁有 owner.json。";
            var net = ex as WebException;
            if (net != null)
            {
                if (net.Status == WebExceptionStatus.TrustFailure || net.Status == WebExceptionStatus.SecureChannelFailure)
                    return "无法验证家庭服务的安全连接，请核对电脑时间和管理配置。";
                var reply = net.Response as HttpWebResponse;
                if (reply != null)
                {
                    int status = (int)reply.StatusCode;
                    if (status == 401 || status == 403) return "管理授权未通过，请检查本机配置。";
                    if (status == 409) return "设备状态已变化，请刷新后再试。";
                    if (status == 429) return "操作较频繁，请稍后再试。";
                }
            }
            return "请求未能确认。请检查网络并刷新状态，确认后再试。";
        }

        // Serialize manual actions and periodic reads. Never replay a POST on timeout.
        async Task Sync(bool manual, string completed = null)
        {
            if (busy) return;
            busy = true;
            EnableActions();
            if (manual) Feedback("正在同步家庭设备…");
            bool reconnecting = !connected;
            try
            {
                var latest = await Task.Run(() => {
                    if (service == null) service = OwnerApi.Load();
                    return service.State();
                });
                if (completed != null) Feedback(completed);
                else if (manual || reconnecting) Feedback(SyncHint);
                Render(latest);
            }
            catch (Exception ex)
            {
                service = null;
                connected = false;
                Text("Link").Text = state == null ? "连接失败" : "同步失败，显示上次结果";
                Find<System.Windows.Shapes.Ellipse>("LinkLamp").Fill = Color("Warn");
                Text("ListHint").Text = "暂时无法读取设备";
                Feedback((completed == null ? "" : completed + " 状态未更新。") + Error(ex), true);
            }
            finally
            {
                busy = false;
                nextSync = Clock.Now + 30;
                EnableActions();
            }
        }

        async Task CreateInvitation(bool kin = false, Device reuse = null)
        {
            if (busy || !connected || activeCode != null || (kin && !state.supportsWatch)) return;
            if (reuse != null && (!kin || !CanReuse(reuse))) return;
            string name = reuse == null ? member.Text.Trim() : reuse.member;
            if (!ValidText(name)) return;
            busy = true;
            EnableActions();
            Feedback(kin ? "正在生成亲情码…" : "正在生成成员码…");
            try
            {
                Invite result = await Task.Run(() => service.Issue(name, kin, reuse == null ? 0 : reuse.id));
                DisplayCode(result, name, kin, reuse == null ? 0 : reuse.profile);
                Find<StackPanel>("Invitation").BringIntoView();
                Feedback(kin ? "只发给共享进度的家人。请在每台设备上输入同一亲情码，收起后可续发同档码。" :
                    "请家人打开「家庭管理」并选择「输入成员码」。电视从「检测更新」进入，手机和平板从「我的」进入。");
            }
            catch (Exception ex) { Feedback(Error(ex), true); }
            finally { busy = false; EnableActions(); }
        }

        async Task Change(Action action, string done, string confirm = null, bool clearDraft = false)
        {
            if (busy || !connected) return;
            busy = true;
            EnableActions();
            try
            {
                if (confirm != null && MessageBox.Show(window, confirm, "莹莹卫视 · 家庭管理",
                    MessageBoxButton.YesNo, MessageBoxImage.Question, MessageBoxResult.No) != MessageBoxResult.Yes) return;
                if (clearDraft) draft.IsReadOnly = true;
                Feedback("正在提交…");
                await Task.Run(action);
                if (clearDraft) draft.Clear();
            }
            catch (Exception ex)
            {
                Feedback(Error(ex), true);
                return;
            }
            finally
            {
                draft.IsReadOnly = false;
                busy = false;
                EnableActions();
            }
            await Sync(false, done);
        }

        Task Ask(string action)
        {
            Device d = Selected;
            string name = action == "diagnose" ? "诊断" : "刷新片库";
            return Change(() => service.Request(d.id, action), "已向 " + d.Description + " 发出" + name + "请求，请家人在设备上确认。");
        }

        Task Revoke()
        {
            Device d = Selected;
            return Change(() => service.Revoke(d.id), "已解除 " + d.Description + " 的绑定。",
                "确定解除 " + d.Description + " 的家庭绑定吗？\n\n这台设备重新加入时需要新的成员码。");
        }

        Task Publish(bool withdraw)
        {
            string message = withdraw ? "" : draft.Text.Trim();
            string confirmation = withdraw ? "要从家庭服务撤下这条通知吗？\n\n" + state.notice.text :
                "发送到所有家庭设备并替换当前通知吗？\n\n" + message;
            return Change(() => service.Publish(message), withdraw ? "已撤下当前通知。" : "通知已发布，设备下次同步时可查看。",
                confirmation, !withdraw);
        }

        [STAThread]
        public static int Main(string[] args)
        {
            try
            {
                ServicePointManager.SecurityProtocol = SecurityProtocolType.Tls12;
                if(args.Length==1 && args[0]=="--ping"){
                    OwnerApi.Load().State();
                    return 0;
                }
                if(args.Length==1 && args[0]=="--episode"){
                    using(var r=new System.IO.StreamReader(Console.OpenStandardInput(),new System.Text.UTF8Encoding(false,true))){
                        string batch=r.ReadLine(), text=r.ReadLine();
                        if(batch==null || text==null || r.ReadLine()!=null) return 2;
                        OwnerApi.Load().EpisodeNotice(batch,text);
                    }
                    return 0;
                }
                var app = new Application();
                var owner = new Owner();
                if (args.Length > 0)
                {
                    if (args[0] != "--check" || args.Length > 2 || args.Length == 2 && args[1] != "--preview") return 2;
                    return owner.Check(args.Length == 2);
                }
                owner.Start();
                return app.Run(owner.window);
            }
            catch
            {
                if (args.Length == 0) MessageBox.Show("无法打开家庭管理窗口。", "莹莹卫视");
                return 1;
            }
        }
    }
}
