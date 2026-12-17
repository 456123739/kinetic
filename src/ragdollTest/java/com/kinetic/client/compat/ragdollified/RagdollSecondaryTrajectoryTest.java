package com.kinetic.client.compat.ragdollified;

import com.kinetic.format.parser.RagdollModelFixture;
import com.kinetic.geckolib3.geo.render.built.GeoModel;
import com.kinetic.geckolib3.model.AnimatedGeoModel;
import com.raiiiden.ragdollified.physics.PhysTransform;
import org.junit.jupiter.api.Test;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Drives the production secondary skeleton with the provider's actual rigid-body trajectories.
 * Physics runs at 20 Hz; the render loop feeds the same pose three times at 60 fps, exactly like
 * the game. Joint angles come from the production state.
 */
class RagdollSecondaryTrajectoryTest {
    private static final Path STEVE_MODEL = Path.of(
            "src/main/resources/assets/kinetic/builtin/misc/2_steve/models/main.json");

    @Test
    void ordinaryDeathBendsJoints() throws Exception {
        try (Trajectory t = new Trajectory(false)) {
            for (int tick = 0; tick < 240; tick++) t.tick(tick);
            System.out.printf(Locale.ROOT, "ordinary: maxKnee=%.1f maxElbow=%.1f%n",
                    t.maxKneeDegrees, t.maxElbowDegrees);
            assertTrue(t.maxKneeDegrees > 12f, "normal falling must bend the knees: " + t.maxKneeDegrees);
            assertTrue(t.maxElbowDegrees > 12f, "normal falling must bend the elbows: " + t.maxElbowDegrees);
        }
    }

    @Test
    void blastProducesJointLagAndFoldedImpact() throws Exception {
        try (Trajectory t = new Trajectory(false)) {
            for (int tick = 0; tick < 240; tick++) {
                if (tick == 100) {
                    RagdollifiedPhysicsFixtureTest.applyBlastKick(t.physics,
                            new javax.vecmath.Vector3f(4f, 8f, 4f),
                            new javax.vecmath.Vector3f(0f, 0.2f, 0f));
                }
                t.tick(tick);
            }
            System.out.printf(Locale.ROOT, "blast: maxKnee=%.1f maxElbow=%.1f%n",
                    t.maxKneeDegrees, t.maxElbowDegrees);
            assertTrue(t.maxKneeDegrees > 20f, "blast must fold the knees: " + t.maxKneeDegrees);
            assertTrue(t.maxElbowDegrees > 20f, "blast must move the arms: " + t.maxElbowDegrees);
        }
    }

    private static final class Trajectory implements AutoCloseable {
        final RagdollifiedPhysicsFixtureTest.Fixture physics;
        final KineticRagdollState state;
        final Vector3f[] positions = new Vector3f[KineticRagdollRig.PART_COUNT];
        final Quaternionf[] rotations = new Quaternionf[KineticRagdollRig.PART_COUNT];
        final int rightForeArm;
        final int rightLowerLeg;
        final int leftLowerLeg;
        float maxKneeDegrees;
        float maxElbowDegrees;

        Trajectory(boolean wall) throws Exception {
            GeoModel model = RagdollModelFixture.load(STEVE_MODEL);
            AnimatedGeoModel rigModel = new AnimatedGeoModel(model);
            KineticRagdollRig rig = KineticRagdollRig.resolve(rigModel);
            assertTrue(rig != null, "built-in player skeleton must map");
            var euler = new RagdollifiedPhysicsFixtureTest.Fixture(
                    RagdollifiedPhysicsFixtureTest.pose(32f, -18f, 9f, 6f), new javax.vecmath.Vector3f());
            physics = new RagdollifiedPhysicsFixtureTest.Fixture(
                    RagdollifiedPhysicsFixtureTest.fullPoseOf(euler), new javax.vecmath.Vector3f(), wall);
            state = new KineticRagdollState(1, rig, model, rigModel.getBoneAttributes(),
                    1f, 1f, null, "misc/2_steve");
            rightForeArm = rig.dynamics()[0].index;
            rightLowerLeg = rig.dynamics()[4].index;
            leftLowerLeg = rig.dynamics()[5].index;
            for (int part = 0; part < positions.length; part++) {
                positions[part] = new Vector3f();
                rotations[part] = new Quaternionf();
            }
            readPose();
            state.ensureMacroOffsets(rotations);
        }

        void readPose() {
            var transform = new PhysTransform();
            for (int part = 0; part < positions.length; part++) {
                physics.parts.get(part).getWorldTransform(transform);
                positions[part].set(transform.origin.x, transform.origin.y, transform.origin.z);
                var q = transform.getRotation(new javax.vecmath.Quat4f());
                rotations[part].set(q.x, q.y, q.z, q.w);
            }
        }

        void tick(int tick) {
            readPose();
            for (int frame = 0; frame < 3; frame++) {
                boolean settled = state.isAsleep() && state.poseUnchanged(positions, rotations)
                        && !state.terrainChangedAt(positions[0].x, positions[0].z, (x, z) -> 0f);
                if (!settled) {
                    state.step(positions, rotations, 1f / 60f, (x, z) -> 0f);
                    state.buildPose(positions, rotations);
                    assertTrue(state.extract());
                    state.readJointPositions();
                }
            }
            maxKneeDegrees = Math.max(maxKneeDegrees, Math.abs(kneeDegrees()));
            maxElbowDegrees = Math.max(maxElbowDegrees, Math.abs(elbowDegrees()));
            physics.step();
        }

        float kneeDegrees() {
            float[] a = state.jointAngles();
            return (float) Math.toDegrees(Math.max(Math.abs(a[rightLowerLeg * 3]),
                    Math.abs(a[leftLowerLeg * 3])));
        }

        float elbowDegrees() {
            return (float) Math.toDegrees(Math.abs(state.jointAngles()[rightForeArm * 3]));
        }

        @Override
        public void close() {
            state.close();
        }
    }
}
