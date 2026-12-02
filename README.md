# 我的调频 · MyFM Radio

一个干净、无广告、无账号的安卓网络收音机。中文音乐台优先，也支持搜索全球电台。

<p align="center">
  <img src="docs/screenshot.png" width="300" alt="我的调频 界面">
</p>

## 特性

- **应用内更新**：启动时静默检查 GitHub Release，有新版本才在顶栏显示「⬆ 更新」；同一版本只弹一次提示，下载到系统「下载」目录后拉起安装器
- **蓝牙断开自动停播**：正在用蓝牙音箱播放时，断开连接会自动停止（用扬声器播放时不受影响）
- **内置 15 个音乐台**（含「80后音悦台·河南网络电台」）


- **四个 Tab** — 音乐台 / 历史 / 收藏 / 搜索
- **14 个内置音乐台** — 全部实机验证可播
- **全球搜索** — 基于 [radio-browser](https://www.radio-browser.info/) 开放数据库
- **热门推荐** — 中文音乐台优先，不给你看一堆听不了的欧美台
- **定时关闭** — 15/30/60/90 分钟，状态栏实时倒计时，到点自动停止
- **后台播放** — 前台 Service + 音频焦点，切后台/息屏不断，别的 App 出声会自动让出
- **播放历史** — 最近 30 条，去重
- **收藏** — 本地持久化
- **无广告 · 无账号 · 无统计 · 不申请多余权限**

## 下载

[**MyFM.apk**](MyFM.apk) — 2.2 MB · Android 7.0+（minSdk 24）

```
包名    com.myfm.radio
版本    1.0.0
```

> 装之前如果装过旧包 `com.mi6.radio`（Mi6 收音机），包名不同会共存，需要手动卸载旧的。

## 解码

用 **ExoPlayer 2.18.1** 而不是系统 `MediaPlayer`，所以除了 MP3 还能放：

`AAC / HE-AAC / AAC+ / HLS(m3u8) / FLAC / Vorbis / Opus`

这很关键——中文电台里 AAC 和 HLS 的比例不低，系统播放器在部分机型上放不了。

## 构建

**不需要 Gradle，不需要 Maven**，全手动调用 SDK 工具链：`aapt2 → javac → d8 → zipalign → apksigner`。

前置：

```bash
# JDK 17+
# Android SDK：build-tools 34.0.0 + platforms/android-34
export ANDROID_HOME=$HOME/android-sdk
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
```

构建：

```bash
bash build-apk.sh
# 产物：MyFM.apk
```

依赖的三个 ExoPlayer AAR 已转成 jar 放在 `libs/`，开箱即可编译，不用联网拉依赖。

> 签名：仓库**不包含**签名密钥（`.gitignore` 里排除了 `*.keystore`）。想自己发版就用 `keytool` 生成一个，
> 或者改 `build-apk.sh` 里的 keystore 路径。

## 工程结构

```
app/src/main/
  AndroidManifest.xml          versionCode / versionName 必须显式写
  java/com/myfm/radio/
    MainActivity.java          四 Tab 界面、定时弹层、列表渲染
    RadioService.java          前台 Service + ExoPlayer + 音频焦点 + 定时器
    RadioData.java             电台数据、搜索/热门、收藏与历史
    RadioApp.java              通知渠道
  assets/stations.json         内置电台（可直接编辑增删）
  res/layout/activity_main.xml 布局
libs/                          ExoPlayer 2.18.1 九个 jar + guava
build-apk.sh                   构建脚本
MyFM.apk                       已签名成品
docs/screenshot.png            截图
```

## 加 / 改内置电台

编辑 `app/src/main/assets/stations.json`，重新构建：

```json
[{"name": "台名", "url": "https://...", "tag": "音乐", "codec": "MP3"}]
```

**加之前一定用 `ffplay` 在目标手机上验证可达**，不要用 `curl`（见下方第 4 条）。

## 手动构建踩过的四个硬坑

留档给后来人，也都是我实际踩过的：

**1. d8 8.2.2：任何带 `this$0` 的内部类都会让它崩溃**

匿名类和**非静态**命名内部类都算，报：

```
NullPointerException: Cannot invoke "String.length()" because "<parameter1>" is null
```

与 class 文件版本、是否引用第三方库都无关。**唯一安全写法 = `static` 嵌套类 + 显式传入所需引用**：

```java
private static final class TimerTick implements Runnable {
    private final MainActivity act;
    TimerTick(MainActivity a) { this.act = a; }   // 显式持有，编译器就不生成 this$0
    ...
}
```

排查：

```bash
for f in $(find build/classes -name "*.class"); do
  javap -p "$f" | grep -q 'this\$0' && echo "$f"
done
```

**2. `aapt2 link` 必须加 `-A app/src/main/assets`**

不然 `stations.json` 不进包，运行时电台列表全空——而且**不报任何错**，表现为"数据为空"。

**3. javac 失败必须 `exit 1`**

曾经写成 `javac ... | grep ... || true` 把编译错误吞掉，结果 APK 照样打出来、安装 `Success`、甚至能启动，
但一进界面就 `ClassNotFoundException`。脚本里现在加了 dex 关键类校验兜底。

**4. 电台可用性要用 `ffplay` 验，不要用 `curl`**

无限直播流会让 `curl -o /dev/null -w "%{http_code}"` 静默超时返回空码，看起来像源站全挂了。
实测有 9 个 qtfm 台 curl 全部空码，但 `ffplay` 一拉就拿到 `Stream #0:0: Audio: mp3, 44100 Hz, stereo`。

```bash
ffplay -hide_banner -nodisp -autoexit -t 2 -i <url> 2>&1 | grep "Stream #0:0: Audio"
```

## 技术备注

- **`codec` 为 `UNKNOWN` 的台不剔除，只排到后面**。radio-browser 没探测到编码 ≠ 放不了，
  CNR-3 音乐之声、AsiaFM亚洲音乐台、891线上音乐台都是这个状态。ExoPlayer 支持面宽，所以"确定可播的排前、未知的排后"更划算。
- **筛中文用 `language=chinese`**，别用 `country=CN`（radio-browser 里返回 0 条）。
- **电台可达性因设备网络而异**：同一个台在这里能播，换台手机可能完全连不上。内置列表是实机验证过的。
- **AAR 只从 `dl.google.com/dl/android/maven2` 下**。部分国内镜像的 `exoplayer-decoder.aar` 是残缺文件（17KB，无 classes.jar）。

## 许可

未附加开源协议。如需使用请先联系作者。