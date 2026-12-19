package com.kinetic.client.playerragdoll;

import com.github.stephengold.joltjni.Body;
import com.github.stephengold.joltjni.BodyCreationSettings;
import com.github.stephengold.joltjni.BodyInterface;
import com.github.stephengold.joltjni.BoxShape;
import com.github.stephengold.joltjni.BroadPhaseLayerInterfaceTable;
import com.github.stephengold.joltjni.CollisionGroup;
import com.github.stephengold.joltjni.GroupFilterTable;
import com.github.stephengold.joltjni.JobSystem;
import com.github.stephengold.joltjni.MassProperties;
import com.github.stephengold.joltjni.ObjectLayerPairFilterTable;
import com.github.stephengold.joltjni.ObjectVsBroadPhaseLayerFilterTable;
import com.github.stephengold.joltjni.PhysicsSettings;
import com.github.stephengold.joltjni.PhysicsSystem;
import com.github.stephengold.joltjni.Quat;
import com.github.stephengold.joltjni.RVec3;
import com.github.stephengold.joltjni.SixDofConstraintSettings;
import com.github.stephengold.joltjni.TempAllocator;
import com.github.stephengold.joltjni.TwoBodyConstraint;
import com.github.stephengold.joltjni.Vec3;
import com.github.stephengold.joltjni.enumerate.EActivation;
import com.github.stephengold.joltjni.enumerate.EAxis;
import com.github.stephengold.joltjni.enumerate.EConstraintSpace;
import com.github.stephengold.joltjni.enumerate.EMotionType;
import com.github.stephengold.joltjni.enumerate.EOverrideMassProperties;
import com.github.stephengold.joltjni.enumerate.ESwingType;
import org.joml.Quaternionf;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 玩家自研布娃娃的 Jolt 世界：15 个盒刚体 + 14 个六自由度关节 + 地形静态盒。
 *
 * <p>只使用 Zarith 提供的 joltjni（Jolt Physics 的 Java 绑定）与 Jolt 原生库。与 Ragdollified 的
 * 六刚体玩家骨架无关：这里的刚体数量、形状、关节都是按 KINETIC 玩家模型（骨盆/胸口/头、上臂/
 * 前臂/手、大腿/小腿/脚）定制的。
 *
 * <p>关节限制用 Jolt {@code SixDOFConstraint} 的 SwingTwist 体系：约束 X 轴 = 扭转（绕肢体长轴），
 * Y/Z = 两个摆动方向。死亡瞬间的初始姿态会先把限制放宽到包含它（见
 * {@link PlayerRagdollSwingTwist}），否则 Jolt 会立刻把肢体拉回限制内、第一帧就跳变。
 *
 * <p>全部刚体共用同一个碰撞组过滤器：只对「关节直接相连」或「静止姿态本来相贴」的刚体对禁用
 * 自碰撞（它们贴面或互相嵌在关节处），其余刚体彼此正常碰撞；与地形（layer 0）也正常碰撞。
 */
final class PlayerRagdollSimulation implements AutoCloseable {
    private static final int OBJECT_LAYER_STATIC = 0;
    private static final int OBJECT_LAYER_DYNAMIC = 1;
    private static final int BROAD_PHASE_STATIC = 0;
    private static final int BROAD_PHASE_DYNAMIC = 1;
    private static final int MAX_BODIES = 512;
    private static final int MAX_BODY_PAIRS = 1024;

    private static boolean sharesJoint(int a, int b) {
        for (PlayerRagdollRig.Joint joint : PlayerRagdollRig.JOINTS) {
            if ((joint.parent() == a && joint.child() == b)
                    || (joint.parent() == b && joint.child() == a)) {
                return true;
            }
        }
        return false;
    }

    /** 静止姿态下两个盒的 AABB 是否相贴/相交（<1cm 间隙）。 */
    private static boolean restBoxesTouch(int a, int b) {
        float gapX = Math.abs(PlayerRagdollRig.centerX(a) - PlayerRagdollRig.centerX(b))
                - PlayerRagdollRig.halfX(a) - PlayerRagdollRig.halfX(b);
        float gapY = Math.abs(PlayerRagdollRig.centerY(a) - PlayerRagdollRig.centerY(b))
                - PlayerRagdollRig.halfY(a) - PlayerRagdollRig.halfY(b);
        float gapZ = Math.abs(PlayerRagdollRig.centerZ(a) - PlayerRagdollRig.centerZ(b))
                - PlayerRagdollRig.halfZ(a) - PlayerRagdollRig.halfZ(b);
        return gapX < 0.0125f && gapY < 0.0125f && gapZ < 0.0125f;
    }
    private static final int MAX_CONTACT_CONSTRAINTS = 512;
    /** 包内诊断：验证构造失败不会留下原生世界。客户端线程单线程访问。 */
    private static int liveSystems;

