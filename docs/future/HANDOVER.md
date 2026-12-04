# HANDOVER · KINETIC 逐骨骼受击箱（交给接手的 AI）

> **这是唯一入口文档。** 先按 §2 复现环境与命令，再读 §3 架构，然后直接看 §5 的待办。
> 不要凭猜测改代码；本项目已经因为"看起来对了"吃过 6 次亏（见 §8）。
>
> 分支：`exp/hit-shape`

---

## 0. 速览（30 秒）

| 项 | 状态 |
|---|---|
| `ProjectileUtil` 共用入口的玩家投射物按逐立方体形状判定 | ✅ 服务器自检 42 PASS / 0 FAIL；不按投射物种类分支 |
| 卧姿（趴/爬） | ✅ 头端判 HEAD、脚端判 BODY，目标都在物理 AABB 外；背后空气落空 |
| 站姿模型头顶超出物理 AABB | ✅ `inflate=0` 时仍命中模型形状 |
| 性能（64 人 8 发 ≤ 0.2% tick） | ✅ 净增 p50 0.0368%，p95 0.1040% |
| 端到端伤害（箭实际飞行并造成伤害） | ⚠️ **未验证**。当前自检只打印状态，没有断言；本次运行箭位置未变，目标血量保持 10.0 |
| TaCZ 适配 | ⚠️ `TaczEntityUtilMixin` 已在配置注册，但本次服务器未加载 TaCZ，目标方法注入及真实伤害链未验证 |
| LR（LesRaisins Tactical） | ❌ 未开始 |
| 近战 | ❌ 主动放弃（理由见 §7） |

**当前 Windows 验证结果：受击箱相关单测通过，服务器自检 42 PASS / 0 FAIL。** 全量单测共 1002 项、12 项跳过、21 项失败；其中 20 项因未设置 `KINETIC_AUDIO_FIXTURE_DIR` 缺少音频夹具，另 1 项 `ModelExporterTest.currentContainerWrittenWithExportSuffixIsRediscoveredAsDirectArtifact` 未找到导出文件对应的 inventory 项。

---

## 1. 任务定义与验收标准

目标优先级：

1. **卧姿/趴下/游泳最重要**——"更真实的受击箱主要就是为了这些 MC 原版没做好的动作服务的"。
2. **TaCZ 适配**（枪械主玩法）。
3. **LR 适配**（LesRaisins Tactical Equipements）。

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

**三个 init 脚本已随仓库提供**（`gradle/dev/`）：

| 仓库内路径 | 作用 |
|---|---|
| `gradle/dev/local-repo-init.gradle` | 注册已有的本地 m2 仓库（离线必需），可用 `KINETIC_LOCAL_MAVEN` 指定其目录 |
| `gradle/dev/no-collab.gradle` | 从 **runtime** 排除 `maven.modrinth`/`curse.maven`/`libs`/`curios`，只留 KINETIC。自检用 |
| `gradle/dev/tacz-only.gradle` | 同上但**保留 TaCZ**，并显式排除 19 个 `maven.modrinth` 模组（它们会崩在自身 mixin） |

> 若本地 Maven 缓存目录未配置或依赖缺失，可通过 `KINETIC_LOCAL_MAVEN` 指定已有的本地 Maven 仓库目录。

**自检门禁**：`KINETIC_SELFTEST_EXIT=1` 时任一断言失败 → `SELFTEST FAILED` + 退出码 1 + `BUILD FAILED`
（已变异验证：故意改坏一条断言 → 构建红）。**红的自检会让构建红，这是预期行为，不要绕过。**

---

## 3. 架构：一次命中是怎么走的

入口：`net.minecraft.world.entity.projectile.ProjectileUtil#getEntityHitResult(Level, Entity, Vec3, Vec3, AABB, Predicate, float)`
—— Minecraft 1.20.1 的箭/三叉戟、`ThrowableProjectile`、火球类、烟花、钓鱼钩、羊驼唾液和潜影贝子弹调用 `getHitResultOnMoveVector` 或委托重载，最终进入这个七参方法。Mixin 按方法入口接管，所以复用该入口的模组投射物也走同一处理；使用自有命中 API 的模组仍须单独适配，TaCZ 见 §5.2。

