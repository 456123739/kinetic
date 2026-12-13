# HANDOVER · KINETIC 逐骨骼受击箱（交给接手的 AI）

> **这是唯一入口文档。** 先按 §2 复现环境与命令，再读 §3 架构，然后直接看 §5 的待办。
> 不要凭猜测改代码；本项目已经因为"看起来对了"吃过 6 次亏（见 §8）。
>
> 分支：`exp/hit-shape`

---

## 0. 速览（30 秒）

| 项 | 状态 |
|---|---|
| Minecraft `ProjectileUtil` 共用入口 | ✅ 逐候选替换受支持玩家的 AABB 窄相；原版与复用此入口的投射物共用处理 |
| LR `ThrowableItemEntity` | ✅ LR `0.4.4` 自有入口已接入；服务器 Mixin apply、缝隙否决、中心命中通过 |
| 卧姿（趴/爬） | ✅ 头端判 HEAD、脚端判 BODY，目标都在物理 AABB 外；背后空气落空 |
| 站姿模型头顶超出物理 AABB | ✅ `inflate=0` 时仍命中模型形状 |
| 性能（64 人 8 发） | ✅ 最终代码 ABAB × 3 组，每组 4000 轮；净增 p50 1.00–1.70 µs（0.0160–0.0272% tick）、p95 3.30–4.80 µs（0.0528–0.0768% tick） |
| 箭端到端伤害 | ⚠️ **未验证**。本次服务器中箭未移动，目标血量保持 10.0；现有代码没有成功伤害断言 |
| TaCZ 专项入口 | ⚠️ `TaczEntityUtilMixin` 已应用；静止中心/缝隙与移动守卫的直接窄相通过，完整候选与伤害链未通过验证 |
| 投射物覆盖边界 | ⚠️ 已覆盖共享 `ProjectileUtil` 入口与 LR `0.4.4` 专项入口；其他绕开这些入口的模组 API 需要逐项适配 |
| 近战 | ❌ 主动放弃（理由见 §7） |

**2026-12-05 Windows 验证：受击箱定向单测共 124 项，123 项通过、1 项跳过、0 失败；带 TaCZ 与 LR `0.4.4` 的服务器自检 49 PASS / 0 FAIL。** 全量单测本轮未运行。

**2026-12-05 Linux 独立复现（另一台机器、另一份 LR 构件）：**
- 全量单测 `1004` 项，`0` 失败；
- 服务器自检：仅原版 `42 PASS / 0 FAIL`；+TaCZ `46 PASS / 0 FAIL`；+TaCZ+LR `0.4.4` `49 PASS / 0 FAIL`；
- 性能（64 人 8 发，ABAB 4000 组）：净增 p50 `0.0304%`、p95 `0.0554%`（预算 0.2%）。

两组数字完全一致，说明 LR 与 TaCZ 的接入不是环境偶然。

---

## 1. 任务定义与验收标准

目标优先级：

1. **Minecraft `ProjectileUtil` 共用入口**——所有通过该入口执行实体窄相的原版投射物与模组投射物共用受击形状。
2. **专属命中入口**——TaCZ 与 LR 已分别接入；按目标模组版本与命中调用链验证。
3. **姿态判定**——卧姿、趴下及游泳姿态依服务端可验证状态选择形状。

验收标准（可判定，不要用"看起来对"代替）：

- 卧姿：**可见头部位置命中且判 HEAD**、**身体背后的空气必须落空**；
  且判据必须**能区分方向翻转**（把映射改反后断言必须变红）。
- TaCZ：**静止玩家**中心射线不被误删、移动玩家不被误删、缝隙射线被形状否决。
- 全局：不破坏既有玩法与网络协议；不改 `tacz-kinetic-addon/`。

---

## 2. 环境与命令

所有命令都从项目根目录运行。以下命令面向 PowerShell。

| 目的 | 命令 |
|---|---|
| 单元测试 | `.\gradlew.bat test --offline -I gradle/dev/local-repo-init.gradle --no-build-cache`；完整音频夹具覆盖还需设置 `KINETIC_AUDIO_FIXTURE_DIR` |
| 服务器自检（约 3 分钟） | 在 PowerShell 设置 `KINETIC_SELFTEST=1`、`KINETIC_SELFTEST_EXIT=1` 后运行 `.\gradlew.bat runServer --offline -I gradle/dev/local-repo-init.gradle -I gradle/dev/no-collab.gradle --no-build-cache` |
| 带 TaCZ 跑自检 | 同上，把 `no-collab.gradle` 换成 `tacz-only.gradle` |

**环境事实**：JDK 17；Gradle 8.12；Forge `1.20.1-47.4.3`；
离线构建必须带 `-I gradle/dev/local-repo-init.gradle`。

**开发期 init 脚本已随仓库提供**（`gradle/dev/`）：

| 仓库内路径 | 作用 |
|---|---|
| `gradle/dev/local-repo-init.gradle` | 注册已有的本地 m2 仓库（离线必需），可用 `KINETIC_LOCAL_MAVEN` 指定其目录 |
| `gradle/dev/no-collab.gradle` | 从 **runtime** 排除 `maven.modrinth`/`curse.maven`/`libs`/`curios`，只留 KINETIC。自检用 |
| `gradle/dev/tacz-only.gradle` | 同上但**保留 TaCZ**，并显式排除 19 个 `maven.modrinth` 模组（它们会崩在自身 mixin） |
| `gradle/dev/lr-test.gradle` | 显式使用本地 LR 测试 Maven，并将 `test.local:lrtactical:0.4.4` 加入 `modRuntimeOnly`；需设置 `KINETIC_LR_TEST_MAVEN` |

> 若本地 Maven 缓存目录未配置或依赖缺失，可通过 `KINETIC_LOCAL_MAVEN` 指定已有的本地 Maven 仓库目录。

