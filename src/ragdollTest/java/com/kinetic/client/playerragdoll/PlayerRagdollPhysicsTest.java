package com.kinetic.client.playerragdoll;

import com.kinetic.geckolib3.geo.render.built.GeoModel;
import com.kinetic.geckolib3.model.AnimatedGeoModel;
import com.kinetic.natives.render.NativeModelState;
import com.raiiiden.zarith.core.jolt.ZarithJolt;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;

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

    @BeforeAll
    static void setUp() throws Exception {
        ZarithJolt.setGameDirectory(Path.of("build", "jolt-test-dir"));
        assertTrue(ZarithJolt.load(), "Jolt native should load: " + ZarithJolt.failureReason());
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
                0f, 0f, 0f, 0f, rig, ZarithJolt.sharedTempAllocator(), ZarithJolt.sharedJobSystem());
    }

    static PlayerRagdollInstance grounded(float[] captured) {
        var instance = instance(captured);
        instance.simulation().addStaticBox(0f, -0.5f, 0f, 30f, 0.5f, 30f);
        return instance;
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
        System.out.printf("settled upY=%.3f pelvisY=%.3f%n", upY, instance.bodyPositions()[1]);
        for (int j = 0; j < PlayerRagdollRig.JOINTS.length; j++) {
            float[] a = jointAngles(instance, PlayerRagdollRig.JOINTS[j]);
            System.out.printf("  final %s->%s %.1f %.1f %.1f%n",
                    PlayerRagdollRig.BODIES[PlayerRagdollRig.JOINTS[j].parent()].boneName(),
                    PlayerRagdollRig.BODIES[PlayerRagdollRig.JOINTS[j].child()].boneName(), a[0], a[1], a[2]);
        }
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
            if (tick == 90) {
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

    /** 墙前：不得穿墙、不得悬空，能落下并睡着。 */
    @Test
    void wallStopsTheCorpse() {
        var instance = instance(deathPose());
        instance.simulation().addStaticBox(0f, -0.5f, 0f, 30f, 0.5f, 30f);
        float wallNearZ = -1.3f;
        instance.simulation().addStaticBox(0f, 2f, wallNearZ - 0.5f, 8f, 3f, 0.5f);

        float minZ = Float.POSITIVE_INFINITY;
        for (int tick = 0; tick < 3600; tick++) {
            instance.advance(1f / 60f);
            for (int i = 0; i < PlayerRagdollRig.BODY_COUNT; i++) {
                var q = new Quaternionf(instance.bodyRotations()[i * 4], instance.bodyRotations()[i * 4 + 1],
                        instance.bodyRotations()[i * 4 + 2], instance.bodyRotations()[i * 4 + 3]);
                float hz = PlayerRagdollRig.halfZ(i);
                float z = instance.bodyPositions()[i * 3 + 2] - Math.abs(q.transform(new Vector3f(0, 0, 1)).z) * hz;
                minZ = Math.min(minZ, z);
            }
            assertTrue(minZ >= wallNearZ - 0.06f, "wall penetration at tick " + tick + ": " + minZ);
        }
        assertTrue(minZ <= wallNearZ + 0.12f, "the fall must actually reach the wall: " + minZ);
        assertTrue(lowestCorner(instance) > -0.06f);
        assertTrue(instance.asleep(), "wall case should also settle");
        instance.close();
    }
}
