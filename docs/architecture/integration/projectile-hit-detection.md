# 投射物玩家命中形状

## 范围与入口

`ProjectileUtilMixin` 拦截 Minecraft `ProjectileUtil.getEntityHitResult(Level, Entity, Vec3, Vec3, AABB, Predicate, float)` 的实体窄相。该入口不按投射物实体种类分支，因此经此入口查询的原版投射物，以及复用该入口的模组投射物，共用同一处理。

这是直接实体命中路径，不是通用物理替换。候选收集仍由调用方传入的 sweep `box` 和 `filter` 决定。非玩家候选保留原版 `AABB.inflate(inflate).clip(start, end)`；姿态不支持的玩家候选也保留原版 AABB。通过支持门禁的玩家才进入逐立方体形状窄相。

TaCZ 不使用 `ProjectileUtil`，而是有自己的 `EntityUtil.getHitResult` 路径；该可选适配与版本边界单独记录在 [TaCZ 命中架构](tacz-hit-detection.md)。其他绕过 `ProjectileUtil` 的模组投射物也必须逐条确认命中 API，并另行接入，不能从本入口的覆盖推定其命中已被替换。

## 一次查询

```text
调用方 sweep box + filter
  → level.getEntities(shooter, box, filter)
  → 非玩家 / 不支持的玩家姿态：原版 inflated AABB clip
  → 支持的玩家姿态：世界线段转为玩家局部空间
  → HitRig bounds 早退，再做逐立方体求交
  → 局部命中点变回世界坐标，与其他候选统一取最近
```

支持姿态为站立，以及服务端 `Pose.SWIMMING`、非真实游泳且非鞘翅飞行时识别出的卧姿。朝向依据服务端 `yBodyRot`，转换使用渲染约定 `180 - yBodyRot`。卧姿额外应用 `ProneTransform`。当前形状由内置 `2_steve` 几何烘焙，尚未按玩家选中的模型、动画控制器或动态骨骼生成独立形状。

玩家物理 AABB 不再作为逐骨骼形状的窄相粗筛。站姿模型头顶及匍匐模型头脚都可能超出该 AABB；直接用它提前拒绝会把可见模型上的射线丢掉。形状自身的局部 bounds 已在 `HitRig.raycastSegment` 内先筛射线，再进入逐盒求交，因此远离形状的候选不必逐盒测试。`inflate` 仍传给形状求交，`HitRig` 按每个盒的半尺寸扩张，并沿用开区间入射点语义。

玩家姿态不受支持时，该候选沿用原版 AABB 窄相并继续参与统一的最近目标比较。形状构建失败或查询期间发生异常时，Mixin 不取消原方法，由 Minecraft 原版实现处理整次查询。非玩家命中与候选谓词继续采用原有职责。

## 验收证据

服务端 `ServerSelfTest.edgeGapChecks` 覆盖实体箱内但模型外的缝隙、`inflate`、正中命中、不同朝向、头顶超出物理 AABB、最近候选和姿态回退。`proneChecks` 断言卧姿头端命中 `HEAD`、脚端命中 `BODY`，并独立确认目标确实进入候选集且射线不与物理 AABB 相交。`crowdScenarioCheck` 在 64 个目标、8 条射线下测量实际 `ProjectileUtil` 调用路径。几何和变换细节见[玩家受击箱实验计划](../../future/hit-shape.md)，当前运行结果见[支持状态](../../status/support-and-verification.md)。