**自检门禁**：`KINETIC_SELFTEST_EXIT=1` 时任一断言失败 → `SELFTEST FAILED` + 退出码 1 + `BUILD FAILED`
（已变异验证：故意改坏一条断言 → 构建红）。**红的自检会让构建红，这是预期行为，不要绕过。**

---

## 3. 架构：一次命中是怎么走的

入口：`net.minecraft.world.entity.projectile.ProjectileUtil#getEntityHitResult(Level, Entity, Vec3, Vec3, AABB, Predicate, float)`
—— Minecraft 1.20.1 的箭/三叉戟、`ThrowableProjectile`、火球类、烟花、钓鱼钩、羊驼唾液和潜影贝子弹调用 `getHitResultOnMoveVector` 或委托重载，最终进入这个七参方法。Mixin 按方法入口接管，所以复用该入口的模组投射物也走同一处理；使用自有命中 API 的模组仍须单独适配，TaCZ 见 §5.2。

`ProjectileUtilMixin` 用 `@WrapOperation` 包装原方法中逐候选执行的 `AABB.clip`，只替换受支持玩家的窄相。原版候选循环、过滤谓词、非玩家命中和最近目标比较仍按宿主方法运行：

```
原版候选循环与 filter
    ├─ 非玩家 / 不支持的姿态 → 原版 inflated AABB.clip
    └─ 支持的玩家 → ProjectilePlayerHitQuery
         ├─ 世界线段转局部坐标
         ├─ 整组 bounds 与单盒 bounds 早退
         ├─ HitRig.raycastSegment(localStart, localEnd, inflate)
         └─ 命中 → 按同一线段比例还原世界交点
原版方法继续比较候选距离并创建 EntityHitResult
```

**失败策略（重要，勿改坏）**：姿态不支持时，该玩家候选沿用原版 AABB 并参与最近目标比较。共享形状不可用或当前候选查询异常时，当前玩家候选立即沿用原版 AABB clip。LR 形状不可用或整次专项查询异常时，原 Mixin 不取消结果，LR 原方法继续执行。

**性能关键**：`ProjectilePlayerHitQuery` 共享一次烘焙的 `HitRig` 与局部坐标 scratch 数组；HitRig 先做 bounds 筛选，再进入逐盒求交。Rig 和查询状态可变，必须在游戏主线程顺序复用。

---

## 4. 已完成能力（含验证位置与证据）

| 能力 | 实现位置 | 验证 | 证据 |
|---|---|---|---|
| 逐立方体骨骼空间盒 46 个 | `PerBoneBoxes.bakePerCube` / `BuiltinRig.baked` | 自检 `hitShapeChecks` | 盒数=46；躯干→BODY、头→HEAD；偏移 0.6 格落空 |
| 随骨骼旋转（立方体自身 rotation/pivot） | `PerBoneBoxes` | 单测 `HitboxMatchesRenderMeshTest` | 与渲染顶点一致 |
| 头子树分区（Head + 后代） | `PerBoneBoxes` | 单测 `PerBoneBoxesTest` | `headshotResolvesToHeadNotHat` |
| `ProjectileUtil` 玩家接管 | `ProjectileUtilMixin` | 自检 `edgeGapChecks` | 缝隙落空、中心命中、站姿头顶与卧姿头脚外伸命中 |
| `inflate` 保持宿主范围语义 | `HitRig.rayBox`（盒半尺寸 + inflate） | 自检 + 单测 | `inflate=0.3` 命中；负值能收窄旋转盒且 bounds 粗筛不漏剩余交点 |
| 朝向 `180 - yBodyRot` | `HitFrameTransform` | 自检 + 单测 | 45° 命中点 z≈0.301，距中心 <0.9 |
| 最近目标 / 混排 | 循环内统一比距离 | 自检 `nearestTargetChecks` | 两个目标返回近的；猪在前时命中猪 |
| 端到端伤害 | `arrowEndToEndChecks` | 当前没有成功命中与伤害断言 | 未验证；本次运行箭位置不变，目标血量未变 |
| 性能 | 共享 Rig、整组及单盒 bounds 粗筛 | 自检 `crowdScenarioCheck` | 最终代码 ABAB × 3 组，每组 4000 轮；64 人 8 发净增 p50 0.0160–0.0272%、p95 0.0528–0.0768%（预算 0.2%） |
| 姿态守卫（蹲/游/骑乘） | `kinetic$matchesStanding` | 自检 + 变异验证 | 蹲下（高1.5）整体退回原版 |

---

## 5. 当前红断言 + 精确下一步

### 5.1 卧姿分区探针（已修复）

2026-12-05 服务器自检结果：`PASS=49, FAIL=0`，其中包含头端/脚端分区、物理 AABB 外命中与背后空气落空断言。

**已排除的假设（都实测过，不要重复验证）**：

| 假设 | 结论 |
|---|---|
| 变换数学错 | ❌ 错不了：`ProneTransform` + `HitFrameTransform` 共 5 条单测通过（7 yaw × 2 姿态 × 4 点往返恒等，误差 <1e-9） |
| 卧姿分支没被选中 | ❌ `HitShapeProbe.lastProne == true` |
| 玩家不在 world | ❌ `getEntitiesOfClass(Player.class, box).contains(player) == true` |
| 探针位置算错 | ❌ 按单测公式 `世界 z = pz − (sy − 0.9)` 取点；且 Z 向探针能命中 |

**根因复现（2026-12-04，Windows）**：

- 当时服务器自检为 `36 PASS / 2 FAIL`，失败项是头端 HEAD、脚端 BODY 分区；修复后的结果见下方复验。
- 两条探针各进入候选循环 1 次，且 `targetCandidate=true`；目标玩家状态为 `spectator=false`、`alive=true`、`removed=false`。
- 目标玩家 AABB 的世界 Z 范围为 `[0.2, 0.8]`。头端探针 Z 为 `-0.35`，脚端探针 Z 为 `1.25`，两者都在 AABB 外。
- 两条探针的 `vanillaAabbClip=false`。旧逻辑在 `kinetic$toLocal` 之前执行玩家物理 AABB 粗筛，导致射线未进入形状查询。

