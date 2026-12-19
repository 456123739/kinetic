# 交付验证台账

> 用途：把「崩溃安全 / 内存·枪械 LOD / 性能 / 动画」四类修复与**验证证据**逐条对齐。
> 每条都给出提交、守护测试和可复现的命令，避免"改了什么"只能从对话历史里翻。

## 0. 产物与总体状态

| 项 | 值 |
| --- | --- |
| jar | `kinetic-3.0-dev-forge+mc1.20.1.jar` |
| 字节数 | 17,910,214 |
| sha256 | `380b9df2c08b197fb779d42a0f8ea414b1cbc7485063774fd5fe9027aad15693` |
| 测试 | 1032 tests / 0 failures / 0 errors / 12 skipped；专用 `ragdollPhysicsTest` 34/0；processorTest 11/0；TaCZ 服务端自检（上轮）96 PASS / 0 FAIL |
| 构建 | JDK 17：`./gradlew test ragdollPhysicsTest build --offline` pass |
| 文档自检 | `python3 docs/tools/check_docs.py` → OK |

复核命令：

```bash
# Requires JAVA_HOME to point to an installed JDK 17.
LANG=C.UTF-8 LC_ALL=C.UTF-8 ./gradlew build -x test --offline --console=plain
sha256sum build/libs/kinetic-3.0-dev-forge+mc1.20.1.jar
./gradlew test --console=plain   # full audio verification also requires KINETIC_AUDIO_FIXTURE_DIR
./gradlew ragdollPhysicsTest --offline -I gradle/dev/local-repo-init.gradle --no-build-cache
python3 docs/tools/check_docs.py   # requires Python 3
```

## 1. 崩溃安全

### 1.1 顶点缓冲预留越界（曾导致启动崩溃）

- **症状**：`BufferBuilder.kinetic$reserve` 抛 `IndexOutOfBoundsException: Range [0, 0 + 20304) out of bounds for length 1536`。
- **根因**：把**顶点数**传给了按**字节**计容的 `ensureCapacity(int)`。
- **修复**：`BufferReservation.bytesFor()` 做溢出拒绝，`fits()` 复核；放不下时返回 `null` 交给 `FallbackVertexWriter`，不再"预留后丢弃"。
- **提交**：`8b48fcf`
- **守护**：`BufferReservationTest`（含常量池扫描，防止调用点再退化）

### 1.2 控制器异常隔离

- **症状**：任一谓词抛 `RuntimeException` 会直接冒到渲染帧，整个游戏崩溃。
- **修复**：`AnimationProcessor.tickAnimation` 里 `controller.process` 包 try-catch，只跳过该控制器这一帧；**只吞 `RuntimeException`**（`Error` 继续冒泡）；日志按 1200 tick 限流。
- **提交**：`a9b1509`
- **守护**：`AnimationProcessorFailureIsolationTest`
  - **行为级**：把 try-catch 抽成 `AnimationProcessor.tryProcess(...)`，用一个"只会抛异常的最小控制器"
    验证两件事——`RuntimeException` 被收成**返回值**（调用方不会被打崩），`OutOfMemoryError` 继续冒泡。
  - **结构级**：渲染循环必须走 `tryProcess` 而不是直接 `controller.process`；失败日志必须按 tick 限流。
- **边界**：`tryProcess` 之外的 `tickAnimation` 完整路径（入参是 `AnimationEvent`、`ExpressionEvaluator`、
  `ModelBones` 一整套运行期对象）仍然只能实机验证；离线覆盖到的是"异常不会从控制器这一层冒出去"。

### 1.3 Curios 跨线程访问

- **症状**：`CuriosCompat` 的 FIXME——`CuriosApi` 的 `ItemStackHandler` 非线程安全，而 native extract / 模型烘焙在 worker 上。
- **修复**：三个 `hasAnyItemEquipped*` 先过 `onRenderThread()`；非渲染线程返回 `false`（不崩）；无 GL 的离线环境探测失败时放行以保持原行为。
- **提交**：`f0f7195`
- **守护**：`CuriosCompatThreadGuardTest`（**源码级**三点断言）
- **为什么不是行为测试**：`CuriosCompat` 直接 `import top.theillusivec4.curios.api.CuriosApi`，
  离线类路径上没有 Curios，加载这个类就会 `NoClassDefFoundError`，因此无法在单测里调用
  `onRenderThread()`。这条同样只能靠源码断言 + 实机日志。

### 1.4 片段着色前的数值安全

- `kinetic.prone_roll` 经 `ease()` 的 clamp 恒落在 `[0,1]`，所以 `math.sqrt(prone_roll)` 不会产生 NaN。
- `LinearBlendTransition` 长度 0 时 `get()` 返回 1（源码里已有 `ticks != 0` 判断），不会 0/0。
- **守护**：`LinearBlendTransitionTest`（提交 `6af5296`）

## 1.5 与本任务相关的提交一览

```bash
git log --oneline 987d98e..HEAD
# a737504 挥砍/投掷重做：按世界 -Z 前方向重新求解，手真正往前挥
# 76157be 整理 PronePredicate 常量位置
# 05c7c14 趴下动作：识别改读玩家使用状态、挥砍/投掷重做、打药舒展加节奏
# ed975bc 侧躺节奏加快：站姿动作途中趴下当帧即完全侧躺
# 0d49ab6 去掉 prone 频道的冗余淡入
# a9b1509 动画控制器故障隔离
# f0f7195 Curios 装备查询加渲染线程门
# 081000a 枪械 LOD 裁决材料 + 文档断链修复
# 6af5296 换弹/掐雷姿态审查（结论：不改）+ 0 长度过渡护栏
# 1debe42 性能实测 + 本台账
```

（`8b48fcf` 的顶点缓冲修复在这段之前，可用 `git show 8b48fcf` 单独查。）

## 2. 内存 · 枪械 LOD 预热

**结论：预热已整体消除，不是"未修复"而是"移除"。**

移出的规模与完整性（可复现）：

```bash
unzip -l build/libs/kinetic-3.0-dev-forge+mc1.20.1.jar | grep -ci "gunlod\|gun_lod"   # → 0
grep -ri "gunlod\|gun_lod" src/ | wc -l                                               # → 0
find todo/gun-lod/src -name "*.java" | wc -l                                          # → 38
find todo/gun-lod/src -name "*.java" -exec cat {} + | wc -l                            # → 7215
```

| 项 | 移出前 | 移出后 |
| --- | --- | --- |
| jar 内 LOD 类 / 资源 | 38 个类 + 进度条 overlay | **0** |
| `src/` 内引用 | 接线点散布 5 处 | **0** |
| 配置项 | `gun_lod` / `gun_lod_prewarm` / `other_player_gun_lod` 等 11 个 | **0**（旧配置残留段被 Forge 忽略） |
| 预热磁盘 | 1000 把约 250 MB | **0** |
| 预热 CPU | 单核约 5%，1000 把约 17 分钟 | **0** |

