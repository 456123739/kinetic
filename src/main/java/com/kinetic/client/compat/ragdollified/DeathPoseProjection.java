package com.kinetic.client.compat.ragdollified;

import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Projects an evaluated model-space bone orientation into MobPoseCapture's Euler convention. */
final class DeathPoseProjection {
    private DeathPoseProjection() {}

    static Vector3f providerAngles(Matrix4f evaluated, Matrix4f rest, Quaternionf providerBase) {
        var current = evaluated.getUnnormalizedRotation(new Quaternionf()).normalize();
        var initial = rest.getUnnormalizedRotation(new Quaternionf()).normalize();
        // Provider applies base * flip * Rzyx(euler) * flip^-1. The desired absolute
        // orientation is base * (current model-space FK * inverse(rest FK)).
        var desired = new Quaternionf(providerBase).mul(current).mul(initial.invert());
        var providerFlip = new Quaternionf().rotationZ((float) Math.PI);
        var local = new Quaternionf(providerFlip).invert()
                .mul(new Quaternionf(providerBase).invert()).mul(desired).mul(providerFlip).normalize();
        // JOML 1.10.5 getEulerAnglesZYX() is not an exact inverse of rotationZYX()
        // for this convention (it returns the middle-angle sign/order used by its matrix API).
        // Invert Rz(z) * Ry(y) * Rx(x) directly to avoid a visible first-frame mismatch.
        float x = (float) Math.atan2(2f * (local.w * local.x + local.y * local.z),
                1f - 2f * (local.x * local.x + local.y * local.y));
        float y = (float) Math.asin(org.joml.Math.clamp(-1f,
                2f * (local.w * local.y - local.z * local.x), 1f));
        float z = (float) Math.atan2(2f * (local.w * local.z + local.x * local.y),
                1f - 2f * (local.y * local.y + local.z * local.z));
        return new Vector3f(x, y, z);
    }
}