**修复与复验（2026-12-05）**：移除受支持玩家姿态的物理 AABB 窄相粗筛，改用逆变换后的 `HitRig` 形状 bounds 提前筛除远离模型的射线。头端探针 `targetCandidate=true`、`vanillaAabbClip=false`、命中 `HEAD`；脚端同样进入候选且 AABB 不相交，命中 `BODY`。背后空气落空，翻转方向会改变 HEAD/BODY 分区。产品范围已由 `BC.projectile-player-model-hitbox` 闭合，覆盖共享 `ProjectileUtil` 入口的原版和复用该入口的模组投射物；TaCZ 自有 API 仍按专项契约单独验证。

**卧姿映射约定（勿改，已有单测覆盖）**：

```
站立 (sx,sy,sz) → 趴姿 (sx, 0.25 − sz, sy − 0.9)
即：绕 X 放平（头朝 +Z）、抬到 y≈0.25、沿 Z 居中 ±0.9
注意 yBodyRot=0 时 yaw=180°，所以世界 −Z 才是"头朝的方向"
```

### 5.2 TaCZ 命中验证（依赖 TaCZ 的专项链路）

2026-12-05 带 TaCZ `1.2.0-hotfix` 的服务器启动成功，Mixin 日志确认 `TaczEntityUtilMixin` 已应用。直接调用 `EntityUtil.getHitResult` 的中心、缝隙和移动守卫断言通过。`findEntityOnPath` 的 FakePlayer 候选仍返回空，所以完整候选路径与真实伤害链仍未验证。

**当前实现**：只有站立、约 1.8 格高且速度平方 ≤`1.0E-4` 的玩家进入模型窄相。缝隙射线被否决，中心射线保留。移动玩家、非玩家、姿态不受支持、形状不可用或出现异常时沿用 TaCZ 原路径。TaCZ 历史样本与当前姿态仍未对齐验证，不能将窄相测试当作真实开枪结果。

---

## 6. 关键约定（改代码前必读）

- **坐标系**：`player.position()` 是**脚底**；模型局部原点也是脚底；单位是方块（不是 1/16）。
- **yaw**：`180 - yBodyRot`（渲染侧同款）。`yBodyRot=0` → yaw=180° → 模型面朝 **−Z**。
- **hitPart**：`HEAD` 由**头子树**（Head + 后代）决定，不是单个 Head 盒
  （`Hat` 盒 inflate:0.5 会包含 Head，只看最近盒会导致永远不判头）。
- **inflate**：形状层把 inflate 加到每个盒的半尺寸上（等价 `AABB.inflate`）；
  inflate=0 时是精确形状。
- **姿态守卫**：共享入口支持站立与非真实游泳、非鞘翅状态下的 `Pose.SWIMMING` 卧姿；蹲、骑乘、真实游泳和鞘翅状态沿用各自宿主 AABB。
- **骨架缓存**：`ProjectilePlayerHitQuery` 返回共享实例，`HitRig` 命中字段和 scratch 坐标数组可变，**不能并发**。

---

## 7. 未完成 / 主动放弃

- **LR `0.4.4`**：`ThrowableItemEntity` 使用独立静态命中入口，`LrThrowableItemEntityMixin` 已复用共享玩家形状查询，服务器自检覆盖缝隙否决和中心命中。适配范围不延伸到其他 LR 版本；真实客户端投掷、伤害、弹跳和爆炸流程仍未验证。
- **其他自定义投射物 API**：共用 `ProjectileUtil` 的投射物自动覆盖。绕过该入口的其他模组需确认具体版本和查询函数，再添加专项适配；当前没有对任意模组 API 的通用承诺。
- **近战**：**主动放弃**。客户端 `Entity#pick` 选目标、服务端只校验距离；
  服务端改用形状会把客户端看起来打中的判成落空 → 制造"打到模型却没伤害"，正是本项目要消灭的症状。
  真要做得两端一起改，且需要能起客户端的环境。

---

## 8. 踩坑清单（每条都是真实踩过的，别再踩）

| # | 现象 | 错误做法 | 正确做法 |
|---|---|---|---|
| 1 | TaCZ 报 `@Shadow field f_9743_ was not located` | 以为 TaCZ 与本环境不兼容 / 把 jar 丢进 `run/server/mods/` / 用 `curse.maven` 的 `-sources-` 产物 / 用 `fg.deobf`（FG6 无此属性） | 在 `build.gradle` 加 `modRuntimeOnly "maven.modrinth:timeless-and-classics-zero:1.2.0-hotfix"`（FG6 会做 SRG→开发名重映射） |
| 2 | 断言全绿但功能不存在 | 测试用未 `reset()` 的 builder | 测试与产线走同一构造路径 |
| 3 | 断言"通过"但方向是反的 | 用 y=1.5 落空当判据 | 判据必须能区分翻转（分区 HEAD/BODY） |
| 4 | `level.getEntities(player, box, …)` 恒为空 | 把"要排除的实体"当成"要查询的实体" | 第一个参数是 **except**；查玩家用 `getEntitiesOfClass(Player.class, box)` |
| 5 | 箭"朝 −Z 飞、不掉血" | 以为速度方向设错 | FakePlayer 的 `hurt()` 不接受伤害，箭以 `delta×(−0.1)` 反弹；换真实可受伤目标 |
| 6 | 性能数字忽大忽小 | 单批 `nanoTime` + 8 次采样 | ABAB 交替 + 大样本分位数 + "净增非负" sanity 断言 |
| 7 | 性能"变快了" | 结果变量未使用，JIT 消除循环 | 加命中计数断言，确保测量期间形状真的工作 |
| 8 | 自检红了但构建绿 | `runServer` 默认退出码 0 | `KINETIC_SELFTEST_EXIT=1` + `Runtime.halt(1)`（已实现） |

