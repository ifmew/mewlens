# 单文件采集的模拟验证

0.15.0 的模拟测试用程序绘制编辑区和行号。样例由 [CaptureInstrument.java](../tests/capture/CaptureInstrument.java) 和 [CaptureReplay.java](../tests/CaptureReplay.java) 生成。测试从已知文本和像素出发，比较采集结果与源帧。

桌面回放把 1,000 行的合成样例拼成 1664 × 30000 的图像。原始测试中，输出的 49,920,000 个像素与渲染结果一致。测试还覆盖中断、续采、跳滚、模糊、折叠、标签变化和末行检查。

在仓库根目录运行 `./tools/build.ps1 -TestOnly` 可复查 Java 回放。它验证采集逻辑和图块拼接，无法测量手机镜头、现场光线、蓝牙延迟或文字识别准确率。实际使用时请按[采集说明](capture.md)核对首屏和末屏。
