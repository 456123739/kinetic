# 普适命中层设计

> 本文保留逐轮调查记录，其中“当前”状态只对各节记录的历史轮次有效。现行命中入口和支持边界以[投射物玩家命中形状](../architecture/integration/projectile-hit-detection.md)、[TaCZ 命中架构](../architecture/integration/tacz-hit-detection.md)及[交接文档](HANDOVER.md)为准。

目标：让玩家受击形状覆盖经过 Minecraft `ProjectileUtil` 共用实体命中入口的原版与模组投射物，并为确认使用独立实体查询的模组添加专项适配。当前专项入口包括 TaCZ `1.2.0-hotfix` 与 LR `0.4.4`，版本、验证及失败回退以对应架构页和[交接文档](HANDOVER.md)为准。其他自有命中 API 仍须逐项核实。近战继续保留原版逻辑。

## 一、命中的三条路径

Minecraft 里"打没打中"分三条完全不同的路径，不能指望一个钩子全覆盖：

| 路径 | 谁在用 | 判定位置 | 可否统一 |
|---|---|---|---|
| **投射物射线** | 箭、三叉戟、雪球、鸡蛋、药水、火球、末影珍珠；多数模组的枪弹 | `ProjectileUtil.getEntityHitResult` | ✅ 一个漏斗 |
| **近战** | 玩家/生物挥击 | 客户端 `Entity#pick` 选目标 → 服务端只校验距离与 `canAttack` | ⚠️ 客户端选目标，服务端不改 |
| **爆炸/范围** | TNT、苦力怕、药水云 | `Entity#getBoundingBox` 做距离/相交 | ❌ 属"体积"语义，不该换成骨骼形状 |

**结论**：投射物能做成真正普适的一层；近战要另想办法；爆炸不该动。

## 二、投射物：唯一漏斗

`ProjectileUtil.getEntityHitResult(Level, Entity shooter, Vec3 start, Vec3 end, AABB box,
Predicate<Entity> filter, float inflate)`（SRG `m_150175_`）是 Minecraft 1.20.1 常见实体投射物的共用窄相入口。箭/三叉戟、`ThrowableProjectile`、火球类、烟花、钓鱼钩、羊驼唾液和潜影贝子弹经 `getHitResultOnMoveVector` 或委托重载进入它。复用这个入口的模组投射物也会进入同一适配；使用自有命中 API 的模组需要单独核实与适配。

它内部做的是：

```java
for (Entity e : level.getEntities(shooter, box, filter)) {
    AABB aabb = e.getBoundingBox().inflate(inflate);
    Optional<Vec3> hit = aabb.clip(start, end);
    if (hit.isPresent() && ...) { 取最近的 → new EntityHitResult(e, hit.get()) }
}
```

**当前接入方式**：`ProjectileUtilMixin` 包装原方法逐候选调用的 `AABB.clip`，只替换受支持玩家的形状窄相。宿主继续执行候选收集、谓词过滤、非玩家求交和最近目标比较；形状交点沿原始线段映射回世界坐标。`ProjectilePlayerHitQuery` 供这些入口共享姿态判定、缓存 Rig 和窄相计算。TaCZ 与 LR 通过各自的自有入口适配，不被 `ProjectileUtil` 接管。

**必须保留原语义**：
- `filter` 谓词（队友、无敌、`canHitEntity`）；
- `inflate` 参数（原版用它做"拾取半径"，玩家是 0.3）；
- 起点在形状内时的处理（原版 `AABB.clip` 不返回贴脸交点；形状窄相也不得虚造 `t=0` 命中）；
- 只对**玩家**替换；其他实体继续走原版 AABB（否则生物、船、盔甲架全要形状，超出范围）。

## 三、近战：为什么不能只靠形状

原版近战的目标选择在**客户端**：`GameRenderer.pick` → `Entity#pick` → `getBoundingBox().inflate(getPickRadius())`。
服务端收到 `ServerboundInteractPacket` 后只校验 `canAttack`、距离与视线，**不重算射线**。

所以在服务端"用骨骼形状重算近战"会与客户端选中的目标冲突——客户端说打中了 A，服务端用形状算出 B，
两者不一致时玩家会看到"我打的是 A，伤害落在 B"。

