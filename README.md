# MemSentinel · 内存哨兵

一个自用的 Android 内存管理与后台冻结工具，由 **主程序 App** 与 **LSPosed 模块** 两部分组成。

不依赖 Gradle，用 `aapt2 + javac + d8 + zipalign + apksigner` 直接产出可安装的签名 APK。

> 项目定位是「能跑、能验证、能看日志」的个人工具，不是面向大众的产品。所有冻结行为都以**内核状态实锤**为准，不接受「调用成功」这种账面结论。

---

## 功能

### 主程序 `xyz.p20081021.memsentinel`
- 内存总览：MemTotal / MemAvailable / Zram / Swap / 内存融合，实时曲线
- 进程排行：按占用排序，支持单进程详情
- 策略链清理：`节流 → Trim Memory → 文件缓存回收 → Zram 缓冲 → 兜底逐出`，逐级递进，前一级见效就停
- 应用评分：根据前台次数、前台时长、后台驻留、被拒次数学习使用习惯，半衰期 7 天
  ```
  score = 30×fast + 4×min(fgCnt,20) + min(fgMin,25) + 3×slow − 8×reject   (封顶 100)
  ```
- 墓碑管理：手动名单、冻结延迟、超时解冻、实时状态（冻结中 / 闲置 / 在跑 / 无进程）
- 白名单、强杀拦截、adj 拉回、心跳检测
- 模块日志一键导出到 `/sdcard/Download/`

### LSPosed 模块 `xyz.p20081021.memsentinel.lspatch`
- 运行在 `system_server` 内，Hook AMS 的进程生命周期
- 后台进程 adj 拉回、拦截强杀、白名单豁免
- 墓碑冻结引擎（见下）
- 内存环形日志（400 条），经 ContentProvider 累积，供主程序导出

---

## 冻结引擎

### 四级级联

| 顺序 | 入口 | 说明 |
|---|---|---|
| 1 | 系统入口 `forceFreezeAppAsyncLSP` / `freezeAppSyncLSP` / `freezeAppAsyncLSP` | 与 `am freeze` 同源，保留 AMS 记账，系统回前台时会自己解冻 |
| 2 | 直写 `/sys/fs/cgroup/uid_X/pid_Y/cgroup.freeze` | 内核落点与 libprocessgroup 完全相同，但绕开厂商 task_profiles 缺失 |
| 3 | cgroup v1 `freezer.state` | 老内核 |
| 4 | `SIGSTOP` | 最后手段，**只停线程不冻 binder**，需用户显式勾选 |

每一级都要回读内核事实（`cgroup.freeze = 1` 或进程状态 `T`）确认，不通过才降级；不认「调用成功」。

### 安全设计

- **binder 先冻**：直写前先 `freezeBinder(pid, true)`，避免其它进程同步调用被冻进程时一直阻塞；失败立即回滚
- **路径白名单**：直写路径必须形如 `/uid_10086/pid_1234`，进程落在 cgroup 根时写下去会冻结整机，硬性拦截
- **回前台真解冻**：`startActivity` / `moveTaskToFront` 等钩子里同步解冻，解冻完再删账
- **启动清理**：模块启动时解开上一轮残留的冻结（临时 root 下模块可能死过一次）
- **反复解冻退避**：被厂商解冻最多重冻 3 次，之后放弃，避免无限拉扯
- **解冻钩子未就绪则不冻结**：唯一的安全阀
- **主程序紧急解冻**：root 直写 `cgroup.freeze=0` + `SIGCONT`，不依赖模块

### 临时 root 适配

冻结能力只取决于内核是否对应用 cgroup 开放 freezer，与 root 是否永久无关；
但临时 root 下模块可能先于冻结状态消失，所以：

1. 开启墓碑前检查模块心跳，钩子未运行直接拒绝开启
2. 受限 ROOT 下开启墓碑需二次确认，说明重启后模块失效的后果
3. 墓碑页直接显示平台能力、系统冻结器开关、模块心跳
4. 状态判定只认内核事实，读不到就显示「状态未知」，绝不猜成「冻结中」

> 排查 OriginOS 6 上「墓碑不生效」的完整证据链见 [docs/VIVO_FREEZE_FIX.md](docs/VIVO_FREEZE_FIX.md)。

## 构建

### 前置
- JDK 8 或 17
- Android SDK `build-tools`（33 或 34）
- `android.jar`（API 33 即可）
- 模块额外需要 Xposed API 82 jar：
  `https://maven.aliyun.com/repository/public/de/robv/android/xposed/api/82/api-82.jar`

> ⚠️ 模块构建必须把 `assets/xposed_init` 打进 APK，LSPosed 靠它找入口类。
> `aapt2 link` 不会打包 assets，`app_lsp/build.sh` 已补上这一步并加了构建期自检；
> 缺这个文件时模块能勾选、能显示已启用，但所有钩子都不会执行。

