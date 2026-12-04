# visual-gameplay-boundary

- Requirement: [REQ.render-model-consistently](../requirements/req-render-model-consistently.md#reqrender-model-consistently)
- Select: 模型体型、碰撞与非视觉玩法边界
- Needs:
  - 涉及外部模组状态与呈现: [BC.integration-does-not-redefine-gameplay](mod-integration.md#bcintegration-does-not-redefine-gameplay)
  - 高风险侵入与例外: [BC.intrusion-exception-is-specific](integration-risk.md#bcintrusion-exception-is-specific)
  - 确定授权范围: [CON.visual-only-scope](../shared.md#convisual-only-scope)
- Landing:
  - [concept](../../concepts/rendering.md#设计目标)
  - [architecture](../../architecture/integration/projectile-hit-detection.md)
  - [architecture](../../architecture/integration/tacz-hit-detection.md)
  - [architecture](../../architecture/integration/lr-throwable-hit-detection.md)
  - [future](../../future/hit-shape.md)
  - [status](../../status/support-and-verification.md)
  - [status](../../status/known-issues/animation.md#tacz-player-projectile-hit-detection)

## DD.rendering-only-replacement

- Constraints: [CON.visual-only-scope](../shared.md#convisual-only-scope)
- Claim: 默认情况下，模型与动画系统的替换以视觉表现为目标，不以外观输入重新定义玩法规则。仅允许本包明确记录的玩家投射物直接命中形状例外、TaCZ 专项契约和 LR 投掷物专项契约；这些例外不得推导为通用模型物理、近战、范围攻击或其他玩法规则。
- Rationale: 系统替换以更丰富的模型效果为价值，并已接受依赖旧系统的相关内容会被破坏；这种兼容代价不能进一步成为按模型体型、动作或外观改变任意碰撞与战斗规则的理由。玩家直接投射物命中是有限的窄相例外，使投射物命中位置与玩家可见模型轮廓相符；它可能取消模型缝隙内原 AABB 的玩家命中，也可能接受实体箱外但模型轮廓内的命中，因此仅限玩家实体命中窄相，保留物理碰撞箱、候选过滤、非玩家目标和其他攻击路径。服务端只使用其可验证的模型几何和可信游戏状态重建姿态，并在任何输入、几何、姿态或运算不完整时保留对应投射物路径的原命中逻辑。该例外不把客户端绘制结果或不完整区域提升为战斗事实。

### BC.visual-size-does-not-change-physics

- Claim: 除 [BC.projectile-player-model-hitbox](#bcprojectile-player-model-hitbox)、独立的 [TaCZ 专项契约](#bctacz-player-bullet-model-hitbox) 和 [LR 投掷物专项契约](#bclr-throwable-player-model-hitbox) 明确限定的玩家投射物直接命中窄相外，模型即使视觉上大于或小于实体，碰撞箱仍遵循原版逻辑，攻击距离、跳跃高度、武器伤害等非视觉玩法参数不因模型或动画改变。

### BC.projectile-player-model-hitbox

- Claim: 使用 Minecraft `ProjectileUtil.getEntityHitResult` 实体命中路径的原版与模组投射物，在直接查询玩家目标时对支持的模型几何和服务端姿态执行窄相求交，适用范围不按投射物种类区分。候选收集与过滤、投射物物理、方块命中、非玩家目标以及伤害和范围效果继续遵循各自原路径，此例外限于玩家直接命中窄相。姿态不受支持或形状查询异常时，该玩家候选使用原版 inflated AABB clip，其他候选继续参与宿主最近目标比较。调用其他命中 API 的模组投射物须有明确的专项适配契约。

### BC.lr-throwable-player-model-hitbox

- Claim: LesRaisins Tactical `0.4.4`（Minecraft `1.20.1` Forge）的 `ThrowableItemEntity` 及其子类，对玩家的直接实体命中使用逐立方体模型形状窄相。LR 原有候选收集、谓词、方块优先、非玩家 AABB、每盒 `0.3` 格膨胀、弹道与爆炸/范围效果保持原职责。姿态不受支持或形状查询失败时，整次 LR 查询沿用其原命中逻辑；本契约不改变爆炸范围伤害、近战、其他版本或其他命中 API。

### BC.tacz-player-bullet-model-hitbox

- Claim: TaCZ 子弹对玩家的命中使用独立于 `ProjectileUtil` 的 TaCZ 专项适配，并受 TaCZ 候选收集、历史样本、伤害与分区契约限制。原版玩家物理 bounding box、移动与阻挡逻辑保持不变；姿态或模型选择不得依赖客户端上传的骨骼矩阵或 hitbox。模型/姿态不受支持、缺少必要区域、数据或变换缺失/越界/非有限、计算失败或历史样本不可用时，整组 OBB 不可用并沿用 TaCZ 原 AABB 命中路径。此例外不适用于 TaCZ 非玩家目标、近战或爆炸范围处理、其他实体或通用物理；headshot 只由同一历史时刻实际命中的头部 OBB 区域决定。玩家保留整体血量，头部与身体分区沿用 TaCZ 既有伤害流程与倍率；手臂按受支持模型的实际粗细计入身体分区，手持物品不计入受击形状，侧面按身体轮廓判定且不追加额外的轮廓补偿几何。