可行方向（按侵入性排序）：
1. **只做校验不做选择**：服务端用形状验证"客户端声称的目标是否真的被形状覆盖"，覆盖不了就拒绝。
   保守、不会打错人，但会把"客户端看起来打到、形状没覆盖"的攻击判为落空——需要形状足够准。
2. **客户端同步改**：同时 mixin `Entity#pick`，让客户端选目标也用形状。两端一致，但客户端改动
   会与其它改 `pick` 的模组冲突，且本机无法验证客户端。
3. **不改近战**：把近战留给原版 AABB，只做投射物。

本轮先做 1（服务端校验），2 需要客户端环境才能验证，暂不做。

## 四、性能

`getEntityHitResult` 在服务端每次投射物 tick 调用一次，候选通常 0–3 个实体。
只对 `Player` 使用模型形状。当前实现先把线段逆变换到实体局部空间，再由 `HitRig` 内部的整组形状 bounds 做保守早退；不得用玩家物理 AABB 拒绝伸出箱外的站姿头顶或卧姿端点。历史性能记录不代表当前实现的性能结论，现行测试口径见[交接文档](HANDOVER.md)。

## 五、验证

本机客户端起不来，所以：

1. **GameTest**（服务端内）：生成玩家 → 在其身旁生成箭 → tick 到命中 → 断言 `Arrow#getOwner`、
   命中点、是否插入；对照：把形状换成空，验证"打到空气"与"打到模型"的差异。
2. **单元测试**：形状层已有 116 项，保持。
3. **审查子 agent**：独立复算 + 变异验证。

## 五点五、实证：TaCZ 不走原版漏斗（本轮检查）

直接从 TaCZ 1.2.0-hotfix 的 jar 反编译 `com.tacz.guns.util.EntityUtil`，`findEntityOnPath` 的字节码是：

```
Projectile.m_20191_()        // projectile.getBoundingBox()
AABB.m_82369_(Vec3)          // expandTowards(deltaMovement)
AABB.m_82400_(double)        // inflate(1.0)
Level.m_6249_(...)           // getEntities(shooter, box, predicate)
EntityUtil.getHitResult(...) // TaCZ 自己的窄相位
```

**没有出现 `ProjectileUtil.m_150175_`**。也就是说：

| 目标 | 是否被"原版漏斗 mixin"覆盖 |
|---|---|
| 原版箭、三叉戟、雪球、药水、火球 | ✅ 是 |
| **TaCZ 枪弹** | ❌ **否**，它是自己的 `EntityUtil.findEntityOnPath` |

**因此"普适层"不能只 mixin `ProjectileUtil`。** 要覆盖 TaCZ 必须独立适配
`@Mixin(com.tacz.guns.util.EntityUtil)`。当前分支已注册 `TaczEntityUtilMixin`，但其静止守卫、AABB 回退及运行验证边界见[TaCZ 命中架构](../architecture/integration/tacz-hit-detection.md)。

这也解释了为什么此前调研记的链路 `EntityKineticBullet.onBulletTick → EntityUtil.findEntityOnPath`
是对的：TaCZ 完全绕开原版。

## 六、待确认

- `ProjectileUtil` 的 SRG 名称在不同 Forge 版本是否需要重新映射（本项目 47.4.3 已确认 `m_150175_`）；
- ~~模组自己的射线（TaCZ）是否调用 `ProjectileUtil`~~ **已实证：不调用**，需单独适配 `EntityUtil`；当前分支已有条件 Mixin 源码，实际注入与玩法结果待运行验证；
- LR `0.4.4` 的 `ThrowableItemEntity` 自有入口已确认并适配；范围和验证见[LR 投掷物架构](../architecture/integration/lr-throwable-hit-detection.md)。其他绕过已知入口的模组仍需确认版本与命中函数。

## 七、已知缺口：躺姿在逐立方体模板上无效（已定位根因）

`RigPoses.lying` 依赖 `MAllBody` 做整体放平，但 `PerBoneBoxes.bakePerCube` 只保留**有立方体**的骨骼。
在 `2_steve` 里实测：

| 骨骼 | 立方体数 | 作用 |
|---|---|---|
| `Root` | 0 | 纯变换 |
| `MAllBody` | 0 | 纯变换（趴下整体旋转） |
| `AllBody` | 0 | 纯变换 |

于是 `rotate("MAllBody", …)` 找不到目标，躺姿变换被**静默丢弃**：
mixin 里调 `RigPoses.lying` 不会抛错、不会崩溃，只是产出的骨架和站立几乎一样。

