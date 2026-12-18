# BRQ_OneKey_ROOT
[README.md](https://github.com/user-attachments/files/36529523/README.md)
# BRQ 一键提权（BRQOneKey）

面向 **BRQ-AN00 / HarmonyOS + Android 12 / 5.10.43 内核** 的一键提权工具。
走 **CVE-2026-43499 + Magisk live（内存态）**，不写系统分区、不替换 `/system`。

## 界面

两态设计：**待命中（黄 #F5B301）** → **提权成功（绿 #22E07A）**

- 仪表盘圆环：开口朝下 `start=138 sweep=264`，两端等高；未提权 progress=0 不画进度弧（无绿色）
- 右上角「获取 Shizuku 授权」胶囊按钮
- ROOT 状态卡：图标居中，未提权=锁（黄底）/ 成功=面具（绿底）
- CONSOLE：红黄绿三点 + 日志区 + 清空

## 授权通道（重要）

这台机器 **没有 `su` 二进制**（Magisk live 是内存态），所以：

| 通道 | 状态 |
|---|---|
| Shizuku（api + **ShizukuProvider**） | ✅ **主通道，能授权就靠它** |
| Shizuku AIDL 自 bindService | 兜底 |
| su 二进制 | ❌ 本机不存在，正常 |

> **ShizukuProvider 绝对不能删**。Shizuku v11+ 的 binder 靠这个 ContentProvider
> 注入到本进程，删了 `Shizuku.pingBinder()` 永远 false，授权必失败。
> 删 provider 是历史上"授权不了"的根因。

## 构建

### GitHub Actions（推荐）
推送到仓库即触发 `.github/workflows/build-apk.yml`，产物在 Artifacts → `BRQ-apk`。

### 本地
```sh
gradle assembleDebug --no-daemon
```
产物：`app/build/outputs/apk/debug/app-debug.apk`

要求：JDK 17、Gradle 7.6.4（wrapper 已配）、Android SDK Platform 33。

## 关键配置（别乱改）

- `gradle.properties`：`android.useAndroidX=true` + `android.enableJetifier=true`
  —— Shizuku 的 api/provider AAR 依赖 AndroidX，关掉必编译失败
- `app/build.gradle`：`api 'dev.rikka.shizuku:api:13.1.5'` + `provider:13.1.5`
  —— **两个都要**，`provider` 负责注入 binder，`api` 负责调用
- `AndroidManifest.xml`：`ShizukuProvider`，authorities `${applicationId}.shizuku`
- `minSdk 24` / `compileSdk 33`，Java 8

## 安装后自检

1. 打开 App，看状态行
   - 黄色「Shizuku 已授权 · 待提权」→ 通道通了
   - 灰色「Shizuku 未连接」→ 去 Shizuku 应用管理里给本 App 授权
2. 若列表里**没有**本 App → 点右上角「获取 Shizuku 授权」
3. 点「一键提权」，成功变绿

## 兜底

App 拿不到通道时，手动执行：
```sh
sh /sdcard/Download/brq_root_magisk.txt
```
（MT 管理器终端 / adb shell 均可）

## 目录

```
app/src/main/
├── AndroidManifest.xml          # ShizukuProvider 在此，勿删
├── java/com/brq/tiquan/
│   ├── MainActivity.java        # 两态切换 setStage()
│   ├── GaugeView.java           # 仪表盘（刻度+渐变弧+发光端点）
│   ├── PrivShell.java           # 通道门面，只暴露自己的 Result
│   ├── ShizukuShell.java        # Shizuku api 库封装
│   ├── ShizukuBinder.java       # AIDL 兜底
│   ├── SuShell.java             # su 通道（本机不可用）
│   ├── Actions.java             # 提动作脚本拼装
│   └── Reflect.java             # 反射工具
└── res/
    ├── layout/activity_main.xml # 349 行，按 1236×2676 竖屏
    ├── drawable/                # 矢量图标 ic_magisk/ic_lock/ic_key
    └── values/{colors,strings,styles}.xml
```

## 已知限制

- `ic_magisk.xml` 是矢量近似（非 Magisk 官方尖角面具）
- 启动器图标为临时矢量，正式发布建议替换
- 本地无 Android SDK 环境时只做静态校验，真编译以 Actions 为准
