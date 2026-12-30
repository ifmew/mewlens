# 帧率与逐页复核

0.15.2 在模拟器和桌面回放中分别改变曝光间隔、确认等待和换文件时间。固定相同的合成文件与版面后，每次只改变一个条件。新曝光到达前的重复画面不能计为一次新观察。

观察真实设备时，先检查 `devices` 中的 `capture_file.finder_1080p`，再比较首屏等待、有效帧和补拍次数。目标频率只限制发送动作的上限。曝光、滚轮生效和画面稳定都需要时间。

[StreamTrial.java](../tests/capture/StreamTrial.java) 和 [cadence.py](../tests/capture/cadence.py) 用于离线模拟和统计。连续展示属于桌面实验，当前 APK 仍逐页核对。操作方法见[采集说明](capture.md)。