**危害等级：高。** 它属于 fail-open 静默失败——编译通过、自检全绿、游戏里趴着的人打不中。

**已做处理**：撤掉 mixin 里的躺姿分支，姿态不认识时整体退回原版（`3b9969f`）。
撤回前的自检证据：4 个偏移 × 5 个高度共 20 个采样点，"形状独有命中=0"。

**修复方向**（下一步）：
1. `bakePerCube` 保留无立方体的变换骨骼，并把父链变换乘进子骨骼的盒子；或
2. 在烘焙**之前**把姿态应用到骨骼树上（`RigPoses` 改造成作用于 `List<Bone>` 而不是 `HitRig`）。

方案 2 更小、更贴近现有烘焙流程；方案 1 更通用但需要重做盒子坐标系。
无论哪种，都必须先有一条"躺姿下形状高度 < 1.0"的断言，且用变异验证确认它会红。

## 八、第 17 轮历史验证记录

### 已验证（真实专用服务器内，24 条断言 + 116 项单元测试）

| 项 | 证据 |
|---|---|
| 形状烘焙与查询 | 46 个逐立方体盒，躯干命中 BODY、头部命中 HEAD、偏移落空 |
| 原版投射物接管 | 同一射线：原版 AABB 命中 → 接形状后落空 → 正中仍命中 |
| inflate 语义 | `inflate=0.3` 时同一条射线命中（与 `AABB.inflate` 等价） |
| 朝向 | 转 90° 后同一缝隙射线改判命中 |
| 姿态守卫 | 蹲下（高 1.5）整体退回原版；变异验证确认断言会红 |
| 非玩家不被吞 | 端到端：箭命中猪并造成伤害（10.0→0.0） |
| 端到端伤害管线 | 箭自飞、自 tick、命中回调、伤害结算全通 |
| 性能 | 单发 7.29 µs，8 发占 tick **0.1167%**（预算 0.2%） |

### 未完成

| 项 | 阻塞原因 |
|---|---|
| 玩家受击伤害结算 | 无头服务器无法构造可受伤的玩家：`ServerPlayer` 无 connection 会 NPE，`FakePlayer.hurt()` 不接受伤害 |
| 躺姿（趴下/游泳） | `bakePerCube` 把盒子烘进**静止世界空间**，纯变换骨骼（`Root`/`MAllBody`/`AllBody`，0 立方体）被丢弃；`RigPoses.lying` 调 `rotate("MAllBody")` 因此是空操作。姿态必须在**烘焙之前**应用到骨骼树 |
| TaCZ | **mixin 已停用**（未注册进 `kinetic.mixins.json`）。P1-1 未修："只删不减"实为 `形状 ∩ TaCZ AABB`，而 TaCZ 的玩家箱会按速度回退（`move(velocity.scale(-5.0))`）、移动时有历史 AABB 与向上偏移，用静止形状去判会**大量误删**移动目标的命中——比不启用更糟。且第三方附属（slashblade/superbwarfare）各自 mixin 崩溃，搭不出可加载 TaCZ 的最小运行时 |
| 近战 | 主动放弃：客户端 `Entity#pick` 选目标、服务端只校验距离；服务端改用形状会制造"打到模型却没伤害" |

### 躺姿的正确修复路径

`bakePerCube` 的盒子是**静止姿态下的世界空间盒**，事后旋转骨骼不会移动盒子。因此：

1. 取模型骨骼表 → 2. 在烘焙**前**给 `MAllBody` 施加趴下旋转与位移 → 3. 用改过的骨骼表 `bakePerCube`
→ 得到一副"趴下模板"，按 Pose 选用。

注意：趴下模板的局部原点与站立不同（身体居中），`toLocal`/`toWorld` 需要随之调整，
否则会出现"箱子在但位置偏"。验收断言必须是"趴下形状高度 < 1.0"并做变异验证。

**更新（第 18 轮实测）**：上面的路径 1 不成立——`bakePerCube` **只读立方体自身的
rotation/pivot，不读骨骼级 rotation**。给 `Root` 加 90° 后再烘焙，得到的模板高度仍是
2.0419 格（与站立一致），姿态完全没生效。

