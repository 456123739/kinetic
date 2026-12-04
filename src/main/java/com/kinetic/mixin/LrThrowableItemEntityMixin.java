package com.kinetic.mixin;

import com.kinetic.hitbox.HitShapeToggle;
import com.kinetic.hitbox.ProjectilePlayerHitQuery;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

import java.util.function.Predicate;

/** Adapts LesRaisins Tactical throwable entities that use their own entity-hit query. */
@Pseudo
@Mixin(targets = "me.xjqsh.lrtactical.entity.ThrowableItemEntity")
public class LrThrowableItemEntityMixin {

    @Inject(method = "getEntityHitResult(Lnet/minecraft/world/level/Level;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/Vec3;Lnet/minecraft/world/phys/AABB;Ljava/util/function/Predicate;)Lnet/minecraft/world/phys/EntityHitResult;",
            at = @At("HEAD"), cancellable = true, require = 0)
    private static void kinetic$shapeAwareHitResult(Level level, Entity projectile,
                                                    Vec3 start, Vec3 end, AABB box,
                                                    Predicate<Entity> filter,
                                                    CallbackInfoReturnable<EntityHitResult> cir) {
        if (HitShapeToggle.disabled) {
            return;
        }
        try {
            // LR 1.20.1 expands each target AABB by 0.3 before clipping the segment.
            cir.setReturnValue(ProjectilePlayerHitQuery.findEntityHitResult(
                    level, projectile, start, end, box, filter, 0.3f));
        } catch (Throwable ignored) {
            // Missing or incompatible optional mod code keeps its own hit query.
        }
    }
}
