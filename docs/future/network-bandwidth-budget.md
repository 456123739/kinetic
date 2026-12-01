# 联机网络预算与优化计划

> 性质：**计划**，不是已实现行为。当前实现仍按[网络架构](../architecture/network/README.md)与[协议](../standards/protocol-v1/README.md)工作。
> 目标：让 KINETIC 的联机流量不高于原版同类开销，并用可复核数字验收，而不是凭“感觉变快”。

## 1. 先回答三个问题

### 1.1 会不会把其他玩家的模型完整传过来？

**不会（内置模型场景）。** 每名玩家的模型同步只有 `PlayerStateUpdate.model = ModelReference + texture_id`：

- 宽手臂（`misc/2_steve`，intrinsic default）→ `builtin_default` 标志，整条状态实测量 **23 B**；
- 细手臂（`misc/1_alex`）→ P5 后 `builtin_slim` 标志，整条状态实测量 **23 B**（P5 前为 32 B hash / 55 B）；
- 贴图只有**名字**（如 `alt1`），图片字节在模型容器里，内置模型两侧本地都有。

客户端激活按 `ModelId` 先查本地索引（`RemoteCatalogActivation.activateLocal`），内置模型直接 Ready，不产生 metadata/chunk 请求。只有**服务端自定义模型**才需要下载容器，且下载一次后供所有玩家复用。

### 1.2 内置模型会不会被当成“远端模型”发布？

会发布一条 **catalog 记录**（`distributableCatalog` 只排除 intrinsic default，未排除 slim alex），实测 **94 B/条**。它不触发下载（本地命中），但会出现在目录里。

### 1.3 能不能压成“一个 bool + 贴图”？

**当前已接近这个形态，但 alex 仍带 32 B hash。**

- `ModelReference` 是 oneof：`model_hash`（32 B）或 `builtin_default`（2 B，表示 wide/steve）；
- slim（alex）已改为 `builtin_slim` 标志，整条状态从 55 B 降到 **23 B**（省 32 B/次）；
- 但这只是每名玩家每次 FULL 省 30 B；按 30 秒周期 FULL 计算约 **1 B/s/玩家**，不构成“大幅削减”。

**“整模型传输”在玩家路径上并不存在**：客户端激活先按 `ModelId` 查本地索引（内置模型直接 Ready），`ClientPlayerStateHandler` 只把 hash + `textureId` 交给 `EntityModelBinding`，渲染请求只查本地 render target，不会为“另一名玩家”下载模型。真正的大块是 §2 的 363 个动画分片与模型包 metadata，不是玩家模型。

贴图同理：wire 上只有**名字**；图片字节属于模型容器，内置模型两侧本地都有，自定义模型则整个容器共享一次（不是每玩家一份）。若将来要支持“每玩家独立图片”，那会**新增**一条贴图传输通道，属于功能扩张，不是省带宽。

### 1.4 动画库会不会整包传输？

**不会。“代号”机制已经存在两层：**

1. **wire 只传引用**：玩家状态里的动画是 `AnimationState.animation_id` 字符串（约 10–30 B，仅变化时发）；加入期只有 `DefaultAnimation{name, hash}` 契约表，没有任何动画文件字节。
2. **模型容器内也去重**：导入自定义模型时，`BuiltinModelIndex.apply` 会把与内置契约同 key 同 hash 的动画从容器里剔除（`accepts(key, hash)` 为真则不加入），运行时用 `DefaultAnimationRuntime` 按名字回退到内置实现。所以自定义模型不会重复打包内置动画。

**唯一剩余成本**：363 条内置契约本身仍逐条发布（56 B/条 × 363 = 20.3 KB，363 个包）。两侧是 exact-build，契约必然相同，因此这是纯冗余——就是 P2 要删掉的部分。删除后内置服务器加入从 366 包/≈30 KB 降到 **3 包 / <1 KB**。

### 1.5 没有玩家选择入口后，还剩什么可省？