因此必须作用于**立方体**：
- 把骨骼链的旋转乘进每个立方体的 pivot/rotation 再烘焙；或
- 烘焙后对盒子做全局旋转合成（中心绕枢轴旋转 + 每盒 3×3 旋转左乘）。

这条由 `ProneBakeTest`（当前 `@Disabled`）作为规格守着：实现正确后它会自动变绿。

## 九、卧姿实现（第 19 轮，已验证）

不走"重新烘焙一副趴下骨架"的路——第 18 轮已证明 `bakePerCube` 只读立方体自身的
rotation/pivot，改骨骼表无效。

改为**变换射线**：卧姿等价于站立几何绕 X 轴转 90°，因此在 `toLocal` 里追加
`Rx(-90)` 逆变换、`toWorld` 里追加 `Rx(+90)` 正变换即可，几何与烘焙完全不动。

判据（自检通过）：
```
卧姿 y=1.5 射线：站立=true 卧姿=false
```
必须有"站立命中"那一半作对照——单看"卧姿落空"会与"玩家根本不在射线上"混淆。

已知近似：未做 `RigPoses.lying` 的身体居中，游泳时身体从脚底往前伸而非绕实体中心展开。
`ProneBakeTest` 仍 `@Disabled` 作为精确版的规格。

## 十、TaCZ 运行时验证的环境死结（第 21 轮，四次尝试后停止）

目标里 TaCZ 适配是硬要求，但**在本机开发环境里搭不出能加载 TaCZ 的运行**。
四次尝试，每次都是不同第三方模组在**它们自己**的 mixin 上崩：

| 次 | 崩溃点 | 处理 |
|---|---|---|
| 1 | `slashblade` @Shadow `m_7160_` 在 `BlockBehaviour$BlockStateBase` 找不到 | 排除 |
| 2 | TaCZ 缺强制依赖 `curios` | 放回 curios |
| 3 | `superbwarfare` `EntityMixin` 应用失败 | 按 module 排除 |
| 4 | `carryon` `EntityMixin` 应用失败 | —— |

根因：这些模组都以 `libs:` 本地 jar 形式进入 `runtimeClasspath`，
`dependencies.removeIf` 在解析时机上不可靠，`exclude group: 'libs'` 又会连带剔除 KINETIC
自己的依赖。而每排除一个，就冒出下一个——这不是配置问题，是这些 jar 本身与
Forge 47.4.3 / 1.20.1 的 mixin 不兼容。

**第五次尝试（决定性）**：绕开 Gradle，直接把 TaCZ 与 curios 的 jar 放进 `run/server/mods/`。
结果 TaCZ **自己**就崩了：

```
InvalidMixinException: @Shadow field f_9743_ was not located in the target class
net.minecraft.server.network.ServerGamePacketListenerImpl. Using refmap tacz.refmap.json
Mixin [tacz.mixins.json:common.ServerPlayNetHandlerMixin] FAILED during APPLY
```

这跟其它附属无关，是 **TaCZ 1.2.0-hotfix 自身的 mixin 与本环境（Forge 1.20.1-47.4.3、
SRG 映射）不兼容**。也就是说：即便清空所有其它模组，TaCZ 在这里也跑不起来。

**结论**：在这台机器上，TaCZ 的端到端验证不可达。不是"还没做"，也不是"别的模组挡路"，
而是 **TaCZ 本身在此环境无法加载**。
要继续只有两条路，都需要环境变化：
1. 独立的最小实例（只放 TaCZ + curios + KINETIC，不含其它附属），在工程外搭建；
2. 在能起客户端的机器上实测。

当前分支已把 `TaczEntityUtilMixin` 注册进 Mixin 配置，但没有在 TaCZ 运行时验证注入和完整结果。
P1-1 的历史讨论仍说明移动目标与 TaCZ 回溯参考系不一致，未取得对应样本的组合必须让位给 TaCZ 原路径。

## 十一、已知的验证体系弱点（两轮独立审查后整理）

本项目反复出现"测试全绿但功能不存在"。两轮独立审查共找出 3 个 P0 假通过，
每个都不是实现 bug，而是**测试没能区分真假**：

| 编号 | 假通过的表现 | 为什么骗过了我 |
|---|---|---|
| 3.1 | `arrowEndToEndChecks` 零个 `check()`，永远返回 0 | 我把"写了代码"当成"断言存在"；后续编辑覆盖后没复查 |
| 3.6 | 测试用未 `reset()` 的 builder，测的几何与产线不同 | 测试与产线两套构造，看着都"能跑" |
| 3.2 | 卧姿断言只验证 `y=1.5` 落空 | 任何高度 <1.5 的姿态都满足，包括**方向反了**的姿态 |

