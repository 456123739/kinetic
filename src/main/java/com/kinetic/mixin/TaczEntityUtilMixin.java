package com.kinetic.mixin;

import com.kinetic.hitbox.HitPart;
import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitShapeProbe;
import com.kinetic.hitbox.HitShapeToggle;
import com.kinetic.hitbox.ProjectilePlayerHitQuery;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.Projectile;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;

/**
 * TaCZ 枪弹的窄相位：用逐骨骼形状**替换** AABB 判定。
 *
 * <p>注入点是公开的 {@code EntityUtil.findEntityOnPath}（TAIL）。
 * 实测 {@code getHitResult}（protected）虽然签名匹配却注入不生效，而本方法可以——
 * 这是用探针验证过的（注入计数 0 vs 1000）。
 *
 * <p>替换语义：
 * <ul>
 *   <li>TaCZ 返回 null，但形状覆盖某个玩家 → 补一个命中（找回 AABB 漏掉的头顶/手臂/趴下腿）；</li>
 *   <li>TaCZ 返回了玩家，但形状不覆盖 → 否决（去掉 AABB 多出来的命中）。</li>
 * </ul>
 * 姿态不支持、结果类型构造失败、任何异常 → 保持 TaCZ 原结果。
 */
@Pseudo
@Mixin(targets = "com.tacz.guns.util.EntityUtil")
public class TaczEntityUtilMixin {

    private static Constructor<?> kinetic$ctor;
    private static Method kinetic$getEntity;
    private static Method kinetic$getHitPos;
    private static boolean kinetic$reflectFailed;

    @Inject(method = "findEntityOnPath", at = @At("TAIL"), cancellable = true, require = 0, remap = false)
    private static void kinetic$shapePhase(Projectile projectile, Vec3 start, Vec3 end,
                                           CallbackInfoReturnable<Object> cir) {
        if (HitShapeToggle.disabled) {
            return;
        }
        try {
            Object original = cir.getReturnValue();
            boolean probe = HitShapeProbe.enabled;
            Entity probeEntity = null;
            if (probe) {
                probeEntity = original != null ? kinetic$entityOf(original) : null;
                HitShapeProbe.lastBranch = (original != null ? "orig-hit" : "orig-null")
                        + (probeEntity instanceof Player probePlayer
                                ? "/pose=" + ProjectilePlayerHitQuery.supportedPose(probePlayer)
                                        + "/yaw=" + probePlayer.yBodyRot
                                : "");
            }
            if (original != null) {
                Entity hit = kinetic$entityOf(original);
                if (hit instanceof Player player) {
                    var pose = ProjectilePlayerHitQuery.supportedPose(player);
                    if (pose != ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED
                            && kinetic$stationary(player)) {
                        HitRig vetoRig = ProjectilePlayerHitQuery.raycastPlayer(player,
                                pose, start, end, 0.0, false);
                    if (probe) {
                        HitShapeProbe.lastBranch += vetoRig == null ? "/veto" : "/keep";
                    }
                    if (vetoRig == null) {
                        cir.setReturnValue(null);
                    }
                    }
                }
                return;
            }

            // 原结果为 null：形状可能覆盖 AABB 打不到的部位（头顶上沿、外手臂、趴下腿）。
            // 候选集合与 TaCZ 完全一致；只有这条分支才需要构造扫描盒。
            AABB box = kinetic$candidateBox(projectile);
            Entity best = null;
            double bestFraction = 0.0;
            boolean bestHead = false;
            double bestDist = Double.MAX_VALUE;
            Entity owner = projectile.getOwner();
            if (probe) {
                HitShapeProbe.lastCandidateCount++;
            }
            // getEntitiesOfClass(Player)：先按类型剪枝，非玩家不进谓词（比 getEntities+e->true 便宜）。
            for (Entity candidate : projectile.level().getEntitiesOfClass(Player.class, box,
                    e -> kinetic$canHit(owner, e))) {
                if (!(candidate instanceof Player player)) {
                    continue;
                }
                var pose = ProjectilePlayerHitQuery.supportedPose(player);
                if (pose == ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED) {
                    continue;
                }
                HitRig rig = ProjectilePlayerHitQuery.raycastPlayer(player, pose, start, end, 0.0, false);
                if (rig == null) {
                    continue;
                }
                if (probe) {
                    HitShapeProbe.lastBranch = "cand/pose=" + pose + "/yaw=" + player.yBodyRot
                            + "/t=" + String.format("%.3f", rig.hitT())
                            + "/part=" + rig.hitPart()
                            + "/pos=" + player.getX() + "," + player.getY() + "," + player.getZ();
                }
                double d = rig.hitT();
                if (d < bestDist) {
                    bestDist = d;
                    best = player;
                    bestFraction = rig.hitFraction();
                    bestHead = rig.hitPart() == HitPart.HEAD;
                }
            }
            if (probe) {
                HitShapeProbe.lastBranch += (best != null ? "/add-hit" : "/add-none");
            }
            if (best != null) {
                Constructor<?> ctor = kinetic$constructor();
                if (ctor != null) {
                    cir.setReturnValue(ctor.newInstance(best,
                            ProjectilePlayerHitQuery.worldHit(start, end, bestFraction), bestHead));
                }
            }
        } catch (Exception t) {
            // 只吞异常，不吞 Error：CancellationException 这类编程错误以前被 catch(Throwable)
            // 藏了起来（表现为"什么都没发生"）。Error 必须抛出去。
            kinetic$warnOnce("single-target shape phase", t);
            HitShapeProbe.lastError = t.toString();
        }
    }

