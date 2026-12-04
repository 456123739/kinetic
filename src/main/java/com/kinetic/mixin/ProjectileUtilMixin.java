package com.kinetic.mixin;

import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.HitShapeProbe;
import com.kinetic.hitbox.HitShapeToggle;
import com.kinetic.hitbox.ProjectilePlayerHitQuery;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.Optional;
import java.util.function.Predicate;

/** Replaces only the player clip in Minecraft's shared projectile narrow phase. */
@Mixin(net.minecraft.world.entity.projectile.ProjectileUtil.class)
public class ProjectileUtilMixin {

    @Unique
    private static Entity kinetic$bestShapeEntity;
    @Unique
    private static Vec3 kinetic$bestShapeHit;
    @Unique
    private static double kinetic$bestShapeDistance;

    private static final String TARGET_METHOD =
            "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;"
                    + "Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;"
                    + "Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;F)"
                    + "Lnet/minecraft/world/phys/EntityHitResult;";

    @Inject(method = TARGET_METHOD, at = @At("HEAD"))
    private static void kinetic$resetQueryState(Level level, Entity shooter, Vec3 start, Vec3 end,
                                                AABB box, Predicate<Entity> filter, float inflate,
                                                CallbackInfoReturnable<EntityHitResult> cir) {
        kinetic$bestShapeEntity = null;
        kinetic$bestShapeHit = null;
        kinetic$bestShapeDistance = Double.MAX_VALUE;
        if (HitShapeProbe.enabled) {
            HitShapeProbe.lastCandidateCount = 0;
            HitShapeProbe.lastPart = null;
            HitShapeProbe.lastProne = false;
            HitShapeProbe.lastHit = false;
        }
    }

    @WrapOperation(method = TARGET_METHOD,
            at = @At(value = "INVOKE",
                    target = "Lnet/minecraft/world/phys/AABB;clip(Lnet/minecraft/world/phys/Vec3;"
                            + "Lnet/minecraft/world/phys/Vec3;)Ljava/util/Optional;"))
    private static Optional<Vec3> kinetic$clipPlayerShape(AABB inflatedBounds, Vec3 start, Vec3 end,
                                                          Operation<Optional<Vec3>> original,
                                                          @Local(ordinal = 2) Entity candidate,
                                                          @Local(argsOnly = true, ordinal = 0) float inflate) {
        boolean probe = HitShapeProbe.enabled;
        if (probe) {
            HitShapeProbe.lastCandidateCount++;
        }
        if (HitShapeToggle.disabled || !(candidate instanceof Player player)) {
            return original.call(inflatedBounds, start, end);
        }

        ProjectilePlayerHitQuery.SupportedPose pose = ProjectilePlayerHitQuery.supportedPose(player);
        if (pose == ProjectilePlayerHitQuery.SupportedPose.UNSUPPORTED) {
            return original.call(inflatedBounds, start, end);
        }
        try {
            HitRig rig = ProjectilePlayerHitQuery.raycastPlayer(
                    player, pose, start, end, inflate, probe);
            if (rig == null) {
                return Optional.empty();
            }
            Vec3 hit = ProjectilePlayerHitQuery.worldHit(start, end, rig.hitFraction());
            double distance = start.distanceToSqr(hit);
            if (distance < kinetic$bestShapeDistance) {
                kinetic$bestShapeEntity = player;
                kinetic$bestShapeHit = hit;
                kinetic$bestShapeDistance = distance;
            }
            return Optional.of(hit);
        } catch (Throwable ignored) {
            // An unavailable shape leaves the caller's AABB narrow phase in control.
            return original.call(inflatedBounds, start, end);
        }
    }

    @WrapOperation(method = TARGET_METHOD,
            at = @At(value = "NEW", target = "net/minecraft/world/phys/EntityHitResult"))
    private static EntityHitResult kinetic$preserveShapeHitPosition(
            Entity entity, Operation<EntityHitResult> original) {
        EntityHitResult result = entity == kinetic$bestShapeEntity && kinetic$bestShapeHit != null
                ? new EntityHitResult(entity, kinetic$bestShapeHit)
                : original.call(entity);
        kinetic$bestShapeEntity = null;
        kinetic$bestShapeHit = null;
        kinetic$bestShapeDistance = Double.MAX_VALUE;
        return result;
    }
}
