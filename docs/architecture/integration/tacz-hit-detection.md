# TaCZ 玩家弹道命中链

> 本页记录当前依赖版本中 TaCZ 的服务器命中链。它与通用 [ProjectileUtil 玩家命中形状](projectile-hit-detection.md)是不同入口。`TaczEntityUtilMixin` 已在 TaCZ `1.2.0-hotfix` 测试运行中应用，窄相自检通过；真实开枪、历史延迟补偿和端到端伤害仍未验收。后续边界见[玩家受击箱实验计划](../../future/hit-shape.md)。

## 当前 TaCZ 调用链

构建固定使用官方发行 **1.2.0-hotfix**（Modrinth 版本 ID `4yAbMXbz`，Minecraft 1.20.1 Forge；对应 CurseForge 文件 `9623132`）。构建坐标为 `maven.modrinth:timeless-and-classics-zero:1.2.0-hotfix`（SHA-1 `32af2ec6ca6d30678e29fa8e632c35123a2971ac`）。本页的调用链已按该发行构件的字节码和 Minecraft 1.20.1 的映射核验。

`EntityKineticBullet.onBulletTick()` 先用方块检测裁剪本 tick 的子弹线段，再根据穿透和爆炸标记选择单目标或多目标查询。两条查询均以子弹当前 AABB `expandTowards(deltaMovement).inflate(1.0)` 收集候选。此处的速度对应未裁剪的扫掠区域，候选仍按目标当前的物理 AABB 收集。两条路径各自完成射手、载具关系和存活判定，通过 `EntityUtil.getHitResult()` 得到交点。单目标路径保留最近者，多目标路径交由子弹按命中距离处理穿透。`TacHitResult` 将实体、交点和 headshot 布尔值交给伤害流程。爆炸弹的直击使用同一单目标查询，爆炸范围伤害另走爆炸流程。

`EntityUtil.getHitResult()` 先执行忽略名单和队伍友伤过滤，再与 `HitboxHelper.getFixedBoundingBox()` 所给的 AABB 求交。命中后优先使用按实体类型配置的头部 AABB。缺少该配置时，以**当前**实体位置相对高度与**当前**眼高比较，范围为眼高上下各 `0.25` 格。静止、非蹲伏的爬行姿态在向上扩张后箱高为 `0.6625` 格，眼高约 `0.4` 格。此时爆头带占箱高约 `75.5%`。这一比例描述未配置头部 AABB 时的静止几何示例，实战命中分布还取决于射线、移动及历史样本。

候选表里每个实体只出现一次（来自 `level.getEntities`），并先排除射手本人与同载具成员。伤害阶段对表内每个元素各调一次伤害并递减 `pierce`；非爆炸弹命中后 `pierce` 归零即销毁，因此同一发子弹对同一目标只扣一次血。这个"一次"依赖两点：候选表不含同一实体的重复条目，以及子弹不会在后续 tick 再命中同一目标。后一条来自 `AABB.clip` 只接受开区间入射点——射线起点位于盒内时它返回空，不会在目标体内连续命中。排序只处理前 `len−1` 项，末位在多目标且高穿透时可能乱序，命中顺序不能假设严格按距离。

### 历史箱和位置补偿

开启延迟补偿时，TaCZ 在服务端玩家 tick `END` 记录历史 AABB 与位移。它先把当前位置放入队列，再计算队首到队尾的差，最后裁剪位置队列到两个元素。连续采样的稳态差值跨两个采样间隔。射手和目标均为 `ServerPlayer` 时，TaCZ 按 `floor(latencyMs × 20 / 1000 + 0.5)` 请求历史索引，并把索引夹到现存范围。历史容量在类初始化时按配置计算，默认一秒。未取得历史箱时可使用当前箱，历史分支的位移另有取值与回退逻辑。

徒步服务器玩家的 AABB 在当前非蹲伏条件下向上扩 `1/16` 格，再沿所选位移逐轴单侧扩张，最后整体平移 `(ServerHitboxOffset − 5) × displacement`，系数默认 `−2`。骑乘及其他目标有额外分支。历史箱与当前候选收集是独立条件。历史数据不包含 KINETIC 的骨骼姿态或身体区域。

## KINETIC 接入与当前限制

`kinetic.mixins.json` 注册带 `@Pseudo` 的 `TaczEntityUtilMixin`，注入点是**公开**的
`EntityUtil.findEntityOnPath(Projectile, Vec3, Vec3)`（`@At("TAIL")`、`cancellable = true`、`remap = false`）。
同类的 `getHitResult`（protected static）虽然签名逐字匹配却不被应用（注入计数恒 0），**不要再去试**。

