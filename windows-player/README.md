# Windows 单文件试播和局域网协助

这里有一个 WPF 试播窗口，适合验证百度授权、播放列表和 WebView2 解码。电脑日常看片和选集请使用 [Windows 完整播放器](../windows-family/README.md)。管理家庭设备使用 [另一套桌面工具](../family-cloud/README.md)。

## 准备依赖

使用 64 位 Windows、.NET Framework 4.8、Windows PowerShell 5.1 和 WebView2 Runtime。先在仓库外新建依赖目录，将下列文件平铺到同一层。仓库不分发依赖或测试视频。

- [Microsoft.Web.WebView2 1.0.3405.78](https://www.nuget.org/packages/Microsoft.Web.WebView2/1.0.3405.78) 的 .NET Framework 版 `Microsoft.Web.WebView2.Core.dll`、`Microsoft.Web.WebView2.Wpf.dll`、win-x64 的 `WebView2Loader.dll`，附带许可文件命名为 `WebView2-LICENSE.txt`。
- [hls.js 1.7.5](https://www.npmjs.com/package/hls.js/v/1.7.5) 的 `dist/hls.min.js`，附带许可文件命名为 `hls-LICENSE.txt`。

在本目录中编译。检查使用模拟响应，自检不会向第三方发起授权。

```powershell
$deps = Read-Host 'Dependencies folder'
powershell -NoProfile -ExecutionPolicy RemoteSigned -File .\build.ps1 -Dependencies $deps -Test
```

## 试播自己的文件

```powershell
$env:YYTV_SAMPLE_PATH = '/莹莹卫视/示例剧 (2025)/示例剧 S01E01.mp4'
.\out\YingYing-Player.exe
```

将示例换成网盘中有权播放的完整路径，注意大小写。工具在目标目录的前 100 项中核对文件，再申请播放列表。填入自己的百度应用信息并由账号本人授权。请在自己的 Windows 账户下使用。勾选记住授权后，登录材料由当前用户的 DPAPI 保护，保存在本地应用数据目录。勿上传个人运行目录、播放报告或截图。

可选的解码测试会从 `out/sample/sample.m3u8` 读取本地测试片段。可以在 `out` 下创建 `sample` 文件夹，在里面用自己安装的 FFmpeg 生成一份 6 秒样本。

```sh
ffmpeg -f lavfi -i testsrc2=size=640x360:rate=24 -f lavfi -i sine=frequency=440 -t 6 -c:v libx264 -g 48 -pix_fmt yuv420p -c:a aac -f hls -hls_time 2 -hls_segment_filename sample%d.ts sample.m3u8
```

## 可选的局域网播放协助

只用于同一可信局域网里的自有电脑和电视。此功能需要电脑在线，可能使用电脑的网盘授权与网络。未配置时不启用，不要对公网开放。普通直连播放不需要它。

1. 准备 JDK，设置 `JAVA_HOME`，在前面的构建命令末尾加上 `-Relay`。它会一起编译 `out/DeskAccess.exe` 和 `out/desk.jar`。
2. 把完整的 `out` 复制到仓库外的受保护目录。在该目录生成仅含一个 RSA 密钥条目的 JKS，命名为 `relay.jks`。密钥密码与存储密码相同，将该密码的一行可打印 ASCII 文本保存为 `relay.pass`。限制只有当前用户可以读取。
3. 在同一目录生成 32 个安全随机字节作为 `relay.key`。导出叶子证书为 DER，取其 SHA-256 的 32 个原始字节，后接 `relay.key` 的 32 个字节，得到电视用的 `yy-relay.bin`。将电脑的局域网 IPv4 单独保存到 `yy-relay-host.txt`，和二进制文件一起按 [Android 构建说明](../android-build/) 配置。这个 APK 只能交给可信设备，私钥和口令始终留在电脑上。
4. 设置 `YYTV_TV_HOST` 和 `YYTV_PC_HOST` 为两端局域网 IPv4，先执行 `DeskAccess.exe --check` 检查本机配置。确认自己的桌面播放器已记住授权后，再运行 `DeskAccess.exe --enable` 并在电视上开启相应选项。用 `DeskAccess.exe --disable` 暂停。