当前客户端唯一的自动选择是**皮肤适配**：`adaptSelfSelectionToSkin` 在本地模型是内置默认、而皮肤要求另一种手臂时发送一次 `SelectModelRequest`（目标仍是本地内置模型，不触发 metadata）。其余选择都来自服务端命令/强制指定；UI 入口已禁用。

因此：

- 玩家模型永远是本地内置 steve/alex，**不需要下载任何玩家模型**；
- 目录里可能存在从未被选中的自定义模型，但它们只占 catalog 记录（约 94 B/条，P1 后成批），不占内容流量；
- P3 之后，自定义模型只在“被服务端强制选择”或“其他实体（投射物/载具）在 32 格内可见”时才拉 metadata；
- 想进一步省掉“永不被选中的模型”的 catalog 记录，需要 publication 携带 target kind 或增加“只发布会被使用的模型”策略；这会与强制选择/命令选择冲突，收益也只有几十字节/条，不建议默认做。

### 1.6 模型列表/预览页还在吗？

**UI 入口已全部禁用，但代码与协议仍在。**

- `ClientSetupEvent.onRegisterKeyMappings` 只注册调试键与额外玩家渲染键，注释明确“模型选择界面与动作轮盘入口已禁用”；
- 全仓没有 `new PlayerModelScreen(...)`；TLM 的 `KineticMaidScreenEvent` 不再注册；
- `PlayerModelScreen`、`PlayerTextureScreen`、`CatalogModelButton`、`CatalogModelCardState` 等类仍然存在，预览协议 ID 6/13/14/15 仍在注册表里；
- 因此**当前不会产生预览流量**；删除这段代码是清理死代码与协议面，不产生运行时带宽收益（但能防止未来误启用）。

## 2. 实测基线（本机 Proto + FrameCodec）

| 项目 | 实测 |
|---|---:|
| 玩家状态 FULL（steve 标志 + 贴图名 + gameplay） | **23 B** |
| 玩家状态 FULL（alex，P5 前） | **55 B** |
| 玩家状态 FULL（alex，P5 后） | **23 B** |
| 移动 delta（1 轴 / 2 轴） | **13 / 16 B** |
| 投射物 / 载具状态（3 个 Molang 变量） | **40 B** |
| 发布分片：1 条默认动画 | 56 B |
| 发布分片：1 条 catalog | 94 B |
| 发布分片：1 条 grant | 43 B |
| 发布分片：1 个 pack | 91 B |
| 发布分片：空 grants | 9 B |
| **363 条默认动画逐条发送** | **363 包 / 20.3 KB** |
| 363 条动画合并为 1 个分片 | **18.4 KB（< 30 KiB 上限）** |

内置模型服务器一次加入的 KINETIC 发布：

| 集合 | 包数 | 字节 |
|---|---:|---:|
| default animations（363 条内置契约） | 363 | 20,328 |
| catalog（仅 alex） | 1 | 94 |
| grants（空） | 1 | 9 |
| packs（1） | 1 | 91 |
| **合计** | **366** | **≈20.5 KB**（加上每包 Forge/Netty 头约 **30 KB**） |

另外两个当前开销点（`docs/status/known-issues/network.md` 记录）：

- **加入即激活全部远端条目**：`ClientSessionRuntime.activateCurrent` 对整份 publication 调用激活；本地没有的每个模型都会发 `MetadataPrefixRequest`。N 个自定义模型时，每个客户端加入要下载 N 份 metadata（每份约 1–4 KB），与是否打开 GUI 无关。
- **目录/授权/动画都是“一条记录一个包”**：`SessionCollectionPublication.fullFragments` 对每条记录生成一个 `SessionFullFragment`。catalog 500 条就是 500 个包；grants 同理。

## 3. 目标预算

