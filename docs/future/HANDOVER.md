# HANDOVER · KINETIC 逐骨骼受击箱（交给接手的 AI）

> **这是唯一入口文档。** 先按 §2 复现环境与命令，再读 §3 架构，然后直接看 §5 的待办。
> 不要凭猜测改代码；本项目已经因为"看起来对了"吃过 6 次亏（见 §8）。
>
> 分支：`exp/hit-shape`　最后更新：2026-12-04

---

## 0. 速览（30 秒）

| 项 | 状态 |
|---|---|
| 原版投射物（箭/三叉戟/雪球/药水/火球）按逐骨骼形状判定 | ✅ 已验证 |
| 端到端伤害（箭真的把人打死） | ✅ 已验证 |
| 性能（64 人 8 发 ≤ 0.2% tick） | ✅ 净增 p50 0.037–0.069%，p95 0.124–0.132% |
| 卧姿（趴/爬） | ⚠️ **变换数学已验证，运行时探针未打通 → 自检 2 条红** |
| TaCZ 适配 | ⚠️ **已能加载；带 TaCZ 跑自检时另有 2 条断言红（FakePlayer 被 TaCZ 筛掉）**。默认自检不加载 TaCZ，这 2 条会被跳过 |
| LR（LesRaisins Tactical） | ❌ 未开始 |
| 近战 | ❌ 主动放弃（理由见 §7） |

**接手第一件事：跑 §2 的两条命令，确认初始状态 = 单测 1002 项全绿（12 skipped）、自检 36 PASS / 2 FAIL。**
（自检失败时门禁会先打印 `SELFTEST FAILED` 再 `halt(1)`，所以看不到 `TOTAL=` 行；
断言总数 = PASS + FAIL = 38。）

---

## 1. 任务定义与验收标准

用户的原始要求（按优先级）：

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

```bash
cd /home/admin/NS/kinetic
export LC_ALL=C.UTF-8 && source /home/admin/NS/gradle-env.sh
```

| 目的 | 命令 |
|---|---|
| 单元测试 | `./gradlew test --offline -I gradle/dev/local-repo-init.gradle --no-build-cache` |
| 服务器自检（~3 分钟） | `KINETIC_SELFTEST=1 KINETIC_SELFTEST_EXIT=1 ./gradlew runServer --offline -I gradle/dev/local-repo-init.gradle -I gradle/dev/no-collab.gradle --no-build-cache` |
| 带 TaCZ 跑自检 | 同上，把 `no-collab.gradle` 换成 `tacz-only.gradle` |

**环境事实**：JDK 17 `/home/admin/NS/tools/jdk-17.0.20.1+1`；Gradle 8.12；Forge `1.20.1-47.4.3`；
离线构建必须带 `-I gradle/dev/local-repo-init.gradle`。

**三个 init 脚本已随仓库提供**（`gradle/dev/`）：

| 仓库内路径 | 作用 |
|---|---|
| `gradle/dev/local-repo-init.gradle` | 注册本地 m2 仓库（离线必需）。默认 `/tmp/local-maven`，可用 `KINETIC_LOCAL_MAVEN` 覆盖 |
| `gradle/dev/no-collab.gradle` | 从 **runtime** 排除 `maven.modrinth`/`curse.maven`/`libs`/`curios`，只留 KINETIC。自检用 |
| `gradle/dev/tacz-only.gradle` | 同上但**保留 TaCZ**，并显式排除 19 个 `maven.modrinth` 模组（它们会崩在自身 mixin） |

> 若某台机器上 `gradle/dev/local-repo-init.gradle` 里的默认路径 `/tmp/local-maven` 不存在，
> 用 `KINETIC_LOCAL_MAVEN=/你的/m2 路径` 覆盖。

**自检门禁**：`KINETIC_SELFTEST_EXIT=1` 时任一断言失败 → `SELFTEST FAILED` + 退出码 1 + `BUILD FAILED`
（已变异验证：故意改坏一条断言 → 构建红）。**红的自检会让构建红，这是预期行为，不要绕过。**

---

## 3. 架构：一次命中是怎么走的

入口：`net.minecraft.world.entity.projectile.ProjectileUtil#getEntityHitResult(Level, Entity, Vec3, Vec3, AABB, Predicate, float)`
—— 原版所有投射物都走它（箭的 `findEntityOnPath`、三叉戟、`ThrowableProjectile` 等）。

