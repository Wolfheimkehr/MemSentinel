# MemSentinel v2.23.0 / LSPatch v1.21.0

Android 内存管理与主动墓碑工具。本版本修复了 OriginOS 6（vivo）等厂商 ROM 上主动墓碑不生效的问题。

## 本次更新

- **修复模块入口未打包**：构建脚本补打 `assets/xposed_init` 与 `META-INF/xposed/java_init.list`，并加构建期自检。缺此文件时模块在 LSPosed 里能勾选、能显示已启用，但所有 Hook 都不会执行——这是墓碑"完全无效"的首要根因
- **冻结改为四级级联**：系统入口 → 直写 `cgroup.freeze` → cgroup v1 → SIGSTOP（需显式勾选），每级回读内核事实验证
- **修复冻结状态误判**：`system_server` 无法通过模块自身的复核路径读到 `cgroup.freeze`，导致成功的系统入口冻结被误报为"系统空转/冻结失败"。改为调用成功即记账 + 三态判定，只有明确读到未冻结才重冻
- **修复平台探测误判**：能力分级纳入系统 API 探测结果，不再因遍历 `/sys/fs/cgroup/uid_*` 失败就误报"无冻结器"
- **修复临时 ROOT 下开启墓碑时确认弹窗无限循环**
- **统一状态显示口径**：AMS 冻结器开关与内核冻结能力拆成两个字段，不再自相矛盾

## 仓库结构

```
app/       主程序（内存管理、墓碑配置界面、root 侧探测与紧急解冻）
app_lsp/   LSPatch 模块（注入 system_server，Hook AMS，执行冻结）
docs/      架构、测试报告、OriginOS 冻结问题排查
test/      纯逻辑单测
releases/  已构建签名的两个 APK
```

## 构建

不依赖 Gradle，用 `aapt2 + javac + d8 + zipalign + apksigner` 直接产出签名 APK。
详见 [README.md](README.md) 的"构建"章节。签名库缺失时脚本会生成临时调试签名（仅本地测试用）。

## 测试

```bash
javac -d /tmp/testout test/TestRunner.java \
  app/src/com/doubao/memsentinel/TombLogic.java \
  app/src/com/doubao/memsentinel/RootTomb.java \
  app_lsp/src/com/doubao/memsentinel/lspatch/FreezeCore.java
java -cp /tmp/testout TestRunner
```

72 项逻辑用例全部通过。

## 安装

需要 root（Magisk / KernelSU）+ LSPosed。安装两个 APK，LSPosed 启用模块并勾选"系统框架"作用域，重启设备，主程序授予 root 权限后进入墓碑页配置名单。

> 临时 root（LKM 漏洞加载）方案下重启会卸载内核模块，钩子失效，需重新注入。
