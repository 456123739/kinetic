package com.kinetic.hitbox;

import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

import java.util.Optional;
import java.util.function.Predicate;

/** Shared player narrow phase for projectile adapters with a vanilla AABB query contract. */
public final class ProjectilePlayerHitQuery {

    public enum SupportedPose {
        UNSUPPORTED,
        STANDING,
        PRONE
    }

    private static RigTemplate template;
    private static boolean templateFailed;
    private static HitRig rig;
    private static double[] localStart;
    private static double[] localEnd;

    private ProjectilePlayerHitQuery() {
    }

    /**
     * Replaces the entity narrow phase while retaining the caller's candidate query and filter.
     * Unsupported player poses and non-player entities keep the vanilla AABB narrow phase.
     */
    public static EntityHitResult findEntityHitResult(Level level, Entity shooter,
                                                       Vec3 start, Vec3 end, AABB box,
                                                       Predicate<Entity> filter, float inflate) {
        boolean probe = HitShapeProbe.enabled;
        if (probe) {
            resetProbe();
        }

        Entity bestEntity = null;
        Vec3 bestHit = null;
        double bestDistance = Double.MAX_VALUE;

        for (Entity candidate : level.getEntities(shooter, box, filter)) {
            if (probe) {
                HitShapeProbe.lastCandidateCount++;
            }
            if (!(candidate instanceof Player player)) {
                Optional<Vec3> vanilla = candidate.getBoundingBox().inflate(inflate).clip(start, end);
                if (vanilla.isPresent()) {
                    double distance = start.distanceToSqr(vanilla.get());
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        bestEntity = candidate;
                        bestHit = vanilla.get();
                    }
                }
                continue;
            }

            SupportedPose pose = supportedPose(player);
            if (pose == SupportedPose.UNSUPPORTED) {
                Optional<Vec3> vanilla = player.getBoundingBox().inflate(inflate).clip(start, end);
                if (vanilla.isPresent()) {
                    double distance = start.distanceToSqr(vanilla.get());
                    if (distance < bestDistance) {
                        bestDistance = distance;
                        bestEntity = player;
                        bestHit = vanilla.get();
                    }
                }
                continue;
            }

            HitRig hitRig = raycastPlayer(player, pose, start, end, inflate, probe);
            if (hitRig == null) {
                continue;
            }
            double hitDistance = hitRig.hitT();
            double distance = hitDistance * hitDistance;
            if (distance < bestDistance) {
                bestDistance = distance;
                bestEntity = player;
                bestHit = worldHit(start, end, hitRig.hitFraction());
            }
        }