`ProjectileUtilMixin` 用 `@Inject(method="getEntityHitResult(...)", at=HEAD, cancellable=true)`
**整体替换**原版循环，逻辑如下：

```
for (Entity candidate : level.getEntities(shooter, box, filter))     // 宽相位，原样
    ├─ 非 Player        → 原版 AABB.inflate(inflate).clip(start,end)，参与"取最近"
    ├─ Player 但姿态不符 → 同上（退回原版）
    └─ Player 且站立/趴姿
         ├─ 粗筛：AABB.clip 空 → 跳过（形状恒在 AABB 内，所以安全）
         ├─ 世界坐标 → 局部坐标（yaw + 可选趴姿变换）
         ├─ HitRig.raycastSegment(localStart, localEnd, inflate)
         └─ 命中 → 局部命中点反算回世界，参与"取最近"
最后统一比较距离，返回最近的 EntityHitResult
```

**失败策略（重要，勿改坏）**：形状烘焙失败、`rig` 未 built、姿态不认识、任何 `Throwable`
→ **`return`（不 cancel）**，整条方法退回原版。绝不吞掉命中。

**性能关键**：骨架只构建一次并缓存（`ProjectileUtilMixin.kinetic$rig()`），热路径只剩射线求交。
`HitRig` 用可变字段存命中结果，**只能顺序复用**（服务端主线程满足）。

---

## 4. 已完成能力（含验证位置与证据）

| 能力 | 实现位置 | 验证 | 证据 |
|---|---|---|---|
| 逐立方体骨骼空间盒 46 个 | `PerBoneBoxes.bakePerCube` / `BuiltinRig.baked` | 自检 `hitShapeChecks` | 盒数=46；躯干→BODY、头→HEAD；偏移 0.6 格落空 |
| 随骨骼旋转（立方体自身 rotation/pivot） | `PerBoneBoxes` | 单测 `HitboxMatchesRenderMeshTest` | 与渲染顶点一致 |
| 头子树分区（Head + 后代） | `PerBoneBoxes` | 单测 `PerBoneBoxesTest` | `headshotResolvesToHeadNotHat` |
| 原版投射物接管 | `ProjectileUtilMixin` | 自检 `edgeGapChecks` | 三态：原版命中 → 形状落空 → 正中仍命中 |
| `inflate` 等价原版 | `HitRig.rayBox`（半尺寸 + inflate） | 自检 | `inflate=0.3` 时同一条射线命中 |
| 朝向 `180 - yBodyRot` | `HitFrameTransform` | 自检 + 单测 | 45° 命中点 z≈0.301，距中心 <0.9 |
| 最近目标 / 混排 | 循环内统一比距离 | 自检 `nearestTargetChecks` | 两个目标返回近的；猪在前时命中猪 |
| 端到端伤害 | 原版管线 | 自检 `arrowEndToEndChecks` | 箭最终 z=-1.00，目标 10.0→0.0 |
| 性能 | 骨架缓存 + AABB 粗筛 | 自检 `crowdScenarioCheck` | 净增 p50 0.0369%–0.0685%、p95 0.1240%–0.1316%（预算 0.2%） |
| 姿态守卫（蹲/游/骑乘） | `kinetic$matchesStanding` | 自检 + 变异验证 | 蹲下（高1.5）整体退回原版 |

---

## 5. 当前红断言 + 精确下一步

### 5.1 卧姿分区探针（**默认配置下的 2 条红**）

实测状态：`PASS=36, FAIL=2`，其余全绿。

```
FAIL 卧姿：头端必须判 HEAD（翻转映射会变成 BODY）
FAIL 卧姿：脚端必须判 BODY（翻转映射会变成 HEAD）
```

**已排除的假设（都实测过，不要重复验证）**：

| 假设 | 结论 |
|---|---|
| 变换数学错 | ❌ 错不了：`ProneTransform` + `HitFrameTransform` 共 5 条单测通过（7 yaw × 2 姿态 × 4 点往返恒等，误差 <1e-9） |
| 卧姿分支没被选中 | ❌ `HitShapeProbe.lastProne == true` |
| 玩家不在 world | ❌ `getEntitiesOfClass(Player.class, box).contains(player) == true` |
| 探针位置算错 | ❌ 按单测公式 `世界 z = pz − (sy − 0.9)` 取点；且 Z 向探针能命中 |