因此"LOD 预热内存"这一项在当前构建里不存在可占用内存的路径。

**未做**：重做。它需要产品先回答三个问题（可辨识轮廓的底线 / 是否降级自己的枪 / 250 MB 磁盘是否可接受），
材料见 [枪械 LOD 裁决材料](../future/gun-lod-decision.md)。

## 3. 性能

### 玩家布娃娃多人压力（2026-12-19，`exp/player-ragdoll`）

`PlayerRagdollPerformanceTest` 同时创建 32 具真实 Steve 15 刚体布娃娃，预热后测量 180 帧活跃期、后续落地休眠、
1000 帧睡眠轮询；另拆分纯 Jolt update 与姿态反解/native extract。诊断机为 Intel Xeon E5-2673 v3 @ 2.40 GHz、
Linux x64、JDK 17，Jolt 报告 AVX2。数据是单次离线同机前后对照，不包含 Forge/GPU/其它模组，不是跨设备帧率承诺。

| 32 具尸体场景 | 优化前 | 优化后 |
|---|---:|---:|
| 每具集中创建 | 1.724 ms | 0.738 ms |
| 32 具全部 60 Hz，物理+姿态 | 20.112 ms/帧 | 7.440 ms/帧 |
| 默认 8 具 60 Hz + 24 具 20 Hz | — | 3.890 ms/帧 |
| 其中纯 Jolt（32 具全 60 Hz） | 18.082 ms/帧 | 6.781 ms/帧 |
| 其中姿态反解+extract | 0.472 ms/帧 | 0.326 ms/帧 |
| 睡眠后轮询（32 具合计） | 0.023 ms/帧 | 0.0036 ms/帧 |
| 32 具 + 每具 147 个方块静态盒（全 60 Hz） | — | 8.182 ms/帧；创建 0.750 ms/具 |

前五行的夹具每具只加一块 60×60 大地面盒，用于同夹具前后对照；最后一行用真实 `Shapes.block()` 铺生产 7×7×6 扫描在平地上会加的三层实心方块（147 个静态盒/具），
覆盖静态盒创建与较多静态体的 broadphase 成本（不包含真实 Level 的方块扫描/`getCollisionShape`，那需要 Minecraft 运行时；夹具同时断言实际步进、落地接触）。
两者都是离线物理+姿态成本，不含 Forge/GPU。

主要收益来自微型 15 刚体世界改用 `JobSystemSingleThreaded`（不再为每次 update 付出多线程调度/屏障），不是减少关节迭代。
多人默认预算为最多 32 具、每 tick 创建 2 具、24 格内最多 8 具全速率；远处/超额尸体 20 Hz；绘制距离只影响绘制，不停止物理（所有保留尸体继续推进），
最远优先淘汰且保护本地玩家。地形只在骨盆换格时补扫，形状几何跨尸体缓存，同尺寸 `BoxShape` 复用；睡眠结果锁存。
复现命令与输出：

```bash
./gradlew ragdollPhysicsTest --offline -I gradle/dev/local-repo-init.gradle --no-build-cache \
  --tests 'com.kinetic.client.playerragdoll.PlayerRagdollPerformanceTest'
# build/verification/player-ragdoll/performance-latest.txt
# build/verification/player-ragdoll/performance-scheduled-latest.txt
# build/verification/player-ragdoll/performance-breakdown-latest.txt
```

`ragdollPhysicsTest` 34/0（新增 20 Hz 落地/休眠、形状复用、最远淘汰、生成预算、排队爆炸补放、实例 key 复用、构造失败释放原生世界、真实方块地形与 32 尸体压力夹具）。KINETIC 自研刚体不注册
网络消息、不在服务端建世界；服务端 MSPT 与 LAN 带宽没有因本功能增加直接成本。真实多人 Forge/GPU 仍未实机验收。

`ProneAction.advance` 每个渲染帧、每个被跟踪玩家各跑一次，是动画侧最热的纯逻辑路径。
`ProneActionThroughputTest` 用 20 万次预热 + 100 万次计时量出单次成本：

```bash
./gradlew test --offline --tests "*ProneActionThroughputTest"
# 本轮本机 system-out：
# [perf] ProneAction.advance = 35.8 ns/call (1000000 calls in 35 ms)
# [perf] ProneAction.ease    = 30.8 ns/call
```

断言上限 2000 ns/call，留了约 40 倍余量吸收 CI 抖动；目的是发现"这条每帧路径上出现分配或哈希查找"
级别的退化，而不是精确 benchmark。

其余性能结论（无新增逐帧分配）：

- `PronePredicate.detect` 的物品分类有两条入口：`isUsingItem()` 为真时，以及"按着使用键且主手未变"的输入回退（`ProneUseIntent`）。两条入口共用 `actionForStack`，且回退本身只是一次 `ConcurrentHashMap` 查表；未按使用键时不会进入分类。
- `PronePredicate.idLooksLike` 原先把注册名 `toLowerCase()` **每次调用都新建字符串**，而它每帧、每个可见玩家都会被问一次。改为按 `Item` 缓存小写 path（表项上限即物品注册表，常驻对象，不会泄漏），热路径上不再产生该分配。
- `PlayerAnimatableCapability` 的皮肤变体判定已从"每帧轮询"改为"事件 + 失效集合驱动"（提交 `987d98e` 之前的工作）。
- `LocalPlayerStateReporter` 原先每次 tick 都先复制、转换整份 roaming 变量，再由 `PlayerStateReportPlanner` 判断这一刻能不能发。改为传供给器：只有通过会话/权威/最小间隔/是否需要该 section 的判断后才采样；无变化的 DELTA 也不再构造 `RoamingState`。
- `ModelRenderTargetLoader` 原先在判断烘焙缓存命中**之前**就 `geoModel(...)` 解析整份源几何，热启动与热切换白付一次 protobuf 解析。改为传几何供给器后，命中路径与 cache-only 探测都不再解析。Geometry bake key 同时包含 raw-UV version 与 culling/translucency/PBR 选项，避免语义变化静默复用旧 native payload。计数回归见 `BakedModelCacheTest`：冷缺失解析 1 次、热命中 0 次、损坏重建 1 次。Intrinsic default 仍绕过磁盘 baked cache，保持 required resident bake 契约。
- 枪械 LOD 移除后遗留的 `BakedModelCache.shared/installShared/bakeOnly/profileRoot/resolveCachePath/isCached` 没有调用方，其中静态入口还会在启动失败后继续持有烘焙根引用，整组删除。
- 内置默认模型的动画原先只做到"按需解析"，proto 原文仍被 `AnimationSource` 捕获并可能常驻整轮会话。现在启动阶段建立完整名称索引并将每条 payload 序列化为独立 bytes；首次取用才 parse、绑定和契约校验，绑定成功后立即 `release` 该条 bytes。362 条真实内置 payload 的 serialize/parse hash round-trip 与 contract 校验已回归；required publication 后后台预绑定有限常用热集，按名称隔离加载并由 close 等待已开始的绑定。渲染路径的首次请求使用受限单航班后台绑定，存在性探针不触发 payload 解析；关闭时活动绑定不会阻塞 render owner，source release 失败按关闭模式分别同步报告或后台重试。即时 release 异常不污染已绑定动画的 READY 状态；未请求或绑定失败的条目也在 close 时释放，且已成功释放项不重复处理、失败项可由后续 close 重试（落盘来源为空实现），回归见 `AnimationStoreTest`、`BakedAnimationCacheTest` 与 `ClientModelBootstrapTest#serializedDefaultAnimationsPreserveAllContractHashes`；`ModelRenderTarget.destroy()` 负责沿资源 owner 生命周期关闭各动画 store。
- 新增 TaCZ 整棵骨骼树的逐帧 CPU 基线（`TaczModelRenderBenchmarkTest`）：57 cube / 1368 顶点 = 19.8 µs/帧、4,816 B/帧，折算 0.347 µs/cube。三个"少建临时对象"的候选实测为负优化（374→486/389/478 ns），已淘汰并记录。