    /**
     * 多目标路径（`pierce > 1 && !explosion` 的穿透枪走这条）。
     *
     * <p>TaCZ 返回的是 {@code ArrayList<EntityResult>}，语义是"这一发会依次结算这些目标"。
     * 我们做两件事，与单目标路径同构：
     * <ul>
     *   <li>否决：表里已有的玩家、静止、形状打不到 → 从表里删掉；</li>
     *   <li>补命中：在**同一个候选盒**里找形状能打到、但表里没有的玩家 → 追加。</li>
     * </ul>
     * 发生补命中且结果多于一项时，按命中点到射线起点的距离稳定排序（与 TaCZ 伤害循环的
     * 最近优先口径一致）；没有补命中时保留 TaCZ 原表序。重复实体只在表里去重一次，
     * 排序只改变结算顺序，不增删原结果。
     */
    @Inject(method = "findEntitiesOnPath", at = @At("TAIL"), cancellable = true, require = 0, remap = false)
    private static void kinetic$shapePhaseMulti(Projectile projectile, Vec3 start, Vec3 end,
                                                CallbackInfoReturnable<List<?>> cir) {
        if (HitShapeToggle.disabled) {
            return;
        }
        try {
            List<?> results = cir.getReturnValue();
            if (results == null) {
                return;
            }
            boolean probe = HitShapeProbe.enabled;
            Constructor<?> ctor = kinetic$constructor();
            if (ctor == null) {
                kinetic$warnOnce("resolve EntityResult constructor",
                        new IllegalStateException("EntityResult constructor unavailable"));
                return;
            }
            // 复制一份再改：原表可能是不可变列表（TaCZ 的单目标路径就返回 Collections.singletonList），
            // 原地 remove/add 遇上不可变列表会抛 UOE，而已做的否决会留在调用方的表里（半改状态）。
            List<Object> work = new ArrayList<>(results.size() + 4);
            java.util.Set<Entity> present = new java.util.HashSet<>();
            // 单次遍历同时完成 present、复制与否决：不再为同一结果反射两次、重复判姿态。
            for (Object result : results) {
                Entity entity = kinetic$entityOf(result);
                if (entity == null) {
                    continue;
                }
                // present 必须在否决前记录，否则被否决的玩家又会被补回来。
                present.add(entity);
                if (entity instanceof Player player) {
                    var pose = ProjectilePlayerHitQuery.supportedPose(player);
                    if (pose != ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED
                            && kinetic$stationary(player)
                            && kinetic$shapeHit(player, pose, start, end) == null) {
                        continue;
                    }
                }
                work.add(result);
            }
            int kept = work.size();
            // 补命中
            int added = 0;
            Entity owner = projectile.getOwner();
            if (ctor != null) {
                for (Player player : projectile.level().getEntitiesOfClass(Player.class,
                        kinetic$candidateBox(projectile), e -> kinetic$canHit(owner, e))) {
                    if (present.contains(player)) {
                        continue;
                    }
                    var pose = ProjectilePlayerHitQuery.supportedPose(player);
                    if (pose == ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED) {
                        continue;
                    }
                    HitRig rig = kinetic$shapeHit(player, pose, start, end);
                    if (rig == null) {
                        continue;
                    }
                    try {
                        work.add(ctor.newInstance(player,
                                ProjectilePlayerHitQuery.worldHit(start, end, rig.hitFraction()),
                                rig.hitPart() == HitPart.HEAD));
                        added++;
                    } catch (Exception failure) {
                        // 尚未 setReturnValue：保留 TaCZ 原表，不提交否决或部分新增。
                        kinetic$warnOnce("construct EntityResult", failure);
                        return;
                    }
                }
            }
            if (added > 0 && work.size() > 1) {
                // 0/1 个结果天然有序：不建距离表、不反射读命中点、不进入排序器。
                // TaCZ 的伤害循环按 hitVec 到起点的距离做部分选择排序，只会取最近的 pierce 个。
                // 所以这里显式按距离排好：既符合它自己的排序口径，也让"补进来的近目标"能正确进入伤害窗口。
                // 先算一次距离再排：比较器里反复反射太贵。
                java.util.Map<Object, Double> dist = new java.util.IdentityHashMap<>();
                for (Object result : work) {
                    dist.put(result, start.distanceToSqr(kinetic$hitPos(result)));
                }
                work.sort((a, b) -> Double.compare(dist.get(a), dist.get(b)));
            }
            if (probe) {
                HitShapeProbe.lastBranch = "multi/kept=" + kept + "/added=" + added
                        + "/total=" + work.size();
            }
            if (added > 0 || work.size() != results.size()) {
                cir.setReturnValue(work);
            }
        } catch (Exception t) {
            kinetic$warnOnce("multi-target shape phase", t);
            HitShapeProbe.lastError = t.toString();
        }
    }

