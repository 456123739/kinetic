# HANDOVER · KINETIC 逐骨骼受击箱（给接手的 AI）

> 本文是唯一入口。读完按 §1 复现，再看 §3 的待办，不要凭猜测改代码。
> 最后更新：2026-12-04，分支 `exp/hit-shape`。

---

## 0. 一句话现状

**原版投射物的逐骨骼命中判定已经做完并验证通过（40 条服务器断言 + 1000 项单测 + 性能达标）。**
**卧姿（趴/爬）的变换数学已验证正确，但运行时探针还没打通——自检当前有 2 条红断言。**
**TaCZ 已能加载，但它的命中路径断言仍红（FakePlayer 被 TaCZ 的候选筛选排除）。**
**LR 未开始。**

---

## 1. 环境与命令（复制即可用）

```bash
cd /home/admin/NS/kinetic
export LC_ALL=C.UTF-8 && source /home/admin/NS/gradle-env.sh
```

| 目的 | 命令 |
|---|---|
| 单元测试（~1000 项，几十秒） | `./gradlew test --offline -I /tmp/local-repo-init.gradle --no-build-cache` |
| 服务器自检（真实专用服务器，~3 分钟） | `KINETIC_SELFTEST=1 KINETIC_SELFTEST_EXIT=1 ./gradlew runServer --offline -I /tmp/local-repo-init.gradle -I /tmp/no-collab.gradle --no-build-cache` |
| 带 TaCZ 跑自检 | 同上，把 `-I /tmp/no-collab.gradle` 换成 `-I /tmp/tacz-only2.gradle` |

**注意**：`/tmp/local-repo-init.gradle`、`/tmp/no-collab.gradle`、`/tmp/tacz-only2.gradle` 是**临时文件，不在仓库里**。
如果接手环境没有它们，需要重建：

- `local-repo-init.gradle`：注册本地 m2 仓库（离线构建必需）。
- `no-collab.gradle`：把 `maven.modrinth` / `curse.maven` / `libs` / `curios` 从 **runtime** 配置排除，
  只留 KINETIC。用于自检（外部模组的 mixin 会和本环境冲突）。
- `tacz-only2.gradle`：同上，但保留 TaCZ；需显式排除 19 个 `maven.modrinth` 模组（其余都会崩在自身 mixin）。

环境事实：JDK 17 在 `/home/admin/NS/tools/jdk-17.0.20.1+1`；Gradle 8.12；Forge 1.20.1-47.4.3。

**自检门禁**：`KINETIC_SELFTEST_EXIT=1` 时，任一断言失败会让 `runServer` 以退出码 1 结束
（已用变异验证：故意改坏一条断言 → `BUILD FAILED`）。所以**红的自检会让构建红**，这是预期行为。

---

## 2. 已经做完的（有证据，禁止回退）

| 能力 | 证据位置 |
|---|---|
| 逐立方体骨骼空间盒（46 个），随骨骼旋转，头子树分区 | `hitShapeChecks`（PASS 盒数 46、躯干 BODY、头 HEAD） |
| 原版投射物接管：箭/三叉戟/雪球/药水/火球 | 同一射线三态：原版 AABB 命中 → 接形状落空 → 正中仍命中 |
| `inflate` 与原版 `AABB.inflate` 等价 | `inflate=0.3` 时同一条射线命中（形状层 `rayBox` 把 inflate 加到半尺寸） |
| 朝向 `180 - yBodyRot`、45°/90° 命中点落在体表 | `edgeGapChecks`，45° 命中点 z≈0.301 |
| 最近目标 / 玩家与非玩家混排 / 非玩家不被吞 | `nearestTargetChecks`（两条 PASS） |
| 端到端伤害 | 箭自飞自 tick，目标 10.0→0.0 |
| 性能 64 人 8 发 | ABAB 4000 组：净增 p50 0.0369%–0.0685%，p95 0.1240%–0.1316%（预算 0.2%） |
| 蹲下/游泳/骑乘 | 姿态守卫整体退回原版，含变异验证 |

