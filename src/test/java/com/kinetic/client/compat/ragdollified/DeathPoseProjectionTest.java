package com.kinetic.client.compat.ragdollified;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeathPoseProjectionTest {
    @Test void proneAncestorIsInheritedByEveryRigidBody() {
        var prone = new Matrix4f().rotationX((float) Math.PI / 2);
        var providerBase = new Quaternionf().rotationXYZ(0.7f, 1.1f, 0f);
        assertRotation(prone, new Matrix4f(), providerBase);
        assertRotation(new Matrix4f(prone).rotateY(.4f).rotateZ(-.2f), new Matrix4f(), providerBase);
    }

    @Test void nonzeroRestPoseDoesNotBecomeAnExtraDeathRotation() {
        var rest = new Matrix4f().rotationZYX(.2f, -.3f, .1f);
        var angles = DeathPoseProjection.providerAngles(rest, rest, new Quaternionf());
        assertTrue(angles.lengthSquared() < 1e-10f);
        assertRotation(new Matrix4f().rotationX(1.2f).mul(rest), rest, new Quaternionf());
    }

    @Test void randomParentChainsRoundTripProviderConjugation() {
        var random = new java.util.Random(917L);
        for (int i = 0; i < 1000; i++) {
            var rest = new Matrix4f().rotationXYZ(random.nextFloat(), random.nextFloat(), random.nextFloat());
            var evaluated = new Matrix4f().rotationZYX(random.nextFloat()*4-2,
                    random.nextFloat()*2-1, random.nextFloat()*4-2).mul(rest);
            assertRotation(evaluated, rest, new Quaternionf().rotationXYZ(.2f, -.7f, 0f));
        }
    }

    private static void assertRotation(Matrix4f evaluated, Matrix4f rest, Quaternionf providerBase) {
        var angles = DeathPoseProjection.providerAngles(evaluated, rest, providerBase);
        var flip = new Quaternionf().rotationZ((float) Math.PI);
        var actual = new Quaternionf(providerBase).mul(flip)
                .mul(new Quaternionf().rotationZYX(angles.z, angles.y, angles.x))
                .mul(new Quaternionf(flip).invert());
        var expected = new Quaternionf(providerBase)
                .mul(evaluated.getUnnormalizedRotation(new Quaternionf()).normalize())
                .mul(rest.getUnnormalizedRotation(new Quaternionf()).normalize().invert());
        assertTrue(Math.abs(actual.dot(expected)) > .99999f,
                () -> "provider rotation must preserve evaluated FK, dot=" + actual.dot(expected)
                        + " angles=" + angles + " actual=" + actual + " expected=" + expected);
    }
}
