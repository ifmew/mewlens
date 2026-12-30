# 小爪机

把 Android 手机架在屏幕前，让支持 MCP 的智能体通过相机看画面，通过蓝牙操作键盘和鼠标，也可以和现场的人对讲。被操作的电脑只需接收普通键鼠输入，无需安装客户端。

**[下载 0.16.3 试用包](https://github.com/ifmew/mewlens/releases/download/v0.16.3/xiaozhuaji-0.16.3-trial.zip)** · [校验文件](https://github.com/ifmew/mewlens/releases/download/v0.16.3/xiaozhuaji-0.16.3-trial.zip.sha256) · [只下载 APK](https://github.com/ifmew/mewlens/releases/download/v0.16.3/xiaozhuaji-0.16.3.apk) · [Windows 连接器源码](https://github.com/ifmew/mewlens-mcp)

试用包适用于 Android 10 及以上和 Windows x64。内含 APK、`xiaozhuaji-mcp.exe`、两份 SHA-256 校验文件和[试用说明](docs/小爪机试用说明.txt)。只用手机取景或在独立局域网直连时，单独安装 APK 即可。

> [!WARNING]
> 配对会开放相机、语音和已连接的蓝牙键鼠。只在获准的设备和场景使用，先移开含有密码、私人信息或未公开资料的画面。连接信息只交给可信的私密会话。**要结束授权，请在手机点「关闭 MCP」。** 退出连接器或关闭聊天窗口仍会保留配对。

## 第一次使用

1. **准备手机。** 安装 APK，按需要授予相机、麦克风和附近设备权限。首次启动默认开启 Tailcat。让手机保持前台，后摄 1× 横向对准测试画面，屏幕四周留一点余量。
2. **注册连接器。** 在运行智能体的 Windows 电脑上把试用包解压到固定目录。将 EXE 配置为 stdio MCP 服务，参数为 `-capture`。使用 Codex CLI 时，在解压目录打开 PowerShell，运行下方命令，然后重启客户端。
3. **首次连接。** 在手机「帮助」中点「复制给 Agent」，把整段内容交给可信智能体。首次调用 `devices` 时传入其中的 `connection`，随后用 `devices({})` 检查 `online`、`sharing` 和 `camera` 是否都为 `true`。
4. **先只看画面。** 试着让智能体“拍一张测试画面，描述看到的内容，先不要操作鼠标和键盘”。无需蓝牙即可拍照。

```powershell
codex mcp add fieldlens -- (Resolve-Path .\xiaozhuaji-mcp.exe).Path -capture
```

要试键鼠，在手机上点「选择电脑 → 新配对」，与目标电脑核对蓝牙配对码。打开空白文档并切换到美式英文键盘布局，确认 `keyboard` 和 `pointer` 就绪后，让智能体输入 `Lens42!`，不回车、不保存。输入焦点或结果不明确时先停下，重新拍照确认。

## 选择连接方式

| 方式 | 适用场景 | 访问范围 |
| --- | --- | --- |
| Tailcat | 手机与智能体不在同一网络，使用 [Windows 连接器](https://github.com/ifmew/mewlens-mcp) | 默认通过公共 DERP 建立连接，能直连时使用点对点通信。持有邀请的首个连接器可接入，手机无需再次确认。 |
| 局域网 MCP | 在可信、隔离的 Wi-Fi 内，直接使用手机显示的 Streamable HTTP 地址 | **明文 HTTP，同网段设备无需额外验证即可看画面、拍照和操作键鼠。** 不要在公共或共享网络启用，不要转发到公网。 |
| 仅本机取景 | 只用手机拍屏 | 先关闭 MCP，再选「仅本机取景」。 |

0.16.3 通过 Android Keystore 和 Windows 当前用户的 DPAPI 保护配对记录。手机退到后台会暂停共享，回到前台后可以恢复。同一 Windows 用户重新启动连接器时会尝试自动重连。关闭 MCP、更换连接模式或中继后需重新配对。不要把邀请、预览链接、配对文件或未遮挡的截图贴到 Issue。

## 工具和示例

| 用途 | MCP 工具 |
| --- | --- |
| 查状态、拍照、取景、换镜头 | `devices`、`take_photo`、`live_preview`、`switch_camera` |
| 操作键鼠并回看 | `act_and_observe` |
| 语音和对讲 | `speak`、`listen`、`call`、`hangup` |
| 单文件采集 | `capture_file`、`capture_status`、`capture_result`、`capture_range`、`capture_retry`、`capture_cancel` |

Windows 连接器初始提供 9 个工具。带 `-capture` 启动并通过 Tailcat 接入支持采集的手机后，刷新 `tools/list` 可发现 15 个。手机的局域网直连服务也支持单文件采集。采集结果是按行索引的图块，`complete` 表示画面覆盖到指定末行，文字准确性仍需人工确认。

- [单文件采集参数与恢复](docs/capture.md)说明如何确认行号、画面重叠和缺口。
- [拍屏校准](docs/pilot-screen.md)配有[离线测试页](examples/screen-check.html)，可先在无敏感资料的显示器上试拍。
- [可选桌面执行器](docs/pilot.md)使用 Python 和本地视觉模型，提供逐段回读和任务恢复。它与 Windows 连接器独立，源码位于 `desktop/pilot/`。
- [EmulStick 接收器](docs/emulstick.md)可用于兼容的 USB 键鼠接收场景。

## 从源码构建

在 Windows 上使用 PowerShell 7、JDK 21、Android SDK 35、Build Tools 35.0.0、NDK r28c 和 Go 1.27.4 或更高版本。设置 `JAVA_HOME`、`ANDROID_HOME`、`ANDROID_NDK_HOME`，确保 `go` 在 PATH 中。在仓库根目录运行以下命令。

```powershell
Push-Location native
go mod download
go mod verify
go test ./...
go vet ./...
Pop-Location
.\tools\build.ps1 -NoDeploy
```

脚本编译 Java 和四种 ABI 的 Tailcat 库，验证签名与权限，输出到 `dist/`。`-NoDeploy` 跳过安装。首次构建会在 `.local/sign/` 创建本地测试签名，妥善保管该目录。自行构建的 APK 使用自己的证书，通常无法直接覆盖试用版。

有 Python 3.12、Pillow 和 Node.js 时，还可以运行离线回归。

```powershell
python -m pip install -r desktop/pilot/requirements.txt
python -B -m unittest discover -s tests -v
python -B tests/hid.py
node --test tests/preview_reconnect.cjs
```

如需制作试用包，在同级目录构建同版本的 [xiaozhuaji-mcp](https://github.com/ifmew/mewlens-mcp/tree/v0.16.3)，再运行 `python -B tools/package_trial.py --connector ..\xiaozhuaji-mcp\dist\xiaozhuaji-mcp.exe`。请使用这个入口打包 Android 和 Windows 两端。

## 许可

项目自有代码采用 [Apache License 2.0](LICENSE)。Go、Tailcat 等第三方组件保留各自的[许可及声明](app/src/main/assets/THIRD_PARTY.txt)。