| 场景 | 当前 | 目标 | 验收方式 |
|---|---:|---:|---|
| 空闲 60s（联机，不操作） | 0 包 | **0 包 / 0 B** | 服务端计数器 |
| 步行 60s | 0 个移动包（服务端轴不变） | **0 个移动包** | 计数器按消息 ID |
| 模型/贴图切换一次 | 2 包（请求+结果） | **≤2 包 / ≤120 B**（P6 后 alex 选择再省 30 B） | 计数器 |
| 内置模型服务器加入 | 366 包 / ≈30 KB | **≤5 包 / ≤1 KB** | 计数器 + 离线预算测试 |
| N=200 自定义模型加入 | 200+ 包 / metadata ≈0.4–0.8 MB | **发布 ≤8 包；GUI/选择前 0 metadata** | 计数器 |
| 浏览一页模型（10 张卡） | 10 次预览请求 | **≤10 张、仅当前页、图标优先** | 客户端计数器 |
| 原版对照 | — | KINETIC 加入开销 ≤ 原版区块/皮肤开销量级 | 同一会话抓包对比 |

> “与原版差不多”指 KINETIC 自身的**附加**流量；原版区块、实体、皮肤流量不计入本预算，也不能被本模组削减。

## 4. 方案

### P0 测量与预算门禁（先做，不改协议）

1. `NetworkHandler` 增加按 message id 的计数器：`packets`、`payloadBytes`、`frameBytes`、`recipients`；服务端每连接一份，客户端一份。导出方式：`/kinetic netstats`（op）与断连日志一行 JSON。
2. 离线预算测试：用固定输入（0/1/200 模型、363 动画、10 grants）序列化 publication，断言包数与字节上限；超过即失败。当前 366 包/30 KB 会作为“改造前基线”保留在测试注释里。
3. 验收前必须拿到用户实机计数器，不允许只凭单测宣称带宽下降。

### P1 发布分片批处理（已实现，无 schema 变更）

`fullFragments` 已把同一集合的多条记录装进同一个 `CollectionOperation`，按 **24 KiB 预算**切分（delta 仍逐记录，后续按需扩展）：

- 363 动画 → 1 包（实测 18.4 KB）；
- 200 catalog → 约 2 包；
- 10 grants → 1 包；
- 空集合仍各发一个空 FULL 操作（协议要求四集合全覆盖）；
- 保持 canonical 排序、`final_fragment` 唯一、每包一个 operation、`<30 KiB` 限制。

风险：接收端 coverage 校验依赖“包数/序列”，批处理后 sequence 变少；现有 `SessionCollectionPublication.Receiver` 已按 operation 而非记录计数，需补多记录 operation 的回归。

### P2 省略内置默认动画集合（已实现，协议 0.4）

363 条内置动画两侧完全一致（exact-build 强制），发布它们是纯冗余：

- 已采用方案 A：`default_animations` 可选；缺席时接收端用本地内置契约补齐，显式携带时仍要求完全一致；
- 版本提升到 `0.4.0-unstable`，协议/一致性/架构文档已同步；旧 peer 因 exact 版本被拒。

实测收益：内置服务器加入降到 **3 包 / 约 0.2 KB 载荷**（catalog 94 B + 空 grants 9 B + pack 91 B）。

### P3 元数据按需激活（核心已实现）

现状：加入即对全部远端条目取 metadata。已裁决改为：

- 加入只激活**本地可解析**的条目（`ActivationSnapshot.Deferred`）；其余不请求 metadata；
- 已接线触发：客户端选择（含皮肤适配）与服务端强制选择/远端玩家 state update；不设后台轮询。独立“32 格可见”触发器尚未接入，当前以 state update 为需求信号；
- 选择未就绪模型时，服务端照常裁决，客户端先渲染默认模型，Ready 后自动切换（`ensureActivated`）；
- 拉取受现有全局 dispatch 限速与并发上限约束；失败不自动重试，下一次显式触发再试；
- 取消/断连沿用现有 exact-connection retirement；
- 模型列表 GUI 随 P4 删除，因此“浏览触发”不再存在；若未来恢复 UI，再补该触发。

