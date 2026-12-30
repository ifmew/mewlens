# 桌面端的本地视觉检查

小爪机在手机上取景。桌面端的 `desktop/pilot/eyes.py` 只判断给定画面，不操作鼠标键盘。它不读取电脑桌面、不调用浏览器接口，也不自动下载、启动、切换模型。需要已有的本机 Basalt 视觉服务或兼容服务。默认用 127.0.0.1 的 18097 端口和模型别名 `qwen4-35b-a3b-ultra`，只请求 `/v1/chat/completions`。服务须支持图像、严格 JSON Schema 和关闭思考的请求参数。

## 调用

从小爪机工程根目录使用 Python 3.10 或更新版本，依赖 Pillow。例中的 `frame` 是已获准在本机处理的当前画面，可以是 Pillow 图像、JPEG 或 PNG 字节。

```python
from desktop.pilot.eyes import LocalEyes

eyes = LocalEyes()
field = "前台库存查询页，商品编号输入框"
before = eyes.check(frame, "focus", field)
after = eyes.check(next_frame, "text", field, expected="Lens42")
```

每次调用只核对一帧。上层负责前后帧的时序、目标设备、输入回执和页面变更检测。文字比较的期望值仅用于本地逐字符核对，请勿把它写入字段描述。不要在不可见或敏感的密码、验证码等输入框使用回读。

| kind | 通过条件 |
| --- | --- |
| focus | 指定的前台可编辑区域确有焦点，输入指示为英文，无遮挡 |
| ime | 能看到英文输入指示，默认查右下角，也可用 target 指定指示位置 |
| text | 满足焦点及英文条件，全部内容清晰可见，大小写、空格、标点与 expected 完全一致。支持空值，期望值最多 4096 字符。视口放不下时须停下核对 |
| control | 指定的可用控件唯一且无遮挡，point 为当前输入图中的像素中心 (x, y)。使用裁剪图需先换算偏移 |
| dialog | 最前面的弹窗与描述一致 |
| state | 当前可见结果与条件一致。单次成功无法证明它来自本次动作 |

返回值包含 `ok`、`reason`、`point` 与 `ime`。只有 ok 为真时才接受该帧的判断。异常、遮挡、重复控件、截断、服务断开、返回了其他模型的结果等情况均拒绝。不得把误拒绝解释为同意，也不要因超时重发已经送出的输入。中文输入法或不明确的状态不会自动切换。

## 数据和限制

只向回环地址发送重新编码的像素、任务类型对应的提示词和目标描述，不跟随重定向，不走系统代理。接口不返回抄录值，不写帧或模型自由文本。需要另外确认本地模型进程可信且没有保存请求。请勿把敏感画面发送给未核实的进程。若画面经过裁剪，请保留判断所需的窗口标题、活动输入区和中英文指示器。模型可能误判，尤其是小字、灰度、反光、遮挡和相似控件。关键动作应由外层独立核验。

## 复验

从工程根目录运行以下测试，默认离线。设置环境变量后会调用已经启动的本机模型，样例采用 Windows 的 Consolas 和微软雅黑字体。

```powershell
python -B -X utf8 -m unittest discover -v -s tests -p test_pilot_eyes.py
$env:FIELDLENS_TEST_QWEN = '1'
python -B -X utf8 -m unittest discover -v -s tests -p test_pilot_eyes.py
```

在本机隔离 Qwen4 上通过了 20 次合成画面判断，包含正反例、中文和缺失输入指示、遮挡、失焦、模糊、禁用和重名控件。开发中单独询问英文状态曾被拒绝，明确默认指示区域后原例通过。额外的灰度样例仍有一次英文状态误拒绝。这些结果不能推出实体拍摄或其他系统页面的正确率。

### 离线浏览器验收

另需本机 Chrome、Node.js 和可通过 `require("playwright")` 加载的 Playwright。若依赖位于其他工程，可把 `NODE_PATH` 设为对应的 `node_modules` 目录。模型须已就绪。

```powershell
$env:FIELDLENS_PILOT_LIVE = '1'
python -B -X utf8 -m unittest discover -v -s tests -p test_pilot_live.py
```

测试在隔离的无头 Chrome 中渲染合成库存页，禁止页面外连。浏览器接收端使用 Playwright 送键、移动指针、点击和截图，右下角 ENG 和鼠标图像由夹具提供。Runner 只通过画面和本地模型判断，不读取 DOM。正例先排除结果已存在，核对焦点与英文指示，键入商品编号并完整回读，再查询、翻页、定位并点击 Details、核对弹窗、关闭并确认结果。反例先用 Tab 把焦点移到 Search，要求任务在发出文本前暂停。这项验收不涉及手机、实体键鼠、系统输入法或真实业务页面。
