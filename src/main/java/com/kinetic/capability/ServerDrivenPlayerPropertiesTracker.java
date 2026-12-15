package com.kinetic.capability;

import com.kinetic.event.LivingShieldBlockEvent;
import com.kinetic.network.forge.PlayerStateHandler;
import com.kinetic.proto.network.AnimationState;
import com.kinetic.proto.network.EffectState;
import com.kinetic.proto.network.EffectStateSet;
import com.kinetic.proto.network.GameplayState;
import com.kinetic.proto.network.MolangVariable;
import com.kinetic.proto.network.PlayerStateUpdate;
import com.kinetic.proto.network.RoamingState;
import com.kinetic.util.TokenBucket;
import it.unimi.dsi.fastutil.objects.Object2FloatMap;
import it.unimi.dsi.fastutil.objects.Object2FloatOpenHashMap;
import it.unimi.dsi.fastutil.objects.Object2IntOpenHashMap;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.effect.MobEffect;
import org.apache.commons.lang3.StringUtils;

public final class ServerDrivenPlayerPropertiesTracker {
    private TokenBucket rateLimiter;
    private boolean lowBandwidth;
    private GameplayState pendingGameplay =
            GameplayState.newBuilder().build();
    private final Object2IntOpenHashMap<MobEffect> pendingEffects = new Object2IntOpenHashMap<>();
    private AnimationState pendingAnimation;
    private int pendingRoamingKey;
    private final Object2FloatOpenHashMap<String> pendingRoaming = new Object2FloatOpenHashMap<>();
    /** 最近一次已经交给广播层的 Roaming 基线；只用于精确去重，不参与权威状态裁决。 */
    private int sentRoamingKey;
    private final Object2FloatOpenHashMap<String> sentRoaming = new Object2FloatOpenHashMap<>();

    private int expLevel = -1;
    private boolean fly;
    private int health = -1;
    private int maxHealth = -1;
    private int foodLevel = -1;
    private final QuantizedMovementState movement = new QuantizedMovementState();
    private boolean inShieldBlockCooldown;
    private String extraAnimation = "";

    public ServerDrivenPlayerPropertiesTracker() {
        setLowBandwidth(false);
    }

    public void setLowBandwidth(boolean value) {
        if (value != lowBandwidth || rateLimiter == null) {
            lowBandwidth = value;
            rateLimiter = value ? new TokenBucket(3, 3) : new TokenBucket(4, 7);
        }
    }

    public void tick(ServerPlayer player, boolean sync, boolean lowBandwidthUsage) {
        setLowBandwidth(lowBandwidthUsage);
        if (!sync) {
            clearPending();
        }
        if (expLevel != player.experienceLevel) {
            expLevel = player.experienceLevel;
            if (sync) pendingGameplay = pendingGameplay.withExperienceLevel(expLevel);
        }
        if (fly != player.getAbilities().flying) {
            fly = player.getAbilities().flying;
            if (sync) pendingGameplay = pendingGameplay.withFlying(fly);
        }
        if (health != (int) player.getHealth()) {
            health = (int) player.getHealth();
            if (sync) pendingGameplay = pendingGameplay.withHealth(health);
        }
        if (maxHealth != (int) player.getMaxHealth()) {
            maxHealth = (int) player.getMaxHealth();
            if (sync) pendingGameplay = pendingGameplay.withMaxHealth(maxHealth);
        }
        if (foodLevel != player.getFoodData().getFoodLevel()) {
            foodLevel = player.getFoodData().getFoodLevel();
            if (sync) pendingGameplay = pendingGameplay.withFoodLevel(foodLevel);
        }
        var movementChanges = movement.observe(player.xxa, player.yya, player.zza);
        if (sync) {
            if (movementChanges.xChanged()) {
                pendingGameplay = pendingGameplay.withMoveXQ7(movementChanges.x());
            }
            if (movementChanges.yChanged()) {
                pendingGameplay = pendingGameplay.withMoveYQ7(movementChanges.y());
            }
            if (movementChanges.zChanged()) {
                pendingGameplay = pendingGameplay.withMoveZQ7(movementChanges.z());
            }
        }
        var cooldown = LivingShieldBlockEvent.inShieldBlockCooldown(player);
        if (inShieldBlockCooldown != cooldown) {
            inShieldBlockCooldown = cooldown;
            if (sync) pendingGameplay = pendingGameplay.withShieldCooldown(cooldown);
        }
        if (sync) {
            broadcastPending(player);
        }
    }