核心实现：`src/main/java/com/kinetic/mixin/ProjectileUtilMixin.java`
用 `@Inject(method="getEntityHitResult(...)", at=HEAD, cancellable=true)` **整体替换**原版循环：

- 非玩家 → 原版 `AABB.clip`
- 站立玩家 → 形状求交（`HitRig.raycastSegment(..., inflate)`）
- 姿态不符 / 形状不可用 / 任何异常 → `return`（退回原版，绝不吞命中）
- 骨架缓存一次（`kinetic$rig()`），热路径只剩射线求交

---

## 3. 当前红的两条断言 + 精确下一步

### 3.1 卧姿分区探针（`ServerSelfTest.proneChecks`）

```
FAIL 卧姿：头端必须判 HEAD（翻转映射会变成 BODY）
FAIL 卧姿：脚端必须判 BODY（翻转映射会变成 HEAD）
```

已知事实（都实测过，不要重复验证）：

1. 变换数学**正确**：`ProneTransform` / `HitFrameTransform` 共 5 条单测通过
   （7 个 yaw × 2 姿态 × 4 点的往返恒等，误差 <1e-9）。
2. mixin 的卧姿分支**确实被选中**：`HitShapeProbe.lastProne=true`。
3. 玩家**确实在 world 里**：`getEntitiesOfClass(...).contains(player) == true`。
4. 但两条 X 向探针的 `HitShapeProbe.lastLocal == null`
   → 说明 mixin 的 `for (Entity candidate : level.getEntities(shooter, box, filter))`
   **没有产出任何 Player 候选**。

**下一步（按顺序做，每步只改一处）**：

```java
// 在 ProjectileUtilMixin 的循环前加计数，确认候选集
int n = 0;
for (Entity c : level.getEntities(shooter, box, filter)) { n++; ... }
HitShapeProbe.lastCandidateCount = n;   // 新增字段
```

同时打印 `player.isSpectator()`、`player.isAlive()`、`player.isRemoved()`。
**重点怀疑：FakePlayer 的 `isSpectator()`**——`Level.getEntities(except, box, predicate)`
内部用 `EntitySelector.NO_SPECTATORS`，若 FakePlayer 被判为 spectator 就会被静默过滤，
而 `getEntitiesOfClass` 不过滤，所以两者结果不同（这正是当前观察到的矛盾）。

若确认是 spectator：改用一个**真实 mob**（如 `Pig`）验证变换链路，或给 FakePlayer 构造时规避。
**不要**为了让断言变绿去改判据——判据本身（头端 HEAD / 脚端 BODY）是对的。

卧姿映射约定（勿改，已有单测）：
`站立(sx,sy,sz) → 趴姿(sx, 0.25−sz, sy−0.9)`；`yBodyRot=0` 时 yaw=180°，世界 **−Z** 是"头朝的方向"。

### 3.2 TaCZ 两条断言（`ServerSelfTest.taczChecks`）

```
FAIL TaCZ 静止玩家：中心射线不被误删
FAIL TaCZ 移动玩家：不被静止守卫误删
```

已知事实：TaCZ 的历史箱与实体 AABB 完全一致（`[0.2,100,0.2]->[0.8,101.8,0.8]`），
中心射线必然穿过却返回 null → `com.tacz.guns.util.EntityUtil.findEntityOnPath` 在
**候选筛选阶段**就排除了 FakePlayer。已试无效：`addFreshEntity`、`setGameMode(SURVIVAL)`、
手动喂 8 帧 `HitboxHelper.onPlayerTick`。

**下一步**：`javap -c com.tacz.guns.util.EntityUtil` 读 `findEntityOnPath` 的谓词
（看它用的是 `EntitySelector.NO_SPECTATORS` 还是自定义 `canHitEntity`），
或改用真实连接玩家（本机做不到）。**同样优先怀疑 spectator**——与 §3.1 可能是同一个根因。

---

## 4. TaCZ 的加载方法（踩了 5 次坑，别再重复）