---

## 9. 验证方法（新增断言时照做）

1. **先写会红的断言**：在改实现之前，确认它能区分"修复前/修复后"。
2. **变异验证**：把实现改坏（改符号、去掉缓存、跳过分支），重跑，**确认断言变红**，再改回。
3. **对照项独立**：等值断言（A==B）必须另有断言确认 A 非空/为真，否则"两边都 null"会假通过。
4. **盲区检查**：涉及角度的用例，至少取一个非 0/90/180 的角度。
5. **记录口径**：性能/覆盖率类数字，写清"测的是什么、含不含原版开销"。

---

## 10. 文件地图

```
src/main/java/com/kinetic/mixin/ProjectileUtilMixin.java   原版投射物接管（核心）
src/main/java/com/kinetic/mixin/TaczEntityUtilMixin.java   TaCZ 路径（已注册，静止守卫）
src/main/java/com/kinetic/mixin/LrThrowableItemEntityMixin.java   LR `0.4.4` 投掷物路径
src/main/java/com/kinetic/hitbox/
    ProjectilePlayerHitQuery.java  各专项入口共享的姿态、缓存与玩家窄相
    PerBoneBoxes.java       烘焙（bake / bakeClustered / bakePerCube）
    HitRig.java             求交（raycastSegment(...,inflate) / contains / hitPart / hitT）
    HitRigBuilder.java      构建 + reset()
    ProneTransform.java     站立↔趴姿（单测）
    HitFrameTransform.java  世界↔局部，含 yaw+prone（单测）
    BuiltinRig.java         从内置 2_steve 模型烘焙
    HitShapeProbe.java      自检探针（lastPart/lastProne/lastLocal/lastHit）
    HitShapeToggle.java     运行时开关（仅用于测净成本）
src/main/java/com/kinetic/selftest/ServerSelfTest.java    服务器自检
src/test/java/com/kinetic/hitbox/                          单元测试
docs/future/universal-hit-layer.md                         设计 + 验证账本 + 未完成项
docs/architecture/integration/lr-throwable-hit-detection.md LR 版本与入口边界
```

---

## 11. 交接检查清单

- [ ] 全量 `./gradlew test` —— 本轮未运行
- [x] `com.kinetic.hitbox.*` 目标单测通过（123 项通过，1 项跳过，0 失败）
- [x] 服务器自检 —— 2026-12-05 带 TaCZ 与 LR `0.4.4` **49 PASS / 0 FAIL**
- [x] 性能自检 —— 最终代码 ABAB × 3 组，每组 4000 轮，64 人 8 发净增 p50 0.0160–0.0272%、p95 0.0528–0.0768%
- [ ] 箭端到端伤害 —— 本次自检箭未移动，目标血量保持 10.0，仍无成功伤害断言
- [ ] TaCZ 完整候选路径与真实伤害链 —— FakePlayer 未进入 `findEntityOnPath` 候选结果
- [ ] LR 客户端投掷、真实伤害、弹跳与爆炸完整流程
- [ ] 改任何判据前先做变异验证
- [ ] 使用 `gradle/dev/` 中已入库的 init 脚本
- [ ] 提交前：工作树干净、无残留 `runServer` 进程

---

## 12. 关键提交（按时间）

```
6690864 docs: 交接文档
c8b3c44 分区探针未进候选循环（local=null）
9f9543b HitFrameTransform + 单测
b454803 ProneTransform + 单测
50c9799 TaCZ 可加载（modRuntimeOnly）
cf02a14 性能达标（ABAB 4000 组）
```

---

## 13. 接手后第一条命令序列（照抄执行）

```pwsh
# 从项目根目录运行
.\gradlew.bat test --offline -I gradle/dev/local-repo-init.gradle --no-build-cache --tests "com.kinetic.hitbox.*"

$env:KINETIC_SELFTEST = "1"
$env:KINETIC_SELFTEST_EXIT = "1"
.\gradlew.bat runServer --offline -I gradle/dev/local-repo-init.gradle -I gradle/dev/no-collab.gradle --no-build-cache
Remove-Item Env:KINETIC_SELFTEST
Remove-Item Env:KINETIC_SELFTEST_EXIT
```

带 TaCZ 与 LR `0.4.4` 的组合自检需先准备 LR 本地 Maven 构件，再运行：

```pwsh
$env:KINETIC_LR_TEST_MAVEN = "D:\path\to\local-maven"
$env:KINETIC_SELFTEST = "1"
$env:KINETIC_SELFTEST_EXIT = "1"
.\gradlew.bat runServer --offline -I gradle/dev/local-repo-init.gradle -I gradle/dev/tacz-only.gradle -I gradle/dev/lr-test.gradle --no-build-cache
Remove-Item Env:KINETIC_LR_TEST_MAVEN
Remove-Item Env:KINETIC_SELFTEST
Remove-Item Env:KINETIC_SELFTEST_EXIT
```

本地 Maven 仓库需包含 `test/local/lrtactical/0.4.4/lrtactical-0.4.4.jar` 及对应 POM。

全量测试需要外部音频夹具目录 `KINETIC_AUDIO_FIXTURE_DIR`；缺失时音频夹具用例会失败。若自检出现失败，先定位具体断言和运行环境，不要绕过门禁。

## 14. Init 脚本

构建与自检直接使用 `gradle/dev/local-repo-init.gradle`、`gradle/dev/no-collab.gradle`、`gradle/dev/tacz-only.gradle` 和 `gradle/dev/lr-test.gradle`。这些脚本已入库，不需要另行生成临时副本。

`local-repo-init.gradle` 的作用是把本地 m2 注册进 `repositories`，离线构建才找得到依赖；
依赖缺失时先确认可用仓库目录已配置，再联网补齐 Gradle 缓存。

