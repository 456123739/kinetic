package com.kinetic.client.compat.ragdollified;

import com.kinetic.format.parser.RagdollModelFixture;
import com.kinetic.geckolib3.geo.render.built.GeoModel;
import com.kinetic.geckolib3.model.AnimatedGeoModel;
import com.raiiiden.ragdollified.RagdollPart;
import org.junit.jupiter.api.Test;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Exercises the real production ragdoll state against the real built-in player model. */
class KineticRagdollStatePhysicsTest {
    private static final Path STEVE_MODEL = Path.of(
            "src/main/resources/assets/kinetic/builtin/misc/2_steve/models/main.json");
    private static final float DT = 1f / 240f;

    @Test
    void highRenderRateCannotSleepBeforeTheFirstFixedSubstep() throws Exception {
        try (StateFixture fixture = new StateFixture(0.6f)) {
            fixture.frame(1f / 60f, 0f);
            assertFalse(fixture.state.isAsleep());
            Matrix4f before = fixture.handPose();

            fixture.frame(DT, 0f);
            assertFalse(fixture.state.isAsleep(), "a zero-substep frame must not freeze the death pose");

            for (int frame = 0; frame < 120; frame++) {
                fixture.frame(DT, 0f);
            }
            Matrix4f after = fixture.handPose();
            float dx = after.m30() - before.m30();
            float dy = after.m31() - before.m31();
            float dz = after.m32() - before.m32();
            assertTrue(dx * dx + dy * dy + dz * dz > 1.0e-6f,
                    "the captured elbow must move after the first real integration");
        }
    }

    @Test
    void raisedTerrainInvalidatesTheSleepingPoseCache() throws Exception {
        try (StateFixture fixture = new StateFixture(0f)) {
            for (int frame = 0; frame < 8; frame++) {
                fixture.frame(1f / 60f, 0f);
            }
            assertTrue(fixture.state.isAsleep(), "the rest fixture must be asleep");
            assertTrue(fixture.state.terrainChangedAt(0f, 0f, (x, z) -> 0.8f),
                    "a raised floor must invalidate the cached sleeping pose");
            fixture.frame(1f / 60f, 0.8f);
        }
    }

    private static final class StateFixture implements AutoCloseable {
        final KineticRagdollState state;
        final Vector3f[] positions = new Vector3f[KineticRagdollRig.PART_COUNT];
        final Quaternionf[] rotations = new Quaternionf[KineticRagdollRig.PART_COUNT];
        final int handBone;

        StateFixture(float elbowAngle) throws Exception {
            GeoModel model = RagdollModelFixture.load(STEVE_MODEL);
            AnimatedGeoModel rigModel = new AnimatedGeoModel(model);
            KineticRagdollRig rig = assertNotNullValue(KineticRagdollRig.resolve(rigModel));
            float[] captured = rigModel.getBoneAttributes();
            for (int bone = 0; bone < model.sortedBones().size(); bone++) {
                int offset = bone * AnimatedGeoModel.BONE_ATTRIBUTE_COUNT;
                captured[offset + 6] = 1f;
                captured[offset + 7] = 1f;
                captured[offset + 8] = 1f;
                captured[offset + 12] = 0xFFFFFF;
                captured[offset + 13] = 0xFFFF;
            }
            var dynamics = rig.dynamics();
            var elbow = java.util.Arrays.stream(dynamics)
                    .filter(dynamic -> dynamic.name.equals("RightForeArm")).findFirst().orElseThrow();
            captured[elbow.bone * AnimatedGeoModel.BONE_ATTRIBUTE_COUNT] = elbowAngle;
            state = new KineticRagdollState(1, rig, model, captured, 1f, 1f, null, "misc/2_steve");
            for (int part = 0; part < positions.length; part++) {
                positions[part] = new Vector3f(0f, 1.125f, 0f);
                rotations[part] = new Quaternionf();
            }
            handBone = boneOf(rigModel, "RightHand");
            state.ensureMacroOffsets(rotations);
        }

        void frame(float seconds, float ground) {
            state.step(positions, rotations, seconds, (x, z) -> ground);
            state.buildPose(positions, rotations);
            assertTrue(state.extract());
            state.readJointPositions();
        }

        Matrix4f handPose() {
            return state.renderState().getNativeState().getBonePoses().getPose(handBone, new Matrix4f());
        }

        @Override
        public void close() {
            state.close();
        }
    }

    private static int boneOf(AnimatedGeoModel model, String name) {
        for (int i = 0; i < model.getSortedBones().size(); i++) {
            if (model.getSortedBones().get(i).getName().equals(name)) {
                return i;
            }
        }
        throw new IllegalArgumentException("missing bone " + name);
    }

    private static KineticRagdollRig assertNotNullValue(KineticRagdollRig value) {
        assertNotNull(value, "the built-in player skeleton must map to a ragdoll rig");
        return value;
    }
}
