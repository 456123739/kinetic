# 动画已知问题

本页只记录当前实现可证实的动画缺口。正常职责和数据流见[动画架构](../../architecture/animation/README.md)。

## TaCZ player projectile hit detection

- `TaczEntityUtilMixin` 已注册在 `kinetic.mixins.json`，通过 `@Pseudo` 和 `require=0` 条件接入 TaCZ `EntityUtil.getHitResult`。当前只对高度约 `1.8`、速度平方不超过 `1.0E-4` 的玩家目标使用内置 `2_steve` 当前静态形状；形状未命中时取消该次 TaCZ 命中，移动目标及其他姿态沿用 TaCZ 原逻辑。它不会增加 TaCZ AABB 之外的候选，也不更改爆炸范围伤害。
- TaCZ `1.2.0-hotfix` 的测试服务器日志已确认 Mixin apply，直接窄相中心、缝隙和移动守卫断言通过。FakePlayer 未能通过 `findEntityOnPath` 候选阶段，因此真实开枪、历史箱/移动补偿和伤害链仍未验收。适配不重建 TaCZ 历史箱或动画骨骼。服务端不求值 KINETIC animation/controller/bones，客户端矩阵或上传 hitbox 不作为权威输入。完整范围与回退见[产品决策](../../product-decisions/decisions/visual-gameplay-boundary.md#bctacz-player-bullet-model-hitbox)，当前调用链见[架构说明](../../architecture/integration/tacz-hit-detection.md)。共享 `ProjectileUtil` 与 LR 投掷物是另两条路径，见[支持状态](../support-and-verification.md)、[ProjectileUtil 架构](../../architecture/integration/projectile-hit-detection.md)及[LR 架构](../../architecture/integration/lr-throwable-hit-detection.md)。

## 载具与披风

- 乘客的 `onGround()` 不是权威值（骑上去时位置被抬高，之后腿部逻辑不再跑），而它直接决定跳跃/滞空动画。
  服务端自检实测：骑猪后 `onGround=false`、两 tick 后 `airTicks=2`、`insideArc=true`，即"坐着不动也播跳跃弧线、
  之后一直播 fall"，载具一快还会是 `sprint_jump`。现按"载具活着 = 接地"处理（`MovementAnimationState.isRiding`），
  并在 `AnimationRegister` 的 `jump` / `sprint_jump` / `walking_jump` / `fall` 上加同样守卫；
  `MovementRidingTest` 与三条服务端断言锁住这条时序。**双端观感仍未实机确认。**
- 披风已由 `CustomPlayerCapeLayer` 覆盖：贴图走 `AbstractClientPlayer#getCloakTextureLocation()`（原版与
  Quick Skin 共用这条方法），摆动按原版 `CapeLayer` 公式（`CapeSwing`），位置在模型 `cape` 骨骼
  `[0,24,2]` + 原版 `cloak` 部件偏移。
- 第一版跑漏了**空间换算**：原版模型 y 向下、自定义模型 y 向上，缺 `scale(1,-1,1)` 时披风底朝上、
  摆动方向也反（实机报障）。x/z 不需要翻（两个模型的 RightLeg 都在模型 `x=+1.9`、都落到世界 `-1.9`）；
  镜像会反转面朝向，所以渲染类型用不裁剪的 `entityCutoutNoCull`。几何复核见
  `analysis/cape_geometry_check.py`（三面板对照图）与 `analysis/cape_test_texture.png`（不对称测试披风）。
  **仍未实机看过的部分**：最终像素位置、与躯干俯仰的关系（这里随 `UpperBody`，原版不随）、
  Quick Skin 动画披风的帧序列。

## 求值与语义

- `isMoving` 当前有逻辑错误，会影响依赖该字段的 `CodedAnimationController`。
- 头部 yaw / pitch 输入已经计算，但 coded head-bone 应用仍被禁用；第一人称手臂也使用独立且未完成的动画运行时，未共享完整 controller 进度。
- 骨骼基准 snapshot 错误地以 `children_hidden` 初始化 `cubes_hidden`，两个可见性通道可能互相污染。
- Controller 的旋转混合仍保留不完整的历史行为；当前 Schema 的 `State` 已没有 `blend_via_shortest_path` 字段（field 7 空置），reader 一律按 `false` 处理，因此该行为无法由模型表达。
- 骨骼绝对轴心由 `kinetic.bone_pivot_abs` 提供；引用旧 `kinetic.bone_absolute_pivot` 名称的模型不会解析到该函数，依赖它的行为缺口仍存在。
- Sound keyframe 与 controller-state sound effect 都能进入同一 `SoundInstanceManager`：无冒号名称解析当前 render target 的模型声音，有冒号名称继续播放 Minecraft `SoundEvent`。模型声音的内容与播放主链已有局部自动化覆盖，但真实 Forge world 的 once-only 触发、音量、OpenAL adoption、设备容量和停止时序仍未验收；`kinetic.play_sound` 使用相同路由。

## 求值频率与逐帧缓存

- 动画求值频率阶梯只有离线与结构判断，没有游戏内 A/B：新旧默认在不同刷新率下的观感差异、"60 Hz 是否足够"都没有实机测量。
- 求值频率上限不减少 `ModelState::Extract`：native 骨骼姿态变换仍每个渲染帧执行一次，因此该机制省下的是 controller / Molang / 物理 / 前后处理，不是全部逐帧动画成本；这是待闭合项。
- 跳跃弧线在第 12 个滞空 tick 交给 `fall`，落地仍由主控制器的 2 tick 起始过渡接回 `walk` / `run`；没有独立的落地缓冲片段，所以从很高的地方落地时"吸收"只靠这 2 tick 混合，未做逐帧落地压缩。
- 跳跃弧线以"起跳瞬间等于步态某帧"为前提，但 `walk` / `run` 的首帧相位与玩家实际起步相位无关；接缝的最坏情况因此是步态其他相位与起跳帧之差，实测约 9°（行走）与 20°（疾跑），由 2 tick 过渡吸收。
- 头部朝向刻意不纳入求值门禁：`CustomHumanoidEntity.codeAnimation` 每渲染帧重写 locator 旋转，因此高频转头不会被降频影响，但也没有独立的实机验证。
- Curios 的装备查询（`hasAnyItemEquipped*`）现在只在渲染线程上执行；`CuriosApi` 返回的
  `ItemStackHandler` 不是线程安全的，非渲染线程直接放弃判定（条件为 false）。动画求值当前走
  `update -> tickAnimation -> predicate`、与渲染同线程，所以这道门对正常路径没有影响；
  它防的是意外的跨线程调用，以及将来把求值挪到 worker 之后的情况。worker 路径没有实机验证。
- 皮肤变体的失效驱动没有游戏内验证；反射订阅 Quick Skin 的 `InternalEventBus` 依赖对方公开字节码、但文档标为 internal 的 API，没有稳定性承诺，API 变动时静默降级为"每玩家判定一次"。当前只在"未安装 Quick Skin"分支执行过该反射路径。
- 逐帧缓存的分配减少量（capability 查询约 46k 次/秒、locator scratch 约 34.5k 次/秒）来自改动测量，不是游戏内端到端性能验收；被拒绝的配置读取与皮肤解析缓存另有实测成本说明，见[实体与帧状态](../../architecture/animation/entity-and-frame-state.md#逐帧缓存与分配)。

## Context、线程与生命周期

- 异步求值没有不可变输入快照，会直接读取 live `Entity`、`level`、`Minecraft` 输入和可选模组 API；同次求值可能混入不同时间点数据，也可能违反外部 API 的线程限制。
- Forge world 中 controller、instruction、defer、config 与多 `RenderContext` 的实际 once-only 行为尚未端到端验证。`AnimatableEntity.executeMolangExp` 只把任务排入 `AnimationProcessor` 的待执行队列，队列的排空时机与同一次逻辑推进内的执行次数没有实机证据，也没有对应自动化覆盖。
- Canonical pose 可以跨兼容 pass 复用，但当前逐次 draw metadata 可能随输出一起复用；例如同帧 shadow pass 可能观察到上一 `RenderContext`。
- 同一 render target 内热替换会保留动画状态并依赖烘焙兼容；兼容性门禁和第一人称独立运行时尚缺完整闭环。
- `AnimationProcessor` 原地修改共享 snapshot 与 attribute，没有事务 staging 或模型 revision 二次校验。控制器级已经有故障隔离：`controller.process` 抛出的 `RuntimeException` 会被捕获，只跳过该控制器这一帧（其余控制器继续跑，它的姿势冻结在上一帧），日志按 1200 tick 限流；`Error` 仍然继续冒泡。因此单个谓词的 bug 不会再让整帧渲染崩掉——但被跳过的那一帧仍然是部分更新：同一帧里更早的控制器写进 snapshot 的值不会回滚。

## Molang 与同步

- 模型内 Molang 已回到本地解释器直接执行 source：加载与绑定会解析 execution-bearing 字段，求值在渲染路径上逐次进行。现在有一个动态 `query.life_time` binding 的解析/求值语义测试及 opt-in 微基准；本机合成样例约 24 ns / 32 B 每次 evaluate、2.3 μs / 1.1 KB 每次 parse。它不代表真实模型函数、完整 `MolangContext` 或 controller 总成本；表达式复杂度上限、生产热路径分布与 tick/render 影响仍未测量，Minecraft/Forge world 层也没有端到端验证。
- Roaming 的 full 与 delta 已由玩家状态报告路径携带并在消费端按协议验证，但网络 inactive storage 仍按模型派生的 32-bit 短键分组，短键碰撞和协议无变量删除语义仍未解决。
- `kinetic.sync` 只携带有限 F32 参数并把参数个数限制为 16，没有目标 identity、独立频率限制，按设计也没有 sequence、ACK、重放或持久化。实体缺失、generation/model 不一致或会话变化时事件会丢失，真实双端 relay/disconnect 路径尚未验证。

## 联动与验证

- 匍匐打药/换弹/持雷/投掷/挥砍已有多视角逐帧渲染与 65 帧几何检查，覆盖接地、刀尖、头侧倾、支撑臂和持雷→投掷接缝；TaCZ 本地换弹事件、gunId 失效与一次性投掷重放有自动化守护。真实客户端中的 rifle/pistol 战术与空仓换弹、三种手雷、非消耗创造投掷、连续两次投掷、副手互斥及联机高延迟仍未实机验收；离线结果不能替代这些组合。
- ParCool 翻滚的 `AllBody.position` 已从最低 -16（整格）收到 -5/-3，允许小幅度贴地/穿地但不再把大半身体压进地面；`ParCoolRollGroundingTest` 只锁资产范围，真实翻滚的观感仍需实机确认。
- 侧躺换弹的 `MAllBody` 侧滚已从 70° 降到 45°、横向位移 0.96→0.65，用于缓解“侧身过多、枪抬太高”；`ProneSidePoseTest` 锁的是资产数值，不是最终视觉验收。
- 主线仍直接接线部分战斗、移动、载具和装备 adapter，大量目标未迁入；既有接线也未按统一输入边界完成线程审计与实机验收，不能视为正式支持。
- Java/corpus 测试已覆盖 animation/controller 的 Proto 映射与字段顺序、`Program` envelope 的 oneof tag 与 source 往返、ModelData 的双 Proto codec 互操作、内置目录索引、模型导入与 raw parse、Roaming 变量存储，以及模型声音 retention/playback/handoff 的局部边界。`MolangEvaluationBenchmarkTest` 现在覆盖一个动态 query binding，并提供 opt-in 的固定表达式 parse/evaluate 微基准；仍缺少 coded / Bedrock / hybrid controller 在真实 entity 上运行、controller config、`kinetic.sync`、多人远端 `Entity`、模型热切换、同帧多 `RenderContext`、声音 once-only/音量/host adoption、第一人称共享和长期 reference convergence 的 Minecraft 端到端测试。完整测试计数见[当前支持状态](../support-and-verification.md)。表达式解释器的广泛语义仍未覆盖。
- `BoneAttribute` 与 `BakedModel` preorder、可见性、locator 的跨语言契约缺少独立 golden 验证；布局重复定义仍有漂移风险。

模组恢复边界见[模组动画联动](../../future/mod-animation-integration.md)，渲染侧的 extract、locator 与重入缺口见[渲染已知问题](rendering.md)。
