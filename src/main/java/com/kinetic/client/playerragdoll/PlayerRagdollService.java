package com.kinetic.client.playerragdoll;

import com.kinetic.Kinetic;
import com.kinetic.capability.PlayerAnimatableCapabilityProvider;
import com.kinetic.client.compat.realcamera.RealCameraBindSource;
import com.kinetic.client.wound.WoundFeature;
import com.kinetic.client.wound.WoundRenderer;
import com.kinetic.config.ClientConfig;
import com.kinetic.geckolib3.core.util.Color;
import com.kinetic.geckolib3.geo.IGeoRenderer;
import com.kinetic.natives.render.NativeRenderer;
import com.kinetic.natives.render.RenderContextType;
import com.mojang.blaze3d.vertex.PoseStack;
import com.raiiiden.zarith.core.jolt.ZarithJolt;
import com.github.stephengold.joltjni.TempAllocator;
import com.github.stephengold.joltjni.TempAllocatorImpl;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.client.event.RenderLevelStageEvent;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix3f;
import org.joml.Matrix4f;
import it.unimi.dsi.fastutil.ints.IntOpenHashSet;

import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;

/**
 * 玩家自研布娃娃的客户端服务：死亡探测 → 捕获 → Jolt 模拟 → 用 KINETIC 模型绘制。
 *
 * <p>整个玩家尸体的物理都由 KINETIC 自己的 15 刚体 Jolt 布娃娃负责，不再读取 Ragdollified 的
 * 6 刚体玩家布娃娃（见 {@link PlayerRagdollSimulation}）。Ragdollified 仍可照常处理其它生物；
 * 玩家侧由 {@code RagdollifiedConfig} 的 mixin 让它让位（见 {@code RagdollifiedConfigMixin}）。
 *
 * <p>生命周期：死亡当刻观察 {@code isDeadOrDying}（客户端收不到 LivingDeathEvent），创建实例并
 * 隐藏垂死玩家的活体渲染；实例在自己模拟的刚体睡眠后停止推进；达到 {@code PlayerRagdoll.LifetimeTicks}
 * 后移除。世界卸载时全部释放。
 */
public final class PlayerRagdollService {
    private static final Map<Integer, PlayerRagdollInstance> INSTANCES = new HashMap<>();
    private static final Map<Integer, Long> EXPIRY_TICK = new HashMap<>();
    /** 生成瞬间的游戏 tick；同 tick 的爆炸包不能再算一次（致死爆炸已由 applyDeathKick 算过）。 */
    private static final Map<Integer, Long> SPAWN_TICK = new HashMap<>();
    private static final IntOpenHashSet HANDLED = new IntOpenHashSet();
    /** 致死爆炸的死亡踢来自同一次爆炸时，爆炸包可能晚 1~2 tick 才到；这个窗口内不重复施加。 */
    private static final long EXPLOSION_GRACE_TICKS = 2L;

    /** 爆炸致死时的初速度基准（格/秒）。 */
    private static final float BLAST_SPEED = 10f;

    private static boolean ready;
    private static long lastFrameNanos;
    /**
     * KINETIC 自己的临时分配器。不能借用 {@link ZarithJolt#sharedTempAllocator()}：那是给
     * Zarith 服务端 {@code PhysicsSpace} 用的单线程 TempAllocator，集成服务器时两边会在
     * 不同线程上同时 update 同一个 allocator——Jolt 的 TempAllocatorImpl 不是线程安全的。
     */
    private static TempAllocator allocator;

    private PlayerRagdollService() {
    }

