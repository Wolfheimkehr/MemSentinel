# MemSentinel 测试报告

时间：2026-12-07
被测版本：主程序 v2.24.0 (vC72)、模块 v1.22.0 (vC30)

## 一、逻辑单测（72 项，全通过）

运行方式：

```bash
javac -d out test/TestRunner.java \
      app/src/xyz/p20081021/memsentinel/TombLogic.java \
      app/src/xyz/p20081021/memsentinel/RootTomb.java \
      app_lsp/src/xyz/p20081021/memsentinel/lspatch/FreezeCore.java
java -cp out TestRunner
```

与旧版的区别：旧测试把被测逻辑抄了一份再测，测的是抄本；现在直接测产品代码。

| 模块 | 用例数 | 覆盖点 |
|---|---|---|
| cgroup 路径解析 | 8 | v2 路径、多行取 unified、空格拼接畸形输入、仅 v1、v1 freezer 路径、根 cgroup、空输入、null |
| 直写路径白名单 | 7 | 合法应用 cgroup、嵌套子目录、**拒绝根 cgroup**、**拒绝 uid 层**、空、null、相对路径 |
| 冻结事实 | 9 | freeze=1/0、读不到值时 T 状态兜底、读不到值且 S 状态不算冻住、值解析边界 |
| 策略级联 | 8 | 四层全开顺序、系统冻结器关闭时直落 v2、无能力无策略、信号需显式同意、首选策略、能力分级 |
| 重冻退避 | 6 | 首次可重冻、间隔过短不重冻、次数用完不重冻、失败 60 秒退避 |
| 进程状态位 | 5 | 普通名、带空格、带括号、畸形输入、null |
| 状态判定 | 16 | 冻结/暂停/在跑/闲置/未知、未知文案不写「冻结中」、CPU 百分比与回绕、tick 换算 |
| root 扫描 | 5 | 进程行解析、cgroup 路径、空清单不发命令、shell 为 null |
| 紧急解冻 | 3 | 数量统计、**命令只写 0 不写 1**、补发 SIGCONT |
| 能力探测 | 4 | v2 可用、无 freezer 结论、root 不可用、字段解析 |

## 二、本次修复的真实缺陷

1. **模块 APK 缺少入口声明（致命）**
   `app_lsp/build.sh` 只用 `aapt2 link` 打包 res 与清单，**aapt2 不打包 assets**，
   导致 `assets/xposed_init` 没进 APK。LSPosed 找不到入口类，`handleLoadPackage` 从不执行——
   模块能勾选、能显示已启用，但所有钩子都是死的。这也是 OriginOS 6 上「墓碑不生效」的首要原因。
   已在构建脚本中补上 assets 与 `META-INF/xposed/java_init.list`，并加构建期自检。

2. **回到前台只删账不解冻（严重）**
   原逻辑认为「importance<400 就说明系统已解冻」，直接 `frozen.remove()`。
   但直写 cgroup 冻上的进程系统并不知情，结果是应用被冻着却再也没人解冻。
   现在回前台一律先真正解冻再删账。

3. **冻结失败原因被吞（严重）**
   `setProcessFrozen` 在厂商 task_profiles 缺失时抛异常，原实现 `catch(Throwable){return false;}`，
   界面只能看到「调用了但 cgroup.freeze 仍为 0」。现在每一级失败都记录具体原因并上报。

4. **直写 cgroup 缺少路径校验（潜在致命）**
   若进程落在 cgroup 根，路径解析得到 `/`，直写会冻结整机。新增 `isAppCgroupPath()` 硬性拦截，
   并单独写了 7 条单测。

5. **冻结不冻结 binder（安全）**
   其它进程同步调用被冻进程会一直阻塞。现在直写前先 `freezeBinder`，失败回滚。

6. **Android 16 接口失配（兼容）**
   `AMS.freezeProcess` 已移除、`unfreezeAppLSP` 变为三参、`isFreezerSupported()` 不再是 CAO 的静态方法。
   现在按版本逐个探测入口。

7. **假冻结误报（体验）**
   读不到 `cgroup.freeze` 时用「路径含 /frozen」兜底，会把目录名误判成冻结状态。已取消该兜底，
   改为显示「状态未知」。

## 三、构建验证

两个 APK 均已在本地产出并签名：

```
MemSentinel_v2.24.0.apk        versionCode 71  targetSdk 27
MemSentinel_LSPatch_v1.22.0.apk versionCode 29 targetSdk 33
```

模块 APK 内已确认包含：

```
assets/xposed_init
META-INF/xposed/java_init.list
classes.dex
```

签名校验通过（v1+v2+v3），`aapt2 dump badging` 读出的包名/版本号与清单一致。

## 四、无法在本机验证的部分

以下必须真机验证，步骤见 `docs/VIVO_FREEZE_FIX.md` 第四节：

- `Freezer.freezeBinder` 与 `setProcessFrozen` 在 OriginOS 6 内核上的实际返回值
- 厂商是否对 `shouldNotFreeze()` 做了私有拦截（表现为系统入口空转，直写仍可生效）
- 冻结后点开应用是否秒开（依赖同步解冻钩子是否命中）
- vivo 自带冻结管理是否会反复解冻（已有 3 次重冻退避）