`ProjectileUtilMixin` 用 `@Inject(method="getEntityHitResult(...)", at=HEAD, cancellable=true)`
**整体替换**原版循环，逻辑如下：

```
for (Entity candidate : level.getEntities(shooter, box, filter))     // 宽相位，原样
    ├─ 非 Player        → 原版 AABB.inflate(inflate).clip(start,end)，参与"取最近"
    ├─ Player 但姿态不符 → 同上（退回原版）
    └─ Player 且站立/趴姿
         ├─ 世界坐标 → 局部坐标（yaw + 可选趴姿变换）
         ├─ HitRig 形状 bounds 早退
         ├─ HitRig.raycastSegment(localStart, localEnd, inflate)
         └─ 命中 → 局部命中点反算回世界，参与"取最近"
最后统一比较距离，返回最近的 EntityHitResult
```

**失败策略（重要，勿改坏）**：姿态不支持时，该玩家候选沿用原版 AABB 并参与最近目标比较。形状烘焙失败、`rig` 未 built 或任何 `Throwable` 时 **`return`（不 cancel）**，整条方法退回原版。绝不吞掉命中。

**性能关键**：骨架只构建一次并缓存（`ProjectileUtilMixin.kinetic$rig()`），热路径只剩射线求交。
`HitRig` 用可变字段存命中结果，**只能顺序复用**（服务端主线程满足）。

---

## 4. 已完成能力（含验证位置与证据）

| 能力 | 实现位置 | 验证 | 证据 |
|---|---|---|---|
| 逐立方体骨骼空间盒 46 个 | `PerBoneBoxes.bakePerCube` / `BuiltinRig.baked` | 自检 `hitShapeChecks` | 盒数=46；躯干→BODY、头→HEAD；偏移 0.6 格落空 |
| 随骨骼旋转（立方体自身 rotation/pivot） | `PerBoneBoxes` | 单测 `HitboxMatchesRenderMeshTest` | 与渲染顶点一致 |
| 头子树分区（Head + 后代） | `PerBoneBoxes` | 单测 `PerBoneBoxesTest` | `headshotResolvesToHeadNotHat` |
| `ProjectileUtil` 玩家接管 | `ProjectileUtilMixin` | 自检 `edgeGapChecks` | 缝隙落空、中心命中、站姿头顶与卧姿头脚外伸命中 |
| `inflate` 等价原版 | `HitRig.rayBox`（半尺寸 + inflate） | 自检 | `inflate=0.3` 时同一条射线命中 |
| 朝向 `180 - yBodyRot` | `HitFrameTransform` | 自检 + 单测 | 45° 命中点 z≈0.301，距中心 <0.9 |
| 最近目标 / 混排 | 循环内统一比距离 | 自检 `nearestTargetChecks` | 两个目标返回近的；猪在前时命中猪 |
| 端到端伤害 | `arrowEndToEndChecks` | 仅日志，无 `check()` 断言 | 未验证；本次自检箭位置不变，目标血量未变 |
| 性能 | 骨架缓存 + HitRig bounds 粗筛 | 自检 `crowdScenarioCheck` | 64 人 8 发净增 p50 0.0368%、p95 0.1040%（预算 0.2%） |
| 姿态守卫（蹲/游/骑乘） | `kinetic$matchesStanding` | 自检 + 变异验证 | 蹲下（高1.5）整体退回原版 |

---

## 5. 当前红断言 + 精确下一步

### 5.1 卧姿分区探针（已修复）

2026-12-05 服务器自检结果：`PASS=42, FAIL=0`。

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

> 默认自检用 `no-collab.gradle`，不加载 TaCZ → `taczChecks` 打印"TaCZ 未安装，跳过"并返回 0。当前 Mixin 已在配置中注册，但本轮没有 TaCZ 注入或真实伤害证据。