### 命令
```bash
# 主程序
ANDROID_SDK_ROOT=/path/to/sdk \
BUILD_TOOLS=/path/to/sdk/build-tools/34.0.0 \
ANDROID_JAR=/path/to/sdk/platforms/android-33/android.jar \
JAVA_HOME=/path/to/jdk \
./app/build.sh

# 模块
XPOSED_JAR=/path/to/api-82.jar ./app_lsp/build.sh
```

可用环境变量：

| 变量 | 默认 | 说明 |
|---|---|---|
| `ANDROID_SDK_ROOT` | `/home/user/sdk` | SDK 根目录 |
| `BUILD_TOOLS` | `$ANDROID_SDK_ROOT/bt/android-14` | build-tools 目录 |
| `ANDROID_JAR` | `$ANDROID_SDK_ROOT/pf2/android-13/android.jar` | 编译用 android.jar |
| `JAVA_HOME` | `/home/user/jdk17` | JDK |
| `XPOSED_JAR` | `/home/user/api82.jar` | 仅模块 |
| `KEYSTORE` | `app/debug.keystore` | 签名库，不存在会自动生成调试签名 |
| `OUT_DIR` | 仓库根目录 | APK 输出目录 |

版本号从 `AndroidManifest.xml` 读取，改清单即改产物名，不会脚本与清单不同步。

---

## 安装

1. 设备需 **root**（Magisk / KernelSU 均可）+ **LSPosed**
2. 安装主程序与模块两个 APK
3. LSPosed 里启用模块，作用域勾选 **系统框架（android）**
4. 重启设备（或重启 system_server）
5. 主程序授予 root 权限，进入「墓碑」页配置名单

> 临时 root（LKM 漏洞加载）方案下，重启会卸载内核模块，钩子全部失效，需要重新注入。

---

## 兼容性

| 能力 | 最低版本 |
|---|---|
| 内存监控、评分、清理 | Android 8.0 (API 26) |
| 墓碑冻结 | **Android 11 (API 30)** |

- 冻结链路依赖 `CachedAppOptimizer` 与 `Process.setProcessFrozen`，Android 10 及以下没有落点
- Hook 使用全限定类名 `com.android.server.am.CachedAppOptimizer`；AOSP 服务类不混淆，主流 ROM 均存在，但极端魔改 ROM 可能改名
- 厂商若自带私有冻结机制（如 vivo `VivoFrozen`），可能与手动冻结策略互相拉扯，表现为「冻 → 解 → 再冻」循环；建议关闭系统侧的后台智能冻结

## 已知限制

- 绕开系统登记后，切回前台依赖模块钩子解冻，若出现黑屏可先在模块设置页「全部解冻」
- 多进程应用会按包名枚举全部 pid 一并冻结，但新 fork 的子进程需等下一轮轮询
- 日志上限 400 条 / 400KB，超出环形覆盖

---

## 目录结构

```
.
├── app/                    主程序
│   ├── AndroidManifest.xml
│   ├── build.sh
│   ├── res/
│   └── src/xyz/p20081021/memsentinel/
│       ├── MainActivity.java      UI、监控、墓碑判定、日志导出
│       ├── AutoService.java       前台服务、策略链、白名单、evict
│       ├── Brain.java             使用习惯评分
│       ├── Priori.java            评分先验与阈值
│       ├── AppPicker.java         应用选择器
│       ├── WhiteProvider.java     白名单/配置 Provider
│       ├── TombLogic.java         墓碑状态判定纯逻辑
│       ├── RootTomb.java          root 侧探测/紧急解冻
│       ├── PersistJobService.java 持久化
│       └── ReviveReceiver.java    自启
├── app_lsp/                 LSPosed 模块
│   ├── AndroidManifest.xml
│   ├── build.sh
│   └── src/xyz/p20081021/memsentinel/lspatch/
│       ├── Entry.java             Hook 入口、配置、墓碑循环、日志
│       ├── FreezeCore.java         冻结决策纯逻辑（可单测）
│       ├── FreezeEngine.java       冻结执行引擎（探测/级联/解冻/binder）
│       ├── SettingsActivity.java  模块状态页
│       └── CfgProvider.java       状态/日志 Provider
├── test/TestRunner.java     纯逻辑单测（cgroup 解析、CPU 换算、状态分类）
├── docs/                    架构、测试报告、OriginOS 冻结排查
└── MemSentinel_v*.apk       预构建产物
```

## 测试

```bash
cd test
javac TestRunner.java && java TestRunner
```

72 项逻辑用例，直接测产品代码（FreezeCore / TombLogic / RootTomb），覆盖 cgroup 路径解析、直写路径白名单、策略级联顺序、重冻退避、状态判定、root 扫描解析、紧急解冻命令安全性。详见 [docs/TEST_REPORT.md](docs/TEST_REPORT.md)。

---

## 免责声明

- 需要 root 与 LSPosed，冻结系统进程可能导致界面卡顿、应用无响应，请自行评估风险
- 本项目仅用于个人学习与设备管理，不保证适配任何特定机型
- 签名使用调试密钥，请勿用于分发或商业用途
- 使用本工具造成的任何数据丢失或设备异常，作者不承担责任

## License

MIT