    /** 结果里的命中点（EntityResult#getHitPos）。 */
    private static Vec3 kinetic$hitPos(Object result) {
        try {
            if (kinetic$getHitPos == null
                    || !kinetic$getHitPos.getDeclaringClass().isAssignableFrom(result.getClass())) {
                kinetic$getHitPos = result.getClass().getMethod("getHitPos");
            }
            return (Vec3) kinetic$getHitPos.invoke(result);
        } catch (Exception t) {
            kinetic$warnOnce("read EntityResult#getHitPos", t);
            throw new IllegalStateException("Cannot read TaCZ hit position", t);
        }
    }

    private static boolean kinetic$warned;

    /** 只告警一次：失败在 require=0 下是静默的，不告警等于功能悄悄消失。 */
    private static void kinetic$warnOnce(String what, Exception failure) {
        HitShapeProbe.lastError = failure.toString();
        if (!kinetic$warned) {
            kinetic$warned = true;
            org.apache.logging.log4j.LogManager.getLogger("kinetic").warn(
                    "[KINETIC] TaCZ shape phase failed at {} — hit shapes are inactive for TaCZ",
                    what, failure);
        }
    }

    /** TaCZ 的候选盒：`bullet.getBoundingBox().expandTowards(delta).inflate(1.0)`（字节码核对过）。 */
    private static AABB kinetic$candidateBox(Projectile projectile) {
        return projectile.getBoundingBox()
                .expandTowards(projectile.getDeltaMovement()).inflate(1.0);
    }

