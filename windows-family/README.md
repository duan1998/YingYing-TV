# Windows 完整播放器

Windows 1.0.0.2 提供平板式片库、选集、原画播放、字幕和音轨选择。可单独使用，或通过亲情码与 Android 端同步观看进度。首次启动片库为空。

## 构建和自检

使用 64 位 Windows、.NET Framework 4.8、Windows PowerShell 5.1 和 WebView2 Runtime。按[试播工具的依赖清单](../windows-player/README.md#准备依赖)在仓库外准备 WebView2 与 hls.js 文件。在本目录执行以下命令。

```powershell
$deps = Read-Host 'Dependencies folder'
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\Build.ps1 -Dependencies $deps
Start-Process .\dist\YingYingTV.exe -ArgumentList '--check' -Wait -PassThru | Select-Object ExitCode
Start-Process .\dist\YingYingTV.exe -ArgumentList '--ui-check' -Wait -PassThru | Select-Object ExitCode
```

首次构建从 NuGet 获取 VideoLAN.LibVLC.Windows 3.0.24，校验摘要后提取所需模块。请保留整个 `dist` 目录及其许可文件。自检退出码 0 表示通过。界面自检需要交互式桌面。仓库不提供测试影片，若自行准备兼容样片，可将 HLS 样片和带双音轨、字幕的 `tracks.mkv` 放在依赖目录的 `sample` 下，分别用 `--playback-test` 和 `--native-test` 验证。

## 首次使用

1. 在仓库外新建本人私有目录。创建 UTF-8 的 `yy-app.json`，仅含字符串字段 `app_key` 和 `secret_key`，使用自己的百度应用配置。每项 12 至 128 个字符，可用字母、数字、下划线和短横线。
2. 可选同步功能需要把[家庭管理生成的客户端配置](../family-cloud/README.md) `yy-family.json` 放入同一目录。Windows 端要求 HTTPS、数字 IPv4、显式端口与 `/yy-family` 前缀。不要复制管理凭据或私钥。
3. 执行以下命令，导入成功后启动播放器，按提示完成本人网盘授权。若需共享进度，给属于同一观看档案的设备输入同一个亲情码。

```powershell
$private = Read-Host 'Private configuration folder'
& .\dist\YingYingTV.exe --configure-family $private | Out-Null
if ($LASTEXITCODE -ne 0) { throw "Configuration failed ($LASTEXITCODE)" }
Start-Process .\dist\YingYingTV.exe
```

配置由当前 Windows 用户保护。导入时若已保存不同应用的配置会返回 6，防止覆盖。原始明文文件应另行妥善保管。仅在本人已授权且需要实际联网检查时使用 `--stream-check`，会访问网盘并静音试播，退出码 21 表示没有记住登录，22 表示授权过期。
