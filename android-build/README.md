# 从源码构建莹莹卫视

电视、手机和平板都安装 `android-tv` 生成的播放器。它根据屏幕和输入方式切换触控或遥控布局。需要用手机操作电视时，在手机上另装 `android-phone`。

| 工程 | 应用 ID | 系统要求 |
| --- | --- | --- |
| `android-tv` 播放器 | `cn.yingying.tv` | 最低 API 19，部分功能要求更高版本 |
| `android-phone` 手机遥控器 | `cn.yingying.companion` | 最低 API 23 |

`android-common` 提供两端共用的局域网协议源码。两款应用均使用 `compileSdk 35`、`targetSdk 28`，保留原有的兼容性设置。发布到应用商店前请另行检查目标平台要求。

## 本地构建

1. 准备 Python 3.9+ 和 curl，并安装 JDK 17 和 Gradle 8.9，确认 `gradle --version` 使用 JDK 17。仓库不附带预编译工具和 Gradle Wrapper。
2. 在 Android Studio 的 SDK Manager 安装 Android SDK Platform 35 和 Build Tools 34.0.0。将 `ANDROID_HOME` 指向 SDK 目录，或在 `android-build/local.properties` 填写本机的 `sdk.dir`。
3. 在仓库根目录运行以下命令。也可以用 Android Studio 打开 `android-build` 文件夹。首次构建需要联网下载 Gradle 插件与 Maven 依赖。

```powershell
gradle -p android-build :android-tv:assembleDebug :android-phone:assembleDebug compileDiagnostics
```

