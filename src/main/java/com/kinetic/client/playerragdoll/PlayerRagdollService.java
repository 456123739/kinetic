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
import com.github.stephengold.joltjni.JobSystem;
import com.github.stephengold.joltjni.JobSystemSingleThreaded;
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

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 玩家自研布娃娃的客户端服务：死亡探测 → 捕获 → Jolt 模拟 → 用 KINETIC 模型绘制。
 *
 * <p>整个玩家尸体的物理都由 KINETIC 自己的 15 刚体 Jolt 布娃娃负责，不再读取 Ragdollified 的
 * 6 刚体玩家布娃娃（见 {@link PlayerRagdollSimulation}）。Ragdollified 仍可照常处理其它生物；
 * 玩家侧由 {@code RagdollifiedConfig} 的 mixin 让它让位（见 {@code RagdollifiedConfigMixin}）。
 *
 * <p>生命周期：死亡当刻观察 {@code isDeadOrDying}（客户端收不到 LivingDeathEvent），捕获快照并按
 * 生成预算创建实例，随后隐藏垂死玩家的活体渲染；实例在自己模拟的刚体睡眠后停止推进；达到 {@code PlayerRagdoll.LifetimeTicks}
 * 后移除。世界卸载时全部释放。
 */
public final class PlayerRagdollService {
    /**
     * key 是 KINETIC 自己的单调实例号，不是实体 id。客户端的本地玩家在重生时会保留同一个
     * 实体 id（ClientPacketListener.handleRespawn 会 setId 回旧 id），但上一具尸体还要活 600 tick；
     * 用实体 id 当 key 会让第二次死亡被当成“已经有实例”而永远不生成。
     */
    private static final Map<Integer, PlayerRagdollInstance> INSTANCES = new HashMap<>();
    private static int nextInstanceId;
    /** 已捕获但还没创建 Jolt 世界的死亡；按实体 id 去重。普通尸体 FIFO，本地玩家优先。 */
    private static final Map<Integer, PendingSpawn> PENDING = new LinkedHashMap<>();
    /** key 是实例号。 */
    private static final Map<Integer, Long> EXPIRY_TICK = new HashMap<>();
    /** 死亡瞬间的游戏 tick；key 是实例号，爆炸包用它判断致死爆炸是否已由 deathKickVelocity 算过。 */
    private static final Map<Integer, Long> SPAWN_TICK = new HashMap<>();
    private static final IntOpenHashSet HANDLED = new IntOpenHashSet();
    /** 致死爆炸的死亡踢来自同一次爆炸时，爆炸包可能晚 1~2 tick 才到；这个窗口内不重复施加。 */
    private static final long EXPLOSION_GRACE_TICKS = 2L;

    /** 爆炸致死时的初速度基准（格/秒）。 */
    private static final float BLAST_SPEED = 10f;
    /** 超过这个距离即使还有全速率名额也用 20 Hz；近景永远优先。 */
    private static final double FULL_RATE_DISTANCE = 24.0;

    private record PendingSpawn(int entityId, String playerName, PlayerRagdollCapture.Captured captured,
                                PlayerRagdollRig.Resolved rig, float x, float y, float z, float yaw,
                                Vec3 initialVelocity, long deathTick) {
    }

    private record FrameEntry(int instanceId, PlayerRagdollInstance instance, double distanceSq) {
    }

    private record ExplosionEvent(long tick, float x, float y, float z, float power) {
    }

    /** 只为尚未创建的排队尸体保留最近爆炸；正常尸体由 applyExplosion 即时处理。 */
    private static final ArrayDeque<ExplosionEvent> RECENT_EXPLOSIONS = new ArrayDeque<>();
    private static final int MAX_RECENT_EXPLOSIONS = 64;

