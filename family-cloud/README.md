# 家庭管理服务

这是可选组件。Android 客户端可以独立使用。要让家里的设备配对、收通知、检查更新或请求协助，才需要自己运行这套服务。源码没有预设服务器，构建和自检都不连接外部服务。

| 目录 | 用途 |
| --- | --- |
| `server/` | 单个家庭使用的 Go HTTPS 服务，管理配对、更新、通知和诊断 |
| `desktop/` | Windows 管理工具与本地配置生成脚本 |
| `alerts/` | 可选的故障收件箱，供自己的通知程序读取及确认 |

每台设备单独完成网盘授权。家庭服务不保存网盘登录信息，不代理影片，只在同一亲情档案内同步进度，也不提供跨账号分享或远程命令执行。

## 1. 离线构建与测试

以下命令以 `family-cloud/` 为起点。Go 服务仅用标准库，需 Go 1.23 或更高版本。在目标系统上可运行以下命令。

```sh
cd server
go test -count=1 ./...
go vet ./...
go build -trimpath -o yingying-family .
```

测试直接调用内存中的 HTTP 处理器，使用临时目录和模拟数据。涵盖一次性配对码、多设备并发、故障去重、权限、撤销、过期、写入失败回滚及启动参数校验。

Windows 端需要 64 位 Windows、Windows PowerShell 5.1 和 .NET Framework 4.8。用下面的命令同时编译桌面端和故障收件箱。

```powershell
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\desktop\build.ps1
```

构建会自动运行两套 `--check` 离线自检。可加 `-Preview` 生成模拟界面图。生成的 `build/YYTV-Owner.exe` 和 `build/YYTV-FaultInbox.exe` 仅供本地使用。不要将实际配置放入源码树。

## 2. 在本地生成配对配置

1. 准备一个能从家庭设备访问的 HTTPS 入口。客户端要求数字 IP、显式端口和可选的路径前缀，例如 `https://<IP>:<PORT>/family`。IPv6 地址要加方括号。不要加末尾斜杠、查询串或片段。
2. 在服务器准备 TLS 叶子证书和配套私钥。服务器使用 PEM 格式。可在服务器用 `openssl x509 -in cert.pem -outform DER -out family.cer` 导出当前的公开叶子证书。只把核对过的公开 DER 文件交给 Windows 管理电脑，私钥留在服务器。
3. 在日后运行管理工具的 Windows 账户下执行以下命令。把目标设为仓库外、当前用户可写的全新私有目录。脚本仅在本地生成随机管理凭据，已有目录会拒绝覆盖。

```powershell
$endpoint = Read-Host 'HTTPS base'
$leaf = Read-Host 'Public DER certificate path'
$privateDir = Read-Host 'New private directory outside this repository'
powershell.exe -NoProfile -ExecutionPolicy RemoteSigned -File .\desktop\Initialize-Family.ps1 -Endpoint $endpoint -PublicCertificate $leaf -Destination $privateDir
```

按用途分别复制生成的文件。不要整包分发该目录。

| 文件 | 去向 |
| --- | --- |
| `owner.json` | 只保留在原 Windows 用户的私有目录，将两个 EXE 放在它旁边。管理凭据由当前用户的 DPAPI 保护。 |
| `owner.sha256` | 仅复制到服务器的 `YY_ROOT` 目录，供服务校验管理凭据。 |
| `yy-family.json` | 复制到仓库的 `android-build/private-assets/`，重新构建自己的 Android 包。文件只含 `base` 和 `certificate`，后者为叶子证书 DER 的 Base64。 |

客户端会核对完整叶子证书及有效期。更换证书前请先安排 Windows 和 Android 配置更新，旧客户端无法自动信任新证书。重新执行初始化脚本会创建新的管理凭据，需配套更新服务端摘要。

## 3. 配置和启动服务器

提供的 `server/yingying-family.service` 是可调整的 Linux systemd 示例，按下列布局准备文件。它使用无特权的 `yingying` 用户和同名组，需要先在目标机器创建。确保服务账户可读取证书、私钥和管理摘要，只有该账户能写状态目录。示例服务使用非特权端口。