    public static void init() {
        if (ready) {
            return;
        }
        try {
            ZarithJolt.load();
            if (!ZarithJolt.isReady()) {
                Kinetic.LOGGER.warn("[player ragdoll] Zarith's Jolt is not available ({}); "
                        + "KINETIC's own player ragdoll physics stays off", ZarithJolt.failureReason());
                return;
            }
        } catch (Throwable failure) {
            Kinetic.LOGGER.warn("[player ragdoll] Zarith could not be loaded; "
                    + "KINETIC's own player ragdoll physics stays off", failure);
            return;
        }
        ready = true;
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST, PlayerRagdollService::onRenderLevel);
        MinecraftForge.EVENT_BUS.addListener(EventPriority.HIGHEST, PlayerRagdollService::onRenderLiving);
        RealCameraBindSource.setPlayerRagdollProvider(PlayerRagdollService::bindSource);
        Kinetic.LOGGER.info("[player ragdoll] KINETIC player ragdoll physics enabled (Zarith Jolt {})",
                ZarithJolt.versionString());
    }

    /** Jolt 是否加载成功、服务是否可被使用。 */
    public static boolean isReady() {
        return ready;
    }

    /** 配置是否允许自研玩家物理。读不到（尚未加载）时按开启处理。 */
    public static boolean ownsPlayerDeaths() {
        if (!ready) {
            return false;
        }
        try {
            return ClientConfig.PLAYER_RAGDOLL_PHYSICS.get();
        } catch (RuntimeException ignored) {
            return true;
        }
    }

    public static boolean shouldYieldDeathAnimation(Player player) {
        return player != null && INSTANCES.containsKey(player.getId());
    }

    /** 客户端每 tick。 */
    public static void tick() {
        var level = Minecraft.getInstance().level;
        if (level == null) {
            clearAll();
            HANDLED.clear();
            return;
        }
        if (!ownsPlayerDeaths()) {
            if (!INSTANCES.isEmpty()) {
                clearAll();
            }
            return;
        }
        long now = level.getGameTime();
        expiries(now);

        IntOpenHashSet present = new IntOpenHashSet(level.players().size());
        for (AbstractClientPlayer player : level.players()) {
            int id = player.getId();
            present.add(id);
            if (!player.isDeadOrDying()) {
                HANDLED.remove(id);
                continue;
            }
            if (HANDLED.add(id)) {
                spawn(player, now);
            }
        }
        HANDLED.retainAll(present);
    }

    private static void expiries(long now) {
        if (EXPIRY_TICK.isEmpty()) {
            return;
        }
        Iterator<Map.Entry<Integer, Long>> iterator = EXPIRY_TICK.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            if (now >= entry.getValue()) {
                iterator.remove();
                drop(entry.getKey());
            }
        }
    }

    private static TempAllocator allocator() {
        if (allocator == null) {
            allocator = new TempAllocatorImpl(32 << 20);
        }
        return allocator;
    }

    private static void spawn(AbstractClientPlayer player, long now) {
        if (INSTANCES.containsKey(player.getId())) {
            return;
        }
        PlayerRagdollCapture.Captured captured = PlayerRagdollCapture.capture(player);
        if (captured == null) {
            Kinetic.LOGGER.debug("[player ragdoll] no KINETIC model for {} at death; skipping",
                    player.getName().getString());
            return;
        }
        try {
            var animatedModel = new com.kinetic.geckolib3.model.AnimatedGeoModel(captured.source());
            PlayerRagdollRig.Resolved rig = PlayerRagdollRig.resolve(animatedModel);
            if (rig == null) {
                Kinetic.LOGGER.debug("[player ragdoll] the model of {} has no player-ragdoll skeleton mapping; "
                        + "skipping", player.getName().getString());
                return;
            }
            var instance = new PlayerRagdollInstance(player.getId(), captured.source(), captured.modelId(),
                    captured.attributes(), captured.widthScale(), captured.heightScale(), captured.texture(),
                    (float) player.getX(), (float) player.getY(), (float) player.getZ(),
                    player.yBodyRot, rig, allocator(), ZarithJolt.sharedJobSystem(), player.level());
            INSTANCES.put(player.getId(), instance);
            EXPIRY_TICK.put(player.getId(), now + lifetimeTicks());
            SPAWN_TICK.put(player.getId(), now);
            applyDeathKick(instance, player);
        } catch (RuntimeException | LinkageError failure) {
            Kinetic.LOGGER.warn("[player ragdoll] failed to spawn the player ragdoll for {}",
                    player.getName().getString(), failure);
        }
    }

    /**
     * 死亡后收到的爆炸冲量（客户端 {@code ClientboundExplodePacket}）。
     *
     * <p>只影响已经存在的 KINETIC 玩家布娃娃；如果这具布娃娃是同一 tick（或刚生成 2 tick 内）
     * 由致死爆炸生成的，跳过——那次的冲击已经由 {@link #applyDeathKick} 按 DamageSource 算过，
     * 再来一次就重复了。
     */
    public static void applyExplosion(double x, double y, double z, float power) {
        if (!ready || !ownsPlayerDeaths() || INSTANCES.isEmpty() || power <= 0f) {
            return;
        }
        var level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        long now = level.getGameTime();
        for (var entry : java.util.List.copyOf(INSTANCES.entrySet())) {
            long born = SPAWN_TICK.getOrDefault(entry.getKey(), Long.MIN_VALUE);
            if (now - born <= EXPLOSION_GRACE_TICKS) {
                continue;
            }
            try {
                entry.getValue().applyExplosion((float) x, (float) y, (float) z, power);
            } catch (RuntimeException failure) {
                Kinetic.LOGGER.warn("[player ragdoll] applying an explosion to the player ragdoll failed", failure);
            }
        }
    }

    /**
     * 死亡当刻的初速度：玩家当前动量 + 爆炸到致死伤害的来源位置。
     *
     * <p>爆炸踢的算法与以前提供方那套一致：从爆心指向尸体，仰角限制在 25°~60°，
     * 距离越近速度越大。这里不读提供方配置，常数写在本地。
     */
    private static void applyDeathKick(PlayerRagdollInstance instance, AbstractClientPlayer player) {
        Vec3 movement = player.getDeltaMovement();
        float vx = (float) movement.x * 20f;
        float vy = (float) movement.y * 20f;
        float vz = (float) movement.z * 20f;
        instance.simulation().setLinearVelocity(vx, vy, vz);

        DamageSource source = player.getLastDamageSource();
        if (source != null && source.is(DamageTypeTags.IS_EXPLOSION)) {
            Vec3 centre = source.getSourcePosition();
            if (centre != null) {
                float dx = (float) (player.getX() - centre.x);
                float dy = (float) (player.getY() + player.getBbHeight() * 0.5 - centre.y);
                float dz = (float) (player.getZ() - centre.z);
                float horizontal = (float) Math.sqrt(dx * dx + dz * dz);
                float distance = (float) Math.sqrt(horizontal * horizontal + dy * dy);
                float hx = horizontal > 1.0e-3f ? dx / horizontal : 0f;
                float hz = horizontal > 1.0e-3f ? dz / horizontal : 0f;
                float elevation = Math.max((float) Math.toRadians(30), Math.min((float) Math.toRadians(60),
                        (float) Math.atan2(dy, Math.max(horizontal, 0.05f))));
                float speed = BLAST_SPEED * (1f - 0.4f * Math.min(distance / 8f, 1f));
                float horizontalSpeed = (float) Math.cos(elevation) * speed;
                instance.simulation().setLinearVelocity(hx * horizontalSpeed,
                        (float) Math.sin(elevation) * speed, hz * horizontalSpeed);
            }
        }
        instance.rebuildPose();
    }

    private static int lifetimeTicks() {
        try {
            return ClientConfig.PLAYER_RAGDOLL_LIFETIME.get();
        } catch (RuntimeException ignored) {
            return 600;
        }
    }

    private static double renderDistance() {
        try {
            return ClientConfig.PLAYER_RAGDOLL_RENDER_DISTANCE.get();
        } catch (RuntimeException ignored) {
            return 64.0;
        }
    }

    private static void drop(int entityId) {
        var removed = INSTANCES.remove(entityId);
        SPAWN_TICK.remove(entityId);
        if (removed != null) {
            removed.close();
        }
    }

    private static void clearAll() {
        for (var instance : INSTANCES.values()) {
            instance.close();
        }
        INSTANCES.clear();
        EXPIRY_TICK.clear();
        SPAWN_TICK.clear();
        lastFrameNanos = 0L;
    }

    // ------------------------------------------------------------------ 渲染

    private static void onRenderLevel(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_ENTITIES) {
            return;
        }
        if (INSTANCES.isEmpty()) {
            lastFrameNanos = 0L;
            return;
        }
        var minecraft = Minecraft.getInstance();
        if (minecraft.level == null) {
            return;
        }
        long now = System.nanoTime();
        float seconds = lastFrameNanos == 0L ? 1f / 60f
                : Math.min((now - lastFrameNanos) / 1.0e9f, 0.1f);
        lastFrameNanos = now;

        var camera = event.getCamera().getPosition();
        double distance = renderDistance();
        double distanceSq = distance * distance;
        for (var entry : java.util.List.copyOf(INSTANCES.entrySet())) {
            PlayerRagdollInstance instance = entry.getValue();
            try {
                if (!instance.asleep()) {
                    instance.advance(seconds);
                }
                double dx = instance.bodyPositions()[0] - camera.x;
                double dy = instance.bodyPositions()[1] - camera.y;
                double dz = instance.bodyPositions()[2] - camera.z;
                if (dx * dx + dy * dy + dz * dz > distanceSq) {
                    continue;
                }
                draw(instance, event.getPoseStack(), minecraft.renderBuffers().bufferSource(), camera);
            } catch (RuntimeException failure) {
                Kinetic.LOGGER.warn("[player ragdoll] rendering/stepping the player ragdoll failed; dropping it",
                        failure);
                drop(entry.getKey());
            }
        }
    }

    private static void draw(PlayerRagdollInstance instance, PoseStack poseStack,
                             MultiBufferSource buffers, Vec3 camera) {
        var renderState = instance.renderState();
        ResourceLocation texture = instance.texture();
        if (texture == null || !renderState.isValid()) {
            return;
        }
        poseStack.pushPose();
        try {
            poseStack.translate(instance.anchorX() - camera.x, instance.anchorY() - camera.y,
                    instance.anchorZ() - camera.z);
            poseStack.scale(instance.widthScale(), instance.heightScale(), instance.widthScale());

            boolean cull = ClientConfig.CULL_BACK_FACES.get();
            var renderType = IGeoRenderer.entityRenderType(texture,
                    renderState.hasTranslucentVertices(), cull);
            int packedLight = LevelRenderer.getLightColor(Minecraft.getInstance().level,
                    BlockPos.containing(instance.anchorX(), instance.anchorY() + 1.0, instance.anchorZ()));
            NativeRenderer.render(buffers.getBuffer(renderType), poseStack.last(),
                    renderState.getNativeState(), renderState.getVertexCount(),
                    packedLight, OverlayTexture.NO_OVERLAY, Color.WHITE.getColor(),
                    RenderContextType.LEVEL);

            if (WoundFeature.enabled() && WoundFeature.allowsModel(instance.modelId())) {
                WoundRenderer.render(buffers, poseStack, renderState, RenderContextType.LEVEL, renderType,
                        packedLight, OverlayTexture.NO_OVERLAY, WoundFeature.tiers(),
                        WoundFeature.configuredTint());
            }
        } finally {
            poseStack.popPose();
        }
    }

    /** 隐藏垂死玩家的 KINETIC 活体渲染（尸体已经由自研布娃娃接管）。 */
    private static void onRenderLiving(RenderLivingEvent.Pre<?, ?> event) {
        if (event.getEntity() instanceof Player player
                && player.isDeadOrDying() && INSTANCES.containsKey(player.getId())) {
            event.setCanceled(true);
        }
    }

    // ------------------------------------------------------------------ 相机

    @Nullable
    public static RealCameraBindSource.Source bindSource(Player player, float partialTick) {
        var state = INSTANCES.get(player.getId());
        if (state == null) {
            return null;
        }
        var renderState = state.renderState();
        if (!renderState.isValid()) {
            return null;
        }
        var geoModel = renderState.getModel();
        if (geoModel == null || geoModel.bakedModel() == null) {
            return null;
        }
        var bones = renderState.getNativeState().getBonePoses();
        if (bones == null || bones.getBoneCount() <= 0) {
            return null;
        }
        var texture = state.texture();
        if (texture == null) {
            return null;
        }
        var modelToWorld = new Matrix4f()
                .translation(state.anchorX(), state.anchorY(), state.anchorZ())
                .scale(state.widthScale(), state.heightScale(), state.widthScale());
        var normalToWorld = new Matrix3f(modelToWorld).invert().transpose();
        return new RealCameraBindSource.Source(RealCameraBindSource.solverFor(geoModel), bones,
                modelToWorld, normalToWorld, texture, state.modelId(),
                interpolatedEntityPosition(player, partialTick));
    }

    private static Vec3 interpolatedEntityPosition(Player player, float partialTick) {
        var position = player.position();
        return position.add(position.subtract(player.xOld, player.yOld, player.zOld)
                .scale(player.tickCount == 0 ? 0 : partialTick - 1));
    }

    /** 测试/诊断用：当前活跃实例数。 */
    public static int activeCount() {
        return INSTANCES.size();
    }
}