LR `0.4.4` 测试 JAR 与 Maven 元数据仅用于开发自检，未加入仓库或生产依赖。启用 LR 自检时，将测试构件放入本地 Maven 仓库并设置 `KINETIC_LR_TEST_MAVEN`，再显式加载 `gradle/dev/lr-test.gradle`；缺少 LR 时 `lrThrowableChecks` 会明确跳过。

---

## 15. 2026-12-06 玩家反馈的两个问题（未完成，交给接手者）

### 问题 2 · 受击箱覆盖 —— 已定位根因，修复未完成

**结论：TaCZ 的窄相位注入从未执行。**

证据链：
1. `TaCZ 头顶诊断：注入调用次数=0 异常=null`（注入体第一行就自增计数，恒为 0）；
2. 运行时 TaCZ jar 的方法签名经 javap 核对：`protected static EntityKineticBullet$EntityResult getHitResult(Projectile, Entity, Vec3, Vec3)`，与注入描述符**逐字一致**；
3. 去掉 `@Pseudo` → 编译失败 `Unable to locate obfuscation mapping for @Inject target getHitResult`（模组方法无 SRG 映射，必须保留 `@Pseudo`）；
4. 恢复 `@Pseudo` + `@Inject(remap = false)` → 编译通过、TaCZ 正常加载、无任何 mixin 报错，**计数仍为 0**。

即：`@Pseudo` + `modRuntimeOnly` 组合下该 mixin 不被应用，与描述符无关。

**下一步（按顺序）**：
1. `-Dmixin.debug.verbose=true` 跑一次，确认 `TaczEntityUtilMixin` 是否出现在 applied 列表；
2. 改用项目已有的 `MixinTweaker` 插件在检测到 TaCZ 时**条件注册**该 mixin（不要依赖 `@Pseudo`）；
3. 或改用 TaCZ 公开 API/事件，绕开内部方法。

**已验证可用**：原版投射物（`ProjectileUtilMixin`）与 LR 投掷物（`LrThrowableItemEntityMixin`）的接管均正常。

**自检基线（当时）**：48 PASS / 3 FAIL，三条 FAIL 全部指向 TaCZ 窄相位未生效。
> 已由 §17 解决，现基线 62 PASS / 0 FAIL。

### 问题 1 · 动作不同步 —— 未开始

现象是"停止后别人反而开始跑"，属于动作状态机与位移状态错位/过期重放。
入口建议：`ServerDrivenPlayerPropertiesTracker`、roaming 快照、`walkAnimation` 采样时机。
需要能起客户端的环境做双端观察，本机无法验证。

---

## 16. 动作不同步（问题 B）的排查笔记 · 2026-12-06

### 已确认的结构事实

1. **腿部动画**读的是原版 `livingEntity.walkAnimation.speed(partialTick)`（`AnimatableEntity:376`）——
   这是客户端每帧从实体位移算出来的，**不可能延迟数秒**。
2. KINETIC **没有**改实体位置同步：全仓库搜不到 `ServerEntity` / `updateInterval` / `setLazy`。
3. 服务端的状态同步在 `ServerDrivenPlayerPropertiesTracker.tick()` 里每 tick 汇总，
   通过 `broadcastPending` 发出 `PlayerStateUpdate`。

### 因此"延迟数秒"的来源只有两种可能

- **(a) 状态同步层**：`pendingAnimation`（setExtraAnimation）或 `pendingRoaming` 的"停止"事件没发出去，
  客户端一直停留在上一个状态；
- **(b) 移动输入取源错误**：`tick()` 里用 `movement.observe(player.xxa, player.yya, player.zza)` 采样。
  **`xxa/zza` 是客户端输入轴**，在专用服务器上是否被 `ServerboundPlayerInputPacket` 填充需要核实；
  若服务端恒为 0，则移动状态永远不变，客户端只能靠自己猜 → 表现为"直立平移"。

### 下一轮的具体验证（不用猜）

在自检里对**真实 ServerPlayer**（不是 FakePlayer）打印每 tick 的
`xxa/zza`、`getDeltaMovement()`、以及 `pendingGameplay` 是否发生变化，
移动 20 tick 后停止，观察停止后 5 tick 内是否产生"归零"的 delta。
- 若 `xxa/zza` 恒为 0 而 `getDeltaMovement()` 非 0 → 确认是 (b)，改用速度反推输入轴；
- 若 `xxa/zza` 正常但停止后无 delta → 确认是 (a)，查 `broadcastPending` 的发送条件。

---

## 17. 受击箱真正生效（收尾）· 2026-12-06

### 17.1 TaCZ 路径：注入点与三个实现缺陷

- **注入点**：`@Pseudo @Mixin(targets="com.tacz.guns.util.EntityUtil")` 注入**公开**的
  `findEntityOnPath(Projectile,Vec3,Vec3)`（TAIL、`cancellable=true`、`remap=false`）。
  `getHitResult`（protected static）签名逐字匹配也不被应用（计数恒 0），已放弃——**不要再去试它**。
- **扫描盒必须由射线推出**。早先写 `projectile.getBoundingBox().expandTowards(end-start).inflate(1.0)`：
  弹体只在起点，沿 z 的补命中整段落在盒外，卧姿腿实测 `TaCZ调用=false`。
  改成 `new AABB(start,end).inflate(1.0)` 后三条补命中全绿。
- **否决权必须有静止守卫**。TaCZ 窄相用 `HitboxHelper` 的历史 AABB 做延迟补偿；玩家移动时
  历史盒与当前姿态形状必然错位，此时否决等于删掉合法命中（"打中不掉血"比"假命中"更糟）。
  只在水平速度 < 0.01 格/tick 时否决；**补命中路径不受此限**（它不删任何已有结果）。

### 17.2 自检夹具污染（本轮最大的坑，烧掉 4 轮）

