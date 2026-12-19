package com.kinetic.client.playerragdoll;

import com.kinetic.geckolib3.core.util.MathUtil;
import com.kinetic.geckolib3.geo.animated.GeoModelState;
import com.kinetic.geckolib3.geo.render.built.GeoModel;
import com.kinetic.geckolib3.model.AnimatedGeoModel;
import com.kinetic.natives.render.NativeModelState;
import com.github.stephengold.joltjni.JobSystem;
import com.github.stephengold.joltjni.TempAllocator;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * 一具玩家自研布娃娃的客户端状态：捕获的死亡姿态 → 15 个刚体的世界位姿 → 骨骼属性。
 *
 * <p><b>死亡姿态继承</b>：出生时把 KINETIC 当前正在绘制的整份骨骼属性复制下来，从它求出 15 个
 * 刚体的初始位姿。此后每帧用刚体的世界朝向反解「相对死亡瞬间的旋转增量」，按骨骼层级
 * 写成局部欧拉角（{@code L = C⁻¹ · D_parent⁻¹ · D_b · C · L0}），因此第一帧与死亡瞬间完全一致，
 * 之后才由 Jolt 接管。该式与旧 6 刚体方案的常量偏移同构：{@code C = B0 · L0⁻¹} 吸收模型
 * 骨骼链与刚体坐标系之间的任何常量差异。
 *
 * <p><b>绘制锚点</b>：模型空间坐标由原生姿态矩阵直接给出（格）。把骨盆刚体的中心与姿态矩阵
 * 给出的骨盆中心对齐，得到「模型局部 → 世界」的平移；缩放沿用能力的宽/高缩放，不再有额外旋转。
 */
final class PlayerRagdollInstance implements AutoCloseable {
    private static final int ATTR = AnimatedGeoModel.BONE_ATTRIBUTE_COUNT;
    private static final float FIXED_STEP = 1f / 60f;
    private static final float COARSE_STEP = 1f / 20f;
    private static final int MAX_SUBSTEPS = 3;
    private static final int MAX_COARSE_SUBSTEPS = 2;
    private static final float MAX_FRAME_SECONDS = 0.1f;
    /** 低速持续多久视为睡着（按实际推进的物理时间，不按渲染帧数）。 */
    private static final float QUIET_SECONDS_TO_SETTLE = 0.75f;

    private final int entityId;
    private final GeoModel source;
    private final String modelId;
    private final AnimatedGeoModel model;
    private final float[] base;
    private final float[] attributes;
    private final GeoModelState renderState = new GeoModelState();
    private final float widthScale;
    private final float heightScale;
    @Nullable
    private ResourceLocation texture;

    private final PlayerRagdollRig.Resolved rig;
    private final PlayerRagdollSimulation simulation;
    /** 地形静态盒（世界里的方块碰撞形状）；离线测试没有 Level 时为 null。 */
    @Nullable
    private final PlayerRagdollTerrain terrain;
    private final Quaternionf baseRotation = new Quaternionf();

    /** 15×3 刚体位置 / 15×4 刚体朝向（世界）。 */
    private final float[] bodyPosition = new float[PlayerRagdollRig.BODY_COUNT * 3];
    private final float[] bodyRotation = new float[PlayerRagdollRig.BODY_COUNT * 4];

    /** 死亡瞬间的模型空间全局朝向 B0 与其局部旋转 L0（每刚体）。 */
    private final Quaternionf[] capturedGlobal = new Quaternionf[PlayerRagdollRig.BODY_COUNT];
    private final Quaternionf[] capturedLocal = new Quaternionf[PlayerRagdollRig.BODY_COUNT];
    /** C = B0 · L0⁻¹。 */
    private final Quaternionf[] chainFrame = new Quaternionf[PlayerRagdollRig.BODY_COUNT];

    private final Quaternionf[] delta = new Quaternionf[PlayerRagdollRig.BODY_COUNT];
    private final Quaternionf scratchA = new Quaternionf();
    private final Quaternionf scratchB = new Quaternionf();
    private final Quaternionf scratchC = new Quaternionf();
    private final Quaternionf scratchD = new Quaternionf();
    private final Vector3f euler = new Vector3f();
    private final Matrix4f matrixScratch = new Matrix4f();
    private final Vector3f centerScratch = new Vector3f();

    private float anchorX;
    private float anchorY;
    private float anchorZ;

