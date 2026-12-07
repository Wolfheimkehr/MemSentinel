# 架构说明

## 组件关系

```
┌─────────────────────────┐        ContentProvider        ┌──────────────────────────┐
│  MemSentinel (主程序)    │ ───────────────────────────▶ │ 模块 (system_server 内)   │
│  UI / 监控 / 策略 / 日志  │ ◀─────────────────────────── │ Hook AMS / 冻结引擎       │
└─────────────────────────┘     名单、配置、解冻请求         └──────────────────────────┘
            │                                                          │
            │ root shell                                                │ 反射 / 原生调用
            ▼                                                          ▼
      /proc /sys/fs/cgroup                                    AMS · CachedAppOptimizer
                                                              Process.setProcessFrozen
```

主程序不直接冻结，只负责「写名单 + 下指令 + 读结果」。冻结动作全部在模块内完成，因为只有 system_server 进程持有足够的权限与进程引用。

## 数据通道

| 方向 | 载体 | 内容 |
|---|---|---|
| 主 → 模块 | 主程序 Provider `com.doubao.memsentinel.white` | 白名单、墓碑名单、冻结延迟、解冻序号 |
| 模块 → 主 | 模块 Provider `com.doubao.memsentinel.lspatch.cfg` | 状态串、诊断信息、环形日志 |
| 主读日志 | root 直接读 `shared_prefs/mcfg.xml` | 绕开 Provider 权限，失败再回退 `content query` |

## 冻结循环（模块侧）

每轮 `tombLoop` 先做维护，再挑新目标：

1. 处理手动解冻请求；首轮做一次残留冻结清理
2. 总闸关闭 → 全部解冻并返回
3. 已冻结清单维护：进程没了清账 / 回前台**真正解冻** / 被厂商解开则重冻（最多 3 次）/
   CPU 仍在涨判定为假冻结
4. 超时解冻
5. 新目标过四道门槛：已在冻结表、受保护、音视频导航类、后台时长不足、未进缓存态
6. 调用冻结引擎，按「系统入口 → cgroup v2 → cgroup v1 → SIGSTOP」级联，每级用内核事实验证

冻结策略的选择逻辑在 `FreezeCore`（纯 Java，可单测），执行在 `FreezeEngine`。

## 数据通道（补充）

模块状态串除冻结清单外，还包含 `cap`（平台能力）、`kr`（内核版本）、`v2`、`sysfz`、`binder`、
`strategy`（每个包实际生效的策略），主程序与模块设置页都能直接看到「为什么冻不住」。

## 判定与 UI 映射

| 内核事实 | UI 文案 | 颜色 |
|---|---|---|
| `cgroup.freeze = 1` | 冻结中 | 绿 |
| 进程状态 `T`（SIGSTOP） | 已暂停 | 绿 |
| 未冻结，CPU 增量 ≈ 0 | 闲置 | 灰 |
| 未冻结，CPU 增量明显 | 在跑 | 橙 |
| 读不到内核状态 | 状态未知（**不再猜成冻结中**） | 灰 |
| 无 pid | 无进程 | 灰 |

CPU 增量取自 `/proc/<pid>/stat` 的第 14–17 字段，按 `CLK_TCK` 归一。

## 为什么不用 dumpsys

`dumpsys activity processes` 的输出字段随 ROM 变化极大（vivo 上直接缺少预期字段），文本近似匹配误报率高。改为 `/proc` + `cgroup` 后，判定依据是内核暴露的稳定接口。