Gradle 使用 Google Maven、Maven Central 和插件仓库获取依赖。具体版本见 [Android Gradle 插件 8.7.3 兼容说明](https://developer.android.com/build/releases/agp-8-7-0-release-notes) 和 [AndroidX Media3 依赖说明](https://developer.android.com/jetpack/androidx/releases/media3)。播放器使用 `media3-exoplayer:1.4.1`。构建会运行 `prepare_audio.py`，按 `audio.sha256list` 校验 Media3 1.4.1 音频桥接源码及 Jellyfin 的 FFmpeg 包，只提取四种 ABI 的音频 JNI 库。可用 `-Ppython=python3` 指定解释器。首次下载后可执行 `python android-build/prepare_audio.py` 离线复核缓存。分发应用前请检查所用 FFmpeg 构建和第三方依赖的许可要求。

### 自动跳过片头片尾

剧集默认开启自动跳过。播放器从作品目录下的 `YYTV-首尾` 读取与文件编号和大小匹配的时间点。可按剧手动设置时长，手动设置优先。没有可靠时间点且没设时长时保留完整播放。片头跳过后可在 6 秒内重看，片尾倒计时 5 秒内可选择保留。时间点生成见[插件说明](../plugins/README.md)。

本地调试 APK 输出到 `android-tv/build/outputs/apk/debug/android-tv-debug.apk` 和 `android-phone/build/outputs/apk/debug/android-phone-debug.apk`。使用本机调试签名。正式发布请使用自己的发布密钥并妥善保管。包名和签名都一致才能直接覆盖已有安装。

## 首次使用

不需要预填应用密钥就能编译。启动播放器后，填写自己在百度网盘开放平台申请的 AppKey 和 SecretKey，按屏幕提示扫码授权。百度网盘的读取及播放能力受实际应用授权和账号权限限制。使用自己的合法媒体，在网盘 `/莹莹卫视` 下按作品建目录。海报、横图、透明片名图和标签可与视频放在同一目录，分别命名为 `poster.jpg`、`backdrop.jpg`、`logo.png` 和 `yingying.json`。

遥控器与电视应在同一个可信局域网内。用电视上显示的地址和配对码完成配对。

## 可选的私有功能

按需在本机创建 `android-build/private-assets/`。默认构建不含家庭服务、电脑日志或电脑代取配置。编译脚本只复制下表列出的可选文件。**这些文件会随 APK 分发，接收者能够提取它们。含私有配置的 APK 仅供可信设备自用。** 不要提交私钥、账号令牌、管理密钥、日志或个人片单。

| 私有文件 | 作用与格式 |
| --- | --- |
| `yy-family.json` | 从自建家庭服务复制客户端配置。顶层 `base` 为 HTTPS 数字 IP 和显式端口，可带路径前缀，末尾不加斜杠。`certificate` 为服务器完整叶子证书 DER 的标准 Base64。不要填管理令牌。更换叶子证书后需更新配置并重新构建。 |
| `yy-diag.bin` | 电脑日志和追剧读取共用的 32 字节随机密钥。两端使用同一份二进制文件。安装后在播放器的「电脑日志」中主动开启。 |
| `yy-relay.bin` 和 `yy-relay-host.txt` | 仅用于已部署兼容代取服务的电脑。前者依次存放电脑 TLS 叶子证书 DER 的 SHA-256 摘要和 32 字节共享密钥，共 64 字节。后者单行填写电脑的内网 IPv4 地址。 |
| `demo/tv_demo.m3u8`、`demo/demo0.ts`、`demo/demo1.ts`、`demo/demo2.ts` | 可选的本地试播素材，需自行提供有权使用的播放列表和三个分片。 |

恢复无配置的构建时，先移出私有文件，再运行 `gradle -p android-build :android-tv:clean :android-tv:assembleDebug`。旧 APK 中的配置不会自动清除。

## 电脑端诊断与追剧读取

`compileDiagnostics` 把 `diag` 下的三个类和播放器的 `LogWire`、`RedirectInfo` 一起编译到 `android-build/build/diag`。也可在仓库根目录仅用 JDK 17 离线编译这五个文件。

```powershell
New-Item -ItemType Directory -Force -Path android-build/build/diag | Out-Null
javac -encoding UTF-8 --release 8 -d android-build/build/diag android-tv/src/cn/yingying/tv/LogWire.java android-tv/src/cn/yingying/tv/RedirectInfo.java android-build/diag/Collector.java android-build/diag/LogReport.java android-build/diag/FollowRead.java
```

首次启用电脑日志时可用 PowerShell 在本机生成密钥。若已配置，沿用已有文件。生成后需重新构建播放器。

```powershell
New-Item -ItemType Directory -Force -Path android-build/private-assets | Out-Null
$keyFile = Join-Path (Get-Location) 'android-build/private-assets/yy-diag.bin'
if (-not (Test-Path -LiteralPath $keyFile)) {
    $rng = [System.Security.Cryptography.RandomNumberGenerator]::Create()
    $key = New-Object byte[] 32
    try {
        $rng.GetBytes($key)
        [IO.File]::WriteAllBytes($keyFile, $key)
    } finally {
        [Array]::Clear($key, 0, $key.Length)
        $rng.Dispose()
    }
}
```

播放器需在前台，已开启电脑日志，且已成功加载当前账户的在线片库。读取工具仅向指定电视的 UDP 37942 端口请求追剧 ID 快照。

```powershell
$env:YY_TV_IP = Read-Host '输入本机局域网内电视的 IPv4 地址'
java -cp android-build/build/diag cn.yingying.tv.FollowRead android-build/private-assets/yy-diag.bin $env:YY_TV_IP
```

成功时输出含 `v` 和 `ids` 的 JSON。退出码非零时请保留上次有效快照。追剧 ID 也属于个人数据，请勿公开。此命令仅读取追剧状态，后续检查与转存由电脑端任务执行。

若需要接收日志，在 Windows 的 `%LOCALAPPDATA%\YingYing-TV\diagnostics` 下保存相同的密钥文件，命名为 `link.bin`。本机与电视需处在同一个 `/24` 私有子网。设定上面的 `YY_TV_IP` 后运行以下命令检查连接。`LogReport` 是接收器内部使用的报告工具。

```powershell
java -cp android-build/build/diag cn.yingying.tv.Collector --once
```

去掉 `--once` 可持续接收。日志写入 `%LOCALAPPDATA%\YingYing-TV\logs`。使用 `--disable` 暂停，使用 `--enable` 恢复并开始接收。