    static int liveSystemCount() {
        return liveSystems;
    }

    /** 重力（格/秒²）：按 1 格 ≈ 1 m 取地球重力的 9.81。 */
    static final float GRAVITY = 9.81f;
    /** 爆炸给尸体的最大速度（格/秒，爆心处）；沿用致死爆炸踢的基准。 */
    static final float EXPLOSION_MAX_SPEED = 10f;

    private PhysicsSystem system;
    private final BodyInterface bodyInterface;
    private final TempAllocator allocator;
    private final JobSystem jobSystem;
    private final Body[] bodies = new Body[PlayerRagdollRig.BODY_COUNT];
    private final int[] bodyIds = new int[PlayerRagdollRig.BODY_COUNT];
    private final List<TwoBodyConstraint> constraints = new ArrayList<>(PlayerRagdollRig.JOINTS.length);
    private GroupFilterTable selfFilter;
    private final List<BoxShape> shapes = new ArrayList<>();
    /** 相同半尺寸的地形盒共享一份原生形状；刚体仍各自独立。 */
    private final Map<StaticShapeKey, BoxShape> staticShapes = new HashMap<>();
    private record StaticShapeKey(float halfX, float halfY, float halfZ) {
    }
    /** 关节锚点（格），按刚体下标；根没有锚点。 */
    private final float[] anchorX = new float[PlayerRagdollRig.BODY_COUNT];
    private final float[] anchorY = new float[PlayerRagdollRig.BODY_COUNT];
    private final float[] anchorZ = new float[PlayerRagdollRig.BODY_COUNT];

    private final RVec3 scratchPosition = new RVec3();
    private final Quat scratchRotation = new Quat();
    private final Vec3 scratchVelocity = new Vec3();
    private boolean closed;

    private PlayerRagdollSimulation(TempAllocator allocator, JobSystem jobSystem) {
        this.allocator = allocator;
        this.jobSystem = jobSystem;

        try {
            var layerMap = new BroadPhaseLayerInterfaceTable(2, 2);
            layerMap.mapObjectToBroadPhaseLayer(OBJECT_LAYER_STATIC, BROAD_PHASE_STATIC);
            layerMap.mapObjectToBroadPhaseLayer(OBJECT_LAYER_DYNAMIC, BROAD_PHASE_DYNAMIC);
            var objectPairFilter = new ObjectLayerPairFilterTable(2);
            objectPairFilter.enableCollision(OBJECT_LAYER_DYNAMIC, OBJECT_LAYER_DYNAMIC);
            objectPairFilter.enableCollision(OBJECT_LAYER_DYNAMIC, OBJECT_LAYER_STATIC);
            var broadPhaseFilter = new ObjectVsBroadPhaseLayerFilterTable(layerMap, 2, objectPairFilter, 2);

            this.system = new PhysicsSystem();
            system.init(MAX_BODIES, 0, MAX_BODY_PAIRS, MAX_CONTACT_CONSTRAINTS,
                    layerMap, broadPhaseFilter, objectPairFilter);
            system.setGravity(0f, -GRAVITY, 0f);

            PhysicsSettings settings = system.getPhysicsSettings();
            settings.setAllowSleeping(true);
            settings.setNumVelocitySteps(16);
            settings.setNumPositionSteps(4);
            settings.setPenetrationSlop(0.003f);
            system.setPhysicsSettings(settings);

            this.bodyInterface = system.getBodyInterfaceNoLock();
            // 每个刚体一个子组。只关掉「直接关节相连或静止姿态本来贴在一起」的刚体对，
            // 其余刚体之间保留碰撞——否则手臂会穿进躯干、大腿会穿进胸口（整具尸体团成一团）。
            this.selfFilter = new GroupFilterTable(PlayerRagdollRig.BODY_COUNT);
            for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
                for (int j = i + 1; j < PlayerRagdollRig.BODY_COUNT; j++) {
                    if (sharesJoint(i, j) || restBoxesTouch(i, j)) {
                        selfFilter.disableCollision(i, j);
                    }
                }
            }
            liveSystems++;
        } catch (RuntimeException | Error failure) {
            // 构造器抛错时外部拿不到对象；已分配的 filter 和 PhysicsSystem 必须在内部释放。
            if (selfFilter != null) {
                try {
                    selfFilter.close();
                } catch (RuntimeException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
                selfFilter = null;
            }
            if (system != null) {
                try {
                    system.forgetMe();
                    system.close();
                } catch (RuntimeException closeFailure) {
                    failure.addSuppressed(closeFailure);
                }
                system = null;
            }
            throw failure;
        }
    }

