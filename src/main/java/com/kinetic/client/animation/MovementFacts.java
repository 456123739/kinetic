package com.kinetic.client.animation;

import com.kinetic.capability.PlayerAnimatableCapability;
import com.kinetic.geckolib3.core.event.predicate.AnimationEvent;
import net.minecraft.world.entity.LivingEntity;

/**
 * 动画判据用的移动事实。
 *
 * <p>本机玩家可以直接信 {@link LivingEntity#isSprinting()}；**远端玩家不行**——
 * 别人看到的你走的是服务端同步来的状态，实战里会出现"本地已经站住、别人还看到原地跑"。
 * 远端一律改用 {@link MovementAnimationState#isMeasuredSprinting()}（逐 tick 位移测量），
 * 它和 {@code walkAnimation} 用同一份位移，停下当 tick 就归零。
 *
 * <p>这与 {@code AnimationRegister} 里 {@code fly} 规则的处理方式一致：
 * 远端读测量值，本地读实体自身状态。
 */
public final class MovementFacts {

    private MovementFacts() {
    }

    public static boolean isSprinting(LivingEntity entity, AnimationEvent<?> event) {
        if (event.getAnimatableEntity() instanceof PlayerAnimatableCapability cap
                && !cap.isLocalPlayer()) {
            return cap.getStateTracker().movementAnimationState().isMeasuredSprinting();
        }
        return entity.isSprinting();
    }
}
