# 网络与同步已知问题

本页只记录当前实现与[当前网络协议](../../standards/protocol-v1/README.md)的落地缺口。正常职责见[网络架构](../../architecture/network/README.md)。

- 当前协议是 `0.4.0-unstable`，只支持同步构建且没有旧 wire reader。真实 Forge 双端的同构建 full/delta/resource/player-state、旧版本 peer 拒绝、secondary-login 单 session 及多人/重连/退出世界组合仍缺机器可判定验证。
- Exact-connection model session、三必需 collection + 可选 default animation 的 typed publication、metadata/model 两类 request、metadata/chunk typed fragment、本地 assembly/terminal owner、逐项授权、server-private forced selection 和唯一 global dispatch 已通过自动化门禁。preview/icon/cover 协议已于 0.4 退役（ID 6/13/14/15 不再注册），内部 `ServerAssetTransfers` presentation 代码与 `PreviewStore`/`ClientPreviewGenerator` 仍待清理。现有 unit/contract 与 thin Forge host 证据不是真实 LAN frame 或完整产品 oracle。
- 协议有意不维护 catalog revision、缺号检测或 resync；exact connection 会丢弃重连前的迟到工作，但同一 active connection 内普通消息的残余跨消息乱序仍可能保留较旧 collection view，需要实机确认。
- Local、KINETIC channel 缺席、版本不匹配、intrinsic-default-only fail-closed，以及迟到 typed fragment/player-state/entity/notice 的真实 Forge 排队组合仍需实机覆盖。
- 独立 Backend 未实现，不属于当前验证范围。

## 性能与带宽审计（2026-11-30）

- KINETIC 不修改服务端玩家 AABB、`EntityDimensions` 或碰撞箱；复杂模型 cube 不是当前带宽来源。原版玩家位置、姿态、潜行/趴下等重要事实仍由 Minecraft 自身网络路径负责，不能由本模组的视觉同步替代。
- 服务端玩家表现同步仍使用 `TRACKING_ENTITY_AND_SELF`，不是全服广播。稳定状态不会每 tick 发包，但旧实现用原始 `xxa/yya/zza` 浮点变化触发 Q7 轴字段；现已在发送前按 wire Q7 值比较，抑制同一量化桶内的浮点抖动，不改变协议字段或观察者范围。
- **适用范围实测**：1.20.1 的 `ServerboundPlayerInputPacket` 只在玩家骑乘时由 `LocalPlayer.tick()` 每 tick 发送（`isPassenger` 分支），步行时走 `sendPosition()`，因此服务端 `ServerPlayer.xxa/zza` 在步行时保持不变、`yya` 从不被 `setPlayerInput` 写入。Q7 去重因此主要影响“骑乘 + 模拟输入/模组写入分数轴”的窄场景；键盘步行时该路径几乎不产生包，不能据此宣称整体带宽下降。
- 客户端 roaming 变更原先还会转换成字符串 map 调用一个空实现的 `reportRoamingChanges`，实际 reporter 下一 tick 才采样；已删除这段无效分配，保留载具本地更新和正式 reporter。
- 投射物/载具模型状态的重复 owner/mount 更新现在按 model hash 与 Molang map 做相等判断；只有内容变化才广播。`StartTracking` 仍无条件发送当前状态，保证新观察者不会因去重丢初始状态。TLM 载具路径也不再在模型查找失败时广播旧 capability。
- 仍未完成真实 Forge/LAN 机器可判定的包数、每玩家字节、观察者 fan-out、token 丢弃率和资源传输与 gameplay 竞争测量；不要仅凭单测宣称实际公网带宽下降。需要优先用 spark/抓包或服务端计数器验证。
- `kinetic.sync`、表达式提交、手部挥动等控制事件仍按产品契约是 best-effort 瞬时消息，当前没有通用 ACK、replay、revision 或全局去重。不能为压带宽而把它们改成骨骼/位置逐帧同步。
- 收藏快照上限仍可能超过单帧物理 `<30 KiB` 约束；大收藏集的分页/分片是独立协议工作，当前不在本轮安全优化中。
- 发布已按集合批处理（P1）并省略内置 default animation（P2）：内置服务器加入从 366 包/约 30 KB 降到 **3 包/约 0.2 KB 载荷**；363 条内置契约只在本地校验，不再上线。若显式携带该集合，接收端仍要求与本地契约完全一致。
- metadata 已改为按需激活（P3）：join 只为本地可解析条目建 Pending，其余为 `Deferred`；客户端选择、皮肤适配与服务端强制/远端 state update 触发 `ensureActivated`，未就绪时继续渲染默认模型。2026-11-30 审查补齐了替换/关闭时的 owner 校验和迟到回调隔离；独立 32 格可见触发尚未接入。
- 加入时 `ClientSessionRuntime.activateCurrent` 会对整份 publication 激活，本地没有的每个模型都会请求 metadata prefix；模型包服务器因此把“所有模型元数据”压到每次加入。修复需要按需激活并涉及产品裁决，见[联机网络预算与优化计划](../../future/network-bandwidth-budget.md)。
- 动画路径同样只传引用：玩家状态只发 animation id 字符串；导入自定义模型时与内置契约相同的动画会被剔除，不重复打包。剩余成本是 363 条内置契约逐条发布（20.3 KB / 363 包，每次加入），属于 exact-build 下的冗余，计划 P2 删除。
- 玩家模型路径已经是“引用 + 贴图名”，没有按玩家传输模型容器；slim（alex）仍以 32 B model hash 表示，可改为 `builtin_slim` 标志（约省 30 B/次，见计划 P6）。真正的加入期大块是 363 个内置动画分片与模型包 metadata，不是玩家模型。
- 模型列表/贴图/下载/配置/女仆模型界面及其按钮、页面 owner、`CatalogDemandTracker`、`CatalogModelCardState` 已于 2026-11-30 删除（P4a）；presentation/preview/icon/cover 消息已于同日从注册表注销（ID 6/13/14/15 保留不复用），客户端/服务端入口与对应测试已删除（P4b）。`ClientAssetBatch` 与 `ClientModelService.createAssetBatch()` 已删除（P4d 安全部分）；`ClientAssetRepository`/`ClientPreviewGenerator` 仍被客户端启动与模型预览校验引用，`ServerAssetTransfers` presentation 代码与导出服务仍在，需专门重构后再删，当前不冒险改动启动路径。
- 不存在“导入自定义模型窗口”：模型导入是启动/热加载时对 models 目录的扫描（`RawModelImporter`/`LegacyModelImporter`/`ModelSourceResolver`），删除会直接移除自定义模型支持；可删的只有预览 GUI 与其协议面。
