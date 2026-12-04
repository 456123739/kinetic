# 投射物玩家命中形状

## 范围与入口

`ProjectileUtilMixin` 在 Minecraft `ProjectileUtil.getEntityHitResult(Level, Entity, Vec3, Vec3, AABB, Predicate, float)` 内包装每个候选实体的 `AABB.clip`。该入口不按投射物实体种类分支，因此经此入口查询的原版投射物，以及复用该入口的模组投射物，共用同一处理。包装只替换受支持玩家的窄相，不接管调用方候选循环，也允许同一方法上的其他模组注入继续工作。

这是直接实体命中路径，不是通用物理替换。候选收集仍由调用方传入的 sweep `box` 和 `filter` 决定。非玩家候选与姿态不支持的玩家候选仍对调用方已经膨胀的 AABB 执行原版 `clip`；通过支持门禁的玩家才进入逐立方体形状窄相。形状查询异常时仅当前玩家候选退回其原 AABB clip，候选排序和方法其余流程继续由原调用方完成。

TaCZ 不使用 `ProjectileUtil`，而是有自己的 `EntityUtil.getHitResult` 路径；该可选适配与版本边界单独记录在 [TaCZ 命中架构](tacz-hit-detection.md)。LesRaisins Tactical `0.4.4` 也使用自己的投掷物实体查询，版本边界与验证见[LR 投掷物命中架构](lr-throwable-hit-detection.md)。其他绕过 `ProjectileUtil` 的模组投射物仍须逐条确认命中 API 并另行接入。

## 一次查询

```text
调用方 sweep box + filter
  → level.getEntities(shooter, box, filter)
  → 非玩家 / 不支持的玩家姿态：原版 inflated AABB clip
  → 支持的玩家姿态：世界线段转为玩家局部空间
  → HitRig bounds 早退，再做逐立方体求交
  → 命中交点变回世界坐标，并保留在 EntityHitResult
  → 其他候选按原调用方逻辑统一取最近
```

支持姿态为站立，以及服务端 `Pose.SWIMMING`、非真实游泳且非鞘翅飞行时识别出的卧姿。朝向依据服务端 `yBodyRot`，转换使用渲染约定 `180 - yBodyRot`。卧姿额外应用 `ProneTransform`。当前形状由内置 `2_steve` 几何烘焙，尚未按玩家选中的模型、动画控制器或动态骨骼生成独立形状。

玩家物理 AABB 不再作为逐骨骼形状的窄相粗筛。站姿模型头顶及匍匐模型头脚都可能超出该 AABB；直接用它提前拒绝会把可见模型上的射线丢掉。形状自身的局部 bounds 已在 `HitRig.raycastSegment` 内先筛射线，再进入逐盒求交，因此远离形状的候选不必逐盒测试。`inflate` 仍传给形状求交，`HitRig` 按每个盒的半尺寸扩张，并沿用开区间入射点语义。

玩家姿态不受支持时，该候选沿用原版 AABB 窄相并继续参与统一的最近目标比较。形状查询异常时，当前候选沿用已膨胀的原版 AABB clip。玩家形状命中点仍返回实际线段交点。非玩家命中与候选谓词继续采用原有职责。

## 验收证据

服务端 `ServerSelfTest.edgeGapChecks` 覆盖实体箱内但模型外的缝隙、`inflate`、正中命中、不同朝向、头顶超出物理 AABB、最近候选和姿态回退。`proneChecks` 断言卧姿头端命中 `HEAD`、脚端命中 `BODY`，并独立确认目标确实进入候选集且射线不与物理 AABB 相交。`crowdScenarioCheck` 在 64 个目标、8 条射线下测量实际 `ProjectileUtil` 调用路径。几何和变换细节见[玩家受击箱实验计划](../../future/hit-shape.md)，当前运行结果见[支持状态](../../status/support-and-verification.md)。
