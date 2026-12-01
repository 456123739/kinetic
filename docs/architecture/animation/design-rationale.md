# 动画决策理由

本文记录派生动画资产与运行时的工程取舍；产品入口见[实体动画求值决策](../../product-decisions/requirements/req-evaluate-entity-animation.md)，权威分层见[文档政策](../../governance/documentation-policy.md)。

## 每个动画使用独立派生 chunk

派生资产为每个动画保存一个独立 zstd chunk，使动画名称与读取范围一一对应。首次请求某个动画时只需读取、解压、解析并绑定该 chunk，不必加载全部动画，也不需要在一个共享压缩流中维护二级 offset、局部解压或额外索引状态。内置 resident 默认模型没有独立磁盘 chunk，因此采用同一边界的紧凑内存表示：完整名称索引加每条序列化 payload；首次请求时 parse 并绑定，成功后释放该条 bytes。

这里选择的是按动画粒度的确定性边界，而不是更细的帧、骨骼或任意 byte-range streaming；后者会增加调度和局部验证状态，却没有对应的日常访问收益。

## 完整发布资产，按需绑定动画

整个派生资产先通过 manifest、chunk table 与结构验证并原子发布，render target 才能 Ready；单个动画的读取、解析和 native bind 则延迟到首次请求。完整发布保证 reader 只能看到旧的完整文件或新的完整文件，按需绑定仍保留 I/O、解压和 native memory 收益。

