# MewLens（小爪机）

**让 AI 编程助手通过 Android 手机看现场屏幕，在获准时操作键鼠、回看结果。**

## 改一行代码，要来回几趟？

漏洞公告一发布，攻击者就可以借助 AI 分析补丁、寻找攻击机会。可在隔离环境里，负责修复的工程师往往连不上外部模型，也用不了平时的 AI 编程助手。即使现场允许拍屏求助，一次排查也常常这样开始。

> **远端**　「麻烦把报错那几行拍给我，带上行号。」
>
> **现场**　「发过去了。右边有点糊，看得清吗？」
>
> **远端**　「看清了，这里拿到的是个空值。能再拍一下调用这个方法的那几行吗？我想看看这个值是从哪儿传进来的。」

等照片传回来，远端工程师给出修改建议，现场同事照着改代码、重新编译、跑测试，再把结果拍回去。要是换了个地方报错，两边又得从「麻烦再拍一张」开始。

**远端等着看下一段代码，现场等着知道下一步怎么改。** 只要一方腾不出手，排查就停在上一张照片上。

## 哪些往返可以省下来？

把手机固定在屏幕前，通过 MCP 连上编程助手。目标电脑无需联网，也无需安装客户端。手机和助手之间仍需网络连接。

- **现场人员操作电脑，助手自己拍。** 工程师把代码翻到相应位置，助手按需拍高清照片，读行号、对照上下文。看不清可以自己重拍，不必每次都请人举起手机、对焦、发图。需要切换文件时，双方还可以语音对讲。
- **允许远程输入时，助手也能自己翻。** 把 [EmulStick 仿真键鼠接收器](docs/emulstick.md)（需另备）插入目标电脑的 USB 口。助手可以在编辑器里查找调用处、翻页，逐步核对屏幕上的代码。现场人员确认修复方案后，助手还可以在授权范围内修改代码、重跑测试、核对结果。

省下这些往返，双方就有时间一起判断更重要的问题。比如，这个参数为空时，应该使用默认值，还是提示用户补填？

只看画面或对讲无需接收器。**手机原生蓝牙 HID 直连电脑仅用于本地测试。**

> [!IMPORTANT]
> **拍成照片的日志和代码，仍受现场的数据管理要求约束。** 使用前请确认现场允许拍屏，且画面可以交给所选的智能体和模型处理。语音传输、外接 USB 设备和远程输入也需分别确认。禁止拍摄的区域请勿使用。

## 下载试用