```
FAIL TaCZ 静止玩家：中心射线不被误删
FAIL TaCZ 移动玩家：不被静止守卫误删
```

**已知**：TaCZ 的历史箱与实体 AABB 完全一致（`[0.2,100,0.2] → [0.8,101.8,0.8]`），
中心射线必然穿过却返回 null → `com.tacz.guns.util.EntityUtil.findEntityOnPath` 在
**候选筛选阶段**排除了 FakePlayer。

**已试无效**：`addFreshEntity`、`setGameMode(SURVIVAL)`、手动喂 8 帧 `HitboxHelper.onPlayerTick`。

**下一步**：

```bash
javap -c -p -classpath <tacz.jar解压目录> com.tacz.guns.util.EntityUtil
# 看 findEntityOnPath 用的谓词：EntitySelector.NO_SPECTATORS？还是自定义 canHitEntity？
```

同样优先怀疑 **spectator**——与 §5.1 可能是同一根因。若是，两处一起解决。

**P1-1 的设计（已实现，勿回退）**：`TaczEntityUtilMixin` 用**静止守卫**——
只有玩家速度 ≈ 0 时才允许形状否决。因为 TaCZ 用 `HitboxHelper` 的历史 AABB 做延迟补偿，
移动时参考系分离，任何否决都可能误删命中；静止时历史箱 == 当前箱，两参考系重合才安全。

---

## 6. 关键约定（改代码前必读）

- **坐标系**：`player.position()` 是**脚底**；模型局部原点也是脚底；单位是方块（不是 1/16）。
- **yaw**：`180 - yBodyRot`（渲染侧同款）。`yBodyRot=0` → yaw=180° → 模型面朝 **−Z**。
- **hitPart**：`HEAD` 由**头子树**（Head + 后代）决定，不是单个 Head 盒
  （`Hat` 盒 inflate:0.5 会包含 Head，只看最近盒会导致永远不判头）。
- **inflate**：形状层把 inflate 加到每个盒的半尺寸上（等价 `AABB.inflate`）；
  inflate=0 时是精确形状。
- **姿态守卫**：高度 ≠1.8 / 骑乘 / 游泳 / 鞘翅 → 整体退回原版。
- **骨架缓存**：`kinetic$rig()` 返回**共享实例**，`HitRig` 命中字段是可变状态，**不能并发**。

---

## 7. 未开始 / 主动放弃

- **LR**：github.com/LesRaisins-Studios/LesRaisins-Tactical-Equipements。
  第一步：查它的子弹是否走 `ProjectileUtil`；不走则仿 `TaczEntityUtilMixin` 单列一个，
  策略同样是"先静止守卫、只删不减"。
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
src/main/java/com/kinetic/hitbox/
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
```

---

## 11. 交接检查清单

- [ ] 全量 `./gradlew test` 全绿 —— 当前 **1002 项中 20 项因缺少 `KINETIC_AUDIO_FIXTURE_DIR` 失败，另有 1 项导出文件发现测试失败，12 项跳过**
- [x] `com.kinetic.hitbox.*` 目标单测通过
- [x] 服务器自检 —— 当前 **42 PASS / 0 FAIL**
- [ ] 箭端到端伤害 —— 当前自检没有断言，箭也未移动，不能声称已验证
- [ ] TaCZ Mixin 运行时注入与真实伤害链验证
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

全量测试需要外部音频夹具目录 `KINETIC_AUDIO_FIXTURE_DIR`；缺失时音频夹具用例会失败。若自检出现失败，先定位具体断言和运行环境，不要绕过门禁。

## 14. Init 脚本

构建与自检直接使用 `gradle/dev/local-repo-init.gradle`、`gradle/dev/no-collab.gradle` 和 `gradle/dev/tacz-only.gradle`。这些脚本已入库，不需要另行生成临时副本。

`local-repo-init.gradle` 的作用是把本地 m2 注册进 `repositories`，离线构建才找得到依赖；
依赖缺失时先确认可用仓库目录已配置，再联网补齐 Gradle 缓存。
