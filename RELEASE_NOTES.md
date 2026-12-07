# MemSentinel v2.24.0 / LSPatch v1.22.0

Android 内存管理与主动墓碑工具。本版本将包名改为 `xyz.p20081021.memsentinel`（原 `com.doubao.memsentinel`），并保留 OriginOS 6 临时 root 下主动墓碑失效的全部修复。

> 说明：`xyz.20081021.memsentinel` 中的 `20081021` 以数字开头，不符合 Java 包名语法，故加 `p` 前缀为 `xyz.p20081021.memsentinel`。

## 本次更新

- **包名改为 `xyz.p20081021.memsentinel`**（模块为 `xyz.p20081021.memsentinel.lspatch`）
- 同步更新 Provider authority（`xyz.p20081021.memsentinel.white` / `.lspatch.cfg`）、Xposed 入口类、文档与测试
- 修复模块入口未打包（补 `assets/xposed_init`，加构建期自检）
- 冻结四级级联，每级回读内核事实验证
- 修复 `system_server` 误判冻结失败、平台探测误判、状态显示口径矛盾
- 修复临时 ROOT 下墓碑开关弹窗死循环

## 升级注意

改包名后是**全新应用**：
1. 旧版 `com.doubao.memsentinel` 可卸载（配置/名单不会自动继承，需重新配置）
2. LSPosed 里需**重新启用新模块**、重新勾选「系统框架」作用域并重启
3. 重新授予 root 权限

## 仓库结构

```
app/       主程序（内存管理、墓碑配置界面、root 侧探测与紧急解冻）
app_lsp/   LSPatch 模块（注入 system_server，Hook AMS，执行冻结）
docs/      架构、测试报告、OriginOS 冻结问题排查
test/      纯逻辑单测（72 项）
releases/  已构建签名的两个 APK
```

## 构建

不依赖 Gradle，用 `aapt2 + javac + d8 + zipalign + apksigner` 直接产出签名 APK。详见 [README.md](README.md)。签名库缺失时脚本会生成临时调试签名（仅本地测试用）。

## 测试

```bash
javac -d /tmp/testout test/TestRunner.java \
  app/src/xyz/p20081021/memsentinel/TombLogic.java \
  app/src/xyz/p20081021/memsentinel/RootTomb.java \
  app_lsp/src/xyz/p20081021/memsentinel/FreezeCore.java
java -cp /tmp/testout TestRunner
```
72 项逻辑用例全部通过。

## 安装

需要 root（Magisk / KernelSU）+ LSPosed。安装两个 APK，LSPosed 启用模块并勾选「系统框架」作用域，重启设备，主程序授予 root 权限后进入墓碑页配置名单。

> 临时 root（LKM 漏洞加载）方案下重启会卸载内核模块，需重新注入。