    private static boolean ready;
    private static long lastFrameNanos;
    /**
     * KINETIC 自己的临时分配器。不能借用 {@link ZarithJolt#sharedTempAllocator()}：那是给
     * Zarith 服务端 {@code PhysicsSpace} 用的单线程 TempAllocator，集成服务器时两边会在
     * 不同线程上同时 update 同一个 allocator——Jolt 的 TempAllocatorImpl 不是线程安全的。
     */
    private static TempAllocator allocator;
    /**
     * 每具布娃娃只有 15 个刚体，并行求解的调度比求解本身还贵；客户端主线程直接执行
     * Jolt jobs，也不与 Zarith 服务端共享线程池。
     */
    private static JobSystem jobSystem;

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
        return player != null && latestInstanceId(player.getId()) >= 0;
    }

    /** 同一实体 id 可能同时有旧尸体和新死亡（本地玩家 id 重生不变）；取最新的实例号。 */
    private static int latestInstanceId(int entityId) {
        return latestInstanceKey(INSTANCES, PlayerRagdollInstance::entityId, entityId);
    }

    static <T> int latestInstanceKey(Map<Integer, T> instances,
                                     java.util.function.ToIntFunction<T> entityIdOf,
                                     int entityId) {
        int latest = -1;
        for (var entry : instances.entrySet()) {
            if (entityIdOf.applyAsInt(entry.getValue()) == entityId && entry.getKey() > latest) {
                latest = entry.getKey();
            }
        }
        return latest;
    }

    /** 客户端每 tick。 */
    public static void tick() {
        var level = Minecraft.getInstance().level;
        if (level == null) {
            clearAll();
            return;
        }
        if (!ownsPlayerDeaths()) {
            // 即使实例/队列为空也要清 HANDLED 与最近爆炸，否则重新启用后旧 id 会被跳过。
            clearAll();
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
                // 玩家已经重生：上一具还没创建的排队死亡不应再占用这个实体 id 的队列槽。
                PENDING.remove(id);
                continue;
            }
            if (HANDLED.add(id)) {
                PendingSpawn pending = prepareSpawn(player, now);
                if (pending != null) {
                    PENDING.put(id, pending);
                }
            }
        }
        HANDLED.retainAll(present);
        drainSpawnQueue(now);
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

    private static JobSystem jobSystem() {
        if (jobSystem == null) {
            jobSystem = new JobSystemSingleThreaded(2048);
        }
        return jobSystem;
    }

    /** 死亡当刻只做轻量快照；昂贵的姿态提取与 Jolt 建世界由队列限额调用。 */
    @Nullable
    private static PendingSpawn prepareSpawn(AbstractClientPlayer player, long now) {
        int localId = Minecraft.getInstance().player != null ? Minecraft.getInstance().player.getId() : -1;
        // 只按实体 id 去重等待中的死亡；已存在的尸体实例不阻止下一次死亡创建新实例
        //（本地玩家重生复用实体 id，旧尸体还在时也必须能显示新尸体）。
        if (PENDING.containsKey(player.getId())) {
            return null;
        }
        // 接纳新死亡不因已建世界满员而拒绝：创建时由 trimToBudget 淘汰最远尸体，保持
        // “新近死亡优先”的契约；排队数量另有上限，避免无限积累。
        if (!hasSpawnBudget(PENDING.size(), maxRagdolls(), player.getId() == localId)) {
            return null;
        }
        PlayerRagdollCapture.Captured captured = PlayerRagdollCapture.capture(player);
        if (captured == null) {
            Kinetic.LOGGER.debug("[player ragdoll] no KINETIC model for {} at death; skipping",
                    player.getName().getString());
            return null;
        }
        try {
            var animatedModel = new com.kinetic.geckolib3.model.AnimatedGeoModel(captured.source());
            PlayerRagdollRig.Resolved rig = PlayerRagdollRig.resolve(animatedModel);
            if (rig == null) {
                Kinetic.LOGGER.debug("[player ragdoll] the model of {} has no player-ragdoll skeleton mapping; "
                        + "skipping", player.getName().getString());
                return null;
            }
            return new PendingSpawn(player.getId(), player.getName().getString(), captured, rig,
                    (float) player.getX(), (float) player.getY(), (float) player.getZ(), player.yBodyRot,
                    deathKickVelocity(player), now);
        } catch (RuntimeException | LinkageError failure) {
            Kinetic.LOGGER.warn("[player ragdoll] failed to capture the player ragdoll for {}",
                    player.getName().getString(), failure);
            return null;
        }
    }

    private static void drainSpawnQueue(long now) {
        int budget = maxSpawnsPerTick();
        var local = Minecraft.getInstance().player;
        if (local != null && budget > 0) {
            PendingSpawn localDeath = PENDING.remove(local.getId());
            if (localDeath != null && now - localDeath.deathTick() < lifetimeTicks()) {
                materialize(localDeath, now);
                budget--;
            }
        }
        Iterator<PendingSpawn> iterator = PENDING.values().iterator();
        while (iterator.hasNext() && budget > 0) {
            PendingSpawn pending = iterator.next();
            iterator.remove();
            if (now - pending.deathTick() >= lifetimeTicks()) {
                continue;
            }
            budget--;
            materialize(pending, now);
        }
    }

    private static void materialize(PendingSpawn pending, long now) {
        var captured = pending.captured();
        PlayerRagdollInstance instance = null;
        boolean handedOff = false;
        int instanceId = nextInstanceId++;
        try {
            var level = Minecraft.getInstance().level;
            if (level == null) {
                return;
            }
            instance = new PlayerRagdollInstance(pending.entityId(), captured.source(), captured.modelId(),
                    captured.attributes(), captured.widthScale(), captured.heightScale(), captured.texture(),
                    pending.x(), pending.y(), pending.z(), pending.yaw(), pending.rig(),
                    allocator(), jobSystem(), level);
            instance.simulation().setLinearVelocity((float) pending.initialVelocity().x,
                    (float) pending.initialVelocity().y, (float) pending.initialVelocity().z);
            instance.rebuildPose();
            for (ExplosionEvent event : RECENT_EXPLOSIONS) {
                // 队列期间到达的爆炸不能丢；致死同一爆炸的前 2 tick 已由初始速度覆盖。
                if (!shouldReplayExplosion(event.tick(), pending.deathTick(), now)) {
                    continue;
                }
                instance.applyExplosion(event.x(), event.y(), event.z(), event.power());
            }
            INSTANCES.put(instanceId, instance);
            handedOff = true;
            // 存活期和爆炸保护窗口都从真正死亡的 tick 算，不因创建排队被延长/错位。
            EXPIRY_TICK.put(instanceId, pending.deathTick() + lifetimeTicks());
            SPAWN_TICK.put(instanceId, pending.deathTick());
            trimToBudget();
        } catch (RuntimeException | LinkageError failure) {
            Kinetic.LOGGER.warn("[player ragdoll] failed to spawn the player ragdoll for {}",
                    pending.playerName(), failure);
        } finally {
            if (instance != null && !handedOff) {
                instance.close();
            }
        }
    }

    /**
     * 死亡后收到的爆炸冲量（客户端 {@code ClientboundExplodePacket}）。
     *
     * <p>影响已经存在的 KINETIC 玩家布娃娃；排队中的死亡会记录最近爆炸并在创建时补放。如果这具
     * 布娃娃是同一 tick（或刚生成 2 tick 内）由致死爆炸生成的，跳过——那次的冲击已经由
     * {@link #deathKickVelocity} 按 DamageSource 算过，再来一次就重复了。
     */
    public static void applyExplosion(double x, double y, double z, float power) {
        if (!ready || !ownsPlayerDeaths() || (INSTANCES.isEmpty() && PENDING.isEmpty()) || power <= 0f) {
            return;
        }
        var level = Minecraft.getInstance().level;
        if (level == null) {
            return;
        }
        long now = level.getGameTime();
        RECENT_EXPLOSIONS.addLast(new ExplosionEvent(now, (float) x, (float) y, (float) z, power));
        while (RECENT_EXPLOSIONS.size() > MAX_RECENT_EXPLOSIONS) {
            RECENT_EXPLOSIONS.removeFirst();
        }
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
    private static Vec3 deathKickVelocity(AbstractClientPlayer player) {
        Vec3 movement = player.getDeltaMovement();
        Vec3 velocity = new Vec3(movement.x * 20f, movement.y * 20f, movement.z * 20f);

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
                velocity = new Vec3(hx * horizontalSpeed, (float) Math.sin(elevation) * speed,
                        hz * horizontalSpeed);
            }
        }
        return velocity;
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

    private static int maxRagdolls() {
        try {
            return ClientConfig.PLAYER_RAGDOLL_MAX_RAGDOLLS.get();
        } catch (RuntimeException ignored) {
            return 32;
        }
    }

    private static int maxFullRate() {
        try {
            return ClientConfig.PLAYER_RAGDOLL_MAX_FULL_RATE.get();
        } catch (RuntimeException ignored) {
            return 8;
        }
    }

    private static int maxSpawnsPerTick() {
        try {
            return ClientConfig.PLAYER_RAGDOLL_MAX_SPAWNS_PER_TICK.get();
        } catch (RuntimeException ignored) {
            return 2;
        }
    }

    /** 总数超预算时先淘汰离观察者最远的尸体；本地玩家的死亡相机尸体不淘汰。 */
    private static void trimToBudget() {
        int budget = maxRagdolls();
        if (INSTANCES.size() <= budget) {
            return;
        }
        var minecraft = Minecraft.getInstance();
        Vec3 viewer = minecraft.player != null ? minecraft.player.position() : Vec3.ZERO;
        int protectedInstance = minecraft.player != null ? latestInstanceId(minecraft.player.getId()) : -1;
        while (INSTANCES.size() > budget) {
            int[] ids = new int[INSTANCES.size()];
            double[] distances = new double[ids.length];
            int i = 0;
            int protectedIndex = -1;
            for (var entry : INSTANCES.entrySet()) {
                ids[i] = entry.getKey();
                float[] position = entry.getValue().bodyPositions();
                double dx = position[0] - viewer.x;
                double dy = position[1] - viewer.y;
                double dz = position[2] - viewer.z;
                distances[i] = dx * dx + dy * dy + dz * dz;
                if (ids[i] == protectedInstance) {
                    protectedIndex = i;
                }
                i++;
            }
            int evict = selectEviction(distances, protectedIndex);
            if (evict < 0) {
                return;
            }
            drop(ids[evict]);
        }
    }

    static boolean hasSpawnBudget(int pending, int max, boolean local) {
        return local || pending < max;
    }

    /** 排队尸体只补放死亡保护窗口之后、创建之前发生的爆炸。 */
    static boolean shouldReplayExplosion(long eventTick, long deathTick, long now) {
        return eventTick > deathTick + EXPLOSION_GRACE_TICKS && eventTick <= now;
    }

    static int selectEviction(double[] distancesSq, int protectedIndex) {
        int result = -1;
        double farthest = Double.NEGATIVE_INFINITY;
        for (int i = 0; i < distancesSq.length; i++) {
            if (i != protectedIndex && distancesSq[i] > farthest) {
                farthest = distancesSq[i];
                result = i;
            }
        }
        return result;
    }

    private static void drop(int instanceId) {
        var removed = INSTANCES.remove(instanceId);
        EXPIRY_TICK.remove(instanceId);
        SPAWN_TICK.remove(instanceId);
        if (removed != null) {
            removed.close();
        }
    }

    private static void clearAll() {
        for (var instance : INSTANCES.values()) {
            instance.close();
        }
        INSTANCES.clear();
        nextInstanceId = 0;
        PENDING.clear();
        EXPIRY_TICK.clear();
        SPAWN_TICK.clear();
        RECENT_EXPLOSIONS.clear();
        HANDLED.clear();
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
        List<FrameEntry> frame = new ArrayList<>(INSTANCES.size());
        for (var entry : INSTANCES.entrySet()) {
            PlayerRagdollInstance instance = entry.getValue();
            double dx = instance.bodyPositions()[0] - camera.x;
            double dy = instance.bodyPositions()[1] - camera.y;
            double dz = instance.bodyPositions()[2] - camera.z;
            double d2 = dx * dx + dy * dy + dz * dz;
            // 距离只决定画不画；所有保留的尸体都必须继续按预算推进物理，否则远处尸体
            // 会停在“还没倒下”的瞬间，玩家走近时才突然开始倒（时间停止）。
            frame.add(new FrameEntry(entry.getKey(), instance, d2));
        }
        frame.sort(Comparator.comparingDouble(FrameEntry::distanceSq));

        int fullRateUsed = 0;
        int fullRateBudget = maxFullRate();
        double fullRateDistanceSq = FULL_RATE_DISTANCE * FULL_RATE_DISTANCE;
        for (FrameEntry entry : frame) {
            PlayerRagdollInstance instance = entry.instance();
            try {
                if (!instance.asleep()) {
                    boolean fullRate = entry.distanceSq() <= fullRateDistanceSq
                            && fullRateUsed < fullRateBudget;
                    if (fullRate) {
                        fullRateUsed++;
                    }
                    instance.advance(seconds, !fullRate);
                }
                if (entry.distanceSq() <= distanceSq) {
                    draw(instance, event.getPoseStack(), minecraft.renderBuffers().bufferSource(), camera);
                }
            } catch (RuntimeException failure) {
                Kinetic.LOGGER.warn("[player ragdoll] rendering/stepping the player ragdoll failed; dropping it",
                        failure);
                drop(entry.instanceId());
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
                && player.isDeadOrDying() && latestInstanceId(player.getId()) >= 0) {
            event.setCanceled(true);
        }
    }

    // ------------------------------------------------------------------ 相机

    @Nullable
    public static RealCameraBindSource.Source bindSource(Player player, float partialTick) {
        int instanceId = latestInstanceId(player.getId());
        var state = instanceId < 0 ? null : INSTANCES.get(instanceId);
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