`Entity#discard()` 在**同一个 tick 内不会**把实体移出 `Level#getEntities`（服务端实体表在 tick 里回收），
而全部自检跑在同一个 tick。于是每个用例都能看到前面用例留在同一坐标的"幽灵玩家"：
卧姿探针 `candidates=3`（应为 1）、`站姿头顶` 拿到的是别的实体、`近战缝隙` 对照失效。
修法：`retire(...)` 先 `setPos(0,-2048,0)` 再 `discard()`，并加断言"本用例附近只有 1 个玩家"。
**新增用例必须用 `retire`，不要直接 `discard`。**

### 17.3 两个几何陷阱（都曾把 bug 当预期）

1. `LivingEntity#getViewYRot()` 读的是 **`yHeadRot`**，不是 `yRot`。只 `setYRot(-90)` 时视角仍是 0°
   （实测 `view=(-0.064,0,0.998)`），必须 `setYHeadRot` 且同步 `yHeadRotO`。
2. **眼睛高度没有厚度缝**：头部连帽子 ±0.281，AABB 半深 0.3 → 缝只有 0.019 宽。
   近战缝隙要取在**胸腹高度**（躯干 ±0.141），视线略下压（`xRot=+7.7`，正数才是低头）横穿。

### 17.4 判据（全部"对照 + 结论"成对，缺一不可）

| 位置 | 对照：原版 AABB / 未接管窄相 | 形状层 | 断言名 |
|---|---|---|---|
| TaCZ 头顶上沿 y=1.9 | 打不到 | 命中 HEAD | `TaCZ 头顶上沿：形状必须命中` |
| TaCZ 外手臂 x=0.95 | 打不到 | 命中 BODY | `TaCZ 外手臂：形状必须命中` |
| TaCZ 卧姿腿 z=1.25 | 打不到 | 命中 BODY | `TaCZ 卧姿腿：形状必须命中` |
| TaCZ 缝隙 z=0.7 | 命中 | 否决 | `TaCZ 静止玩家：缝隙射线被形状否决` |
| 近战缝隙（胸腹） | 命中 | 否决 | `近战缝隙：形状不覆盖时必须否决` |

**变异验证**：把 `ProjectilePlayerHitQuery.raycastPlayer` 改成恒 `null`（形状永不命中），
自检从 **64 PASS / 0 FAIL** 变成 **16 项失败**，上表每条正向断言都在其中，
而"AABB 打不到"的对照仍绿 → 断言确实由形状层驱动。
（变异已还原，见提交历史。）

### 17.5 同步（问题 B）

`ServerDrivenPlayerPropertiesTracker.broadcastPending` 旧顺序是 `clearPending()` → `rateLimiter.request()`，
被限流拒绝时增量永久丢失（"停下后别人还看到在跑"）。改为**先申请令牌、拿到才清空**。
新增只读探针 `hasPendingUpdate()` 与时序断言：连发 5 次（窗口 4 条 / 143 ms）后必须仍有 pending；
等过窗口再 `tick()` 后必须清空。修复前第一条必红。
另加一条兜底断言：`populateFull`（全量包）必须携带当前动作的停止态——即使某条增量被限流丢掉，
权威值仍在全量包里，最多影响一帧，不会像修复前那样一直卡在旧动画。
**仍未做客户端双端验证**（本机不能起客户端），这一条需要在有客户端的环境复看。

### 17.6 多目标路径（穿透枪）

`EntityUtil.findEntitiesOnPath`（`pierce > 1 && !explosion` 走它）返回 `ArrayList<EntityResult>`，
现已同样注入 TAIL：表内玩家按同一规则否决（删项），再从同一候选盒补命中，合并后按
`hitVec` 距离排序（TaCZ 的伤害循环本身就是按距离取最近 `pierce` 个），改的是副本再 `setReturnValue`。
自检：缝隙射线 `size=0`（否决）、头顶上沿 `size=1` 且 `getEntity()==目标`（补命中）、
旁观者不进表（`canBeHitByProjectile()` 不排除旁观，必须显式判）。

**审查纠正**：先前注释写"追加到表尾 = 最后才打到他"是错的——TaCZ 会对整个数组做部分选择排序，
近的补命中会**顶掉**一个原有命中（`pierce` 配额竞争）。已改为显式排序并写进文档。

**候选盒必须用 `getDeltaMovement()`**（TaCZ 字节码里就是它），不是 `end - start`：
子弹被方块裁剪时两者不同。夹具里弹体不 tick，`getDeltaMovement()` 是 0，
必须显式 `setDeltaMovement(0,0,5)`，否则候选盒只有 0.5 格——这是"卧姿腿扫不到"的真正原因之一。

### 17.7 LR（LesRaisins Tactical 0.4.4）本轮首次真跑

以前 LR 断言一直是"未安装，跳过"。本轮把 `~/111/servermods/[TaCZ：绿葡萄战术装备] lrtactical-forge-1.20.1-0.4.4.jar`
装进临时 maven 仓库后跑通：

```bash
mkdir -p /tmp/lrmaven/test/local/lrtactical/0.4.4
cp "[TaCZ：绿葡萄战术装备] lrtactical-forge-1.20.1-0.4.4.jar" \
   /tmp/lrmaven/test/local/lrtactical/0.4.4/lrtactical-0.4.4.jar
# 同目录写一个最小 pom（groupId=test.local, artifactId=lrtactical, version=0.4.4）
KINETIC_LR_TEST_MAVEN=/tmp/lrmaven ./gradlew runServer -PkineticTacz \
  -I gradle/dev/local-repo-init.gradle -I gradle/dev/tacz-only.gradle -I gradle/dev/lr-test.gradle
```

结果（72 PASS / 0 FAIL，含 LR 7 条）：

- `LR 投掷物：形状缝隙命中被否决`（对照：`inflate(0.3)` 的原 AABB 在该缝隙处确实命中）
- `LR 投掷物：模型中心仍然命中`
- `LR 卧姿腿：原版 AABB(0.3) 确实打不到` + `形状必须命中且是目标`