**[下载 0.16.4 试用包](https://github.com/ifmew/mewlens/releases/download/v0.16.4/xiaozhuaji-0.16.4-trial.zip)** · [校验文件](https://github.com/ifmew/mewlens/releases/download/v0.16.4/xiaozhuaji-0.16.4-trial.zip.sha256) · [只下载 APK](https://github.com/ifmew/mewlens/releases/download/v0.16.4/xiaozhuaji-0.16.4.apk) · [Windows 连接器源码](https://github.com/ifmew/mewlens-mcp)

小爪机的英文名为 **MewLens**。已发布的试用包沿用 `xiaozhuaji` 文件名，已有用户无需因改名重装或重新配对。

试用包适用于 Android 10 及以上和 Windows x64。内含 APK、`xiaozhuaji-mcp.exe`、两份 SHA-256 校验文件和[试用说明](docs/小爪机试用说明.txt)。只用手机取景或在独立局域网直连时，单独安装 APK 即可。

> [!WARNING]
> MCP 配对会开放相机、语音和已连接的键鼠。请先将密码、个人信息和未经授权的内容移出画面。连接信息只交给可信的私密会话。**「关闭 MCP」会停止共享并保留配对。要撤销 Tailcat 授权，请点「帮助 → 连接管理 → 移除连接」。**

## 第一次使用

1. **准备手机。** 安装 APK，按需要授予相机、麦克风和附近设备权限。首次启动默认开启 Tailcat。让手机保持前台，后摄 1× 横向对准测试画面，屏幕四周留一点余量。
2. **注册连接器。** 在运行智能体的 Windows 电脑上把试用包解压到固定目录。将 EXE 配置为 stdio MCP 服务，参数为 `-capture`。使用 Codex CLI 时，在解压目录打开 PowerShell，运行下方命令，然后重启客户端。
3. **首次连接。** 在手机「帮助」中点「复制给 Agent」，把整段内容交给可信智能体。首次调用 `devices` 时传入其中的 `connection`，随后用 `devices({})` 检查 `online`、`sharing` 和 `camera` 是否都为 `true`。
4. **先只看画面。** 试着让智能体“拍一张测试画面，描述看到的内容，先不要操作鼠标和键盘”。无需蓝牙即可拍照。

```powershell
codex mcp add fieldlens -- (Resolve-Path .\xiaozhuaji-mcp.exe).Path -capture
```

## 用 EmulStick 操作键鼠

1. 把 EmulStick 插到**要操作的电脑**的 USB 口，确认接收器处于「原生组合键鼠」模式。电脑会识别出 USB 键盘和鼠标，电脑自身的蓝牙可以关闭。
2. 打开**手机**蓝牙。在小爪机点「选择电脑 → EmulStick · 搜索 USB 接收器」，允许附近设备权限，核对地址末四位后连接。已连接其他设备时，先点「断开键鼠」，再点「换电脑」。
3. 手机显示「EmulStick」和「断开键鼠」后，用 `devices({})` 确认 `keyboard` 和 `pointer` 就绪。打开空白文档，切到美式英文键盘布局，确认焦点后输入 `Lens42!`，不回车、不保存。结果不明确时先停下并重新拍照。

使用接收器时，跳过「新配对」和「键鼠自检」。前者用于手机与电脑直接配对，后者仅检查手机的原生蓝牙 HID 注册。请在用完后断开键鼠并拔下接收器。[连接与排查](docs/emulstick.md)

**仅限本地测试的蓝牙 HID 直连**需要手机和测试电脑同时开启蓝牙。在手机点「选择电脑 → 新配对」，从电脑端添加手机，核对配对码后回到小爪机选中测试电脑。

## 选择连接方式

| 方式 | 适用场景 | 访问范围 |
| --- | --- | --- |
| Tailcat | 手机与智能体不在同一网络，使用 [Windows 连接器](https://github.com/ifmew/mewlens-mcp) | 默认通过公共 DERP 建立连接，能直连时使用点对点通信。持有邀请的首个连接器可接入，手机无需再次确认。 |
| 局域网 MCP | 在可信、隔离的 Wi-Fi 内，直接使用手机显示的 Streamable HTTP 地址 | **明文 HTTP，同网段设备无需额外验证即可看画面、拍照和操作键鼠。** 不要在公共或共享网络启用，不要转发到公网。 |
| 仅本机取景 | 只用手机拍屏 | 先关闭 MCP，再选「仅本机取景」。 |

### 从 0.16.3 升级

请覆盖安装 APK、替换 EXE 并重启连接器。两端一起更新后，0.16.3 已保存的 Tailcat 配对可继续使用。手机使用 Android Keystore，电脑使用当前 Windows 用户的 DPAPI 保护配对记录。不要把邀请、预览链接、配对文件或未遮挡的截图贴到 Issue。

- **暂停共享**时点「关闭 MCP」。相机、语音和远程操作停止，蓝牙键鼠仍连接。重新开启 MCP 或从桌面重新打开应用后，原电脑可自动重连。用 `devices({})` 检查状态，再用 `live_preview` 取得新链接。
- **撤销授权**时点「帮助 → 连接管理 → 移除连接」。即使电脑离线或 MCP 已关闭，也能让旧电脑和旧邀请立即失去访问权限。连接器收到通知后会删除配对并停止重试。再次连接需要新邀请。
- 切换到局域网会保留 Tailcat 配对。更换中继前请先移除原连接。局域网共享需单独点「关闭 MCP」停止。

## 工具和示例

| 用途 | MCP 工具 |
| --- | --- |
| 查状态、拍照、取景、换镜头 | `devices`、`take_photo`、`live_preview`、`switch_camera` |
| 操作键鼠并回看 | `act_and_observe` |
| 语音和对讲 | `speak`、`listen`、`call`、`hangup` |
| 日常采集 | `capture_file` 启动，`capture_status` 查进度，`capture_range` 直接取图 |
| 核对与中断处理 | `capture_result` 查来源清单，`capture_cancel` 停止采集，`capture_retry` 仅续采按行任务 |

Windows 连接器初始提供 9 个工具。带 `-capture` 启动并通过 Tailcat 接入支持采集的手机后，刷新 `tools/list` 可发现 15 个。手机的局域网直连服务也支持单文件采集。

当前源码默认用 PageDown 采集整页并返回 2 位灰度 PNG。读图时核对首尾、接缝和易混字符，必要时用 `text_bits=0` 取彩色原图。按行校验和续采用 `mode="adaptive_step"`。0.16.4 试用包仅支持按行。

- [单文件采集参数与恢复](docs/capture.md)说明如何确认行号、画面重叠和缺口。
- [拍屏校准](docs/pilot-screen.md)配有[离线测试页](examples/screen-check.html)，可先在无敏感资料的显示器上试拍。
- [可选桌面执行器](docs/pilot.md)使用 Python 和本地视觉模型，提供逐段回读和任务恢复。它与 Windows 连接器独立，源码位于 `desktop/pilot/`。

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

如需制作试用包，在同级目录构建同版本的 [MewLens MCP](https://github.com/ifmew/mewlens-mcp/tree/main)，再运行 `python -B tools/package_trial.py --connector ..\mewlens-mcp\dist\xiaozhuaji-mcp.exe`。请使用这个入口打包 Android 和 Windows 两端。

## GitHub Actions

[MewLens Android](https://github.com/ifmew/mewlens/actions/workflows/build.yml) 在推送到 `main`、向 `main` 提交 PR、推送版本标签或手动运行时检查源码和 Git 历史，运行离线测试，并用 `.\tools\build.ps1 -NoDeploy -Unsigned` 构建四种架构。可从运行页面下载 `android-unsigned`，保留 7 天。该 APK 尚未签名，不能直接安装。

发布时先公开[同版本的 Windows 连接器](https://github.com/ifmew/mewlens-mcp/releases)，再推送与 `versionName` 一致的 `v` 标签。工作流校验连接器后创建预发布草稿。维护者核对云端产物，在本机签名、验证证书并运行打包脚本，复核后再附加文件并公开。签名私钥和口令只保存在本机。

## 许可

项目自有代码采用 [Apache License 2.0](LICENSE)。Go、Tailcat 等第三方组件保留各自的[许可及声明](app/src/main/assets/THIRD_PARTY.txt)。