接管语义（仅玩家目标，且姿态可映射到内置形状）：

- **否决**：TaCZ 已返回玩家、且该玩家水平速度 < `1.0E-4` 时，用当前姿态的形状重算这条射线；
  形状落空则把结果置空。静止守卫的理由是 TaCZ 窄相用的是 `HitboxHelper` 的历史 AABB，
  玩家移动时历史盒与当前姿态形状必然错位，此时否决等于删掉合法命中。
- **补命中**：TaCZ 返回 `null` 时，在**与 TaCZ 相同的候选集合**
  （`bullet.getBoundingBox().expandTowards(delta).inflate(1.0)`）里逐个玩家试形状，
  取最近者构造 `EntityHitResult`。候选集合刻意与 TaCZ 一致——本层只在 TaCZ 已收集到的候选里
  重新做窄相，不新增候选，符合 `BC.tacz-player-bullet-model-hitbox`。
- **多目标**：同一条 `findEntitiesOnPath` 也注入（TAIL）。表里已有的玩家按上面的规则否决（删项），
  再从**同一个候选盒**里补命中；改的是**副本**，最后 `setReturnValue`
  （原表可能是不可变列表，原地改会留下半改状态）。两条路径共用 `kinetic$candidateBox`。
- 补命中遵守原版目标过滤：`canBeHitByProjectile()`、排除射手本人、`canHarmPlayer` 队伍友伤。
- 候选盒用 `getDeltaMovement()`（与 TaCZ 字节码一致），**不是** `end - start`：
  子弹被方块裁剪时两者不同，用后者会缩小候选集。夹具必须显式给弹体设 delta，
  否则 `getDeltaMovement()` 为 0、候选盒只有 0.5 格，目标根本进不来（踩过）。
- 诊断字符串全部由 `HitShapeProbe.enabled` 门控，生产路径不分配。

已知限制（未处理，勿当成已修）：

- **多目标路径**（`findEntitiesOnPath`）补命中后会按命中点距离稳定排序（顺序与 TaCZ 伤害循环的
  最近优先口径一致），否则保留 TaCZ 原表顺序；同距离项保持原有相对次序。排序只发生在确有补命中
  且结果多于一项时，单条结果不排序。
- **反射/访问失败**：`EntityResult` 构造器、`getEntity`、`getHitPos` 任一失败或类型不匹配时，
  整条多目标相位放弃并保留 TaCZ 原表；单目标相位保留 TaCZ 原结果。绝不提交半改的表，
  也不把失败命中点当作最近目标。辅助读取缓存按运行时类型校验，避免跨类复用错误 `Method`。
- **补命中的目标过滤**沿用 `canBeHitByProjectile()`、排除射手/同载具、`canHarmPlayer`；
  没有复刻 TaCZ 的 `AmmoConfig.isBulletDamageIgnored` 与 `IGNORE_TEAM_FRIENDLY_FIRE=false`
  配置（既有行为）。在默认配置外，补命中的候选可能比 TaCZ 原过滤更宽或更窄。
- **单目标路径否决返回 `null` 而不是"下一个候选"**：若被否决的玩家身后还有别的目标，
  那一发不会转打后面（多目标路径没有这个问题，它只是删表项）。
- **历史姿态不参与**：形状只用当前 `yBodyRot`/姿态，不重建 TaCZ 的历史骨骼；
  所以静止守卫之外的情况仍可能错位。
- 形状层只覆盖内置 `2_steve` 形状可映射的站姿/卧姿。

自检判据（`KINETIC_SELFTEST=1`，带 TaCZ）：枪口放在目标 1 格内，保证目标真的进了 TaCZ 候选集；
断言成对——先证明"未接管窄相打不到"，再证明"接管后命中"；否决分支另有
`orig-hit/.../veto` 分支断言。`EntityUtil.getHitResult` 被直接调用时永远走 AABB，
它的结果只能当"未接管"的对照，不能当接管后的判据。

## 版本与验证边界

`EntityKineticBullet`、`EntityUtil`、`HitboxHelper` 与 `TacHitResult` 是 TaCZ 内部实现，不是稳定 API。后续若扩大适配范围，必须针对构建实际固定的 1.2.0-hotfix 构件核对候选收集、回溯样本、命中点和 headshot 全链路，并在可选依赖隔离下验证缺失/不匹配回退；只通过另一个 TaCZ 版本的编译或离线检查不能证明兼容。