**LR 只有卧姿腿能当正向判据**：它的窄相给 AABB 膨胀 0.3，头顶（1.8+0.3=2.1 > 帽子 2.031）和
手臂（0.8+0.3=1.1 > 袖子 1.016）都被盖住了，做不出"AABB 漏、模型覆盖"的区间。

`JAVA_TOOL_OPTIONS=-Dmixin.debug.verbose=true` 的 applied 列表也确认了：
`Mixing TaczEntityUtilMixin ... into com.tacz.guns.util.EntityUtil` 与
`Mixing LrThrowableItemEntityMixin ... into me.xjqsh.lrtactical.entity.ThrowableItemEntity`。

### 17.8 基线

- 自检（TaCZ + LR 0.4.4）：**73 PASS / 0 FAIL**；不带 LR 时 67 PASS / 0 FAIL（LR 7 条跳过）。
- 性能：原版路径单发 0.30 µs，8 发占 tick 0.0048%（门限 0.2%）；
  TaCZ 未命中路径拆分实测：候选查询 5.6–6.5 µs + 形状射线 0.9–1.1 µs ≈ 6.5 µs/发，
  8 发占 tick 0.10–0.12%（门限 0.2%）。自检里看到的 19.76 µs 含 `Method.invoke` 反射开销，
  生产路径没有反射，不计入产品预算。
- `-PkineticSmoke` + `runServer` 在本机起不来（`kinetic.mixins.json` 读不到），
  干净环境冒烟仍需另找办法；原版路径的断言已全部包含在 TaCZ 那次运行里（不依赖 TaCZ）。

---

## 18. 远端"原地跑步"（疾跑后松开前进键）· 2026-12-06

现象：A 疾跑时松开 W，A 自己看到静止，别人看到原地跑步动画。

### 根因

远端玩家的"在跑"判据取错了来源：

1. `MovementAnimationState.update()` 用 `player.getDeltaMovement().horizontalDistanceSqr()`。
   **远端实体的 `getDeltaMovement()` 不是位移**：客户端只在收到运动包时改它，玩家停下后不再发包，
   它要么恒为 0、要么停在旧值上按 `LivingEntity.tick()` 的 `scale(0.98)` 缓慢衰减。
   于是"已经站住"这件事传不到动画状态机，疾跑闸门（进入 0.0144 / 退出 0.01）一直不释放。
2. 持枪（TaCZ/SWarfare）分支直接读 `livingEntity.isSprinting()`——同样依赖同步来的状态，
   和位移不同步时就会出现"腿在跑、人不动"。

本地玩家两条都正常（自己的 delta 与输入都是权威值），所以只有别人看到错。

### 修法

- `MovementAnimationState.update()` 改为用**逐 tick 真实位移** `(x-x₀, z-z₀)` 计算速度，
  和 `walkAnimation` 用的是同一个量；停下当 tick 就归零。新增包内接缝
  `updateFromPosition(onGround, inWater, x, z, tick)`，单测只喂数字。
- 新增 `MovementFacts.isSprinting(entity, event)`：**远端玩家**改读测量值，本地玩家仍读
  `isSprinting()`（与 `AnimationRegister` 里 `fly` 规则的本地/远端分流一致）。
  TaCZ 与 SWarfare 两条持枪动画分支都改用它。

### 证据

- 单测 `MovementAnimationStateSprintTest`（5 条）：
  停止位置当 tick 清除疾跑 / 0.1 格每 tick 不算疾跑 / 同一 tick 重复采样不重复计位移 /
  离地即退出 / `reset()` 清历史不留假疾跑。全量单测 **1013 通过 / 12 跳过 / 0 失败**。
- 服务端自检无回归：**73 PASS / 0 FAIL**（TaCZ + LR）。
- **未做视觉验收**：本机不能起客户端，"别人看到的是不是终于停了"仍需双端复看。

### 残余（本轮未动）

- **molang 控制器路径**（`CtrlBinding.register("run", ... isSprinting())`）仍读 `isSprinting()`：
  它的 `Condition` 只拿得到 `LivingEntity`，拿不到 animatable/stateTracker，改造要动签名。
  走 Java 主判据的模型（含内置 2_steve）已修；走 molang 控制器的模型仍可能在远端出现旧行为。
- `MovementFacts.isSprinting` 依赖 `PlayerStateTracker.movementAnimationState()` 已被采样；
  预览实体/未挂 tracker 的情况回落到 `isSprinting()`。

### 顺带确认的一个事实（未修，记录）

`ServerboundPlayerInputPacket` 只在**骑乘**时发送（`LocalPlayer.tick()` 的 `isPassenger()` 分支），
徒步玩家的 `ServerPlayer.xxa/zza` 恒为 0。所以协议里的 `moveX/Y/Z`（Q7）对徒步玩家永远是 0，
任何依赖 `kinetic.zza` 之类 molang 变量的模型都拿不到输入轴。要修得改成从速度反推，
本轮未动，避免扩大改动面。

---

## 19. 披风层 + 载具内"原地跑跳" · 2026-12-13

### 19.1 载具内显示跳跃/悬空（服务端可证的根因）

实测（服务端自检 `骑乘诊断`，骑猪）：`mounted=true`、`onGround=false`、两 tick 后 `airTicks=2`、
`insideArc=true`。原版乘客的 `onGround()` **不是权威值**（骑上去时位置被抬高，之后腿部逻辑不再跑），
而它是跳跃/滞空动画的开关，于是：

- 第 1~11 tick → `jump` / `sprint_jump`（载具一快，`jumpStyle` 就是 SPRINT）= "跑动时跳跃"；
- 之后 `insideJumpArc()` 为假 → `fall` = "悬空"。