**现象**：两条 **X 向**探针的 `HitShapeProbe.lastLocal == null`
→ mixin 的 `for (... : level.getEntities(shooter, box, filter))` **没有产出任何 Player 候选**。

**下一步（按顺序，每步只改一处）**：

1. 在 `ProjectileUtilMixin` 循环前加候选计数（新增 `HitShapeProbe.lastCandidateCount`），
   同时打印 `player.isSpectator()` / `isAlive()` / `isRemoved()`。
2. **首要怀疑：`FakePlayer.isSpectator()` 为 true**。`Level.getEntities(except, box, predicate)`
   内部套 `EntitySelector.NO_SPECTATORS`，而 `getEntitiesOfClass` 不套——
   这正好解释"后者能找到、前者找不到"的矛盾。
3. 若确认是 spectator：换用**真实 mob**（`Pig`）验证变换链路，或改用真实连接玩家。
   **不要**为了让断言变绿去改判据——判据（头端 HEAD / 脚端 BODY）是对的。

**卧姿映射约定（勿改，已有单测覆盖）**：

```
站立 (sx,sy,sz) → 趴姿 (sx, 0.25 − sz, sy − 0.9)
即：绕 X 放平（头朝 +Z）、抬到 y≈0.25、沿 Z 居中 ±0.9
注意 yBodyRot=0 时 yaw=180°，所以世界 −Z 才是"头朝的方向"
```

### 5.2 TaCZ 命中断言（2 条红，**仅当加载 TaCZ 时执行**）

> 默认自检用的是 `no-collab.gradle`，不加载 TaCZ → `taczChecks` 打印"TaCZ 未安装，跳过"并返回 0。
> 要看这两条红，必须用 `tacz-only2.gradle` 跑（见 §2）。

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

- [ ] `./gradlew test` 全绿 —— 当前 **1002 项、12 skipped、0 failed**
- [ ] 服务器自检 —— 当前 **36 PASS / 2 FAIL**（卧姿分区），属已知问题，不是环境坏
- [ ] 改任何判据前先做变异验证
- [ ] 不要把 `/tmp/*.gradle` 当仓库内容
- [ ] 提交前：工作树干净、无残留 `runServer` 进程（`ps aux | grep forgeserveruserdev`）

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

```bash
# 1) 环境
cd /home/admin/NS/kinetic && git checkout exp/hit-shape && git pull
export LC_ALL=C.UTF-8 && source /home/admin/NS/gradle-env.sh

# 2) 确认基线：应输出 "1002 项、12 skipped、0 failed"
./gradlew test --offline -I gradle/dev/local-repo-init.gradle --no-build-cache

# 3) 确认自检基线：应输出 36 个 PASS + 2 个 FAIL（卧姿分区），退出码 1
KINETIC_SELFTEST=1 KINETIC_SELFTEST_EXIT=1 ./gradlew runServer \
  --offline -I gradle/dev/local-repo-init.gradle -I gradle/dev/no-collab.gradle --no-build-cache
```

若第 2 步不是全绿，或第 3 步的 FAIL 不是那两条卧姿断言 → **先修环境，不要动业务代码**。

## 14. 脚本说明（已入库，此处为参考）

```bash
# /tmp/no-collab.gradle —— 自检用：只留 KINETIC
cat > /tmp/no-collab.gradle <<'EOF'
allprojects {
    configurations.matching { it.name == 'runtimeClasspath' }.configureEach { c ->
        c.exclude group: 'maven.modrinth'
        c.exclude group: 'curse.maven'
        c.exclude group: 'top.theillusivec4.curios'
        c.exclude group: 'libs'
    }
}
EOF

# /tmp/tacz-only2.gradle —— 带 TaCZ 自检：只留 TaCZ（并排除 19 个会崩的 modrinth 模组）
# 关键点：c.exclude group: 'libs' / group: 'curse.maven'，
#         再对 maven.modrinth 逐个 module 排除，除 timeless-and-classics-zero 外全排。
```

`local-repo-init.gradle` 的作用是把本地 m2 注册进 `repositories`，离线构建才找得到依赖；
若缺失，先联网跑一次 `./gradlew build` 让 Gradle 缓存依赖。
