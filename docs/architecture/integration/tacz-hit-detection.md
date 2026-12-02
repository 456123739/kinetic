# TaCZ 玩家弹道命中链

> 本页记录当前依赖版本中 TaCZ 的服务器命中链。玩家子弹命中继续使用 TaCZ 自己的 AABB 路径。离线几何原型与接入前置条件见[玩家受击箱实验计划](../../future/hit-shape.md)。

## 当前 TaCZ 调用链

构建固定使用官方发行 **1.2.0-hotfix**（Modrinth 版本 ID `4yAbMXbz`，Minecraft 1.20.1 Forge；对应 CurseForge 文件 `9623132`）。构建坐标为 `maven.modrinth:timeless-and-classics-zero:1.2.0-hotfix`（SHA-1 `32af2ec6ca6d30678e29fa8e632c35123a2971ac`）。本页的调用链已按该发行构件的字节码和 Minecraft 1.20.1 的映射核验。

`EntityKineticBullet.onBulletTick()` 先用方块检测裁剪本 tick 的子弹线段，再根据穿透和爆炸标记选择单目标或多目标查询。两条查询均以子弹当前 AABB `expandTowards(deltaMovement).inflate(1.0)` 收集候选。此处的速度对应未裁剪的扫掠区域，候选仍按目标当前的物理 AABB 收集。两条路径各自完成射手、载具关系和存活判定，通过 `EntityUtil.getHitResult()` 得到交点。单目标路径保留最近者，多目标路径交由子弹按命中距离处理穿透。`TacHitResult` 将实体、交点和 headshot 布尔值交给伤害流程。爆炸弹的直击使用同一单目标查询，爆炸范围伤害另走爆炸流程。

`EntityUtil.getHitResult()` 先执行忽略名单和队伍友伤过滤，再与 `HitboxHelper.getFixedBoundingBox()` 所给的 AABB 求交。命中后优先使用按实体类型配置的头部 AABB。缺少该配置时，以**当前**实体位置相对高度与**当前**眼高比较，范围为眼高上下各 `0.25` 格。静止、非蹲伏的爬行姿态在向上扩张后箱高为 `0.6625` 格，眼高约 `0.4` 格。此时爆头带占箱高约 `75.5%`。这一比例描述未配置头部 AABB 时的静止几何示例，实战命中分布还取决于射线、移动及历史样本。

候选表里每个实体只出现一次（来自 `level.getEntities`），并先排除射手本人与同载具成员。伤害阶段对表内每个元素各调一次伤害并递减 `pierce`；非爆炸弹命中后 `pierce` 归零即销毁，因此同一发子弹对同一目标只扣一次血。这个"一次"依赖两点：候选表不含同一实体的重复条目，以及子弹不会在后续 tick 再命中同一目标。后一条来自 `AABB.clip` 只接受开区间入射点——射线起点位于盒内时它返回空，不会在目标体内连续命中。排序只处理前 `len−1` 项，末位在多目标且高穿透时可能乱序，命中顺序不能假设严格按距离。

### 历史箱和位置补偿

开启延迟补偿时，TaCZ 在服务端玩家 tick `END` 记录历史 AABB 与位移。它先把当前位置放入队列，再计算队首到队尾的差，最后裁剪位置队列到两个元素。连续采样的稳态差值跨两个采样间隔。射手和目标均为 `ServerPlayer` 时，TaCZ 按 `floor(latencyMs × 20 / 1000 + 0.5)` 请求历史索引，并把索引夹到现存范围。历史容量在类初始化时按配置计算，默认一秒。未取得历史箱时可使用当前箱，历史分支的位移另有取值与回退逻辑。

徒步服务器玩家的 AABB 在当前非蹲伏条件下向上扩 `1/16` 格，再沿所选位移逐轴单侧扩张，最后整体平移 `(ServerHitboxOffset − 5) × displacement`，系数默认 `−2`。骑乘及其他目标有额外分支。历史箱与当前候选收集是独立条件。历史数据不包含 KINETIC 的骨骼姿态或身体区域。

## KINETIC 边界与当前限制

服务端已有玩家模型选择、catalog 内容身份与受控模型来源。模型几何定义以 render-target 数据块存储；但服务端当前没有将其转换为 hitbox 的运行时 owner，也没有与客户端 `ModelRenderTargetLoader` 对应的玩家骨骼姿态求值 owner，更不求值 KINETIC animation、controller 或 bones。当前动画同步不是逐骨骼、逐时刻的权威姿态快照。客户端绘制矩阵因此不能成为服务端 hitbox 输入。

KINETIC 当前的 Mixin 配置和可选依赖门面没有 TaCZ 服务器命中接入，既不生成 OBB，也不改变 TaCZ 候选收集、历史 AABB、命中点或 headshot。完整实现前，所有玩家子弹命中保持 TaCZ 原有行为；服务端姿态来源与阻塞原因见[支持缺口](../../status/known-issues/animation.md#tacz-player-projectile-hit-detection)。

## 版本与验证边界

`EntityKineticBullet`、`EntityUtil`、`HitboxHelper` 与 `TacHitResult` 是 TaCZ 内部实现，不是稳定 API。任何后续接入必须针对构建实际固定的 1.2.0-hotfix 构件核对候选收集、回溯样本、命中点和 headshot 全链路，并在可选依赖隔离下验证缺失/不匹配回退；只通过另一个 TaCZ 版本的编译或离线检查不能证明兼容。