这是模型包服务器上**最大**的带宽收益（N×1–4 KB → 0），但改变“选择后立即可见”的体验，必须由产品裁决。

### P4 删除已禁用的模型列表与预览子系统（P4a GUI、P4b 线面、P4d 安全部分已完成）

**必须保留（这是模型加载主链，不是“导入窗口”）：**

- `RawModelImporter`、`LegacyModelImporter`、`ModelSourceResolver`、`ReloadableModelCatalog`：它们负责扫描 models 目录、解析 raw/legacy 容器并生成 catalog；删除等于删除自定义模型支持。
- 协议 ID 12（chunk，模型内容必需）、4/11（metadata prefix，激活必需）。

**可删除（UI 入口已禁用，或仅为预览服务）：**

- 界面：**已删除（P4a）** `PlayerModelScreen`、`ModelInfoScreen`、`PlayerTextureScreen`、`DownloadScreen`、`OpenModelFolderScreen`、`ConfigScreen`、`DisclaimerScreen`、`MaidModelScreen`、`MaidTextureScreen`、`CatalogBrowserState`、`CatalogDemandTracker` 及按钮/输入/IMC 事件。`CustomGuiPlayerEntity`/`PreviewRenderHost` 仍被预览链使用，随 P4b 删除。
- 按钮/状态：`CatalogModelButton`、`CatalogTextureButton`、`PackButton`、`CatalogModelCardState`、`PreviewAnimationInfo`、`DownloadScreenInterModEvent`。
- 预览/导出链：`ClientPreviewGenerator`、`PreviewStore`、`RemotePresentationFetcher` 的 preview/icon/cover 分支、客户端 `ModelExportService.registerExporter`；`ExportCommand` 已按决策删除（2026-11-30）；`ModelExportService` 仍被 `ClientPreviewGenerator` 引用，待预览链整体清理时一并删除。
- 协议 ID 6（presentation page request）、13（preview）、14（icon）、15（pack cover）。

**收益边界**：这些入口已死，删除**不会**降低运行时带宽或帧时间；`PreviewStore` 构造本身无 I/O，启动节省也很小。实际收益是减少 4 个 wire 面、缩小 JAR/类面、消除误启用预览流量的可能，并为 P2 的协议 0.4 让路。

### P5 玩家变体枚举（协议 0.4，已完成）

`ModelReference` 增加 `bool builtin_slim = 3`（oneof），把 slim 从 32 B hash 降为 2 B 标志：

- 玩家 FULL：alex 55 B → 23 B；`SelectModelRequest` 同步减少 32 B；
- 与 P2/P4 共用一次 0.4 版本提升，边际成本低；
- 不改变“本地模型优先”的激活逻辑，只是让 wire 字面上成为“宽/细 + 贴图名”。

配套内容策略（非代码）：服务端若确定只用内置玩家模型，就不要安装自定义 player target 模型；否则客户端仍会为可见的自定义模型下载容器，这是内容成本而不是协议浪费。

### P6 玩家状态（已完成，保持）

Q7 等值去抖、投射物/载具状态等值去重、删除客户端无效字符串转换已落地；本轮不再改协议。注意实测：`ServerboundPlayerInputPacket` 只在骑乘时发送，步行时服务端 `xxa/zza` 不变，因此这部分收益仅限“骑乘 + 模拟输入”窄场景。

## 5. 协议与文档变更清单

| 变更 | 版本 | 文档 |
|---|---|---|
| 分片批处理 | 无 wire 变更 | 协议“每包一个 operation、多记录”说明补测 |
| 默认动画可选 | 0.4.0-unstable | `standards/protocol-v1`、conformance、golden |
| 删除 presentation/preview/icon/cover | 0.4.0-unstable | 协议、`docs/README`、asset pipeline |
| 元数据按需 | 0.4.0-unstable（若改变激活语义） | architecture/network/catalog-sync、player-state |

## 6. 测试矩阵