### 本次 CPU 基线

诊断主机为 Intel Core i5-1135G7 @ 2.40 GHz、Windows 10 x64、Temurin JDK 17.0.20.1；内嵌 Windows native DLL 报告 AVX2。以下是单次本机基线，不是跨设备性能承诺。

```bash
KINETIC_BENCH_EXTRACT=1 KINETIC_BENCH_DIAGNOSTIC=1 KINETIC_BENCH_RENDER=1 ./gradlew test --offline --tests "*NativeExtractCostBenchmarkTest*"
KINETIC_BENCH_MOLANG=1 ./gradlew test --offline --tests "*MolangEvaluationBenchmarkTest*"
```

`NativeExtractCostBenchmarkTest` 用合成 opaque 模型；Extract 预热 5,000 次，计时 200,000 次并按 5 个 40,000-call batch 报告中位数。render 直接计时 `NativeRenderer.nRender` 的 JNI fallback `int[]` 输出，预热 500 次、5 个 2,000-draw batch，不包含 Java `VertexConsumer` 回放、Minecraft/Iris draw 或 GPU。

| 模型形状 | 骨骼 / cube | scheduled vertices | Extract batch 中位数 | Native render batch 中位数 |
| --- | ---: | ---: | ---: | ---: |
| tiny | 1 / 1 | 12 | 437.8 ns/call | 670.3 ns/draw |
| small | 6 / 6 | 72 | 666.9 ns/call | 783.6 ns/draw |
| mid | 16 / 16 | 192 | 873.6 ns/call | 1,588.9 ns/draw |
| large | 31 / 25 | 300 | 1,410.3 ns/call | 1,585.8 ns/draw |
| player shape | 61 / 46 | 552 | 2,372.1 ns/call | 2,605.1 ns/draw |

线程分配计数显示，Extract 原先每次稳定分配 `144 B`，来源是 Java pose/render-index 借用视图包装；按 native 地址与数量复用后，本轮稳定状态计量为 `0 B/call`。其中 player shape 从 144 B 降至 56 B 再到 0 B；Extract 耗时在各轮 batch 波动内，没有据此宣称帧耗时下降。`NativeModelStateIntegrationTest` 覆盖稳定地址复用、ShortBuffer cursor 重置、失败失效与 close。

`MolangEvaluationBenchmarkTest` 使用一个动态 `query.life_time` 变量及固定表达式。本机单次测量为 parse `2,322 ns / 1,128 B`、evaluate `23.6 ns / 32 B`；evaluate batch 约 13~36 ns，波动较大。该样本不代表完整 controller、实际模型表达式分布或生产 GC。

这些诊断不含真实模型加载、动画 controller 全链、Java 顶点提交、多实体调度、透明/PBR、多 pass、GPU 同步、MSPT 或 GC 周期；不能替代 Forge/Iris A/B 或目标设备验证。native 源码工程不在当前工作树，以上 native 数据来自预编译 DLL。

### TaCZ 受击路径与 Roaming 同步（2026-12-15）

这轮只削减 KINETIC 附加开销和重复的视觉增量，不改 TaCZ 候选集合、目标过滤、姿态/命中判定、命中点/爆头结果、穿透顺序或协议字段；没有启动客户端。

- **命中路径**：原结果非 `null` 时不再构造候选 AABB、不再解析 `EntityResult` 构造器；只有原结果为 `null` 的补命中分支才建 `getBoundingBox().expandTowards(getDeltaMovement()).inflate(1.0)`。单目标补命中只为最终选中项算一次 `worldHit`；多目标同一次遍历完成 present/副本/否决；`getEntity`/`getHitPos` 的 `Method` 按运行时类型校验后缓存。补命中改变结果且多于一项时，按 `distanceToSqr(getHitPos)` 稳定排序；无补命中保留 TaCZ 原表序。访问器/构造失败放弃整条相位、不提交半改表。
- **进程内计时**（同机、同一自检夹具、含自检反射，`KINETIC_SELFTEST=1` 带 TaCZ；不代表实机 MSPT/GC）：多目标单发 `47.96 µs → 32.55–43.52 µs`（8 发占 tick `0.7673% → 0.5208–0.6964%`，多次运行随 JIT/主机负载波动）。单目标补命中查询+形状门禁 `3.42–7.87 µs`/发，8 发 `0.0547–0.1259%`；该门禁不含完整生产过滤/结果构造，只作冒烟。此前“未命中路径”夹具实际量到的是 veto 分支，已纠正，不能拿旧数作前后对比。
- **带宽**（构造重复夹具；`NetworkTrafficStats` 统计交给 Forge 前的帧/字节，不是 Netty 或到达 ACK）：同 ID 动画重触发 20 次仍 `1 → 21 帧` / `15 → 315 B`，故意不去重（客户端要 `indicateReload()` 重新播放）。相同 Roaming 再发 20 次新增 `0 帧 / 0 B`；Roaming 真变化立即发并清 pending；限流中 A→B→A 取消未发出的 B，过窗口 tick 也不补发；`tryBroadcast` 失败不推进基线，恢复后同值仍可重试。FULL 只在交给分发层成功后按**实际发出的 Roaming 段**替换基线（`sendAuthoritativeFull`、客户端报告 FULL、`CapabilityEvent` 脏 FULL 均走 `broadcastFull`），单观察者 FULL 不推进全局基线。
- **验证**：带 TaCZ 的 `KINETIC_SELFTEST=1` / `KINETIC_SELFTEST_EXIT=1` 为 `TOTAL=96 FAIL=0`；全量单元测试 1027 tests / 0 failures / 0 errors / 12 skipped。独立复审当前 diff 无 blocker/high。一次运行在既有箭 tick 用例处被 watchdog 以 70 秒 tick 终止（尚未进入新增断言），同命令重跑 96/0，记录为未复现的主机停顿异常。
- **限制**：Roaming 去重只覆盖服务端驱动的 Roaming 增量；不阻止动画重触发，也不改客户端 50ms 报告计划器。补命中过滤沿用 `canBeHitByProjectile` + `canHarmPlayer`，未复刻 TaCZ 的伤害忽略名单/`IGNORE_TEAM_FRIENDLY_FIRE=false` 配置（既有行为）。真实 LAN 带宽、手机/Iris/Forge 实机 MSPT 与 GC 仍未验证。