修法：**载具活着 = 接地**（`MovementAnimationState.isRiding`），并让 `airTicks` 归零、
`sprinting` 与 `jumpStyle` 一并复位；`AnimationRegister` 的 `jump` / `sprint_jump` / `walking_jump` /
`fall` 四条再加 `!isRiding` 守卫——只改状态机不够，`fall` 判据里 `!onGround()` 仍会命中乘客。

覆盖本地与远端：`getVehicle()` 两端都同步，所以"自己看"和"别人看"从此走同一条规则。

证据：单测 `MovementRidingTest`（4 条）+ 服务端断言 `骑乘：坐着不动不得累计滞空 tick`、
`骑乘：载具在动也不算玩家疾跑`、`骑乘：下车后不再按接地处理`。

### 19.2 披风层（Quick Skin 披风）

原版披风由 `PlayerRenderer` 的 `CapeLayer` 绘制，KINETIC 替换整条玩家渲染链后那一层不执行，
所以装 Quick Skin 的玩家在自定义模型上没有披风（`attachments.md` 的既有 Claim 一直没被覆盖）。

新增 `CustomPlayerCapeLayer`，逐条对齐原版：

- **贴图来源**：`AbstractClientPlayer#getCloakTextureLocation()`。原版披风与 Quick Skin 披风都从这条方法
  出来（Quick Skin 用 `MixinAbstractClientPlayer` 改写它），因此不需要分辨来源；动画披风的当前帧再问一次
  `QuickSkinCompat.capeFrame()`（反射 `CapeAnimationHelper.markCapeVisible → beginCapeLookup →
  resolveCurrentFrameOnce`，与它自己的 `CapeLayerMixin` 同序）。半透明披风走
  `CapeRenderTypes.translucent`。
- **开关**：`isCapeLoaded()`、`isModelPartShown(CAPE)`、不可见、胸甲是鞘翅——与原版逐条一致；
  另外尊重 Quick Skin 的饰品可见性规则（`AccessoryCapeVisibility.rule().allows`）。
- **摆动**：`CapeSwing`，逐项照抄原版公式（竖直 `clamp(dy*10, -6, 32)`、前向 `clamp(...,0,150)`、
  侧向 `clamp(...,-20,20)`、步行正弦、蹲伏 +25、基础 6°、yaw `180 - f3/2`）。
- **位置与朝向**：模型 `cape` 骨骼 pivot `[0, 24, 2]`（两肩之间、身后 0.125 格），加原版 `cloak` 部件
  自带的 `(0,0,2)` 偏移；尺寸用原版 `PlayerModel.renderCloak`（不缩放）。
- **贴背距离（第二版修正）**：原版披风内表面正好压在躯干背面（躯干半厚 4/16、披风 3/16~4/16）。
  内置模型躯干更薄（背面在 2.25/16），照抄原版常数会让披风悬空约 0.1 格——实机报"披风是悬浮的"。
  改成在骨骼处再 `translate(0,0,-0.5/16)`：内表面 2.5/16、外表面 3.5/16，与躯干背面只差 1/64 格，
  既有贴背观感，也留出 Z 冲突余量。披风挂在 `UpperBody` 子骨骼上，躯干俯仰时跟着走、相对关系不变；
  摆动只朝身后开角，不会往身体里压。
- **空间换算（第一版漏了，实机报"底朝上 + 摆动反向"）**：原版玩家模型 y 向下、渲染时整体
  `scale(-1,-1,1)`；自定义模型 y 向上，**x/z 与模型同号**（判据：两个模型的 RightLeg 都在模型
  `x=+1.9`，落到世界都是 `-1.9`）。所以只需要 `pose.scale(1,-1,1)` 再套原版三个旋转，
  x 不能再翻——一开始按 `RotZ(180)`（x、y 同时翻）推过，是错的。
  镜像会反转三角面朝向，因此渲染类型从不裁剪的 `entityCutoutNoCull` 走
  （`entitySolid` 会把外表面剔掉、只剩内表面）。

证据：`CapeSwingTest`（8 条，期望值是按原版公式手算的常数）、`CapeBonePositionTest`（2 条，锁
`cape` 骨骼的数字）、`QuickSkinCompatIsolationTest` 仍绿（门面里不出现 `com.quickskin`）。

**几何复核（本轮新增，无需客户端）**：`analysis/cape_geometry_check.py` 把原版 cloak 盒的八个角按
"原版参考 / 当前实现 / 修复后"三种映射同时算一遍并渲染成对照图。修复前下边缘 y=**+16**（在两肩之上，
即底朝上）、z 只有 1..2 单位（陷在身体里）；修复后下边缘 y=**-16**、z=3..4 单位，四角标记与
"原版参考"面板逐点一致。同目录的 `analysis/cape_test_texture.png` 是四象限异色的不对称披风，
用于进游戏肉眼确认（蓝=外面，红=贴身面，左上白点用来判上下）。

**离线整模预览**：`analysis/cape_preview.py` 把"玩家模型 + 披风"一起渲染出来（复用
`analysis/anim_render.py` 的软光栅），披风几何/UV 按 `ModelPart.Cube`+`Polygon` 的公式逐面复算，
变换链与 Java 端逐项一致。产物：`analysis/cape_preview.png`（背面静止 / 背面摆动 55° / 左侧 / 正面）、
`analysis/cape_preview_back.png`（放大背面：白点在**上**、四象限顺序与贴图一致 = 没上下颠倒、没左右镜像）、
`analysis/cape_preview_swing.png`（侧视静止 vs 55°：披风朝**身后**抬起 = 摆动方向正确）。

**未验收**：本机不能起客户端，披风的最终像素位置（尤其与躯干俯仰的相对关系）没有实机看过；
Quick Skin 的**动画**披风只做了反射接线，没有验证帧序列。原版披风不随躯干俯仰，这里的披风挂在
`UpperBody` 子骨骼上，会随躯干一起低头——这是有意选择（避免披风穿进后背），需要视觉确认。