### 从这些案例抽出的判据规则

1. **断言必须能区分"修复前"与"修复后"**。写不出会红的版本，就不是断言。
2. **测试与产线必须走同一个构造路径**（同参数、同初始化）。两套配置 = 没测。
3. **对照项不能共用同一个盲区**。yaw 断言用 45° 而非 0/90——后两个角度下 `R(2θ)` 与 `R(θ)` 重合。
4. **"两边都为 null 也算相等"是假通过的常见形态**。等值断言必须先独立确认其中一边非空。
5. **变异验证是唯一可靠的验收方式**：把实现改坏，看断言是否变红；不变红就是没测到。

### 尚未处理的弱点（明确记账）

- `perfChecks` 没有命中断言，JIT 可能把整个循环消除；阈值 50 µs/发 比 0.2% 预算（12.5 µs/发）松 4 倍；
- `yaw45` 的距离断言对绕玩家中心的旋转不变，把 yaw 符号改回 `+θ` 仍会通过；
- `inflated` / `centre` / `rotated` 三条只判非 null，不判 `getEntity()` 与位置；
- `TOTAL` 只统计 `check()`，`catch` 里的 `failed++` 不增加总数，可能出现 `FAIL > TOTAL`；
- ~~自检失败不会让 Gradle 构建失败（没有 CI 门禁）~~ → 已修并**变异验证**：
  把 `check("overworld 存在", level != null)` 改成 `false` 后重跑，
  得到 `SELFTEST FAILED: 1 项失败` + `BUILD FAILED in 53s` + 退出码 1；恢复后复绿；
- `ProneBakeTest` 是 `@Disabled` 的规格，卧姿实现目前**停用**，不是可用状态。

## 十二、第 38 轮历史交付状态

### 目标四项硬指标

| 指标 | 状态 | 证据 |
|---|---|---|
| 逐立方体受击形状（随骨骼旋转、头子树分区） | ✅ | 46 盒；单元测试 + 服务器断言 |
| 原版投射物按形状判定 | ✅ | 同一射线三态对照；inflate=0.3 命中；朝向 45°/90°；最近目标；玩家/非玩家混排；非玩家不被吞 |
| 端到端伤害管线 | ✅ | 箭飞出去把目标从 10 血打到 0，带断言 |
| 性能 64 人 8 发 ≤0.2% tick | ✅ | ABAB 4000 组：净增 p50 **0.0685%**、p95 **0.1240%**，形状命中 4000/4000 |

自检 32 条断言全绿；hitbox 单元测试 117 项（1 skipped 规格）；CI 门禁经变异验证。

### 未达成（明确记账，不算完成）

| 项 | 状态与原因 |
|---|---|
| **TaCZ 适配** | `TaczEntityUtilMixin` 已在配置中注册，运行时注入与命中链尚未验收。旧环境记录显示 TaCZ `1.2.0-hotfix` 在当时的 Forge 映射环境无法加载；静止守卫之外的移动/回溯路径仍沿用 TaCZ 逻辑 |
| **LR 适配** | 第 38 轮记录时尚未识别目标模组；后续已确认 LR `0.4.4` 并适配其投掷物入口，当前范围见[LR 架构页](../architecture/integration/lr-throwable-hit-detection.md) |
| **卧姿/游泳** | 已停用。射线变换法实现过，但独立审查指出 X 轴方向反了（得到向后+下沉的体），当前一律退回原版 |
| **近战** | 主动放弃。客户端 `Entity#pick` 选目标、服务端只校验距离；服务端改用形状会制造"打到模型却没伤害"，正是要避免的症状 |

### 性能测量的方法学教训

同一个指标前后报过四个互相矛盾的数：0.1167%（JIT 消除循环）、1.0080%（含原版固有开销的口径）、
0.2363%（8 次采样被噪声主导）、-0.1240%（负净增，物理不可能）。

最终可信的数需要同时满足：ABAB 交替消除漂移、大样本取分位数、以及"净增非负"的 sanity 断言。
**没有 sanity 断言时，噪声会被当成结果写进结论。**
