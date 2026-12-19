# death-ragdoll

- Requirement: [REQ.integrate-mod-content](../requirements/req-integrate-mod-content.md#reqintegrate-mod-content)
- Select: 玩家死亡布娃娃的可见身体（实验分支：KINETIC 自研玩家物理）
- Needs:
  - 界定外部玩法职责: [DD.rendering-only-replacement](visual-gameplay-boundary.md#ddrendering-only-replacement)
  - 处理高风险侵入或例外: [DD.intrusive-change-needs-adjudication](integration-risk.md#ddintrusive-change-needs-adjudication)
  - 可选依赖不兼容: [DD.local-failure-degradation](failure-isolation.md#ddlocal-failure-degradation)
  - 外部模型附着: [DD.preserve-vanilla-attachments](attachments.md#ddpreserve-vanilla-attachments)
- Landing:
  - [architecture](../../architecture/integration/ragdoll.md)
  - [status](../../status/known-issues/rendering.md#布娃娃身体)

## DD.player-ragdoll-own-physics

- Constraints: [CON.visual-only-scope](../shared.md#convisual-only-scope)
- Claim: 实验分支上，玩家死亡后的刚体物理由 KINETIC 用 Zarith 提供的 Jolt 引擎按 KINETIC 玩家模型自己的解剖模拟：胸口、手肘、膝盖在内的 15 段刚体与 14 个关节，死亡瞬间的骨骼姿态原样成为第一帧，此后整体由该物理驱动，关节角度受各关节活动范围约束，刚体之间的碰撞也生效。
- Rationale: 提供方 API 固定六刚体，表达不了 KINETIC 玩家模型的胸口与肘膝；它底层的物理引擎（joltjni / Jolt）足够好。改用自研的 15 段骨架之后，这些关节获得真实约束、碰撞与冲量，而不是 KINETIC 侧的次级弹簧。代价是 KINETIC 自己维护玩家布娃娃的模拟与生命周期；Zarith 只做可选前置，不打包。

### BC.ragdoll-body-substitution-scope

- Claim: 只有当布娃娃属于玩家、且该玩家当前模型能映射到 KINETIC 的 15 段玩家骨架时，才由 KINETIC 自研的玩家布娃娃物理绘制并模拟；护甲、饰品与血迹仍按既有路径绘制，其它实体（怪物、断肢）不进入该范围。

### BC.ragdoll-joint-motion-is-continuous-and-bounded

- Claim: 变成布娃娃的瞬间不得出现关节突变：初始骨骼姿态等于死亡当刻正在绘制的姿态，此后由物理驱动继续运动，而不是被拉直或冻结；任何时刻关节角度都不超出其活动范围，四肢不得转入躯干内部。

### BC.ragdoll-physics-is-own

- Claim: 玩家布娃娃的刚体数量、形状、关节限制、碰撞、冲量、击退与生命周期由 KINETIC 自研的玩家布娃娃物理决定；它不读取 Ragdollified 的玩家布娃娃，也不改变伤害、死亡、掉落或其它玩法状态。Ragdollified 仍处理其它生物。

### BC.ragdoll-lifetime-and-distance-are-kinetic-config

- Claim: 玩家布娃娃的绘制距离与存活时间由 KINETIC 的 `PlayerRagdoll` 客户端配置决定；提供方的取值不影响玩家布娃娃。

### BC.player-ragdoll-multiplayer-budget-is-local

- Claim: 多人连续死亡时，自研玩家布娃娃的客户端成本必须有界：近景与本地玩家尸体优先，远处和超额尸体可以降低更新频率，但不得停止已经开始的物理时间（绘制距离只影响绘制，不能冻结未倒下的尸体）；超出保留上限时先移除最远尸体；集中创建必须分摊到多个客户端 tick。该预算不增加服务端物理或网络同步，不改变伤害、死亡与掉落，也不降低近景关节限制或求解精度。

### BC.ragdoll-keeps-the-death-wound-appearance

- Claim: 尸体必须保留死亡时的受伤外观。玩家实体在死亡后会被移除，因此该外观所依赖的模型身份与血量状态必须在死亡瞬间随姿态一并保存，不能在实体消失后回退成"无伤"。

### BC.player-ragdoll-receives-later-explosions

- Claim: 死亡后收到的方块爆炸必须作用到仍存在的玩家布娃娃：按原版爆炸范围（`power × 2`）线性衰减的径向速度推动其刚体，并可将其重新唤醒；生成后 2 tick 内收到的爆炸包视为同一次致死爆炸、不重复施加。因多人预算排队、尚未创建的尸体在创建时补放其排队期间收到的爆炸。该行为只改 KINETIC 自己的布娃娃速度，不改变伤害、方块破坏、掉落或其它实体。

### BC.ragdoll-substitution-degrades-locally

- Claim: Zarith 缺席、配置关闭或自研路径某一步失败（无 KINETIC 模型、骨架无法映射、姿态提取失败）时，玩家布娃娃退回提供方的原版路径或 KINETIC 的死亡动画；不得出现同一具尸体的两份身体，也不得阻断启动或影响其它实体。

### BC.ragdoll-remains-bindable-for-camera-mods

- Claim: 尸体由 KINETIC 绘制期间，相机类联动（真实相机）必须能继续绑定到这具尸体，而不是已被提供方从渲染中摘除的玩家模型；提供方自带的死亡相机仍然优先，KINETIC 不得与之争夺同一帧的最终相机位姿。相机正处在尸体头部内时，头骨内壁不得遮挡视线。

## 侵入例外记录

按 [BC.intrusion-exception-is-specific](integration-risk.md#bcintrusion-exception-is-specific) 记录本次取代外部模组绘制内容的依据。

- 触发条件：布娃娃提供方存在、玩家死亡生成布娃娃、该玩家有可映射的 KINETIC 模型，且本帧 KINETIC 已准备好替代绘制。
- 侵入点：仅取消提供方玩家身体路径中绘制原版人形基础部件的私有渲染方法；不修改其物理、网络、生命周期或其它渲染路径。
- 受影响对象：该玩家布娃娃的原版人形身体与其第二层皮肤；护甲、饰品、血迹、怪物布娃娃、断肢不受影响。
- 风险传播：提供方版本变化导致注入点失配时，KINETIC 侧拿不到接管状态，因此不会绘制自己的模型，也不会跳过提供方身体；最坏结果是本功能静默失效，而不会出现双份身体或崩溃。
- 既有防护：注入点全部声明为可缺失；接管状态逐帧建立；单个布娃娃绘制异常被隔离并回退。
- 降级可行性：具备真实可用的降级路径（回退提供方原版人形），因此不属于无法降级的侵入。
- 真实需求与理由：玩家模型被替换后，提供方的人形尸体不再代表玩家外观；作品模型的关节也无法由有限刚体表达，需要 KINETIC 侧骨架承接。
- 证据：`KineticRagdollMathTest` 覆盖初始姿态的零跳变与关节范围语义；其余为设计推导，实机视觉验收见[状态](../../status/known-issues/rendering.md#布娃娃身体)。
- 人工接受范围：仅限上述玩家布娃娃可见身体的原版人形部件绘制，不扩展到提供方其它行为。

### 玩家自研玩家物理接管时 Ragdollified 玩家布娃娃让位（实验分支）

- 触发条件：Zarith 在位、`PlayerRagdoll.Enabled` 为真，KINETIC 自己的玩家布娃娃物理接管玩家死亡。
- 侵入点：让 `RagdollifiedConfig.isRagdollEnabledFor` 对玩家返回 `false`；丢弃服务端发来的玩家 `RagdollSpawnPacket`。两个注入点都 `require = 0`，只作用于玩家。
- 受影响对象：只影响 Ragdollified 的玩家布娃娃生成；怪物布娃娃、其它事件与网络包不受影响。
- 风险传播：注入点失配时自研物理照常运行，同时 Ragdollified 也生成玩家布娃娃（可能出现两具）；最坏是外观重复，不会崩溃。
- 既有防护：自研布娃娃不依赖 Ragdollified 的运行时类；其无法加载时整条自研路径不注册，完全回到旧提供方路径。
- 降级可行性：可随时用 `PlayerRagdoll.Enabled=false` 回到旧的提供方六刚体路径；缺失 Zarith 时自动如此。
- 真实需求与理由：玩家模型的多数关节必须由 15 段刚体承载，提供方的六刚体玩家骨架做不到；让位避免同一具尸体两份布娃娃。
- 证据：`PlayerRagdollPhysicsTest` / `PlayerRagdollOfflineVisualTest`（Jolt 真运行）；其余为设计推导，实机未验收。
- 人工接受范围：仅限玩家布娃娃的生成开关与生成包，不修改 Ragdollified 的物理、网络或其它生物。

### 客户端爆炸包给玩家布娃娃施加冲量（实验分支）

- 触发条件：客户端收到原版 `ClientboundExplodePacket`，且至少存在一具 KINETIC 玩家布娃娃（或同一 tick 刚生成的布娃娃）。
- 侵入点：在 `ClientPacketListener.handleExplosion` 的 RETURN 处读取包的爆心与 `power`，调用 KINETIC 自己的布娃娃模拟增加速度；`require = 0`。
- 受影响对象：只变 KINETIC 自研玩家布娃娃的刚体速度与唤醒状态；不改玩家实体、世界、方块、伤害或其它实体。
- 风险传播：注入点失配时只是尸体不再响应后续爆炸，物理与渲染仍正常；不会崩溃或出现第二具尸体。
- 既有防护：没有玩家布娃娃、Zarith 缺席、配置关闭时直接返回；单具布娃娃异常被 try/catch 隔离。
- 降级可行性：可随时用 `PlayerRagdoll.Enabled=false` 关闭自研物理；该注入本身只影响表现，不影响原版爆炸。
- 真实需求与理由：死亡瞬间的爆炸已有致死 `DamageSource` 的初速度，但尸体存活期间的新爆炸需要从客户端爆炸包获得爆心与威力，否则布娃娃对后续爆炸无反应。
- 证据：`PlayerRagdollPhysicsTest.explosionAfterDeathWakesAndThrowsTheCorpse`（范围外不生效、范围内唤醒并抬升、再次入睡）与 `PlayerRagdollOfflineVisualTest.explosionThrowsTheSettledCorpse`（离线 CPU 深度渲染）；实机未验收。
- 人工接受范围：仅读取原版爆炸包并对 KINETIC 自己的玩家布娃娃施加冲量，不改变爆炸本身。