        return bestEntity == null ? null : new EntityHitResult(bestEntity, bestHit);
    }

    /** Classifies the player's server-visible pose against the baked hit shapes. */
    public static SupportedPose supportedPose(Player player) {
        if (player.getPose() == Pose.SWIMMING
                && !player.isSwimming()
                && !player.isFallFlying()) {
            return SupportedPose.PRONE;
        }
        if (matchesStanding(player)) {
            return SupportedPose.STANDING;
        }
        return SupportedPose.UNSUPPORTED;
    }

    /**
     * Tests a supported player against the shared cached shape.
     *
     * @return the hit rig for a hit, or {@code null} for a shape miss
     */
    public static HitRig raycastPlayer(Player player, SupportedPose pose,
                                      Vec3 start, Vec3 end, double inflate, boolean recordProbe) {
        if (pose == SupportedPose.UNSUPPORTED) {
            throw new IllegalArgumentException("Player pose has no matching hit shape");
        }
        if (!Double.isFinite(inflate)) {
            throw new IllegalArgumentException("Projectile inflate must be finite");
        }
        boolean prone = pose == SupportedPose.PRONE;

        HitRig hitRig = cachedRig();
        if (hitRig == null || !hitRig.isBuilt()) {
            throw new IllegalStateException("Built-in projectile hit shape is unavailable");
        }

        double playerX = player.getX();
        double playerY = player.getY();
        double playerZ = player.getZ();
        double yaw = Math.toRadians(180.0 - player.yBodyRot);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        double[] startLocal = scratchStart();
        double[] endLocal = scratchEnd();
        toLocal(start.x - playerX, start.y - playerY, start.z - playerZ,
                prone, cos, sin, startLocal);
        toLocal(end.x - playerX, end.y - playerY, end.z - playerZ,
                prone, cos, sin, endLocal);

        // 诊断：把变换后的局部射线记下来，便于和离线单测输入直接对比。
        com.kinetic.hitbox.HitShapeProbe.lastTransform = String.format(
                "local=(%.3f,%.3f,%.3f)->(%.3f,%.3f,%.3f) yaw=%.1f prone=%s",
                startLocal[0], startLocal[1], startLocal[2],
                endLocal[0], endLocal[1], endLocal[2], player.yBodyRot, prone);
        boolean hit = hitRig.raycastSegment(startLocal[0], startLocal[1], startLocal[2],
                endLocal[0], endLocal[1], endLocal[2], inflate);
        if (recordProbe) {
            HitShapeProbe.lastProne = prone;
            double[] lastLocal = HitShapeProbe.lastLocal;
            lastLocal[0] = startLocal[0];
            lastLocal[1] = startLocal[1];
            lastLocal[2] = startLocal[2];
            lastLocal[3] = endLocal[0];
            lastLocal[4] = endLocal[1];
            lastLocal[5] = endLocal[2];
            HitShapeProbe.lastHit = hit;
            HitShapeProbe.lastPart = hit ? hitRig.hitPart() : null;
        }
        return hit ? hitRig : null;
    }

    /**
     * 近战判定：攻击者视线射线是否覆盖目标的逐骨骼形状。
     *
     * <p>原版近战没有射线——客户端用 AABB 选中目标，服务端只校验距离。所以玩家会看到
     * "对着空气挥也掉血"（AABB 比模型大）。这里在服务端补一道形状校验：视线射线打不到
     * 目标的模型就不让这次攻击生效。
     *
     * <p>保守策略：姿态不支持、形状不可用、任何异常 → 返回 {@code true}（放行，保持原版行为）。
     * 只有明确测出"没打中模型"时才否决。
     */
    public static boolean meleeCovers(Player attacker, Player target) {
        SupportedPose pose = supportedPose(target);
        if (pose == SupportedPose.UNSUPPORTED) {
            return true;
        }
        HitRig hitRig = cachedRig();
        if (hitRig == null || !hitRig.isBuilt()) {
            return true;
        }
        Vec3 eye = attacker.getEyePosition();
        double reach = 3.0 + target.getBbWidth() * 0.5;
        Vec3 end = eye.add(attacker.getViewVector(1.0f).scale(reach));

        double[] startLocal = scratchStart();
        double[] endLocal = scratchEnd();
        double yaw = Math.toRadians(180.0 - target.yBodyRot);
        double cos = Math.cos(yaw);
        double sin = Math.sin(yaw);
        boolean prone = pose == SupportedPose.PRONE;
        toLocal(eye.x - target.getX(), eye.y - target.getY(), eye.z - target.getZ(),
                prone, cos, sin, startLocal);
        toLocal(end.x - target.getX(), end.y - target.getY(), end.z - target.getZ(),
                prone, cos, sin, endLocal);

        // 贴脸时眼睛可能已经在形状内部：原版 AABB.clip 对起点在内返回空，
        // 但近战不该因为"站得太近"判空——先看起点是否在形状内。
        if (hitRig.contains(startLocal[0], startLocal[1], startLocal[2])) {
            return true;
        }
        return hitRig.raycastSegment(startLocal[0], startLocal[1], startLocal[2],
                endLocal[0], endLocal[1], endLocal[2], 0.0);
    }

    /** Maps a hit fraction on the original world-space segment to its world hit position. */
    public static Vec3 worldHit(Vec3 start, Vec3 end, double fraction) {
        return new Vec3(
                start.x + (end.x - start.x) * fraction,
                start.y + (end.y - start.y) * fraction,
                start.z + (end.z - start.z) * fraction);
    }

    /** Cached immutable-pose shape shared by the supported projectile adapters. */
    public static HitRig cachedRig() {
        if (templateFailed) {
            return null;
        }
        if (rig == null) {
            if (template == null) {
                template = BuiltinRig.baked();
                if (template == null) {
                    templateFailed = true;
                    return null;
                }
            }
            HitRigBuilder builder = new HitRigBuilder(template);
            builder.reset();
            rig = builder.rebuild();
            if (!rig.isBuilt()) {
                rig = null;
                templateFailed = true;
            }
        }
        return rig;
    }

    private static boolean matchesStanding(Player player) {
        return Math.abs(player.getBbHeight() - 1.8D) < 0.01D
                && !player.isPassenger()
                && !player.isSwimming()
                && !player.isFallFlying()
                && player.getPose() == Pose.STANDING;
    }

    private static void resetProbe() {
        HitShapeProbe.lastCandidateCount = 0;
        HitShapeProbe.lastPart = null;
        HitShapeProbe.lastProne = false;
        HitShapeProbe.lastHit = false;
    }

    private static double[] scratchStart() {
        if (localStart == null) {
            localStart = new double[3];
            localEnd = new double[3];
        }
        return localStart;
    }

    private static double[] scratchEnd() {
        scratchStart();
        return localEnd;
    }

    private static void toLocal(double x, double y, double z, boolean prone,
                                double cos, double sin, double[] out) {
        double localX = x * cos - z * sin;
        double localZ = x * sin + z * cos;
        if (!prone) {
            out[0] = localX;
            out[1] = y;
            out[2] = localZ;
            return;
        }
        ProneTransform.proneToStanding(localX, y, localZ, out);
    }
}
