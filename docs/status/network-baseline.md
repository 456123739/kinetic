# 联机网络基线（2026-11 离线实测）

> 常驻文档；`build/` 清理后仍保留。计划见[联机网络预算与优化计划](../future/network-bandwidth-budget.md)。

测量方式：JUnit 探针直接构造 Proto，经 `ProtocolBuffer.serialize` 与 `FrameCodec.encode` 得到 KINETIC 帧字节（不含 Forge/Netty/TCP 头）。探针测试已删除，仅保留数据。

| 消息 | Proto | 帧 |
|---|---:|---:|
| PlayerStateUpdate FULL（steve 标志 + 贴图名 + gameplay） | 22 | 23 |
| PlayerStateUpdate FULL（alex 32B hash + 贴图名，P5 前） | 54 | 55 |
| PlayerStateUpdate FULL（alex slim 标志 + 贴图名，P5 后） | 22 | 23 |
| 移动 delta（1 轴 / 2 轴） | 12 / 15 | 13 / 16 |
| ProjectileModelState / VehicleModelState（3 vars） | 39 | 40 |
| SessionFullFragment：1 条默认动画 | 55 | 56 |
| SessionFullFragment：1 条 catalog | 93 | 94 |
| SessionFullFragment：1 条 grant | 42 | 43 |
| SessionFullFragment：1 个 pack | 90 | 91 |
| SessionFullFragment：空 grants | 8 | 9 |
| SessionFullFragment：363 条动画合并 | 18,413 | 18,414 |

内置模型服务器一次加入（当前实现）：

| 集合 | 包数 | 载荷字节 |
|---|---:|---:|
| default animations（363 条） | 363 | 20,328 |
| catalog（仅 slim alex） | 1 | 94 |
| grants（空） | 1 | 9 |
| packs（1） | 1 | 91 |
| 合计 | **366** | **≈20.5 KB**（线缆约 30 KB） |

预算门禁：`SessionCollectionPublicationPackingTest.builtinJoinPayloadFitsThreePacketsAndOneKilobyte` 断言 join 三个 operation 载荷 ≤1 KiB。

稳态证据：初始 FULL 之后，连续 200 个报告机会在动画/roaming 输入不变时返回 0 个报告（`PlayerStateReportPlannerTest.unchangedIdleAndWalkingTicksProduceNoReportsAfterTheBaseline`）；步行不改变这些输入，因此空闲与步行都不产生新增玩家状态包。

结论：玩家模型与动画均不整包传输；P5 后宽/细手臂都只发 2 B 标志，整条玩家 FULL 均为 23 B。加入期的固定大块已从 363 条内置动画契约降为 3 个集合包。

## P1 批处理后的实测（同一探针口径）

| 集合 | 包数 | 帧字节 |
|---|---:|---:|
| default animations（363 条合并） | 1 | 18,414 |
| catalog（1 条 slim alex） | 1 | 94 |
| grants（空） | 1 | 9 |
| packs（1） | 1 | 91 |
| 合计 | **4** | **≈18.6 KB**（线缆约 19 KB） |

批处理只减少包数与每包开销，字节主体（动画契约）仍待 P2 省略。

## P2 省略内置动画契约后的目标值

| 集合 | 包数 | 帧字节 |
|---|---:|---:|
| catalog（1 条 slim alex） | 1 | 94 |
| grants（空） | 1 | 9 |
| packs（1） | 1 | 91 |
| default animations | 0（本地补齐） | 0 |
| 合计 | **3** | **194 B** |

目标准入见 `docs/future/network-bandwidth-budget.md` §3。