    /**
     * 建一具布娃娃。
     *
     * @param rig            解析后的骨骼映射（锚点、骨骼下标）
     * @param positions      15×3 世界位置（x,y,z）
     * @param rotations      15×4 世界朝向（x,y,z,w）
     * @param linearVelocity 15×3 初速度（可 null）
     * @param angularVelocity 15×3 初角速度（可 null）
     */
    static PlayerRagdollSimulation create(PlayerRagdollRig.Resolved rig,
                                          float[] positions, float[] rotations,
                                          float[] linearVelocity, float[] angularVelocity,
                                          TempAllocator allocator, JobSystem jobSystem) {
        PlayerRagdollSimulation simulation = new PlayerRagdollSimulation(allocator, jobSystem);
        try {
            for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
                simulation.anchorX[i] = rig.anchorX[i] * PlayerRagdollRig.MODEL_UNIT;
                simulation.anchorY[i] = rig.anchorY[i] * PlayerRagdollRig.MODEL_UNIT;
                simulation.anchorZ[i] = rig.anchorZ[i] * PlayerRagdollRig.MODEL_UNIT;
            }
            simulation.buildBodies(positions, rotations, linearVelocity, angularVelocity);
            simulation.buildJoints(positions, rotations);
            return simulation;
        } catch (RuntimeException | Error failure) {
            simulation.close();
            throw failure;
        }
    }

    private void buildBodies(float[] positions, float[] rotations,
                             float[] linearVelocity, float[] angularVelocity) {
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            float hx = PlayerRagdollRig.halfX(i);
            float hy = PlayerRagdollRig.halfY(i);
            float hz = PlayerRagdollRig.halfZ(i);
            // 细小刚体（手/脚）在 Jolt 默认凸半径 0.05 下会变成圆球——显式给个小的凸半径。
            float radius = Math.min(hx, Math.min(hy, hz)) * 0.15f;
            var shape = new BoxShape(new Vec3(hx, hy, hz), radius);
            shapes.add(shape);

            var settings = new BodyCreationSettings(shape,
                    new RVec3(positions[i * 3], positions[i * 3 + 1], positions[i * 3 + 2]),
                    new Quat(rotations[i * 4], rotations[i * 4 + 1], rotations[i * 4 + 2], rotations[i * 4 + 3]),
                    EMotionType.Dynamic, OBJECT_LAYER_DYNAMIC);
            var mass = new MassProperties();
            try {
                mass.setMass(PlayerRagdollRig.BODIES[i].mass());
                settings.setOverrideMassProperties(EOverrideMassProperties.CalculateInertia);
                settings.setMassPropertiesOverride(mass);
                settings.setFriction(0.7f);
                settings.setRestitution(0.0f);
                settings.setLinearDamping(0.02f);
                settings.setAngularDamping(i == 5 || i == 8 ? 0.3f : (i == 11 || i == 14 ? 0.2f : 0.08f));
                if (i == 5 || i == 8) {
                    // 手的盒子极小（1×1×2 像素），转动惯量微乎其微：腕部限制一受力就高频抖动。
                    settings.setInertiaMultiplier(8f);
                } else if (i == 11 || i == 14) {
                    // 脚也小（1×1×1 像素）：踝部限制处的同种抖动。
                    settings.setInertiaMultiplier(4f);
                }
                settings.setAllowSleeping(true);
                settings.setMaxAngularVelocity(25f);
                settings.setCollisionGroup(new CollisionGroup(selfFilter, 1, i));
                if (linearVelocity != null) {
                    settings.setLinearVelocity(linearVelocity[i * 3], linearVelocity[i * 3 + 1], linearVelocity[i * 3 + 2]);
                }
                if (angularVelocity != null) {
                    settings.setAngularVelocity(angularVelocity[i * 3], angularVelocity[i * 3 + 1], angularVelocity[i * 3 + 2]);
                }
                Body body = bodyInterface.createBody(settings);
                if (body == null) {
                    throw new IllegalStateException("Jolt refused player ragdoll body " + i);
                }
                bodyInterface.addBody(body, EActivation.Activate);
                bodies[i] = body;
                bodyIds[i] = body.getId();
            } finally {
                // joltjni 的这些设置对象各自持有一份原生内存，用完即放。
                settings.close();
                mass.close();
            }
        }
    }

    private void buildJoints(float[] positions, float[] rotations) {
        var frame = new Quaternionf();
        var relative = new Quaternionf();
        var inConstraint = new Quaternionf();
        var qa = new Quaternionf();
        var qb = new Quaternionf();
        float[] angles = new float[3];

        for (PlayerRagdollRig.Joint joint : PlayerRagdollRig.JOINTS) {
            int a = joint.parent();
            int b = joint.child();

            PlayerRagdollSwingTwist.frame(joint, frame);

            qa.set(rotations[a * 4], rotations[a * 4 + 1], rotations[a * 4 + 2], rotations[a * 4 + 3]);
            qb.set(rotations[b * 4], rotations[b * 4 + 1], rotations[b * 4 + 2], rotations[b * 4 + 3]);
            relative.set(qa).conjugate().mul(qb);
            PlayerRagdollSwingTwist.toConstraint(frame, relative, inConstraint);
            PlayerRagdollSwingTwist.angles(inConstraint, angles);
            // 限制放宽到包含死亡姿态 —— 否则 Jolt 会在首步把肢体硬拉回限制内。
            float twistMin = Math.min((float) Math.toRadians(joint.twistMin()), angles[0]) - 1.0e-4f;
            float twistMax = Math.max((float) Math.toRadians(joint.twistMax()), angles[0]) + 1.0e-4f;
            float swingYMin = Math.min((float) Math.toRadians(joint.swingYMin()), angles[1]) - 1.0e-4f;
            float swingYMax = Math.max((float) Math.toRadians(joint.swingYMax()), angles[1]) + 1.0e-4f;
            float swingZMin = Math.min((float) Math.toRadians(joint.swingZMin()), angles[2]) - 1.0e-4f;
            float swingZMax = Math.max((float) Math.toRadians(joint.swingZMax()), angles[2]) + 1.0e-4f;

            var settings = new SixDofConstraintSettings();
            try {
                settings.setSpace(EConstraintSpace.LocalToBodyCom);
                // 关节锚点只有一份：子骨骼的枢轴。分别换算到两个刚体的局部坐标。
                settings.setPosition1(new RVec3(
                        anchorX[b] - PlayerRagdollRig.centerX(a),
                        anchorY[b] - PlayerRagdollRig.centerY(a),
                        anchorZ[b] - PlayerRagdollRig.centerZ(a)));
                settings.setPosition2(new RVec3(
                        anchorX[b] - PlayerRagdollRig.centerX(b),
                        anchorY[b] - PlayerRagdollRig.centerY(b),
                        anchorZ[b] - PlayerRagdollRig.centerZ(b)));
                settings.setAxisX1(new Vec3(joint.axisXx(), joint.axisXy(), joint.axisXz()));
                settings.setAxisY1(new Vec3(joint.axisYx(), joint.axisYy(), joint.axisYz()));
                settings.setAxisX2(new Vec3(joint.axisXx(), joint.axisXy(), joint.axisXz()));
                settings.setAxisY2(new Vec3(joint.axisYx(), joint.axisYy(), joint.axisYz()));
                settings.setSwingType(ESwingType.Pyramid);
                settings.makeFixedAxis(EAxis.TranslationX);
                settings.makeFixedAxis(EAxis.TranslationY);
                settings.makeFixedAxis(EAxis.TranslationZ);
                settings.setLimitedAxis(EAxis.RotationX, twistMin, twistMax);
                settings.setLimitedAxis(EAxis.RotationY, swingYMin, swingYMax);
                settings.setLimitedAxis(EAxis.RotationZ, swingZMin, swingZMax);

                TwoBodyConstraint constraint = settings.create(bodies[a], bodies[b]);
                constraint.setNumVelocityStepsOverride(24);
                constraint.setNumPositionStepsOverride(8);
                system.addConstraint(constraint);
                constraints.add(constraint);
            } finally {
                settings.close();
            }
        }
    }

    void step(float seconds) {
        system.update(seconds, 2, allocator, jobSystem);
    }

    /** 批量加完静态地形盒后重建一次 broadphase（与 Zarith 在大量静态体后的做法一致）。 */
    void optimizeBroadPhase() {
        system.optimizeBroadPhase();
    }

    /** 测试用：相同地形尺寸应只持有一份原生形状。 */
    int staticShapeCount() {
        return staticShapes.size();
    }

    /** 读出 15 个刚体的世界位置与朝向。 */
    void readTransforms(float[] positions, float[] rotations) {
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            bodyInterface.getPositionAndRotation(bodyIds[i], scratchPosition, scratchRotation);
            positions[i * 3] = (float) scratchPosition.x();
            positions[i * 3 + 1] = (float) scratchPosition.y();
            positions[i * 3 + 2] = (float) scratchPosition.z();
            rotations[i * 4] = scratchRotation.getX();
            rotations[i * 4 + 1] = scratchRotation.getY();
            rotations[i * 4 + 2] = scratchRotation.getZ();
            rotations[i * 4 + 3] = scratchRotation.getW();
        }
    }

    boolean allAsleep() {
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            if (bodyInterface.isActive(bodyIds[i])) {
                return false;
            }
        }
        return true;
    }

    boolean isActive(int body) {
        return bodyInterface.isActive(bodyIds[body]);
    }

    float linearSpeed(int body) {
        bodyInterface.getLinearVelocity(bodyIds[body], scratchVelocity);
        return scratchVelocity.length();
    }

    float angularSpeed(int body) {
        return bodyInterface.getAngularVelocity(bodyIds[body]).length();
    }

    /** 给某个刚体的速度加一个增量（线速度，格/秒）。 */
    private void addVelocity(int body, float vx, float vy, float vz) {
        bodyInterface.getLinearVelocity(bodyIds[body], scratchVelocity);
        bodyInterface.setLinearVelocity(bodyIds[body], new Vec3(
                scratchVelocity.getX() + vx, scratchVelocity.getY() + vy, scratchVelocity.getZ() + vz));
        bodyInterface.activateBody(bodyIds[body]);
    }

    /** 给所有刚体加同样的线速度增量。 */
    void addLinearVelocity(float vx, float vy, float vz) {
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            addVelocity(i, vx, vy, vz);
        }
    }

    /** 直接设置所有刚体的线速度。 */
    void setLinearVelocity(float vx, float vy, float vz) {
        var v = new Vec3(vx, vy, vz);
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            bodyInterface.setLinearVelocity(bodyIds[i], v);
            bodyInterface.activateBody(bodyIds[i]);
        }
    }

    /**
     * 爆炸冲击：按每个刚体到爆心的距离分配速度（越近越快），方向沿爆心→该刚体，
     * 并保证一个向上的仰角（否则贴地爆炸把尸体平推）。
     */
    void applyBlast(float centreX, float centreY, float centreZ, float speed) {
        float[] positions = new float[PlayerRagdollRig.BODY_COUNT * 3];
        float[] rotations = new float[PlayerRagdollRig.BODY_COUNT * 4];
        readTransforms(positions, rotations);
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            float px = positions[i * 3] - centreX;
            float py = positions[i * 3 + 1] - centreY;
            float pz = positions[i * 3 + 2] - centreZ;
            float distance = (float) Math.sqrt(px * px + py * py + pz * pz);
            float share = Math.min(1.3f, Math.max(0.6f, 1.0f / Math.max(0.3f, distance)));
            float horizontal = (float) Math.sqrt(px * px + pz * pz);
            float dx = horizontal > 1.0e-3f ? px / horizontal : 0f;
            float dz = horizontal > 1.0e-3f ? pz / horizontal : 0f;
            float elevation = Math.max((float) Math.toRadians(25), Math.min((float) Math.toRadians(60),
                    (float) Math.atan2(py + 0.4f, Math.max(horizontal, 0.05f))));
            float horizontalSpeed = (float) Math.cos(elevation) * speed * share;
            addVelocity(i, dx * horizontalSpeed,
                    (float) Math.sin(elevation) * speed * share, dz * horizontalSpeed);
        }
    }

    /**
     * 死亡后收到的爆炸（{@code ClientboundExplodePacket}）：按每个刚体到爆心的距离做和原版爆炸相同的
     * 线性衰减。原版的范围是 {@code power × 2}（TNT power=4，影响 8 格），这里用同一范围；速度基准是
     * {@link #EXPLOSION_MAX_SPEED}，并像 {@link #applyBlast} 一样给一个向上的仰角下限，
     * 免得贴地爆炸把平躺的尸体只往地面里推。
     *
     * @return 是否至少有一个刚体被推动
     */
    boolean applyExplosion(float centreX, float centreY, float centreZ, float power) {
        if (power <= 0f) {
            return false;
        }
        float reach = power * 2f;
        float[] positions = new float[PlayerRagdollRig.BODY_COUNT * 3];
        float[] rotations = new float[PlayerRagdollRig.BODY_COUNT * 4];
        readTransforms(positions, rotations);
        boolean pushed = false;
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            float px = positions[i * 3] - centreX;
            float py = positions[i * 3 + 1] - centreY;
            float pz = positions[i * 3 + 2] - centreZ;
            float distance = (float) Math.sqrt(px * px + py * py + pz * pz);
            if (distance >= reach) {
                continue;
            }
            float falloff = 1f - distance / reach;
            float horizontal = (float) Math.sqrt(px * px + pz * pz);
            float dx = horizontal > 1.0e-3f ? px / horizontal : 0f;
            float dz = horizontal > 1.0e-3f ? pz / horizontal : 0f;
            float elevation = Math.max((float) Math.toRadians(25), Math.min((float) Math.toRadians(60),
                    (float) Math.atan2(py + 0.4f, Math.max(horizontal, 0.05f))));
            float speed = EXPLOSION_MAX_SPEED * falloff;
            float horizontalSpeed = (float) Math.cos(elevation) * speed;
            addVelocity(i, dx * horizontalSpeed, (float) Math.sin(elevation) * speed, dz * horizontalSpeed);
            pushed = true;
        }
        return pushed;
    }

    /** 添加一个静态盒（地形或测试墙）；返回刚体 id。 */
    int addStaticBox(float centreX, float centreY, float centreZ,
                     float halfX, float halfY, float halfZ) {
        float radius = Math.min(halfX, Math.min(halfY, halfZ)) * 0.4f;
        var key = new StaticShapeKey(halfX, halfY, halfZ);
        BoxShape shape = staticShapes.get(key);
        if (shape == null) {
            shape = new BoxShape(new Vec3(halfX, halfY, halfZ), radius);
            staticShapes.put(key, shape);
            shapes.add(shape);
        }
        var settings = new BodyCreationSettings(shape,
                new RVec3(centreX, centreY, centreZ), Quat.sIdentity(), EMotionType.Static, OBJECT_LAYER_STATIC);
        try {
            settings.setFriction(0.9f);
            settings.setRestitution(0.0f);
            Body body = bodyInterface.createBody(settings);
            if (body == null) {
                throw new IllegalStateException("Jolt refused a player ragdoll terrain box");
            }
            bodyInterface.addBody(body, EActivation.DontActivate);
            return body.getId();
        } finally {
            settings.close();
        }
    }

    /**
     * 释放这个 Jolt 世界。
     *
     * <p>顺序按 Jolt 的约束：先 {@code removeAllConstraints} 把约束从系统摘掉，再关闭我们持有的
     * 约束句柄（在移除前 close 会让系统还指着已释放的约束）；随后 {@code removeAllBodies} +
     * {@code destroyAllBodies} 才真正销毁刚体（只 remove 不 destroy 会把原生内存留到进程结束）。
     * 最后依次释放形状、自碰撞过滤器（它们都还有引用计数）与 {@code PhysicsSystem} 本身。
     */
    @Override
    public void close() {
        if (closed) {
            return;
        }
        closed = true;
        system.removeAllConstraints();
        for (TwoBodyConstraint constraint : constraints) {
            constraint.close();
        }
        constraints.clear();
        system.removeAllBodies();
        system.destroyAllBodies();
        for (BoxShape shape : shapes) {
            shape.close();
        }
        shapes.clear();
        staticShapes.clear();
        selfFilter.close();
        system.forgetMe();
        system.close();
        liveSystems--;
    }
}