## 4. 动画

| 场景 | 修复 | 提交 | 守护 |
| --- | --- | --- | --- |
| 滑铲与趴下互斥 | 只排除 `SlideLock` 不够：它仅在**持枪**滑铲时锁定，拿刀/空手滑铲会被当成爬行，滑铲挥刀于是播成趴下挥刀。改为按**水平速度**判定（与 `AnimationRegister` 区分 `climb`/`climbing` 同一门槛 0.2 格/tick），并在最后一次"快"之后再保留 0.6 秒覆盖滑铲减速尾段；判定抽成纯函数 | — | `SlideLockTest` / `SlideLockWiringTest` / **`ProneActionPoseGateTest`**（逐条否决 + 速度门槛专项） |
| 近战（趴下挥砍） | 0.75s / 13 关键帧，降低中段抬刀后集中前向横扫；两段由同一生成源正反同步，首末帧锚定 `prone:hold:sword`；193 帧刀尖最高 12.46、最低 0.95；手腕 X 扫距 2.17~8.54、Z 前伸至 -10.90，命中时肘接近伸直；预备位→侧滚 41 档最低 2.792 | — | `ProneSwingAlternationTest`、`PronePoseDataTest`、多视角带刀渲染 |
| 近战（站起后残留） | 挥动结束且不再趴着时 `STOP` 趴下变体（判定抽成 `shouldStopProneVariant`） | `05c7c14` | `ProneWiringTest`（结构）+ **`SwingPredicateStopRuleTest`**（行为） |
| 打药 | 1.44s 完整循环：拿起/接触/推注/停顿/拔离/收回；首末姿势闭合，Catmull-Rom 与运行期一致 | — | `PronePoseDataTest`、逐帧渲染 |
| 死亡 | 布娃娃捕获死亡瞬间的 KINETIC 骨骼，不退回僵直站姿 | — | `KineticRagdollMathTest`（映射/零跳变/关节范围） |
| 侧躺过渡 | 站姿动作途中趴下**当帧即完整侧躺**（`CATCH_UP_PROGRESS=1.0` + 频道过渡 0），进入 0.15s / 退出 0.24s | `ed975bc`、`0d49ab6` | `ProneActionTest` |
| 站起 / 死亡时的收尾 | 不再趴着时走 **SNAP 0.08s** 而不是 EXIT 0.24s；`armedCatchUp` 留住"动作是站着开始的"，再趴下当帧到位 | — | `ProneActionTest#standingUpSnapsTheRollBackWithinTheSnapWindow`、`#standingUpKeepsTheActionKindSoLyingDownAgainIsImmediate` |
| 换弹 / 掐雷 | 换弹有退匣/取匣/插入/上膛，持雷有拔销/抬雷；左手操作物品时不再冒充支撑臂，持雷与投掷共用接缝补偿 | — | `TacReloadHintTest`、`GunFirePredicateGateTest`、`PronePoseDataTest` |
| 趴下动作识别 | 换弹由 CLIENT 事件→当前 PLAY_ONCE→服务端同步接力；投掷按蓄力/主手脱手/随挥分态，无裸持有常驻；第二次投掷显式重播，副手不串主手。趴着按右键拿不到 `isUsingItem` 时，改用真实按键意图（`ProneUseIntent`：按着使用键 + 同一件主手物品 + 3 秒上限），两条入口共用同一个分类函数 | — | `GunFirePredicateGateTest`、`TacReloadHintTest`、`ProneThrowableReleaseTest`、`PronePredicateMappingTest`、**`ProneUseIntentTest`** |
| 布娃娃没生成 | Ragdollified 1.2.2 由服务端权威生成；客户端死亡入口仅注入姿态并等待 6 tick，未收到服务端布娃娃才兜底 spawn。排队后验证 20 tick，仍不存在就登记回退、恢复死亡动画和尸体可见性 | — | `RagdollDeathYieldTest`、`RagdollTuningTest` 定向测试通过（禁止立即客户端 spawn、独立探测待处理状态） |
| 跨姿态接力 | 趴着挥到一半站起来（或反向）时，新动画从**同一进度**继续（`seekTo` + `playAnimationSeeked`），不再回到第 0 帧 | — | `AnimationSeekTest`、`ProneSwingHandoverTest` |
| 侧躺时头的侧倾 | `Head` 的 Y（绕身体长轴）从默认 +20（实测侧倾 **84°**，像整个头侧躺在耳朵上）收到目标 **45°**；X/Z 由 `prone_head_tilt.py` 联立反解，视线俯仰与横偏都不变 | — | `PronePoseDataTest`（只钉通道存在）；数值见 `prone-actions.md` §2.1 |
| 2026-11 实机性能归因 | spark 全线程 300s（59 线程 / 99,324 节点）+ 启动内存采样 + GraalVM 25 参数：KINETIC 代码占全部线程采样 **0.67%**、存活集 **819.8 KiB / 3.0 GiB（0.03%）**；可归因最大常驻项为 TaCZ 依赖的 GeckoLib 动画烘焙（`software.bernie...Keyframe` 1055 万个 ≈ 483 MiB，连同 mclib 常量约 1 GiB）；启动平台期 68.8s 与 4.3s 级 MSPT 尖刺对应 `AlwaysPreTouch` + ZGC/JVMCI 与 17 GiB 换页 | — | `build/verification/performance/2026-11-attribution.md`；结论只对这份采样成立 |
| 趴下侧躺蓄力循环 | `prone:action:grenade` 是 1.2s 的**单向抬臂**（首末帧不同，资产声明 HOLD_ON_LAST_FRAME），但运行时把非 THROW 的动作一律强制 `LOOP`，于是每 1.2 秒把手臂弹回起点。改为按动作分型：THROW=PLAY_ONCE、GRENADE=HOLD_ON_LAST_FRAME（举到位后停住）、打药/换弹=LOOP | — | `ProneGrenadeHoldTest`（分型映射 + 两套骨骼资产的首末帧必须不同）、`ProneWiringTest` |
| 支撑侧手臂入地 | 落地按动作真实支撑关系计算：左臂静止支撑时参与，换弹/拔销/投掷操作物品时退出；头与动作侧右臂始终不参与 | — | `PronePoseDataTest`、65 帧接地检查 |
| 行进/疾跑跳跃与滞空 | 两段跳跃曾是"同一姿态的两档幅度"，且整段循环、手臂外甩、落地跳帧。现在：跳跃为一次性弧线（0.60s），第 12 tick 交给 1.0s 循环 `fall`；首帧精确等于 `walk@0.50` / `run@0.29` 步态帧（接缝 ≤3°），末帧逐通道等于 `fall` 首帧（0°）；`fall` 循环闭合；时间曲线用 PCHIP 烘焙成 0.03s 密集关键帧（快起—短促顶点—加速释放，无过冲脉动），根部走真实抛物线；滞空手臂独立、贴身屈肘、不前后摆动（≤32°），左手 Z 负方向才是外展 | — | `MovementAnimationAssetTest`（一次性/循环、首末接缝、烘焙关键帧数、手臂幅度、两段差异）、`MovementAnimationStateTest`（airTicks 与 12 tick 边界）、`walking_jump-angles.png`、`sprint_jump-angles.png`、`fall-angles.png`、`jump-seam.png`、`jump-walking-vs-sprint.png` |