    private float accumulator;
    private boolean poseBuilt;
    /** 连续「几乎不动」的步数；达到阈值后视为静止（Jolt 的睡眠在少数接触构型下不会触发）。 */
    private float quietSeconds;
    private boolean settled;

    PlayerRagdollInstance(int entityId, GeoModel source, String modelId,
                          float[] capturedAttributes,
                          float widthScale, float heightScale,
                          @Nullable ResourceLocation texture,
                          float originX, float originY, float originZ, float bodyYawDegrees,
                          PlayerRagdollRig.Resolved rig,
                          TempAllocator allocator, JobSystem jobSystem,
                          @Nullable Level level) {
        this(entityId, source, modelId, capturedAttributes, widthScale, heightScale, texture,
                originX, originY, originZ, bodyYawDegrees, rig, allocator, jobSystem, level, false);
    }

    /** 最后一个参数只供包内故障注入测试：在正常路径恒为 false。 */
    PlayerRagdollInstance(int entityId, GeoModel source, String modelId,
                          float[] capturedAttributes,
                          float widthScale, float heightScale,
                          @Nullable ResourceLocation texture,
                          float originX, float originY, float originZ, float bodyYawDegrees,
                          PlayerRagdollRig.Resolved rig,
                          TempAllocator allocator, JobSystem jobSystem,
                          @Nullable Level level, boolean failAfterSimulationForTest) {
        PlayerRagdollSimulation createdSimulation = null;
        try {
            this.entityId = entityId;
            this.source = source;
            this.modelId = modelId;
            this.widthScale = widthScale;
            this.heightScale = heightScale;
            this.texture = texture;
            this.rig = rig;

            this.base = capturedAttributes.clone();
            this.model = new AnimatedGeoModel(source);
            this.attributes = model.getBoneAttributes();
            System.arraycopy(base, 0, attributes, 0, Math.min(base.length, attributes.length));

            this.baseRotation.rotationY((180f - bodyYawDegrees) * Mth.DEG_TO_RAD);

            float[] spawnPositions = new float[PlayerRagdollRig.BODY_COUNT * 3];
            float[] spawnRotations = new float[PlayerRagdollRig.BODY_COUNT * 4];
            computeSpawnPose(originX, originY, originZ, spawnPositions, spawnRotations);

            createdSimulation = PlayerRagdollSimulation.create(rig, spawnPositions, spawnRotations,
                    null, null, allocator, jobSystem);
            this.simulation = createdSimulation;
            this.terrain = level == null ? null : new PlayerRagdollTerrain(level);
            if (failAfterSimulationForTest) {
                throw new IllegalStateException("injected player ragdoll construction failure");
            }

            rebuildPose();
            if (terrain != null) {
                // 第一帧前就把尸体脚下的地形静态盒建好：否则第一步会直接穿过脚下的地面。
                terrain.ensure(simulation, bodyPosition[0], bodyPosition[1], bodyPosition[2]);
            }
        } catch (RuntimeException | Error failure) {
            // 构造器抛错时调用方拿不到 this；必须在内部关闭已经建成的原生世界。
            if (createdSimulation != null) {
                try {
                    createdSimulation.close();
                } catch (RuntimeException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
            }
            try {
                renderState.close();
            } catch (RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            }
            throw failure;
        }
    }

    /**
     * 从捕获姿态求出 15 个刚体的世界位姿。
     *
     * <p>姿态矩阵把模型静止坐标（格）映射到当前模型空间坐标；刚体中心取立方体中心在姿态矩阵下
     * 的像，朝向取姿态矩阵的旋转（相对静止姿态）。世界坐标 = 原点 + 基础旋转 · (缩放 ∘ 模型坐标)。
     */
    private void computeSpawnPose(float originX, float originY, float originZ,
                                  float[] positions, float[] rotations) {
        try (NativeModelState current = NativeModelState.create();
             NativeModelState rest = NativeModelState.create()) {
            if (!current.extract(source.bakedModel(), base)) {
                throw new IllegalStateException("native pose extraction failed for the captured death pose");
            }
            var restModel = new AnimatedGeoModel(source);
            rest.extract(source.bakedModel(), restModel.getBoneAttributes());

            for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
                int bone = rig.bone[i];
                var pose = current.getBonePoses().getPose(bone, matrixScratch);
                var restPose = rest.getBonePoses().getPose(bone, new Matrix4f());

                centerScratch.set(PlayerRagdollRig.centerX(i), PlayerRagdollRig.centerY(i),
                        PlayerRagdollRig.centerZ(i));
                pose.transformPosition(centerScratch);
                centerScratch.mul(widthScale, heightScale, widthScale);
                centerScratch.rotate(baseRotation);
                positions[i * 3] = originX + centerScratch.x;
                positions[i * 3 + 1] = originY + centerScratch.y;
                positions[i * 3 + 2] = originZ + centerScratch.z;

                var currentRotation = pose.getUnnormalizedRotation(new Quaternionf()).normalize();
                var restRotation = restPose.getUnnormalizedRotation(new Quaternionf()).normalize();
                var deltaRotation = currentRotation.mul(restRotation.invert());
                capturedGlobal[i] = deltaRotation;
                copyRotation(scratchA.set(baseRotation).mul(deltaRotation), rotations, i * 4);

                int offset = bone * ATTR;
                capturedLocal[i] = MathUtil.getQuatFromEulerZYX(
                        new Vector3f(base[offset], base[offset + 1], base[offset + 2]));
                chainFrame[i] = new Quaternionf(capturedGlobal[i]).mul(new Quaternionf(capturedLocal[i]).invert());
                delta[i] = new Quaternionf();
            }
            // 捕获姿态的脚可能因动画接触修正略低于实体原点。把整具刚体抬到支撑面上，
            // 仅平移、不改任何关节角；否则第一步就会从穿地状态弹开。
            float lowest = Float.POSITIVE_INFINITY;
            for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
                var q = new Quaternionf(rotations[i * 4], rotations[i * 4 + 1], rotations[i * 4 + 2], rotations[i * 4 + 3]);
                for (int corner = 0; corner < 8; corner++) {
                    var v = new Vector3f((corner & 1) == 0 ? -PlayerRagdollRig.halfX(i) : PlayerRagdollRig.halfX(i),
                            (corner & 2) == 0 ? -PlayerRagdollRig.halfY(i) : PlayerRagdollRig.halfY(i),
                            (corner & 4) == 0 ? -PlayerRagdollRig.halfZ(i) : PlayerRagdollRig.halfZ(i)).rotate(q);
                    lowest = Math.min(lowest, positions[i * 3 + 1] + v.y);
                }
            }
            float lift = Math.max(0f, -lowest);
            for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
                positions[i * 3 + 1] += lift;
            }
        }
    }

    private static void copyRotation(Quaternionf q, float[] out, int offset) {
        out[offset] = q.x;
        out[offset + 1] = q.y;
        out[offset + 2] = q.z;
        out[offset + 3] = q.w;
    }

    /**
     * 把当前刚体位姿写回骨骼属性并重建原生姿态。
     *
     * <p>对每个刚体：{@code P = baseRotation⁻¹ · W}（模型空间全局朝向），
     * {@code D = P · B0⁻¹}（相对死亡瞬间的增量），再按
     * {@code L = C⁻¹ · D_parent⁻¹ · D · C · L0} 得局部旋转。
     */
    void rebuildPose() {
        simulation.readTransforms(bodyPosition, bodyRotation);

        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            scratchA.set(bodyRotation[i * 4], bodyRotation[i * 4 + 1], bodyRotation[i * 4 + 2],
                    bodyRotation[i * 4 + 3]);
            scratchA.set(scratchB.set(baseRotation).conjugate().mul(scratchA));
            delta[i].set(scratchA).mul(scratchC.set(capturedGlobal[i]).invert());
        }

        System.arraycopy(base, 0, attributes, 0, Math.min(base.length, attributes.length));
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            int parent = PlayerRagdollRig.BODIES[i].parent();
            // L = C⁻¹ · D_parent⁻¹ · D · C · L0
            scratchA.set(chainFrame[i]).conjugate();
            if (parent >= 0) {
                scratchA.mul(scratchB.set(delta[parent]).conjugate());
            }
            scratchA.mul(delta[i]).mul(chainFrame[i]).mul(capturedLocal[i]);
            MathUtil.getEulerAnglesZYX(scratchA, euler);
            int offset = rig.bone[i] * ATTR;
            attributes[offset] = euler.x;
            attributes[offset + 1] = euler.y;
            attributes[offset + 2] = euler.z;
        }

        if (!renderState.extract(model)) {
            throw new IllegalStateException("native pose extraction failed while rebuilding a player ragdoll");
        }
        measureAnchor();
        poseBuilt = true;
    }

    /** 用骨盆的骨骼矩阵校准模型锚点：世界 = 锚点 + 缩放 · 模型坐标。 */
    private void measureAnchor() {
        var pose = renderState.getNativeState().getBonePoses().getPose(rig.bone[0], matrixScratch);
        centerScratch.set(PlayerRagdollRig.centerX(0), PlayerRagdollRig.centerY(0),
                PlayerRagdollRig.centerZ(0));
        pose.transformPosition(centerScratch);
        anchorX = bodyPosition[0] - widthScale * centerScratch.x;
        anchorY = bodyPosition[1] - heightScale * centerScratch.y;
        anchorZ = bodyPosition[2] - widthScale * centerScratch.z;
    }

    /**
     * 推进物理（固定步长累积，掉帧时限制补步数）。
     *
     * @return 本帧是否真的推进过（位姿已重建）
     */
    boolean advance(float seconds) {
        return advance(seconds, false);
    }

    /**
     * @param coarse 多人预算下的 20 Hz 远距/超额模式；Jolt 仍做两个碰撞子步，近景路径不变
     */
    boolean advance(float seconds, boolean coarse) {
        if (settled) {
            return false;
        }
        float fixedStep = coarse ? COARSE_STEP : FIXED_STEP;
        int maxSubsteps = coarse ? MAX_COARSE_SUBSTEPS : MAX_SUBSTEPS;
        accumulator += Math.min(seconds, MAX_FRAME_SECONDS);
        int steps = 0;
        while (accumulator >= fixedStep && steps < maxSubsteps) {
            simulation.step(fixedStep);
            accumulator -= fixedStep;
            steps++;
        }
        if (steps == maxSubsteps) {
            accumulator = 0f;
        }
        if (steps > 0) {
            rebuildPose();
            if (terrain != null) {
                // 尸体被撞飞/炸飞后会离开出生点的扫描范围：跟着骨盆把新的方块补成静态盒。
                terrain.ensure(simulation, bodyPosition[0], bodyPosition[1], bodyPosition[2]);
            }
            updateQuietWindow(fixedStep * steps);
        }
        return steps > 0;
    }

    /** 速度已足够低时累计静止窗口；窗口够长就当作睡着（跳过后续步进）。 */
    private void updateQuietWindow(float advancedSeconds) {
        float maxLinear = 0f;
        float maxAngular = 0f;
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            maxLinear = Math.max(maxLinear, simulation.linearSpeed(i));
            maxAngular = Math.max(maxAngular, simulation.angularSpeed(i));
        }
        if (maxLinear < 0.15f && maxAngular < 0.7f) {
            quietSeconds += advancedSeconds;
        } else {
            quietSeconds = 0f;
        }
        if (quietSeconds >= QUIET_SECONDS_TO_SETTLE) {
            settled = true;
        }
    }

    boolean asleep() {
        // Jolt 的睡眠结果只读取一次并锁存；之前每帧会对 15 个刚体重复做 JNI isActive 查询。
        // 爆炸冲量会清 settled，因此之后仍能重新唤醒。
        if (!settled && simulation.allAsleep()) {
            settled = true;
        }
        return settled;
    }

    void applyBlast(float x, float y, float z, float speed) {
        settled = false;
        quietSeconds = 0f;
        simulation.applyBlast(x, y, z, speed);
        rebuildPose();
    }

    /** 死亡后收到的方块爆炸（由客户端爆炸包驱动）；只有真的推到刚体才唤醒这具布娃娃。 */
    boolean applyExplosion(float x, float y, float z, float power) {
        if (!simulation.applyExplosion(x, y, z, power)) {
            return false;
        }
        settled = false;
        quietSeconds = 0f;
        rebuildPose();
        return true;
    }

    int entityId() {
        return entityId;
    }

    GeoModel source() {
        return source;
    }

    String modelId() {
        return modelId;
    }

    GeoModelState renderState() {
        return renderState;
    }

    float widthScale() {
        return widthScale;
    }

    float heightScale() {
        return heightScale;
    }

    @Nullable
    ResourceLocation texture() {
        return texture;
    }

    void texture(@Nullable ResourceLocation value) {
        this.texture = value;
    }

    float anchorX() {
        return anchorX;
    }

    float anchorY() {
        return anchorY;
    }

    float anchorZ() {
        return anchorZ;
    }

    float[] bodyPositions() {
        return bodyPosition;
    }

    float[] bodyRotations() {
        return bodyRotation;
    }

    PlayerRagdollSimulation simulation() {
        return simulation;
    }

    boolean poseBuilt() {
        return poseBuilt;
    }

    @Override
    public void close() {
        simulation.close();
        renderState.close();
    }
}
