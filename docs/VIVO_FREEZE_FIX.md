# vivo OriginOS 6「主动墓碑不生效」排查与修复

> 结论先行：导致墓碑完全不生效的**首要原因不是冻结算法，而是模块 APK 少打了入口声明文件**
> （`assets/xposed_init`），LSPosed 找不到入口类，整个模块的钩子一个都不会执行。
> 其次才是冻结策略本身在厂商 ROM 上的适配问题。两者本次都已修复。

---

## 一、证据链

### 1. 模块根本没被加载（决定性）

`MemSentinel_LSPatch_v1.20.0.apk` 的内容：

```
AndroidManifest.xml
res/drawable/ic_launcher.xml
resources.arsc
classes.dex
META-INF/...
```

LSPosed 加载模块时按以下顺序找入口类：

1. `META-INF/xposed/java_init.list`（新约定）
2. `assets/xposed_init`（旧约定，内容为入口类全限定名）

两者都没有时，`handleLoadPackage()` 永远不会被调用。模块在 LSPosed 管理器里**能被列出、能勾选、能显示已启用**（因为 `xposedmodule` meta-data 是完整的），但实际上一行钩子代码都没跑。

成因：`app_lsp/build.sh` 只用 `aapt2 link` 打包 `res/` 与清单，而 **aapt2 不会打包 assets**，脚本里也没有手动 `zip` 进去。`app/src/.../assets/xposed_init` 文件本身是存在的（内容为 `xyz.p20081021.memsentinel.lspatch.Entry`），只是没进 APK。

修复：

- 构建脚本补上 `zip -r unsigned.apk assets`，并同时写入 `META-INF/xposed/java_init.list`（两种约定都满足）。
- 增加构建期自检：APK 内找不到 `xposed_init` 就直接构建失败，不再产出「看起来正常」的坏包。
- 修复后的 `MemSentinel_LSPatch_v1.22.0.apk` 已包含这两个文件。

> 安装后必须在 LSPosed 里确认：模块状态为「已激活」，作用域勾选「系统框架（android）」，然后**重启手机**。
> 模块主界面「模块钩子」一行显示心跳秒数，才说明入口真的被调用了。

### 2. 冻结策略在厂商 ROM 上的三处硬伤

即便模块被加载，原实现在 vivo 上仍可能冻不住：

| 问题 | 原实现 | 后果 |
|---|---|---|
| 系统冻结器被 ROM 关闭 | 只会调用系统入口（`freezeAppAsyncLSP`），`use_freezer=false` 时它是空转 | 调用成功、进程不动 |
| `setProcessFrozen` 失败被吞 | `catch (Throwable) { return false; }`，不记录任何原因 | 界面只看到「调用了但 cgroup.freeze 仍为 0」 |
| 回到前台只删账不解冻 | 认为「系统会自己解冻」，直接 `frozen.remove()` | 直写 cgroup 冻上的进程**永远没人解冻**，应用打不开 |

`Process.setProcessFrozen` 的真实落点是 libprocessgroup 的 `SetProcessProfiles(uid, pid, {"Frozen"})`，
它依赖厂商的 `task_profiles.json` / `cgroups.json`；配置缺失或被改写时会**抛异常**（不是返回 false）。
原实现既没有捕获原因，也没有第二条落点。

### 3. Android 16 的接口变化

对照 AOSP 主干（Android 16）确认：

- `ActivityManagerService.freezeProcess(String,int,boolean)` **已移除**，`am freeze` 现在走
  `CachedAppOptimizer.forceFreezeAppAsyncLSP(ProcessRecord)`，并新增 `--sticky`（`setFreezeSticky`）语义。
- 冻结能力由 `Freezer.isFreezerSupported()` 决定，实现是「能否读取到本进程的 `FreezerState`（即 `cgroup.freeze`）」。
- `unfreezeAppLSP` 的签名变成 `(ProcessRecord, int, boolean)`，旧代码按 `<=2` 个参数匹配，在 16 上只能匹配到两参重载。
- `CachedAppOptimizer.isFreezerSupported()`（12~15 的公开静态方法）在 16 上已不存在，需要改用 AMS 的
  `isAppFreezerSupported()` 或 `Freezer` 门面。

---

## 二、修复后的冻结引擎

### 四级级联（每级都要用内核事实验证，不通过才降级）

```
系统入口  →  cgroup v2 直写  →  cgroup v1 freezer  →  SIGSTOP（需用户显式开启）
```

| 级别 | 做什么 | 适用场景 |
|---|---|---|
| 系统入口 | `forceFreezeAppAsyncLSP` / `freezeAppSyncLSP` / `freezeAppAsyncLSP` | 系统冻结器可用；保留 AMS 记账，系统自己会在回前台时解冻，最安全 |
| cgroup v2 直写 | 向 `/sys/fs/cgroup/uid_X/pid_Y/cgroup.freeze` 写 `1` | 系统入口空转（vivo 常见）；与 libprocessgroup 的最终落点完全相同，但绕开厂商 task_profiles |
| cgroup v1 | 向 `freezer.state` 写 `FROZEN` | 老内核 |
| SIGSTOP | `kill -19` | 内核完全没开放 freezer 时的最后手段，**只停线程不冻 binder**，必须用户勾选 |

每次冻结后都会回读内核事实（`cgroup.freeze` 的值或进程状态 `T`）确认，不认「调用成功」。

### 安全设计（对应「不损害设备」）