## 5. 已知限制（明确未做）

| 项 | 原因 |
| --- | --- |
| 枪械 LOD 重做 | 需产品裁决，见上文 |
| 第一人称手臂 / 背景渲染 | `RenderArmEvent` 与背景层调用仍被注释；启用必须实机验证 |
| Curios worker 路径 | 已加线程门，但 worker 上"条件为 false"的观感没有实机验证 |
| 动画求值的事务性 | 控制器级已隔离，但被跳过的那一帧仍是"部分更新"（同帧更早的控制器写入不回滚） |
| 玩家布娃娃 Jolt 后端与真实客户端观感 | 自研 15 刚体 Jolt 已有真实离线物理与 32 尸体压力夹具；提供方旧路径仍是 JBullet 夹具。真实 GPU、多人同步与 Forge 端到端帧时间未测 |
| 自定义同名骨架与非单位缩放的布娃娃 | 当前验证对象是内置 Steve 骨骼；宏父链存在非单位静止旋转或高度缩放不为 1 时的精确对齐仍是已知边界 |

## 6. 本轮执行记录（2026-11-28）

- 聚焦验证通过：`NativeExtractCostBenchmarkTest`、`NativeModelStateIntegrationTest`（3 tests）、Molang benchmark/语义测试（2 tests）和 `ProneActionThroughputTest`（2 tests）。`processorTest --offline` 通过。
- 本轮动画定向验证通过：`ProneActionTest`、`PronePoseDataTest`、`PronePredicateMappingTest`、`ProneSwingAlternationTest`、`ProneSwingHandoverTest`、`ProneWiringTest`、`SwingPredicateStopRuleTest`。
- 本轮 JDK 17 toolchain 构建 `./gradlew build -x test --offline` 通过，最终 JAR 字节数和 SHA-256 见 §0；Javadoc 生成过程有 generated source/comment warning，但任务未失败。`processorTest` 与 shaded schema check 也随构建通过。
- 全量 `./gradlew test --offline --console=plain` 通过：884 tests、0 failures、0 errors、11 skipped；本轮网络回归包含 `QuantizedMovementStateTest`、`ModelInfoCapabilityDedupTest`、`MinecraftStateHandlerTest`。
- `git diff --check`、`docs/tools/check_docs.py` 与 `check_complexity_relationships.py` 均通过。本轮改进没有启动真实 Minecraft 客户端或 dedicated server；Java 25 仅保留源码/构建兼容性边界，未声称 Java 25 实机验证。
- 工具：新增 `scripts/profile-java-memory.py`（启动前挂着、OS+JVM 采样、结束时类直方图与包归因；已支持 ZGC 的 `ZHeap used …M` 与 K/M/G 单位，并输出“运行环境与 JVM 体检”段；支持 `--manual` 手选 java.exe/javaw.exe 进程、回车开始/结束，并从目标进程自身的 java 旁边找 GraalVM 的 jcmd）与 `scripts/analyze-spark.py`（离线解码 spark bytebin protobuf，输出 self-time 热点与线程/聚合器告警），分别带 `scripts/test_profile_java_memory.py`（12 项，含真实子进程冒烟）。
- 动画/侧躺修复（2026-12-01）：ParCool 四种翻滚的 `AllBody.position` Y 从 -16/-10 收到 -5/-3，保留小幅贴地并消除整格下压；侧躺换弹 `MAllBody` 侧滚 70°→45°、横向位移 0.96→0.65；换弹改 `PLAY_ONCE`，医疗/换弹仅在新动作沿 `indicateReload()`，TaCZ 换弹提示 8→40 tick 且开火清除，`ProneUseIntent` 不再要求按下瞬间已趴下。新增 `ParCoolRollGroundingTest`、`ProneSidePoseTest`、`PronePredicateMappingTest` 重播边界；全量 `880 / 0 / 0 / 11`。
- 真实相机/TaCZ 准星（2026-12-01）：自动绑定回退不再要求贴图前缀匹配（默认头部 UV 找不到面仍让位）；不动真实相机相机位姿；新增 `CrosshairMath`/`TacCrosshairCalibration` 与条件式 `TacCrosshairMixin`，仅在 True Camera 接管且 TaCZ 画准星时按玩家弹道方向投影平移准星；绑定增加默认头部目标自动回退与 150 ms、同相机实体的短暂保持。回归：`CrosshairMathTest`（上下/左右符号、背后目标、NaN 边界）；全量 `877 / 0 / 0 / 11`。真实 GPU/TaCZ 腰射与快速转头仍需实机验收。
- 审查修复（2026-11-30）：`RemoteCatalogActivation` 在本地激活汇总及 metadata 网络边界重新校验 owner，取消/替换/关闭不再继续发起请求，也不把取消记为可重试模型失败；`ClientSessionRuntime` 对迟到完成同时校验 connection 与 activation，避免旧连接取消回调踢掉新连接。补 4 项回归：替换 Deferred 不联网、取消不产失败、迟到回调 superseded、显式错误动画契约/假 slim 标志拒绝。全量 `873 / 0 / 0 / 11`。
- P4d 安全清理（2026-11-30）：删除零调用的 `ClientAssetBatch` 与 `ClientModelService.createAssetBatch()`；`ClientAssetRepository`/`ClientPreviewGenerator`/导出服务仍被客户端 bootstrap 引用，未改启动路径。全量 `869 / 0 / 0 / 11`，JAR 缩小 1.2 KB。
- 网络预算门禁（2026-11-30）：`SessionCollectionPublicationPackingTest.builtinJoinPayloadFitsThreePacketsAndOneKilobyte` 断言 catalog+空 grants+空 packs 三个 operation 的序列化载荷 ≤1 KiB；结合 P2 receiver 测试固定 3 包上限。全量 `869 / 0 / 0 / 11`。
- 网络稳态门禁（2026-11-30）：`PlayerStateReportPlannerTest.unchangedIdleAndWalkingTicksProduceNoReportsAfterTheBaseline` 断言初始 FULL 后 200 个不变机会 0 报告；与“步行不改变 animation/roaming 输入”的代码路径一致。全量 `868 / 0 / 0 / 11`。
- 网络 P5（2026-11-30）：`ModelReference` 新增 `builtin_slim` 标志；服务端按内置 `misc/1_alex` 路径发 2 B 标志，客户端映射到本地 slim 模型。alex 玩家 FULL 从 55 B 降到 23 B。回归：`ModelReferenceCodecTest.slimFlagIsCompactAndDistinctFromHashes`、`PlayerStateHandlerDeltaTest.slimReferenceResolvesToTheLocalSlimModel`；全量 `867 / 0 / 0 / 11`。
- 网络 P3（2026-11-30）：`ActivationSnapshot.Deferred` + `ClientModelSession.ensureActivated`；join 只激活本地可解析条目，客户端选择/皮肤适配与服务端强制/远端 state update 触发按需 metadata；未就绪继续默认模型。回归：`RemoteCatalogActivationTest.deferredPublicationDoesNotFetchUntilExplicitlyActivated`、`ModelSessionContractTest`（delta 新条目 Deferred、ensure 转 Pending）。全量 `865 / 0 / 0 / 11`。独立 32 格可见触发未接入。
- 网络 P4c（2026-11-30）：删除恒失败的 `/kinetic export` 命令与 `RootCommand` 注册；内部 `ModelExportService` 因仍被 `ClientPreviewGenerator` 引用而保留，待预览链清理。全量 `863 / 0 / 0 / 11`。
- 网络 P4b（2026-11-30）：preview/icon/cover 四个消息从注册表注销（ID 6/13/14/15 保留不复用），删除客户端/服务端入口、`ServerModelService.acceptPresentationPageRequest` 与对应测试；`FrameCodec` 对未注册 ID 失败关闭。全量 `863 / 0 / 0 / 11`。内部 `ServerAssetTransfers` presentation 代码、`PreviewStore`、`ClientPreviewGenerator` 与导出服务仍待清理。
- 网络 P4a（2026-11-30）：删除已禁用的模型列表/贴图/下载/配置/女仆界面、卡片/按钮/页面 owner 与 IMC 下载入口；更新 selection 产品决策为“自动皮肤适配 + 服务端裁决”，标记相关 complexity 机制退休。全量 `882 / 0 / 0 / 11`（删除 14 项 GUI 测试），JAR 缩小 115 KB。P4b（预览/导出协议）待做。
- 网络 P2（2026-11-30）：协议提升到 `0.4.0-unstable`；`default_animations` 改为可选，缺席时接收端以本地内置契约补齐，显式携带仍要求完全一致；`fullFragments` 不再发送该集合。内置服务器加入从 4 包/≈18.6 KB 降到 **3 包/194 B 载荷**。回归：`SessionCollectionPublicationPackingTest`（含 receiver 补齐）、`PublicUnstableVersionTest`；全量 `896 / 0 / 0 / 11`。
- 网络 P0/P1（2026-11-30）：`NetworkTrafficStats` 按 message id 计数并接入 `NetworkHandler` 收发，`/kinetic netstats` 输出快照（`NetworkTrafficStatsTest` 6 项）；`SessionCollectionPublication.fullFragments` 改为按集合、24 KiB 预算批处理（`SessionCollectionPublicationPackingTest` 5 项）。内置服务器加入分片 366 → 4；363 条动画契约仍待 P2。全量 `895 / 0 / 0 / 11`；构建环境因清理 `build/tmp/.cache` 丢失 `intermediateToNamed.zip`，已从仓库 `gradle/mcp` 恢复，mixinextras 经本地 Maven 种子解析（未改构建配置）。
- 网络带宽审计（2026-11-30）：确认 KINETIC 不改服务端玩家 AABB/碰撞箱，原版位置/姿态/潜行/趴下事实仍由 Minecraft 网络负责；玩家表现同步仍是 tracking-scoped。新增 Q7 量化轴比较，抑制同一 wire 桶内的原始浮点抖动（实测该输入包只在骑乘时发送，步行时服务端轴不变，故收益仅限骑乘+模拟输入的窄场景）；删除客户端 roaming 对空 `reportRoamingChanges` 的无效字符串转换；投射物/载具重复 model+Molang state 更新去重，`StartTracking` 仍发送当前快照。回归：`QuantizedMovementStateTest`、`MinecraftStateHandlerTest`；真实 Forge/LAN 包数/字节/fan-out 仍未验收，详见 `docs/status/known-issues/network.md`。
- 第三轮（滞空与接缝）：把"长滞空循环跳跃、手臂外甩、起落跳帧"作为缺陷处理，改为一次性弧线 + 循环 `fall`，首帧复刻步态帧、末帧等于 `fall` 首帧；改用 PCHIP 烘焙曲线并量化每帧姿态变化（疾跑起跳 33°/帧 → 顶点 2.4 → 落地前 6）。证据：`jump-seam.png`（sha256 `b6ffe5645b6ccb93f795ff53ba07b27339cae65f056453e75f199df214ca247e`）、`fall-angles.png`（`f4bf52e1912bf3def612a86da29ba4aabd5f43e531c019d7f159e7dc0a806a24`）。
- 第二轮（分型打磨）：把"两段像同一个动作"作为缺陷处理，按 FA 的组织思路（普通跳/疾跑跳独立状态、按脚起跳计时、速度平方缩放、疾跑抑制平衡摆臂）重写为双足跳 vs 跃出，并修掉 `UpBody`+`UpperBody` 累加导致的双倍前倾。对照图 `jump-walking-vs-sprint.png`（sha256 `c31fe504fe7bf6fd2adf8dee1d8795fdab78de6e3ecc8e58c914e3e07a3905e3`）、`walking_jump-angles.png`（`0c59fa2eba1222244e98fb47b80591518a81e65a637af4a2f2da393477ce13e4`）、`sprint_jump-angles.png`（`dac5020ffd58fbb42d256e7dc9187c2259462fca880d70a51933a1e3f49d66fe`）。
- 玩家布娃娃物理修复（2026-12-16）：完整 `MobPose` 注入补齐提供方要求的六段非空半尺寸，消除 `MobPoseCapture.extentsFor` 的必现 NPE；移除 `getXRot()` 视角俯仰对整具尸体初始朝向的污染；细分关节重力改用当前关节角旋转后的力臂；高帧率零子步帧不得进入休眠；地面检测从变形矩阵变换骨骼静止枢轴取得真实关节位置，按每个末端所在列采样地形，手/脚使用末端半径；地面约束使用与绘制一致的根旋转，地形变化使休眠缓存失效。证据：`KineticRagdollSubJointTest`、`KineticRagdollStatePhysicsTest`（真实内置 Steve 骨架/状态）、`RagdollifiedPhysicsFixtureTest`（真实 Ragdollified 1.2.2 六刚体/JBullet）与 `RagdollOfflineVisualTest`；`ragdollPhysicsTest` 10/0；全量 `1030/0/0/12`、processorTest `11/0`；最终 JAR 见 §0。边界：未启动客户端，Jolt 与真实 Forge/GPU 观感、自定义骨链和非单位缩放未验收。
- 玩家布娃娃视觉对照补验（2026-12-17）：把原先混在同一张图里的普通死亡与爆炸冲击拆成三条序列。无冲量对照在落地后（tick 60–240）断言 `torsoY` 不高于落点 +0.04 且 `<0.30`、`torsoUpY<0.35`；爆炸序列在 tick 100 注入全局速度增量，断言峰值抬升 `>0.5`、过顶后 30 tick 内落地、之后不再 `>0.30` 且终态线速度 `<0.25`；靠墙序列加入静态墙近面 `z=+0.70`，断言全时段不穿透（`maxZ<=nearZ+0.06`）、实际接触墙、最低点高于地面余量、终态 `torsoY<1.0` 且 `torsoUpY<0.7`（实测约 `0.925 / 0.57`，呈倚墙塌坐而非站立），并输出墙体可见的侧视与前斜视。证据图：[无冲量侧视](figures/ragdoll-control-side.png)、[爆炸弹道侧视](figures/ragdoll-blast-side.png)、[靠墙侧视](figures/ragdoll-wall-side.png)、[靠墙前斜视](figures/ragdoll-wall-front.png)；其余视角文件在同一目录。`ragdollPhysicsTest` 10/0、全量 `1030/0/0/12`。前一版红圈中的 5.30s 腾空对应本序列 5.00s 测试注入的速度增量（弹道顶点附近），不是无冲量死亡自行浮起；上一版没有对照组、也未标注冲量时刻，现已修正展示与断言。
- 玩家布娃娃惯性/爆炸动作补强（2026-12-17）：细分关节恢复“受击惯性”，对刚体线速度作 0.07s 一阶低通后求相对加速度（扣除六刚体均值，排除自由落体/整体平移），力矩 `-(jointRotation·rest) × a_relative × inertia`；`RagdollSecondaryTrajectoryTest` 以提供方真实轨迹驱动生产状态，测得普通倒地膝/肘最大屈曲 >12°，爆炸（按 ClientRagdoll 的距离/质量份额+外扩方向的真实分布冲量）膝/肘 150°/145°，明显大于无惯性时的 84°/27°。爆炸视觉改为该分布冲量（`ragdoll-blast-*.png`）后出现翻滚与折叠，不再是整具同速平移。墙距扫描（0.30~1.20）显示 1.20 时收成坐姿（`ragdoll-wall-*.png`），0.70~1.00 仍为提供方六刚体求解器的斜靠边界；KINETIC 未修改提供方物理。另将地面防穿透从“每帧叠加冲量”改为“0.08s 消除穿透的目标角速度、不反向叠加”，但真实轨迹下仍会因末端在模型坐标中的深度检出而饱和（未改观，属已知遗留）。`ragdollPhysicsTest` 12/0；全量 1032/0/0/12。
- 第一轮多角度实渲染审查：侧视放大发现旧稿躯干后仰、双腿角度接近导致侧视重合成一条腿、小臂未参与、0.82 秒尾段超出滞空窗口。修正符号与错腿收腿后重渲染，`analysis/anim_render.py` 新增 `--fixed-frame`（逐帧自动取景会把腾空高度归一化掉），`analysis/jump_review.py` 输出五角度固定取景图。证据：`build/verification/animation/walking_jump-angles.png`（sha256 `7d4028d5b7e99818e735299c8d7a273ef4231dfb6f90e41e2b386b88a2594e82`）、`sprint_jump-angles.png`（`87dabf33651a1049f01852ee3fd5eeceacde5f63b47d5ac7adb36a2f8211e22b`）；守护 `MovementAnimationAssetTest`。默认动画契约仍是 362 条，modelHash 随动画内容更新为 `d61ecaf47313e1fb99fec7584b9d89fe15da2e1dde2d5c7788849eaa2f3edb16`。