    public void addEffect(ServerPlayer player, MobEffect effect, int level) {
        pendingEffects.put(effect, level);
        broadcastPending(player);
    }

    public void removeEffect(ServerPlayer player, MobEffect effect) {
        pendingEffects.put(effect, 0);
        broadcastPending(player);
    }

    public void setExtraAnimation(ServerPlayer player, boolean sync, String animation) {
        if (StringUtils.isEmpty(animation) && StringUtils.isEmpty(extraAnimation)) {
            return;
        }
        // 同一个动画 ID 再播一次是**重新触发**：客户端会 indicateReload()。
        // 它不是可去重的状态观察，绝不能为了省包在这里按 ID 去重。
        extraAnimation = animation;
        if (sync) {
            pendingAnimation = (animation.isEmpty()
                    ? AnimationState.newBuilder()
                            .setStopped(true)
                    : AnimationState.newBuilder()
                            .setAnimationId(animation)).build();
            broadcastPending(player);
        } else {
            pendingAnimation = null;
        }
    }

    public void acceptClientAnimation(String animation) {
        extraAnimation = animation;
        pendingAnimation = null;
    }

    public void updateMolangVars(ServerPlayer player, boolean sync, int modelKey,
                                 Object2FloatMap<String> variables) {
        if (lowBandwidth || !sync) {
            return;
        }
        if (pendingRoamingKey != modelKey) {
            pendingRoamingKey = modelKey;
            pendingRoaming.clear();
        }
        if (sentRoamingKey != modelKey) {
            sentRoamingKey = modelKey;
            sentRoaming.clear();
        }
        // wire 值仍是原始 F32：只跳过与已发基线逐位相等的项，不量化、不延迟、不丢真实变化。
        for (var entry : variables.object2FloatEntrySet()) {
            String name = entry.getKey();
            float value = entry.getFloatValue();
            if (!sentRoaming.containsKey(name)
                    || Float.floatToIntBits(sentRoaming.getFloat(name)) != Float.floatToIntBits(value)) {
                pendingRoaming.put(name, value);
            } else {
                // ABA：未发出的 A→B 若又回到已发送的 A，必须取消 B，不能过窗口发旧值。
                pendingRoaming.remove(name);
            }
        }
        broadcastPending(player);
    }

    /** 客户端报告已被独立下行转发；只清掉重复 pending，不在投递前推进已发送基线。 */
    public void acceptClientRoaming() {
        pendingRoaming.clear();
        pendingRoamingKey = 0;
    }

    /** 客户端 DELTA 已成功交给广播层：合并去重基线，供下一次服务端采样使用。 */
    public void noteClientRoamingDelivered(int modelKey, Object2FloatMap<String> variables) {
        if (sentRoamingKey != modelKey) {
            sentRoaming.clear();
        }
        sentRoamingKey = modelKey;
        sentRoaming.putAll(variables);
    }

    /** FULL 已包含整个命名空间：后续 DELTA 只携带相对这份基线的真实变化。 */
    public void noteFullRoaming(int modelKey, Object2FloatMap<String> variables) {
        sentRoamingKey = modelKey;
        sentRoaming.clear();
        sentRoaming.putAll(variables);
    }

    public void populateFull(
            PlayerStateUpdate.Builder update,
            ServerPlayer player) {
        var gameplay = GameplayState.newBuilder()
                .setFlying(player.getAbilities().flying)
                .setExperienceLevel(player.experienceLevel)
                .setFoodLevel(player.getFoodData().getFoodLevel())
                .setHealth((int) player.getHealth())
                .setMaxHealth((int) player.getMaxHealth())
                .setMoveXQ7(QuantizedMovementState.quantize(player.xxa))
                .setMoveYQ7(QuantizedMovementState.quantize(player.yya))
                .setMoveZQ7(QuantizedMovementState.quantize(player.zza))
                .setShieldCooldown(LivingShieldBlockEvent.inShieldBlockCooldown(player))
                .build();
        update.setGameplay(gameplay);

        var effects = EffectStateSet.newBuilder();
        for (var instance : player.getActiveEffects()) {
            var key = BuiltInRegistries.MOB_EFFECT.getKey(instance.getEffect());
            if (key != null) {
                effects.addEffects(EffectState.newBuilder()
                        .setEffectId(key.toString())
                        .setLevel(instance.getAmplifier() + 1)
                        .build());
            }
        }
        update.setEffects(effects.build());
        update.setAnimation(extraAnimation.isEmpty()
                ? AnimationState.newBuilder()
                        .setStopped(true).build()
                : AnimationState.newBuilder()
                        .setAnimationId(extraAnimation).build());
    }