    /** 形状窄相；姿态不支持时返回 null（调用方需先判 supportedPose）。 */
    private static HitRig kinetic$shapeHit(Player player,
                                           ProjectilePlayerHitQuery.SupportedPose pose,
                                           Vec3 start, Vec3 end) {
        return ProjectilePlayerHitQuery.raycastPlayer(player, pose, start, end, 0.0, false);
    }

    /**
     * 补命中必须遵守原版/TaCZ 的目标过滤，否则会打队友、打旁观、打尸体、打自己。
     *
     * <p>TaCZ 的候选收集用 {@code PROJECTILE_TARGETS}（存活、非旁观、可拾取），
     * 窄相里再叠一层队伍友伤与忽略名单。这里用原版公开谓词 + {@code canHarmPlayer} 复刻，
     * 不碰 TaCZ 内部方法。
     */
    private static boolean kinetic$canHit(Entity owner, Entity candidate) {
        // canBeHitByProjectile() 只是 isAlive() && isPickable()，**不排除旁观**——
        // LivingEntity.isPickable() 仅表示"未移除"。TaCZ 自己的 PROJECTILE_TARGETS 排除旁观，
        // 不补这一条，旁观者会吃掉穿透弹的 pierce 配额。
        if (!candidate.canBeHitByProjectile() || candidate.isSpectator()) {
            return false;
        }
        if (owner == candidate) {
            return false;
        }
        if (owner != null && candidate.isPassengerOfSameVehicle(owner)) {
            return false;
        }
        return !(owner instanceof Player shooterPlayer)
                || !(candidate instanceof Player target)
                || shooterPlayer.canHarmPlayer(target);
    }

    /**
     * 否决权的"静止守卫"。
     *
     * <p>TaCZ 的窄相用 {@code HitboxHelper} 的历史 AABB 队列做延迟补偿；玩家在移动时，
     * 历史盒与"当前姿态的形状"必然错位。此时用当前形状去否决，会把合法命中删掉，
     * 玩家看到的是"明明打中了却不掉血"——比原来的假命中更糟。
     *
     * <p>所以只在目标基本静止（水平速度 &lt; 0.01 格/tick）时行使否决权。
     * 补命中（AABB 漏、模型覆盖）不受此限：那条路径不会删掉任何已有的命中。
     */
    private static boolean kinetic$stationary(Player player) {
        return player.getDeltaMovement().horizontalDistanceSqr() < 1.0E-4;
    }

    private static Entity kinetic$entityOf(Object result) {
        if (result == null) {
            return null;
        }
        try {
            if (kinetic$getEntity == null
                    || !kinetic$getEntity.getDeclaringClass().isAssignableFrom(result.getClass())) {
                kinetic$getEntity = result.getClass().getMethod("getEntity");
            }
            return (Entity) kinetic$getEntity.invoke(result);
        } catch (Exception t) {
            kinetic$warnOnce("read EntityResult#getEntity", t);
            throw new IllegalStateException("Cannot read TaCZ result entity", t);
        }
    }

    private static Constructor<?> kinetic$constructor() {
        if (kinetic$reflectFailed) {
            return null;
        }
        if (kinetic$ctor == null) {
            try {
                Class<?> type = Class.forName("com.tacz.guns.entity.EntityKineticBullet$EntityResult");
                kinetic$ctor = type.getConstructor(Entity.class, Vec3.class, boolean.class);
            } catch (Throwable t) {
                kinetic$reflectFailed = true;
                kinetic$warnOnce("resolve EntityResult constructor", new IllegalStateException(t));
                return null;
            }
        }
        return kinetic$ctor;
    }
}