- 玩家自研布娃娃物理（2026-12-18，实验分支 `exp/player-ragdoll`）：玩家死亡不再是 Ragdollified 的六刚体，而是 KINETIC 自己用 Zarith（可选前置、不打包）的 Jolt 跑 15 段刚体（骨盆/胸口/头、上臂/前臂/手、大腿/小腿/脚）+ 14 个 SixDOF 关节，重力按 1 格≈1 m 取 9.81 格/秒²。肘/膝单轴铰链，肩/髋/脊柱/颈/腕/踝用扭转+双轴摆动；关节限制取保守活动度（太大对折成团），并把限制放宽到包含死亡姿态保证首帧逐骨骼一致（`L = C⁻¹ Dp⁻¹ D C L0`）。只对相邻/相贴的刚体对禁用自碰撞（否则四肢穿入躯干）；地形为尸体周围的方块碰撞静态盒；刚体碰撞盒取最小半轴 15% 的圆角盒（近似直角盒，避免小肢体被 Jolt 默认 0.05 凸半径变成球）；接触穿透容差 0.003；出生时把捕获姿态整体平移到刚好贴地（捕获脚可低于实体原点 1.5cm），不动关节角；刚体慢到阈值 45 步视为睡着（Jolt 睡眠 + 低速度窗口兜底）；爆炸致死从 DamageSource 爆心给初速度（仰角 30–60°、10 格/秒、距离衰减），之后 `applyBlast` 按距离分配速度增量（每刚体份额 0.6–1.3）。Ragdollified 让位：`isRagdollEnabledFor` 对玩家返回 false 的 mixin、丢弃玩家 `RagdollSpawnPacket` 的 mixin（均 require=0），`PlayerRagdoll.Enabled=false` 或 Zarith 缺失时回退旧提供方路径。证据：`PlayerRagdollPhysicsTest` 7 项（首帧一致、落地并入睡、肘膝胸峰值弯曲、关节限制、爆炸与靠墙、自由飞行段按 y=c+bt+at² 拟合得 g=9.81±1、死亡后爆炸唤醒并再次落地）、`PlayerRagdollOfflineVisualTest` 4 项（无冲量/爆炸/靠墙/死亡后爆炸 CPU 深度图）；`ragdollPhysicsTest` 23/0，全量 `1032/0/0/12`。图：[无冲量侧视](figures/player-ragdoll-control-side.png)、[爆炸侧视](figures/player-ragdoll-blast-side.png)、[靠墙侧视](figures/player-ragdoll-wall-side.png)（其余视角同目录）。多轮黑盒视觉审查后修正：时间标签曾按 20 tick/s 换算（显示值=真实秒数×3，看起来像慢动作/反重力），已改 60 tick/s 并加密弹道帧、标注 `com` 质心高度与图例；墙在倒向一侧 z=−1.30，墙距按完整 OBB 支撑计算（先前误用单轴投影），终态 −0.003 即压入 3mm 贴墙，physics 测试断言终态与墙的距离 ≤1cm；爆炸为从骨盆下 0.2 格的径向分布冲量（仰角 25–60°、每刚体份额 0.6–1.3，图题标注 radial、10 格/秒），在 9.81 下顶点约 5.7m、约 2.0s 落地，落地瞬间最低角点 −0.025、10.12 回到 −0.004、10.17 −0.012，10.33 起在 −0.004 内；爆炸落地后 10.5/10.75/11/11.5/12/13s 帧显示姿态缓慢趋于静止（COM 0.379→0.325；10.33 的 up=−0.386 在 10.50 翻到 +0.444，终态 +0.345，属一次 head-first 落地后的半翻身，非大回正）。第六轮黑盒视觉审查（只看渲染图）结论为「可作为交付证据」；遗留备注：控制序列 1.0–1.4s 为双脚着地时的被动屈膝塌陷（无主动姿态控制），blast 落地瞬间 10.07 最低角点 −0.025（超出 3mm 接触容差，10.12 回到 −0.004，10.17 −0.012，为冲击瞬态），终态是贴地半折叠而非 control 式平躺；径向爆炸冲量图上只体现竖直弹道与翻滚，横向位移未单列。关节处仍可能有小范围接触穿插。边界：未启动客户端，真实 GPU/多人同步/多尸体帧时间未验收；只支持内置 Steve 15 段骨架。
- 死亡后爆炸冲量接入（2026-12-18，`exp/player-ragdoll`）：客户端 `ClientboundExplodePacket` 通过 `ClientPacketListener.handleExplosion` 的 RETURN 注入（`require=0`）进入 `PlayerRagdollService.applyExplosion`。每具仍存在的玩家布娃娃按刚体到爆心距离施加 `2×power` 范围内线性衰减的径向速度（基准 `EXPLOSION_MAX_SPEED=10` 格/秒，仰角下限 25°，与原版 `power×2` 范围一致）；只有至少一个刚体被推动才清 `settled` 并重新步进。布娃娃生成后 2 tick 内跳过爆炸包，避免致死爆炸的 `DamageSource` 初速度与包冲量重复。新增 `PlayerRagdollPhysicsTest.explosionAfterDeathWakesAndThrowsTheCorpse`（范围外不生效、范围内唤醒、近处比远处快、抬升 >1 格、再次入睡）与 `PlayerRagdollOfflineVisualTest.explosionThrowsTheSettledCorpse`（16 帧离线深度渲染，图 `player-ragdoll-explosion-{side,front}.png`）；`ragdollPhysicsTest` 23/0，全量 `1032/0/0/12`，processorTest 11/0；JAR 见 §0。边界：未启动客户端，真实爆炸包时序/多人/GPU 未实机验收；注入失配时只是尸体不响应后续爆炸。
- 玩家布娃娃物理源码核对后的修复（2026-12-18，`exp/player-ragdoll`）：对照 Zarith 0.4.0 源码修掉四处原有问题。① 生产路径此前从未添加地形静态盒（`addStaticBox` 只有测试调用）——新增 `PlayerRagdollTerrain`：以骨盆为中心扫 7×7×6 格方块，`BlockState.getCollisionShape` → `toAabbs()` 转静态盒（单块 >8 个 AABB 取整块包围盒；未加载区块不记已扫；总预算 320），新增累计到 64 后调用 `optimizeBroadPhase`，并随骨盆移动在每步后补扫新位置。② 释放顺序：先 `removeAllConstraints` 再关约束句柄（约束改存 `TwoBodyConstraint` 而非 `TwoBodyConstraintRef`），`removeAllBodies` + `destroyAllBodies` 后才释放形状与 `GroupFilterTable`，最后 `forgetMe()` + `PhysicsSystem.close()`；`BodyCreationSettings`/`MassProperties`/`SixDofConstraintSettings` 在用后 finally close，`create()` 失败时关闭半成品。③ 客户端不再借用 `ZarithJolt.sharedTempAllocator()`（Zarith 服务端 `PhysicsSpace` 的同一条非线程安全 `TempAllocatorImpl`），改用自己的 32MB `TempAllocatorImpl`。④ 新增 `PlayerRagdollPhysicsTest.terrainVoxelShapeBecomesStaticBoxes`（5×5 个 `Shapes.block()` 共 25 个静态盒，落地并入睡）与 `emptyVoxelShapeAddsNoBoxes`（空形状不加盒、尸体照常下落），测试也改用自有 allocator。`ragdollPhysicsTest` 25/0，全量 `1032/0/0/12`，processorTest 11/0；JAR 见 §0。边界：未启动客户端，真实 Level 的区块/方块回退路径由上述形状级测试与编译保证，未实机验收。

- 玩家布娃娃连续死亡与远处时停修复（2026-12-19，`exp/player-ragdoll`）：① 本地玩家重生时客户端复用同一实体 id，旧尸体仍占用 `INSTANCES[entityId]`，第二次死亡因此被当成已有实例而消失。现改为活跃尸体按 KINETIC 单调实例号存储，实体 id 只做死亡探测/排队去重；相机绑定、活体渲染让出和本地玩家保护按该实体 id 的最新实例查找，旧尸体与新尸体可并存。② 绘制距离此前同时阻断物理步进，导致远处未倒下的尸体在玩家回来时从头开始倒。现在距离只控制绘制，所有保留尸体仍按 32 具预算推进（近景 8 具 60 Hz、其余 20 Hz），不再冻结时间。新增 `latestInstanceKeyHandlesRepeatedEntityIds`；`ragdollPhysicsTest` 34/0。边界：未启动客户端，实际多人/GPU 观感仍需实机确认。