```text
/usr/local/bin/yingying-family
/etc/yingying-tv/family.env
/etc/yingying-tv/owner.sha256
/etc/yingying-tv/tls/cert.pem
/etc/yingying-tv/tls/key.pem
/etc/yingying-tv/release/         可选，存放自己的 Android 更新包
/var/lib/yingying-tv/             由 systemd 的 StateDirectory 创建
```

把 `server/family.env.example` 复制到上述 `family.env` 后填写。

| 环境变量 | 含义 |
| --- | --- |
| `YY_LISTEN` | 必填。服务器本机可绑定的数字 IP 和端口，格式为 `IP:PORT` 或 `[IPv6]:PORT`。请只对需要访问的网络开放。 |
| `YY_ROOT` | 必填。上述证书、摘要及可选更新包的根目录，使用绝对路径。 |
| `YY_STATE_DIR` | 必填。单个服务进程独占的可写绝对目录，存放 `state.json`。 |
| `YY_PREFIX` | 可留空。若客户端地址含路径，填写对应前缀，例如 `/family`。 |

把示例单元安装到 `/etc/systemd/system/`，核对路径后执行 `systemctl daemon-reload` 和 `systemctl start yingying-family`。未设置监听地址或缺少必需文件时，程序会退出。服务直接提供 HTTPS，健康检查为入口地址后的 `/health`。如需自行运行二进制文件，先导出环境变量并创建可写状态目录。

打开 Windows 家庭管理，选择适合的配对方式。两类码均为 8 位，有效期 10 分钟。服务重启后未使用的码失效，整个家庭最多绑定 24 台设备。

- **普通成员码** 只用一次，可在 Android 的「家庭管理」中输入，观看进度保存在本机。
- **亲情码** 让同一个人的 Android 和 Windows 播放器使用同一份进度。有效期内可多次使用，每份档案最多 6 台设备。过期后选择已绑定的设备，为同一档案生成新码。其他家庭成员应另建档案。Windows 播放器需要使用 IPv4 和 `/yy-family` 前缀，服务器的 `YY_PREFIX` 及各端配置须一致。

服务保存作品与集的标识、播放位置、时长及修订号。设备按修订号更新，避免过期进度覆盖新记录。解除档案的最后一台设备会移除该档案的云端进度，换机时请先配对新设备。

## 4. 发布自己的 Android 更新

准备与已安装版本包名、签名一致且版本码更高的 APK。服务只读取本机文件。将不超过 32 MiB 的 APK 复制到 `YY_ROOT/release/`，文件名为 APK 的小写 SHA-256 十六进制摘要加 `.apk`。再将该目录的 `current.json` 更新为以下结构。

```json
{
  "code": 1,
  "name": "0.0.1",
  "sha256": "<lowercase SHA-256 of the APK>",
  "size": 1
}
```

以上均为占位值。填写实际版本码、三段式版本名、摘要和字节数。建议先复制 APK，再用同目录临时文件原子替换清单。没有有效清单时，设备仍可配对和接收通知。只有已配对设备可通过服务下载更新。

## 5. 诊断与提醒

- 「在线」表示最近 180 秒与服务联系过，不能据此判断是否正在播放。管理窗口打开期间约每 30 秒同步一次。
- 刷新片库或请求诊断需要家人在设备上确认。每台设备同时只能有一个待处理请求，30 分钟失效。最近一份诊断包含系统 API 级别、屏幕尺寸、错误次数和限定的事件记录。
- 自动故障上报按设备选择。服务仅保留近 7 天最多 12 批分类计数。关闭上报后，该设备下一次成功同步会清除其自动故障记录。手动诊断单独保留，7 天后清理。
- 可选的 `YYTV-FaultInbox.exe --peek` 读取未确认记录，输出事件编号、设备编号、时间、版本、分类计数与中文摘要。通知处理成功后，用 `YYTV-FaultInbox.exe --ack <编号,编号>` 在本地确认。它只在同目录的 `alert-receipts.json` 保留编号，不自带消息平台账号或后台任务。

服务状态、管理员文件、TLS 材料、终端配置、故障回执、APK 和构建产物都应留在私有环境。解除家庭绑定会撤销该设备访问家庭服务的资格，网盘授权需在设备上另行退出。
