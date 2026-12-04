# LesRaisins Tactical 投掷物命中形状

## 适用版本与入口

当前适配针对 LesRaisins Tactical `0.4.4`、Minecraft `1.20.1` Forge。该版本的 `ThrowableItemEntity.getHitResult` 会先做方块裁剪，再调用自己的静态 `getEntityHitResult(Level, Entity, Vec3, Vec3, AABB, Predicate)`。`GrenadeEntity`、`SmokeGrenadeEntity`、`StickyGrenadeEntity`、`StunGrenadeEntity` 和 `EffectCloudGrenadeEntity` 继承这一基类查询。

`LrThrowableItemEntityMixin` 在静态实体查询入口接管窄相，并复用[共享玩家形状查询](projectile-hit-detection.md)。原调用方给定的候选 `box` 和 `filter` 保持不变。LR 原版查询对各候选实体的 AABB 使用 `inflate(0.3)`，适配将同一膨胀量应用于玩家的逐盒形状。非玩家候选仍按 LR 的膨胀 AABB 求交。

## 回退与边界

姿态不受支持时，共享查询对该玩家使用其原 AABB。Mixin 不可用、形状构建失败或查询抛出异常时，取消注入，LR 原方法继续处理整次查询。方块优先级、投掷物运动、弹跳、伤害、爆炸和范围效果仍由 LR 负责。

本适配仅覆盖上述版本中继承此静态入口的 LR 投掷物玩家直接命中。它不代表对 LR 其他版本、其他模组自有命中 API、近战、爆炸范围伤害或通用实体物理的兼容承诺。产品边界见[视觉与玩法边界](../../product-decisions/decisions/visual-gameplay-boundary.md#bclr-throwable-player-model-hitbox)。

## 验收证据

服务器自检通过运行时反射调用 LR 实际入口，确认原 AABB 会接纳的形状缝隙射线被否决，模型中心射线仍然命中。Mixin 日志确认其已应用到 `ThrowableItemEntity`。该检查不替代双客户端投掷、真实伤害结算和完整弹跳/爆炸流程验证。当前自检与性能记录见[交接文档](../../future/HANDOVER.md)。
