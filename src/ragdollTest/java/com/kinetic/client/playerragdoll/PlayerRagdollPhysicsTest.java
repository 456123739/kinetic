package com.kinetic.client.playerragdoll;

import com.kinetic.geckolib3.geo.render.built.GeoModel;
import com.kinetic.geckolib3.model.AnimatedGeoModel;
import com.kinetic.natives.render.NativeModelState;
import com.github.stephengold.joltjni.JobSystem;
import com.github.stephengold.joltjni.JobSystemSingleThreaded;
import com.github.stephengold.joltjni.TempAllocator;
import com.github.stephengold.joltjni.TempAllocatorImpl;
import com.raiiiden.zarith.core.jolt.ZarithJolt;
import net.minecraft.world.phys.shapes.Shapes;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 玩家自研布娃娃（15 刚体、Jolt）的真实离线物理测试：不启动 Minecraft，也不走 Ragdollified。
 */
class PlayerRagdollPhysicsTest {
    private static final Path STEVE_MODEL =
            Path.of("src/main/resources/assets/kinetic/builtin/misc/2_steve/models/main.json");

    private static GeoModel model;
    private static AnimatedGeoModel animated;
    private static PlayerRagdollRig.Resolved rig;
    /** 与生产同构：KINETIC 用自己的 TempAllocator，不借 Zarith 服务端的 shared 那个。 */
    private static TempAllocator allocator;
    private static JobSystem jobSystem;

    @BeforeAll
    static void setUp() throws Exception {
        ZarithJolt.setGameDirectory(Path.of("build", "jolt-test-dir"));
        assertTrue(ZarithJolt.load(), "Jolt native should load: " + ZarithJolt.failureReason());
        allocator = new TempAllocatorImpl(32 << 20);
        jobSystem = new JobSystemSingleThreaded(2048);
        model = com.kinetic.format.parser.RagdollModelFixture.load(STEVE_MODEL);
        animated = new AnimatedGeoModel(model);
        rig = PlayerRagdollRig.resolve(animated);
        assertNotNull(rig, "steve model must resolve the 15-body player skeleton");
    }

    // ------------------------------------------------------------------ helpers

    static float[] restPose() {
        return new AnimatedGeoModel(model).getBoneAttributes().clone();
    }

    static float[] deathPose() {
        float[] attributes = restPose();
        // 死亡瞬间的典型动态姿态：肘部屈曲、膝部微屈、头颈偏转。
        setRotation(attributes, "RightForeArm", 0.45f, 0f, 0f);
        setRotation(attributes, "LeftForeArm", 0.4f, 0f, 0f);
        setRotation(attributes, "RightLowerLeg", -0.2f, 0f, 0f);
        setRotation(attributes, "LeftLowerLeg", -0.15f, 0f, 0f);
        setRotation(attributes, "Head", 0.1f, 0.3f, 0f);
        return attributes;
    }

    static void setRotation(float[] attributes, String bone, float x, float y, float z) {
        var b = animated.getBoneMap().get(com.kinetic.geckolib3.core.molang.util.StringPool.computeIfAbsent(bone));
        int index = animated.getSortedBones().indexOf(b);
        int off = index * AnimatedGeoModel.BONE_ATTRIBUTE_COUNT;
        attributes[off] = x;
        attributes[off + 1] = y;
        attributes[off + 2] = z;
    }

    static PlayerRagdollInstance instance(float[] captured) {
        return new PlayerRagdollInstance(1, model, "misc/2_steve", captured, 1f, 1f, null,
                0f, 0f, 0f, 0f, rig, allocator, jobSystem, null);
    }

    static PlayerRagdollInstance grounded(float[] captured) {
        var instance = instance(captured);
        instance.simulation().addStaticBox(0f, -0.5f, 0f, 30f, 0.5f, 30f);
        return instance;
    }

