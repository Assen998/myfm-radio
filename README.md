# 我的调频 · MyFM Radio

一个干净、无广告、无账号的安卓网络收音机。中文音乐台优先，也支持搜索全球电台。

<p align="center">
  <img src="docs/screenshot.png" width="300" alt="我的调频 界面">
</p>

## 特性

- **四个 Tab** — 音乐台 / 历史 / 收藏 / 搜索
- **15 个内置音乐台** — 全部实机验证可播，含「80后音悦台·河南网络电台」
- **全球搜索** — 基于 [radio-browser](https://www.radio-browser.info/) 开放数据库
- **热门推荐** — 中文音乐台优先，不给你看一堆听不了的欧美台
- **定时关闭** — 15/30/60/90 分钟，状态栏实时倒计时，到点自动停止
- **后台播放** — 前台 Service + 音频焦点，切后台/息屏不断，别的 App 出声会自动让出
- **蓝牙断开自动停播** — 用蓝牙音箱听时断开连接会自动停止
- **应用内更新** — 启动时静默检查新版本，有更新才在顶栏出现按钮
- **播放历史** — 最近 30 条，去重
- **收藏** — 本地持久化
- **无广告 · 无账号 · 无统计 · 不申请多余权限**

## 下载

前往 **[GitHub Releases](https://github.com/Assen998/myfm-radio/releases)** 页面下载最新版 APK。

- 系统要求：Android 7.0 及以上（minSdk 24）
- 支持 `AAC / HE-AAC / AAC+ / HLS(m3u8) / FLAC / Vorbis / Opus`，用 ExoPlayer 解码

> 如果装过更早的 `com.mi6.radio`（Mi6 收音机），包名不同会共存，需要手动卸载旧的。

## 构建

**不需要 Gradle，不需要 Maven**，全手动调用 SDK 工具链：`aapt2 → javac → d8 → zipalign → apksigner`。

```bash
export ANDROID_HOME=$HOME/android-sdk      # build-tools 34.0.0 + platforms/android-34
export JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64
bash build-apk.sh                          # 产物：MyFM.apk
```

ExoPlayer 依赖已转成 jar 放进 `libs/`，开箱即可编译，不用联网拉依赖。

> 签名密钥不在仓库里（`.gitignore` 排除了 `*.keystore`）。自己发版请用 `keytool` 生成一个，或改 `build-apk.sh` 里的 keystore 路径。

## 工程结构

```
app/src/main/
  AndroidManifest.xml          versionCode / versionName 必须显式写
  java/com/myfm/radio/
    MainActivity.java          四 Tab 界面、定时弹层、列表渲染
    RadioService.java          前台 Service + ExoPlayer + 音频焦点 + 定时器 + 蓝牙监听
    RadioData.java             电台数据、搜索/热门、收藏与历史
    RadioApp.java              通知渠道
    Updater.java               检查更新 / 下载 APK / 拉起安装器
    ApkProvider.java           把下载的 APK 以 content:// 交给安装器
  assets/stations.json         内置电台（可直接编辑增删）
  res/layout/activity_main.xml 布局
libs/                          ExoPlayer 2.18.1 九个 jar + guava
build-apk.sh                   构建脚本
docs/screenshot.png            截图
```

## 加 / 改内置电台

编辑 `app/src/main/assets/stations.json`，重新构建：

```json
[{"name": "台名", "url": "https://...", "tag": "音乐", "codec": "MP3"}]
```

加之前建议在目标手机上用 `ffplay` 实测可达（无限直播流用 `curl` 探测会静默超时，看起来像源站挂了）。

## 许可

未附加开源协议。如需使用请先联系作者。