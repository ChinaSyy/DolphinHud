# DolphinHud（海豚 HUD 手机端）

旧手机放仪表台当 HUD：通过蓝牙 SPP 接收车机端 DolphinRange 推来的车速，
横屏全屏黑底绿字大数字，正向显示，放在仪表台上直接看。

## 数据链路与延迟

```
车机 DolphinRange (BydSource 车速 50ms 快通道 / 其他数据源的 reading 流)
  -> HudServer 变化即发 (NDJSON 一行一条，如 {"speed":52.0,"soc":67,"power":18.4,"ts":...})
  -> 蓝牙 SPP (RFCOMM)
  -> DolphinHud 逐行读取，收到就立刻刷新大数字
```

- 不走周期轮询：车机端攒到新车速就立刻写出，手机端读到一行就刷一帧。
- 高德导航数据（DolphinRange 1.5.7+）：车机监听高德标准广播
  `AUTONAVI_STANDARD_BROADCAST_SEND`（KEY_TYPE=10001），把转向箭头、
  距转向点距离、下一道路名、限速等字段拼进同一行 JSON；手机端在大数字
  下方显示「x米后 左转进入XX路」，巡航时显示当前路名、限速和航向箭头，
  测速点会提示剩余距离。演示模式下车机端会轮播模拟导航，方便先验显示。
- 稳速无变化时靠 1 秒心跳行保活；数据源断开超过 2 秒，车机改发不含
  `speed` 的行，手机端立刻变灰 `--`，不会挂着陈旧车速。
- 实际下限由车速读取周期决定：BYD 直读时车速 50ms 一帧，其余数据源
  沿用各自的更新节奏。目标端到端约 100–200ms。

## 使用

1. 车机装 DolphinRange 1.5.6+，设置 → 手机 HUD 打开「HUD 车速推送（蓝牙）」。
2. 先在手机系统蓝牙里与车机配对一次。
3. 手机装本 App，首次运行选择车机蓝牙；之后启动自动连接、断线自动重连。
4. 长按大数字可调整超速阈值（默认 120 km/h），超过阈值数字变红。

前置：车机端推送随 DolphinRange 进程存活，建议同时开启车机端悬浮窗保活。

## 地图模式（高德 JS API）

借鉴 esp32-bike-nav-display 的软件方案：右上角点按打开设置，填入你自己的
高德 Web端(JS API) Key 与安全码，点「保存并进入地图」。页面用高德驾车路线
规划，手机 GPS 提供位置/航向，地图按航向旋转（车头朝上）、显示路线和下一
转向卡；若车机端装了 DolphinRange 1.5.7+ 且蓝牙连着，定位优先用车机广播的
经纬度/航向/车速（车外天线更准），手机 GPS 兜底。返回键回到 HUD 大数字模式。没有 Key 时只显示加载失败提示。
注意：地图模式的路线是手机高德自己规划的，可能与车机高德路线不一致；
HUD 大数字模式仍走车机广播数据，两者是两个模式。

## 在线更新

与 DolphinRange 同款机制：启动时从 GitHub 仓库
`ChinaSyy/DolphinHud` 的 `release/site/update.json`（依次尝试直连、
ghfast、gh-proxy 三个镜像）读取最新版本，与本机 versionCode 比较；
有新版时顶部提示「发现新版本，点屏幕更新」，点击后下载并校验
大小/SHA-256，校验通过才调起系统安装器。查不到清单或无新版时静默。

## 构建

与 DolphinRange 同级工程，复用同一套 Gradle/AGP/Kotlin 版本：

```powershell
$env:JAVA_HOME="F:\AndroidStudio\jbr"
.\gradlew.bat assembleDebug
```

产物：`app/build/outputs/apk/debug/app-debug.apk`。