1. **binder 先冻**：直写 cgroup 前先调 `Freezer.freezeBinder(pid, true, 1000)`。否则其它进程同步调用被冻进程会一直阻塞，
   最坏能拖死 system_server。冻结失败立即回滚 binder，绝不留下「binder 冻住、进程没冻」的状态。
   Android 12/13 没有独立 binder 冻结接口，此时行为与系统自己的冻结器一致，并在日志里明确告警。
2. **路径白名单**：直写前强制校验路径必须形如 `/uid_10086/pid_1234`。进程若落在 cgroup 根（路径 `/`），
   写下去会**冻结整机**，这一条在 `FreezeCore.isAppCgroupPath()` 里被硬性拦住，并有专门单测。
3. **回前台真解冻**：`startActivity` / `moveTaskToFront` / `startProcessLocked` 等钩子里**同步**解冻
   （异步解冻会有「进程还冻着、事务已发出」的窗口），解冻后再删账。
4. **启动清理**：模块启动时检查名单内进程，发现上一轮残留的冻结立即解开——临时 root 下模块可能死过一次再被拉起。
5. **反复解冻退避**：被厂商自己的冻结管理解开时最多重冻 3 次、间隔 ≥10 秒，之后放弃并记录，避免「冻→解→冻」无限拉扯。
6. **解冻钩子未挂上就不冻结**：这是唯一的安全阀，保持不变。
7. **主程序紧急解冻**：不依赖模块，用 root 把所有应用 cgroup 的 `cgroup.freeze` 写 0 并补 `SIGCONT`。
   只写 0，不写 1，方向永远是安全的。

### 诊断信息

模块状态串新增：平台能力、内核版本、cgroup v2 是否可用、系统冻结器是否可用、binder 能否冻结、
每个包实际生效的策略。运行日志会给出失败的确切原因，例如：

```
冻结 com.xxx 失败原因：写 cgroup.freeze 失败（SELinux 或只读）
冻结 com.xxx 失败原因：binder 有未完成事务(-11)，跳过冻结
平台探测 内核=Linux 6.1.xx cgroupV2=true v1=false 系统冻结器=false/false binder=true
```

---

## 三、临时 root 与永久 root 的差异

临时 root（LKM 漏洞加载）与永久 root 在**冻结能力上没有区别**——冻结是内核 cgroup 接口，
只取决于内核有没有对应用 cgroup 开放 freezer。真正的区别在**可靠性**：

| 维度 | 永久 root | 临时 root |
|---|---|---|
| 模块生命周期 | 随开机常驻 | 重启即失效，需重新加载 LKM / Zygisk |
| 冻住后谁解冻 | 系统或模块都在 | 模块可能先死，冻住的进程没人认领 |
| 主程序应对 | 常规 | 必须能自己验证内核事实、能 root 紧急解冻 |

对应的业务差异：

1. **心跳门禁**：开启墓碑前检查模块心跳，钩子没运行直接拒绝开启，并说明原因。
2. **知情确认**：受限 ROOT 下开启墓碑弹窗说明「重启后模块会失效、需要 root 紧急解冻」。
3. **平台能力可视化**：墓碑页顶部直接显示「内核是否开放冻结器 / 系统冻结器开关 / 模块心跳」。
4. **紧急解冻常驻**：不依赖模块，随时可用。
5. **状态不撒谎**：读不到 `cgroup.freeze` 时显示「状态未知」，不再用「路径里含 frozen」猜成冻结中。

---

## 四、真机验证步骤

1. 安装 `MemSentinel_LSPatch_v1.22.0.apk`，在 LSPosed 中确认模块**已激活**、作用域勾选「系统框架」，重启手机。
2. 安装 `MemSentinel_v2.24.0.apk`，授予 root。进入「墓碑」页，确认顶部显示：
   - 模块钩子：运行中（心跳 N 秒前）
   - 平台能力：cgroup v2 冻结可用 / 内核未开放冻结器
3. 添加一个可牺牲的第三方应用到冻结清单，按 Home 退到后台，等待「延迟秒数」。
4. 点「检查冻结状态」：该应用应显示 **冻结中 pid=xxxx · 稳定 Ns**。
5. 交叉验证（可选，adb / root shell）：

   ```sh
   cat /sys/fs/cgroup/uid_<uid>/pid_<pid>/cgroup.freeze   # 应为 1
   cat /proc/<pid>/stat | awk '{print $3}'                # 冻结后不再是 R
   ```

6. 点开该应用，应能秒开（模块同步解冻）。若出现黑屏/转圈，立即点「紧急解冻」。
7. 导出模块日志，确认 `冻结成功 xxx 策略=...` 一行，以及平台探测行。

### 若仍冻不住，按日志对号入座

| 日志 | 含义 | 处理 |
|---|---|---|
| 模块钩子：未运行 | 入口没被调用 | 确认 APK 内含 `assets/xposed_init`；重装后重启；检查作用域 |
| 内核未开放冻结器 | 应用 cgroup 没有 `cgroup.freeze` | 只能勾选「SIGSTOP 停进程」兼容模式 |
| 系统入口空转 + 直写成功 | 厂商关了 `use_freezer` | 正常，已在用直写策略 |
| 写 cgroup.freeze 失败（SELinux 或只读） | system_server 域被限制 | 反馈该机型，需单独适配 |
| binder 有未完成事务(-11) | 目标进程正忙 | 属正常跳过，下一轮会重试 |