    static float comY(PlayerRagdollInstance instance) {
        double sum = 0;
        double mass = 0;
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            sum += PlayerRagdollRig.BODIES[i].mass() * instance.bodyPositions()[i * 3 + 1];
            mass += PlayerRagdollRig.BODIES[i].mass();
        }
        return (float) (sum / mass);
    }

    static void run(PlayerRagdollInstance instance, int ticks) {
        for (int i = 0; i < ticks; i++) {
            instance.advance(1f / 60f);
        }
    }

    static float lowestCorner(PlayerRagdollInstance instance) {
        float lowest = Float.POSITIVE_INFINITY;
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            lowest = Math.min(lowest, lowestCorner(instance, i));
        }
        return lowest;
    }

    static float lowestCorner(PlayerRagdollInstance instance, int body) {
        var q = new Quaternionf(instance.bodyRotations()[body * 4], instance.bodyRotations()[body * 4 + 1],
                instance.bodyRotations()[body * 4 + 2], instance.bodyRotations()[body * 4 + 3]);
        float hx = PlayerRagdollRig.halfX(body);
        float hy = PlayerRagdollRig.halfY(body);
        float hz = PlayerRagdollRig.halfZ(body);
        float lowest = Float.POSITIVE_INFINITY;
        for (int corner = 0; corner < 8; corner++) {
            var v = new Vector3f((corner & 1) == 0 ? -hx : hx, (corner & 2) == 0 ? -hy : hy,
                    (corner & 4) == 0 ? -hz : hz).rotate(q);
            lowest = Math.min(lowest, instance.bodyPositions()[body * 3 + 1] + v.y);
        }
        return lowest;
    }

    /** 量一个关节当前的三轴角度（度）：0 扭转、1 摆动 Y、2 摆动 Z。 */
    static float[] jointAngles(PlayerRagdollInstance instance, PlayerRagdollRig.Joint joint) {
        var qa = new Quaternionf(instance.bodyRotations()[joint.parent() * 4],
                instance.bodyRotations()[joint.parent() * 4 + 1], instance.bodyRotations()[joint.parent() * 4 + 2],
                instance.bodyRotations()[joint.parent() * 4 + 3]);
        var qb = new Quaternionf(instance.bodyRotations()[joint.child() * 4],
                instance.bodyRotations()[joint.child() * 4 + 1], instance.bodyRotations()[joint.child() * 4 + 2],
                instance.bodyRotations()[joint.child() * 4 + 3]);
        var relative = new Quaternionf(qa).conjugate().mul(qb);
        var frame = PlayerRagdollSwingTwist.frame(joint, new Quaternionf());
        var inConstraint = PlayerRagdollSwingTwist.toConstraint(frame, relative, new Quaternionf());
        float[] radians = new float[3];
        PlayerRagdollSwingTwist.angles(inConstraint, radians);
        return new float[]{(float) Math.toDegrees(radians[0]), (float) Math.toDegrees(radians[1]),
                (float) Math.toDegrees(radians[2])};
    }

    /** 无冲量：倒地→贴地→静止→Jolt 入睡，全程不穿地。 */
    @Test
    void ordinaryDeathFallsSettlesAndSleeps() {
        var instance = grounded(deathPose());
        float minLowest = Float.POSITIVE_INFINITY;
        boolean touched = false;
        float settledPelvis = Float.NaN;
        for (int tick = 0; tick < 900; tick++) {
            instance.advance(1f / 60f);
            float lowest = lowestCorner(instance);
            minLowest = Math.min(minLowest, lowest);
            assertTrue(lowest > -0.06f, "floor penetration at tick " + tick + ": " + lowest);
            if (lowest < 0.05f) {
                touched = true;
            }
            if (tick == 300) {
                settledPelvis = instance.bodyPositions()[1];
            }
            for (float value : instance.bodyPositions()) {
                assertFalse(Float.isNaN(value), "NaN position at tick " + tick);
            }
        }
        assertTrue(touched, "the corpse must touch the floor");
        assertTrue(instance.asleep(), "the grounded corpse should fall asleep");
        assertTrue(minLowest > -0.06f, "penetration: " + minLowest);
        assertTrue(Math.abs(instance.bodyPositions()[1] - settledPelvis) < 0.05f,
                "pelvis moved after t=15s: " + settledPelvis + " -> " + instance.bodyPositions()[1]);

        // 躺倒：躯干的上方向已经不是世界 +Y。
        var q = new Quaternionf(instance.bodyRotations()[0], instance.bodyRotations()[1],
                instance.bodyRotations()[2], instance.bodyRotations()[3]);
        float upY = new Vector3f(0f, 1f, 0f).rotate(q).y;
        assertTrue(upY < 0.45f, "torso should be lying down, upY=" + upY);
        instance.close();
    }

    /** 膝盖/手肘/胸口的关节真的能弯（死亡姿态的弯曲被保留，并会因重力而进一步折叠）。 */
    @Test
    void kneesElbowsAndChestBend() {
        var instance = grounded(deathPose());
        float maxKnee = 0f;
        float maxElbow = 0f;
        float maxSpine = 0f;
        for (int tick = 0; tick < 900; tick++) {
            instance.advance(1f / 60f);
            for (int j = 0; j < PlayerRagdollRig.JOINTS.length; j++) {
                var joint = PlayerRagdollRig.JOINTS[j];
                float[] angles = jointAngles(instance, joint);
                float bend = Math.max(Math.abs(angles[0]), Math.max(Math.abs(angles[1]), Math.abs(angles[2])));
                String child = PlayerRagdollRig.BODIES[joint.child()].boneName();
                if (child.contains("LowerLeg")) {
                    maxKnee = Math.max(maxKnee, bend);
                } else if (child.contains("ForeArm")) {
                    maxElbow = Math.max(maxElbow, bend);
                } else if (child.equals("UpperBody")) {
                    maxSpine = Math.max(maxSpine, bend);
                }
            }
        }
        assertTrue(maxKnee > 30f, "knees did not bend during the fall: " + maxKnee);
        assertTrue(maxElbow > 30f, "elbows did not bend during the fall: " + maxElbow);
        assertTrue(maxSpine > 5f, "chest did not bend during the fall: " + maxSpine);
        instance.close();
    }

    /** 限制必须被遵守：任意时刻各关节的角度都不超过（放宽到含初始姿态的）范围。 */
    @Test
    void jointLimitsAreRespected() {
        float[] captured = deathPose();
        var instance = grounded(captured);
        float[] initial = new float[PlayerRagdollRig.JOINTS.length * 3];
        float[][] limits = new float[PlayerRagdollRig.JOINTS.length][6];
        for (int j = 0; j < PlayerRagdollRig.JOINTS.length; j++) {
            var joint = PlayerRagdollRig.JOINTS[j];
            float[] angles = jointAngles(instance, joint);
            initial[j * 3] = angles[0];
            initial[j * 3 + 1] = angles[1];
            initial[j * 3 + 2] = angles[2];
            limits[j][0] = Math.min(joint.twistMin(), angles[0]);
            limits[j][1] = Math.max(joint.twistMax(), angles[0]);
            limits[j][2] = Math.min(joint.swingYMin(), angles[1]);
            limits[j][3] = Math.max(joint.swingYMax(), angles[1]);
            limits[j][4] = Math.min(joint.swingZMin(), angles[2]);
            limits[j][5] = Math.max(joint.swingZMax(), angles[2]);
        }
        for (int tick = 0; tick < 600; tick++) {
            instance.advance(1f / 60f);
            for (int j = 0; j < PlayerRagdollRig.JOINTS.length; j++) {
                float[] angles = jointAngles(instance, PlayerRagdollRig.JOINTS[j]);
                assertTrue(angles[0] >= limits[j][0] - 8f && angles[0] <= limits[j][1] + 8f,
                        "twist out of limits at tick " + tick + " joint " + j + ": " + angles[0]);
                assertTrue(angles[1] >= limits[j][2] - 8f && angles[1] <= limits[j][3] + 8f,
                        "swingY out of limits at tick " + tick + " joint " + j + ": " + angles[1]);
                assertTrue(angles[2] >= limits[j][4] - 8f && angles[2] <= limits[j][5] + 8f,
                        "swingZ out of limits at tick " + tick + " joint " + j + ": " + angles[2]);
            }
        }
        instance.close();
    }

    /**
     * 死亡后的方块爆炸（{@code ClientboundExplodePacket}）：按 2×power 范围、线性衰减推动刚体，
     * 推不到的远处爆炸完全不生效，被推到的尸体重新醒来并离地。
     */
    @Test
    void explosionAfterDeathWakesAndThrowsTheCorpse() {
        var instance = grounded(deathPose());
        run(instance, 900);
        assertTrue(instance.asleep(), "should be asleep before the explosion");

        // 射程外（power=1，范围 2 格）的爆炸不得推动它。
        assertFalse(instance.applyExplosion(40f, 2f, 0f, 1f), "far explosion must not reach the corpse");
        assertTrue(instance.asleep(), "a far explosion must not wake the corpse");

        float[] p = instance.bodyPositions().clone();
        float cx = p[0];
        float cy = p[1] + 0.05f;
        float cz = p[2];
        assertTrue(instance.applyExplosion(cx, cy, cz, 4f), "power 4 must reach the corpse");
        assertFalse(instance.asleep(), "explosion must wake the corpse");

        // 离爆心更近的胸口应比最远的脚得到更高的速度（线性衰减）；骨盆正好在爆心正下方，
        // 被仰角下限钳成纯竖直，不用它来比。
        float nearSpeed = instance.simulation().linearSpeed(1);
        float farSpeed = instance.simulation().linearSpeed(14);
        assertTrue(nearSpeed > farSpeed, "closer bodies must receive a stronger impulse: "
                + nearSpeed + " vs " + farSpeed);

        float before = comY(instance);
        float peak = before;
        for (int tick = 0; tick < 240; tick++) {
            instance.advance(1f / 60f);
            peak = Math.max(peak, comY(instance));
        }
        assertTrue(peak > before + 1.0f, "the explosion must lift the corpse: " + before + " -> " + peak);
        for (int tick = 0; tick < 600; tick++) {
            instance.advance(1f / 60f);
        }
        assertTrue(instance.asleep(), "the thrown corpse must settle again");
        assertTrue(lowestCorner(instance) > -0.06f, "penetration after the explosion: " + lowestCorner(instance));
        instance.close();
    }

    /** 爆炸冲量：被抛起、有界飞行、落回地面并再次入睡。 */
    @Test
    void blastLaunchesAndLands() {
        var instance = grounded(deathPose());
        run(instance, 900);
        assertTrue(instance.asleep(), "should be asleep before the blast");

        float restY = instance.bodyPositions()[1];
        float[] b = instance.bodyPositions();
        instance.applyBlast(b[0], b[1] - 0.2f, b[2], 10f);

        float peak = restY;
        boolean landed = false;
        boolean descending = false;
        for (int tick = 0; tick < 1200; tick++) {
            instance.advance(1f / 60f);
            peak = Math.max(peak, instance.bodyPositions()[1]);
            if (tick == 45) {
                assertTrue(peak > 3.4f, "10 m/s launch must produce a substantial ballistic arc: " + peak);
            }
            if (tick == 135) {
                descending = true;
                assertTrue(instance.bodyPositions()[1] < peak - 1.5f,
                        "gravity must bring the airborne body down promptly");
            }
            if (tick > 30 && instance.bodyPositions()[1] < 0.5f) {
                landed = true;
            }
            float low = lowestCorner(instance);
            assertTrue(low > -0.1f, "penetration after blast at " + tick + ": " + low);
        }
        assertTrue(descending, "ballistic descent phase was not observed");
        assertTrue(peak > restY + 0.4f, "blast did not launch the body: " + restY + " -> " + peak);
        assertTrue(landed, "the launched body must land (pelvisY=" + instance.bodyPositions()[1] + ")");
        assertTrue(instance.asleep(), "the body should settle again after landing");
        instance.close();
    }

    /**
     * 腾空段只有重力：对质心高度做 y = c + b t + a t² 最小二乘拟合，-2a 必须落在 9.81 附近。
     * 防止重力/步长调错后离线图看起来仍在“飘”（时间标签错 3 倍曾造成这种错觉）。
     */
    @Test
    void freeFlightFollowsEarthGravity() {
        var instance = grounded(deathPose());
        run(instance, 900);
        float[] b = instance.bodyPositions();
        instance.applyBlast(b[0], b[1] - 0.2f, b[2], 10f);

        double totalMass = 0;
        for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
            totalMass += PlayerRagdollRig.BODIES[i].mass();
        }
        double[] times = new double[240];
        double[] heights = new double[240];
        int samples = 0;
        for (int tick = 0; tick < 240 && samples < times.length; tick++) {
            instance.advance(1f / 60f);
            if (lowestCorner(instance) > 0.05f) {
                double com = 0;
                for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
                    com += PlayerRagdollRig.BODIES[i].mass() * instance.bodyPositions()[i * 3 + 1];
                }
                times[samples] = (tick + 1) / 60.0;
                heights[samples] = com / totalMass;
                samples++;
            }
        }
        assertTrue(samples > 40, "not enough airborne samples: " + samples);

        // 最小二乘 y = c + b t + a t²（0 号样本为爆炸后起跳，t 从 0 开始也可；拟合只看曲率）。
        double sx = 0, sx2 = 0, sx3 = 0, sx4 = 0, sy = 0, sxy = 0, sx2y = 0;
        for (int i = 0; i < samples; i++) {
            double t = times[i] - times[0];
            double y = heights[i] - heights[0];
            double t2 = t * t;
            sx += t;
            sx2 += t2;
            sx3 += t2 * t;
            sx4 += t2 * t2;
            sy += y;
            sxy += y * t;
            sx2y += y * t2;
        }
        // 解 3x3 正规方程，取二次项系数 a。
        double[][] m = {
                {samples, sx, sx2, sy},
                {sx, sx2, sx3, sxy},
                {sx2, sx3, sx4, sx2y}
        };
        for (int col = 0; col < 3; col++) {
            int pivot = col;
            for (int row = col + 1; row < 3; row++) {
                if (Math.abs(m[row][col]) > Math.abs(m[pivot][col])) {
                    pivot = row;
                }
            }
            double[] tmp = m[col];
            m[col] = m[pivot];
            m[pivot] = tmp;
            for (int row = col + 1; row < 3; row++) {
                double factor = m[row][col] / m[col][col];
                for (int k = col; k < 4; k++) {
                    m[row][k] -= factor * m[col][k];
                }
            }
        }
        double[] solution = new double[3];
        for (int row = 2; row >= 0; row--) {
            double sum = m[row][3];
            for (int k = row + 1; k < 3; k++) {
                sum -= m[row][k] * solution[k];
            }
            solution[row] = sum / m[row][row];
        }
        double gravity = -2.0 * solution[2];
        assertTrue(gravity > 8.8 && gravity < 10.8,
                "free-flight gravity must be near 9.81, fitted " + gravity);
        instance.close();
    }

    /** 墙前：不得穿墙、不得悬空，能落下并睡着。 */
    @Test
    void wallStopsTheCorpse() {
        var instance = instance(deathPose());
        instance.simulation().addStaticBox(0f, -0.5f, 0f, 30f, 0.5f, 30f);
        float wallNearZ = -1.3f;
        instance.simulation().addStaticBox(0f, 2f, wallNearZ - 0.5f, 8f, 3f, 0.5f);

        float minZ = Float.POSITIVE_INFINITY;
        float finalMinZ = 0f;
        for (int tick = 0; tick < 3600; tick++) {
            instance.advance(1f / 60f);
            float frameMin = Float.POSITIVE_INFINITY;
            for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
                var q = new Quaternionf(instance.bodyRotations()[i * 4], instance.bodyRotations()[i * 4 + 1],
                        instance.bodyRotations()[i * 4 + 2], instance.bodyRotations()[i * 4 + 3]);
                float hx = PlayerRagdollRig.halfX(i);
                float hy = PlayerRagdollRig.halfY(i);
                float hz = PlayerRagdollRig.halfZ(i);
                for (int corner = 0; corner < 8; corner++) {
                    var v = new Vector3f((corner & 1) == 0 ? -hx : hx, (corner & 2) == 0 ? -hy : hy,
                            (corner & 4) == 0 ? -hz : hz).rotate(q);
                    frameMin = Math.min(frameMin, instance.bodyPositions()[i * 3 + 2] + v.z);
                }
            }
            minZ = Math.min(minZ, frameMin);
            finalMinZ = frameMin;
            assertTrue(frameMin >= wallNearZ - 0.06f, "wall penetration at tick " + tick + ": " + frameMin);
        }
        assertTrue(finalMinZ <= wallNearZ + 0.01f && finalMinZ >= wallNearZ - 0.01f,
                "the body must rest in contact with the wall, gap " + (finalMinZ - wallNearZ));
        assertTrue(lowestCorner(instance) > -0.06f);
        assertTrue(instance.asleep(), "wall case should also settle");
        instance.close();
    }

    /** 方块碰撞形状（VoxelShape）真能变成地形静态盒：一块整方块挡住落下的尸体并让它睡着。 */
    @Test
    void terrainVoxelShapeBecomesStaticBoxes() {
        var instance = instance(restPose());
        int added = 0;
        for (int bx = -2; bx <= 2; bx++) {
            for (int bz = -2; bz <= 2; bz++) {
                added += PlayerRagdollTerrain.addShape(instance.simulation(), Shapes.block(), bx, -1, bz);
            }
        }
        assertEquals(25, added, "every full block should become one static box");
        assertEquals(1, instance.simulation().staticShapeCount(),
                "equal block extents must share one native BoxShape");
        run(instance, 240);
        assertTrue(lowestCorner(instance) > -0.06f,
                "voxel-shape terrain should stop the corpse: " + lowestCorner(instance));
        assertTrue(lowestCorner(instance) < 0.05f,
                "corpse should rest on the block top: " + lowestCorner(instance));
        assertTrue(instance.asleep(), "the corpse should fall asleep on the voxel-shape terrain");
        instance.close();
    }

    /** 空形状（空气/无碰撞方块）不能加任何静态盒，尸体照常下落。 */
    @Test
    void emptyVoxelShapeAddsNoBoxes() {
        var instance = instance(restPose());
        assertEquals(0, PlayerRagdollTerrain.addShape(instance.simulation(), Shapes.empty(), 0, -1, 0));
        run(instance, 120);
        assertTrue(lowestCorner(instance) < -1f, "without terrain the corpse must fall: " + lowestCorner(instance));
        instance.close();
    }

    /** 多人预算的 20 Hz 粗模式仍按现实时间落地、保持接触并睡着。 */
    @Test
    void coarseSimulationSettlesAtTwentyHertz() {
        var instance = grounded(deathPose());
        for (int frame = 0; frame < 900; frame++) {
            instance.advance(1f / 60f, true);
        }
        assertTrue(lowestCorner(instance) > -0.06f,
                "coarse simulation must not fall through the ground: " + lowestCorner(instance));
        assertTrue(instance.asleep(), "the coarse corpse should settle");
        instance.close();
    }

    /** 地形形状几何在所有尸体间按 VoxelShape identity 复用。 */
    @Test
    void voxelShapeGeometryIsShared() {
        VoxelShape shape = Shapes.box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0);
        float[] first = PlayerRagdollTerrain.shapeGeometry(shape);
        float[] second = PlayerRagdollTerrain.shapeGeometry(shape);
        assertSame(first, second, "the same collision shape must not be unpacked again");
        assertEquals(6, first.length);
        assertEquals(0.25f, first[4], 1.0e-6f);
    }

    /** 构造器在建好 Jolt 世界后失败，也必须由自己销毁半成品；调用方拿不到 instance 代劳。 */
    @Test
    void failedConstructorReleasesTheNativeWorld() {
        int before = PlayerRagdollSimulation.liveSystemCount();
        assertThrows(IllegalStateException.class, () -> new PlayerRagdollInstance(99, model, "misc/2_steve",
                deathPose(), 1f, 1f, null, 0f, 0f, 0f, 0f, rig, allocator, jobSystem, null, true));
        assertEquals(before, PlayerRagdollSimulation.liveSystemCount(),
                "a constructor exception must not leak its PhysicsSystem");
    }

    @Test
    void pendingExplosionReplaySkipsTheLethalGraceWindow() {
        assertFalse(PlayerRagdollService.shouldReplayExplosion(9, 10, 20));
        assertFalse(PlayerRagdollService.shouldReplayExplosion(10, 10, 20));
        assertFalse(PlayerRagdollService.shouldReplayExplosion(12, 10, 20));
        assertTrue(PlayerRagdollService.shouldReplayExplosion(13, 10, 20));
        assertTrue(PlayerRagdollService.shouldReplayExplosion(20, 10, 20));
        assertFalse(PlayerRagdollService.shouldReplayExplosion(21, 10, 20));
    }

    /** 本地玩家重生会复用实体 id；同一实体 id 下的旧尸体不能遮住新实例的查找。 */
    @Test
    void latestInstanceKeyHandlesRepeatedEntityIds() {
        Map<Integer, Integer> instances = new HashMap<>();
        instances.put(4, 42);
        instances.put(9, 7);
        instances.put(7, 42);
        assertEquals(7, PlayerRagdollService.latestInstanceKey(instances, value -> value, 42));
        assertEquals(9, PlayerRagdollService.latestInstanceKey(instances, value -> value, 7));
        assertEquals(-1, PlayerRagdollService.latestInstanceKey(instances, value -> value, 99));
    }

    /** 排队数量有上限，但已建世界满员时仍要接纳新死亡，由创建时的 trim 淘汰最远尸体。 */
    @Test
    void spawnBudgetAdmitsNewDeathsWhenTheWorldCapIsFull() {
        assertTrue(PlayerRagdollService.hasSpawnBudget(0, 32, false));
        assertTrue(PlayerRagdollService.hasSpawnBudget(31, 32, false));
        assertFalse(PlayerRagdollService.hasSpawnBudget(32, 32, false));
        assertTrue(PlayerRagdollService.hasSpawnBudget(32, 32, true));
    }

    /** 超额淘汰最远的尸体，但本地玩家死亡相机正在绑定的尸体受保护。 */
    @Test
    void evictionPrefersTheFarthestUnprotectedCorpse() {
        double[] distances = {4.0, 100.0, 25.0, 9.0};
        assertEquals(2, PlayerRagdollService.selectEviction(distances, 1));
        assertEquals(1, PlayerRagdollService.selectEviction(distances, -1));
        assertEquals(-1, PlayerRagdollService.selectEviction(new double[]{100.0}, 0));
    }
}