| 层 | 用例 |
|---|---|
| 单测 | 批处理边界（0 条、1 条、刚好 24 KiB、超限切分）、四集合空/非空、canonical 顺序、final 唯一 |
| 接收端 | 多记录 operation 的 coverage、重复 key 拒绝、30 KiB 拒绝、批处理后的 sequence |
| 预算 | 固定输入下的包数/字节断言（0/1/200 模型、363 动画） |
| 协议 | 0.4 版本拒绝旧 peer、golden 序列化 |
| 清理 | 删除后无残留引用；GUI 类不存在时启动/运行测试通过 |
| 实机 | 双客户端 LAN：空闲/步行/切换/加入计数器；模型包服务器加入只发生本地激活 |

## 7. 风险与回滚

- 批处理错误会破坏目录完整性 → 保留“逐条发送”开关？不引入运行期开关；用测试覆盖并在失败时恢复逐条实现。
- 协议提升会让旧构建无法互连（本就 exact-build），文档需明确。
- 删除 GUI 后如果产品恢复入口，需要重写预览协议；这是 P4 的主要机会成本，需确认“永久禁用”。
- P3 改变选择体验，未裁决前不实施。

## 8. 准备工作清单（实施前必须完成）

- [x] 基线测量：Proto/FrameCodec 实测量已记录（§2）；基线报告见[联机网络基线](../status/network-baseline.md)。
- [x] 目标量化：§3 预算表；空闲/步行/切换/加入/浏览分别有上限。
- [x] 范围边界：§1 已确认“玩家模型/动画不整包传输”；§P4 已区分“必须保留的导入扫描链”与“可删的预览链”。
- [x] 计数器：`NetworkTrafficStats` 按 message id 记录 `packets/bytes`；`NetworkHandler` 收发钩子；`/kinetic netstats` 输出快照。回归 `NetworkTrafficStatsTest`。
- [x] 离线预算测试：`SessionCollectionPublicationPackingTest` 覆盖 363/2000 动画、2000 grants、500 catalog 的切分与 24 KiB 上限。
- [x] 离线预算门禁：join 三个 operation 载荷 ≤1 KiB；稳态 200 个机会 0 报告（`unchangedIdleAndWalkingTicksProduceNoReportsAfterTheBaseline`）。
- [ ] 实机基线：用户双客户端 LAN，空闲 60s / 步行 60s / 切换一次 / 加入各记录一次计数器。
- [x] P2：省略内置 default animation（协议 0.4），`SessionCollectionPublicationPackingTest` 覆盖 receiver 补齐。
- [x] 决策（2026-11-30，已确认）：
  - P3 触发：选择 + 其他玩家模型在 **32 格内首次可见**；打开模型列表触发因 P4 删除 GUI 而不存在。
  - 选择未就绪模型：先显示默认模型，Ready 后自动切换。
  - 列表占位（若未来恢复 UI）：路径名 + 加载中。
  - P4：**永久删除**模型列表 GUI 与 preview/icon/cover 协议。
  - `ExportCommand` 已删除；`ModelExportService` 随预览链清理一并删除。

## 9. 实施顺序与验收

1. P0 计数器 + 预算测试（不改行为）；
2. P1 批处理（低风险，先拿包数收益）；
3. P2 + P4 协议 0.4（一次版本提升，清冗余与死面）；
4. P3（产品裁决后再做）；
5. 全量测试、构建、文档检查；用户实机计数器确认预算。

验收门槛：全量测试 0 失败；预算测试全部 ≤ 目标；用户实机加入包数/字节达标；空闲与步行 0 新增包。

## 10. 非目标

- 不修改玩家物理 AABB/碰撞、不发送骨骼或逐帧姿态。
- 不改变 best-effort、无 ACK/revision 的产品契约。
- 不把 `kinetic.sync`、表达式提交改成逐帧同步。
- 不在本轮删除 models 目录扫描/raw/legacy 导入链。