`build.gradle` 里除了 `collabImplementation`，**必须**再加：

```gradle
modRuntimeOnly "maven.modrinth:timeless-and-classics-zero:1.2.0-hotfix"
```

原因：`collabImplementation` 只用于编译，运行期拿到的是**未重映射**的 jar（SRG 名 `f_9743_`），
在本开发环境（官方名）必然报 `@Shadow field f_9743_ was not located`。
FG6 的 `modRuntimeOnly` 会做 SRG→开发名重映射。

**错误做法（已证伪）**：
- 把 jar 直接放进 `run/server/mods/` → 不重映射，同样崩；
- 用 `curse.maven` 的 `-sources-` 分类器产物 → 那不是可加载的 mod；
- 用 `fg.deobf(...)` → FG6 没有 `fg` 属性（`Could not get unknown property 'fg'`）。

---

## 5. 验证纪律（本项目已因违反这些吃过 6 次亏）

1. **断言必须能区分"修复前/修复后"**。写不出会红的版本就不是断言。
2. **测试与产线必须同一构造路径**。曾出现测试用未 `reset()` 的 builder，测的几何与产线不同。
3. **对照项不能共用盲区**。yaw 要测 45°，不能只测 0/90（那两个角度下 `R(2θ)` 与 `R(θ)` 重合）。
4. **"两边都为 null 也算相等"是假通过的常见形态**。等值断言先独立确认一边非空。
5. **变异验证是唯一可靠验收方式**：把实现改坏，确认断言变红。
6. **测量必须有 sanity 断言**。性能曾报过 4 个互相矛盾的数
   （0.1167% JIT 消除 / 1.0080% 口径错 / 0.2363% 噪声 / −0.1240% 物理不可能）。
   可信测量 = ABAB 交替 + 大样本分位数 + "净增非负"断言。

---

## 6. 未开始 / 主动放弃

- **LR**（LesRaisins Tactical Equipements，github.com/LesRaisins-Studios/LesRaisins-Tactical-Equipements）：
  未开始。第一步：查它的子弹是否走 `ProjectileUtil`；不走则仿 `TaczEntityUtilMixin` 单列一个。
- **近战**：主动放弃。客户端 `Entity#pick` 选目标、服务端只校验距离；
  服务端改用形状会制造"打到模型却没伤害"——正是本项目要消灭的症状。若要动，必须两端一起改。

---

## 7. 文件地图

```
src/main/java/com/kinetic/mixin/ProjectileUtilMixin.java   原版投射物接管（核心，P0）
src/main/java/com/kinetic/mixin/TaczEntityUtilMixin.java   TaCZ 路径（已注册，静止守卫）
src/main/java/com/kinetic/hitbox/
    PerBoneBoxes.java      烘焙：bake / bakeClustered / bakePerCube
    HitRig.java            求交：raycastSegment(..., inflate) / contains / hitPart / hitT
    HitRigBuilder.java     构建 + reset()
    ProneTransform.java    站立↔趴姿（有单测）
    HitFrameTransform.java 世界↔局部（含 yaw+prone，有单测）
    BuiltinRig.java        从内置 2_steve 模型烘焙模板
    HitShapeProbe.java     自检探针：lastPart / lastProne / lastLocal / lastHit
    HitShapeToggle.java    运行时开关（仅供测量净成本）
src/main/java/com/kinetic/selftest/ServerSelfTest.java    服务器自检（40 条）
src/test/java/com/kinetic/hitbox/                          单元测试
docs/future/universal-hit-layer.md                         设计 + 验证账本
```

---

## 8. 交接检查清单

- [ ] `./gradlew test` 全绿（当前：应全绿，~1000 项）
- [ ] 服务器自检：**当前 FAIL=2**（卧姿分区），这是已知状态，不是环境问题
- [ ] 改任何判据前，先按 §5 做变异验证
- [ ] 不要把 `/tmp` 的 init 脚本当成仓库内容
- [ ] 提交前确认工作树干净、无残留 `runServer` 进程（`ps aux | grep forgeserveruserdev`）