    private void broadcastPending(ServerPlayer player) {
        if (!hasPending()) {
            return;
        }
        var update = PlayerStateHandler.newDelta(player.getId());
        if (pendingGameplay.getSerializedSize() != 0) {
            update.setGameplay(pendingGameplay);
        }
        if (!pendingEffects.isEmpty()) {
            var effects = EffectStateSet.newBuilder();
            pendingEffects.object2IntEntrySet().fastForEach(entry -> {
                var key = BuiltInRegistries.MOB_EFFECT.getKey(entry.getKey());
                if (key != null) {
                    effects.addEffects(EffectState.newBuilder()
                            .setEffectId(key.toString())
                            .setLevel(entry.getIntValue())
                            .build());
                }
            });
            update.setEffects(effects.build());
        }
        if (pendingAnimation != null) {
            update.setAnimation(pendingAnimation);
        }
        if (!pendingRoaming.isEmpty()) {
            var roaming = RoamingState.newBuilder()
                    .setModelKey(pendingRoamingKey);
            pendingRoaming.object2FloatEntrySet().fastForEach(entry -> roaming.addVariables(
                    MolangVariable.newBuilder()
                            .setName(entry.getKey())
                            .setValue(entry.getFloatValue())
                            .build()));
            update.setRoaming(roaming.build());
        }
        // 先申请令牌，拿到才清空 pending。
        // 旧实现是"先 clearPending() 再 request()"，被限流拒绝时这条更新就永久丢失：
        // 玩家停止移动的那一帧如果正好被限流，客户端永远收不到"停止"，
        // 于是一直播放奔跑动画——这正是玩家报告的"停下后别人还看到他在跑"。
        // 动作状态（roulette / extra animation）不能等令牌：它决定"这个人现在该播什么"，
        // 晚一两帧就是肉眼可见的动作延迟，而它本身很少变（不是每 tick 的位移增量）。
        // 位移/生命值等高频增量继续走限流，避免带宽炸掉。
        boolean urgent = pendingAnimation != null;
        if (!rateLimiter.request() && !urgent) {
            return;
        }
        var message = update.build();
        boolean submitted = PlayerStateHandler.tryBroadcast(player, message);
        if (submitted && !pendingRoaming.isEmpty()) {
            if (sentRoamingKey != pendingRoamingKey) {
                sentRoaming.clear();
            }
            sentRoamingKey = pendingRoamingKey;
            sentRoaming.putAll(pendingRoaming);
        }
        // 本地分发失败仍按既有 best-effort 语义清空 pending，但不推进已发送基线，
        // 这样下一次相同值的独立更新仍可重试，不会被错误去重。
        clearPending();
    }

    /**
     * 只读探针：当前是否有尚未发出的增量。
     *
     * <p>存在的理由是一个真实的数据丢失 bug——旧实现先 {@code clearPending()} 再申请令牌，
     * 被限流拒绝时这条增量永久丢失（"停下后别人还看到在跑"）。没有这个探针就无法在
     * 服务端断言"被拒时增量还在"，只能靠客户端肉眼看动画。
     */
    public boolean hasPendingUpdate() {
        return hasPending();
    }

    private boolean hasPending() {
        return pendingGameplay.getSerializedSize() != 0 || !pendingEffects.isEmpty()
                || pendingAnimation != null || !pendingRoaming.isEmpty();
    }

    private void clearPending() {
        pendingGameplay = com.kinetic.proto.network.GameplayState
                .newBuilder().build();
        pendingEffects.clear();
        pendingAnimation = null;
        pendingRoaming.clear();
        pendingRoamingKey = 0;
    }

}