单动画失败的产品边界见 [BC.animation-failure-is-local](../../product-decisions/decisions/animation-isolation.md#bcanimation-failure-is-local)。在整体结构尚未验证时提前发布局部动画，会把一个文件拆成多个可见提交点并扩大恢复状态；启动时预绑定全部动画则会放弃独立 chunk 的主要价值。

## 源文本与执行结构分开

当前实现把解析放在模型加载期：一次解析把每个位置的 Molang 源变成 `IValue` AST，AST 随 render target 发布为共享只读资源，此后每帧只做 AST 遍历。求值期复用同一个 `ExpressionEvaluator`，identifier 在解析期已经绑定到具体 binding 对象或 pooled 名称，因此 tick/render 路径不承担源解析、binding 名称查找或资源构造；entity 一侧只有变量存储、controller 时间线与自己持有的引用。

选择的边界是「解析一次、共享只读、按 entity 隔离可变状态」。如果把源解析或解析结果的所有权放进求值路径，解析成本和资源生命周期就会跟着 tick/render 与 entity 走；这会把替换、失败与释放的边界从 render target 扩散到每个 entity，而日常收益并不存在——模型的源文本在一次加载后不再变化。这里不声称任何性能结论：解释器的 cold/warm/hot 成本尚未实机测量，见[动画已知问题](../../status/known-issues/animation.md)。

与已回退的 target-scoped AOT 机制相关的取舍（target 级编译发布、bytecode 产物、artifact cache、host ABI 与 closed catalog）随该机制一起删除，本页不为它保留理由；容器仍以 `mixel.common.Program` envelope 携带执行字段，但本项目只写入和读取其中的 `source`。解析与 binding 的所有权见 [Molang runtime](molang-runtime.md#模块与发布流程)。

## 连续采样与离散因果分开

骨骼按累计时间采样可以降低远处对象的求值成本；离散指令若只取区间终点，则会改变作品逻辑，因此采用[区间推进](controllers-and-playback.md#指令区间推进)。可观察义务见[动画时间语义](../../product-decisions/decisions/animation-sampling.md)与[重复观察隔离](../../product-decisions/decisions/animation-isolation.md)。

## 行进跳跃按起跳事实分型

默认玩家动作保留原有 `jump` 触发和播放契约，并新增 `walking_jump` 与 `sprint_jump` 两个同级候选。`PlayerStateTracker` 每个实体 tick 只采样一次水平速度；起跳瞬间把速度分型锁存到落地，避免空中减速导致控制器在同一次跳跃中切换动作。水平速度平方低于 `0.0025` 使用普通跳跃，达到该值使用行进跳跃，达到 `0.0144` 使用疾跑跳跃。地面疾跑状态使用 `0.0144` 进入、`0.01` 退出的迟滞，避免阈值附近抖动；入水、落地和 tracker reset 都清除锁存状态。

Steve 与 Alex 的 `main.animation.json` 各自包含三段滞空动画：0.60 秒的 `walking_jump`、0.60 秒的 `sprint_jump`，以及 1.0 秒循环的 `fall`。它们与原地跳的 `jump` 同为 `Priority.NORMAL`，因此跑酷、持枪等更高优先级的控制器仍可整体接管。

**一次性弧线 + 循环滞留。** 两段跳跃都是 `PLAY_ONCE`：`MovementAnimationState` 记录连续滞空 tick，起跳后前 11 tick 属于跳跃弧线，第 12 tick 起由 `fall` 接管。普通跳跃约 12 tick 落地，弧线刚好在落地前收束；跳跃提升、跳崖等长滞空则进入 `fall` 的循环漂浮，不再把跳跃动画循环播放。`fall` 的首末帧完全相同，循环内部只有 ±5° 的缓慢摆动。

**起跳与落地零跳变。** 两段跳跃的首帧分别等于 `walk` 0.50 秒（左脚蹬地）与 `run` 0.29 秒（跑步蹬地）的整副骨骼姿态——这两个姿态是从步态片段中提取后写死的，因此接缝处骨骼差 ≤ 3°。两段跳跃的末帧又逐通道等于 `fall` 的首帧，切换时姿态差为 0。落地时引擎用主控制器的 0.1 秒（2 tick）起始过渡把 `fall` / 跳跃末姿态混合回 `walk` / `run`，没有额外的一次性落地片段。

**时间曲线。** 关键帧不是按等间隔手写的，而是把控制点用单调三次 Hermite（PCHIP）烘焙成 0.03 秒间隔的密集关键帧：数值变化大的短区间自动成为爆发段，变化小的长区间成为顶点漂浮段；PCHIP 是 C1 且不过冲，避免了逐段缓动在每个控制点重新加速造成的脉动，也避免了 Catmull-Rom 在密集控制点之间的过冲抖动。根部高度走真实抛物线（`4u(1-u)H`），因此上升减速、下落加速的节奏与重力一致。

**滞空手臂独立且收敛。** 手臂不参与腿部的剪刀或收腿节奏，也不做行走式前后摆动：上臂贴近身体（约 −8°）、肘部保持弯曲（约 −26°）、外展只有约 13°。行走跳全程张臂保持平衡，疾跑跳在飞行中把手臂收在身前（跑者驱动），临近落地才张开到共享的滞空姿态。左臂 Z 为负才是外展（原生变换对 Z 不取反，早期写成正值会让手臂抱到胸前，这一点由渲染探针确认）。

**两段跳跃仍是两种动作。** 行走跳是双足收腿的小跳：胸腔总前倾约 4°、错腿 ≤ 20°、根部上抬 3.0；疾跑跳是长剪刀跃出：总前倾约 22°、错腿约 90°、根部上抬 3.3，且后腿蹬直、前腿高抬。落地姿态统一为一前一后（`LeftLeg` −6°、`RightLeg` +12°），便于立即接回跑步。

离线审查必须使用**固定取景窗**：`analysis/anim_render.py` 默认逐帧按自身包围盒取景，会把跳跃的高度变化归一化掉，令腾空看起来像原地摆姿势。`--fixed-frame` 让一行共用同一取景窗；`analysis/jump_review.py` 进一步让正面/左侧/右侧/背面/左前五个角度共用同一窗口，并标注时间与角度，作为多角度回归证据。

## 渲染路径的异步绑定与关闭

惰性动画 store 保留同步 `get` 以兼容旧调用者，但渲染路径使用 `request`：首次请求只提交一个受限、单航班的后台绑定，当前帧返回空值，后续帧在同一名称请求完成后继续播放。名称存在性使用不触发加载的 `hasName`，因此 controller discovery 和 predicate 不会为了探测而解析完整 payload；失败且没有 fallback 的名称不再被视为可播放。

默认模型发布后的有限 hot set 由 client worker 延迟预热，不加入 required startup barrier；关闭时先切断新的请求，活动绑定完成后再释放 source。render-target 销毁不等待活动 source I/O：没有活动加载时可在 render owner 上同步释放并报告失败，有活动加载或非 render-owner 关闭时转入后台重试。动画对象、texture binding 和 GeoModel 仍由各自 owner 负责释放；这套机制只约束等待和所有权，不构成真实客户端性能或线程安全实测。
