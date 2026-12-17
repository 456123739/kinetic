package com.kinetic.client.compat.ragdollified;

import com.raiiiden.ragdollified.MobModelHelper;
import com.raiiiden.ragdollified.MobPoseCapture;
import com.raiiiden.ragdollified.RagdollBodyFactory;
import com.raiiiden.ragdollified.RagdollPart;
import com.raiiiden.ragdollified.physics.PhysTransform;
import com.raiiiden.ragdollified.physics.PhysicsBody;
import com.raiiiden.ragdollified.physics.PhysicsConstraint;
import com.raiiiden.ragdollified.physics.PhysicsWorld;
import com.raiiiden.ragdollified.physics.StepQuality;
import com.raiiiden.ragdollified.physics.jbullet.JBulletWorld;
import org.junit.jupiter.api.Test;

import javax.vecmath.Quat4f;
import javax.vecmath.Vector3f;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Executes the provider's real six-body factory, constraints and JBullet solver without a game client. */
class RagdollifiedPhysicsFixtureTest {
    private static final float DT = 1f / 20f;

    @Test
    void standingDeathFallsInsteadOfRemainingBalancedOnBuriedFeet() throws IOException {
        Fixture fixture = new Fixture(pose(0f, 0f, 0f, 0f), new Vector3f());
        StringBuilder timeline = new StringBuilder("tick,torsoY,torsoUpY,lowestY\n");
        for (int tick = 0; tick <= 160; tick++) {
            if (tick % 10 == 0) {
                Sample sample = fixture.sample();
                timeline.append(tick).append(',').append(sample.torsoY()).append(',')
                        .append(sample.torsoUpY()).append(',').append(sample.lowestY()).append('\n');
            }
            fixture.step();
        }
        Sample end = fixture.sample();
        Path output = Path.of("build", "figures", "ragdoll-physics-baseline.csv");
        Files.createDirectories(output.getParent());
        Files.writeString(output, timeline.toString(), StandardCharsets.UTF_8);
        assertTrue(end.torsoUpY() < 0.35f,
                "a motionless standing corpse must lose balance and lie down, upY=" + end.torsoUpY());
        assertTrue(end.lowestY() > -0.06f, "rigid parts must not sink into the floor: " + end.lowestY());
    }

    @Test
    void fullTransformsReproduceEulerInitialPoseExactly() {
        MobPoseCapture.MobPose euler = pose(28f, -8f, 12f, 6f);
        Fixture first = new Fixture(euler, new Vector3f());
        Map<RagdollPart, MobPoseCapture.PartTransform> transforms = new EnumMap<>(RagdollPart.class);
        PhysTransform transform = new PhysTransform();
        for (int i = 0; i < first.parts.size(); i++) {
            first.parts.get(i).getWorldTransform(transform);
            Vector3f half = new Vector3f();
            first.parts.get(i).getShape().getHalfExtents(half);
            transforms.put(RagdollPart.byIndex(i), new MobPoseCapture.PartTransform(
                    new Vector3f(transform.origin), transform.getRotation(new Quat4f()), half));
        }
        MobPoseCapture.MobPose full = new MobPoseCapture.MobPose(new EnumMap<>(RagdollPart.class),
                transforms, new Vector3f());
        Fixture second = new Fixture(full, new Vector3f());
        assertSameInitialPose(first, second);
    }

    @Test
    void deathBesideWallStopsAtWallAndRestsOnTheFloor() {
        Fixture captured = new Fixture(pose(32f, -18f, 9f, 6f), new Vector3f());
        Fixture fixture = new Fixture(fullPoseOf(captured), new Vector3f(), true);
        float maxZ = Float.NEGATIVE_INFINITY;
        float nearestContact = Float.POSITIVE_INFINITY;
        for (int tick = 0; tick < 240; tick++) {
            Vector3f min = new Vector3f();
            Vector3f max = new Vector3f();
            for (PhysicsBody part : fixture.parts) {
                part.getWorldAabb(min, max);
                maxZ = Math.max(maxZ, max.z);
                nearestContact = Math.min(nearestContact, Math.abs(max.z - fixture.wallNearZ()));
            }
            assertTrue(maxZ <= fixture.wallNearZ() + 0.06f,
                    "corpse penetrated wall at tick " + tick + ": maxZ=" + maxZ
                            + " nearZ=" + fixture.wallNearZ());
            fixture.step();
        }
        Sample finalSample = fixture.sample();
        Vector3f velocity = new Vector3f();
        fixture.parts.get(RagdollPart.TORSO.index).getLinearVelocity(velocity);
        assertTrue(maxZ >= fixture.wallNearZ() - 0.06f,
                "corpse must actually contact the wall, maxZ=" + maxZ + " nearZ=" + fixture.wallNearZ());
        assertTrue(nearestContact <= 0.06f, "wall contact was never observed");
        assertTrue(finalSample.lowestY() > -0.06f,
                "wall-leaning corpse must remain above the floor: " + finalSample.lowestY());
        assertTrue(finalSample.torsoY() < 1.0f,
                "wall-leaning corpse must slump well below standing height: " + finalSample.torsoY());
        assertTrue(finalSample.torsoUpY() < 0.7f,
                "wall-leaning corpse must stay visibly tilted, not upright: " + finalSample.torsoUpY());
        assertTrue(velocity.length() < 0.2f,
                "wall-leaning corpse must come to rest: " + velocity);
    }

    @Test
    void productionPartTransformsSatisfyTheProviderExtentsContract() {
        for (RagdollPart part : RagdollPart.values()) {
            float[] half = RagdollifiedCompat.providerHalfExtents(part.index);
            assertTrue(half.length == 3 && half[0] > 0f && half[1] > 0f && half[2] > 0f,
                    "part " + part + " must carry the provider's required non-null extents");
            Map<RagdollPart, MobPoseCapture.PartTransform> transforms = new EnumMap<>(RagdollPart.class);
            transforms.put(part, new MobPoseCapture.PartTransform(
                    new Vector3f(), new Quat4f(0f, 0f, 0f, 1f),
                    new Vector3f(half[0], half[1], half[2])));
            var pose = new MobPoseCapture.MobPose(new EnumMap<>(RagdollPart.class), transforms, null);
            Vector3f extents = pose.extentsFor(part);
            assertTrue(extents != null && extents.x > 0f && extents.y > 0f && extents.z > 0f,
                    "MobPose.extentsFor must accept the production transform payload for " + part);
        }
    }

    @Test
    void fullTransformCorpseFallsAndAnswersALaterExplosionImpulse() throws IOException {
        Fixture captured = new Fixture(pose(32f, -18f, 9f, 6f), new Vector3f());
        Fixture fixture = new Fixture(fullPoseOf(captured), new Vector3f());
        StringBuilder timeline = new StringBuilder("tick,torsoY,torsoUpY,lowestY,torsoX,torsoZ\n");
        for (int tick = 0; tick < 100; tick++) {
            if (tick % 10 == 0) append(timeline, tick, fixture.sample(), fixture.torsoPosition());
            fixture.step();
        }
        Sample fallen = fixture.sample();
        Vector3f beforeBlast = fixture.torsoPosition();
        // Same as ClientRagdoll.applyGlobalVelocityKick(velocity, null): add to every part and activate it.
        applyGlobalKick(fixture, new Vector3f(4f, 6f, 4f));
        for (int tick = 100; tick < 240; tick++) {
            if (tick % 10 == 0) append(timeline, tick, fixture.sample(), fixture.torsoPosition());
            fixture.step();
        }
        Vector3f afterBlast = fixture.torsoPosition();
        afterBlast.sub(beforeBlast);
        Sample finalSample = fixture.sample();
        Vector3f finalVelocity = new Vector3f();
        fixture.parts.get(RagdollPart.TORSO.index).getLinearVelocity(finalVelocity);
        Path output = Path.of("build", "figures", "ragdoll-physics-full-pose.csv");
        Files.createDirectories(output.getParent());
        Files.writeString(output, timeline.toString(), StandardCharsets.UTF_8);
        assertTrue(fallen.torsoUpY() < 0.35f, "captured leaning corpse must finish falling: " + fallen.torsoUpY());
        assertTrue(fallen.lowestY() > -0.06f, "full-pose rigid parts must stay above floor: " + fallen.lowestY());
        assertTrue(afterBlast.length() > 0.2f, "a later impulse must move the corpse: " + afterBlast.length());
        assertTrue(finalSample.torsoUpY() < 0.35f && finalSample.torsoY() < 0.30f,
                "blast flight must end with the body back on the ground: " + finalSample);
        assertTrue(finalSample.lowestY() > -0.06f,
                "landed body must not remain embedded in the floor: " + finalSample.lowestY());
        assertTrue(finalVelocity.length() < 0.25f,
                "landed body must be at rest, not hovering/sliding: " + finalVelocity);
    }

    static void applyGlobalKick(Fixture fixture, Vector3f kick) {
        for (PhysicsBody part : fixture.parts) {
            Vector3f velocity = new Vector3f();
            part.getLinearVelocity(velocity);
            velocity.add(kick);
            part.setLinearVelocity(velocity);
            part.activate();
        }
    }

    /**
     * Mirrors ClientRagdoll.applyGlobalVelocityKick(velocityKick, blastCentre): the provider gives
     * near parts a larger share (0.5..1.6) and a blended outward direction. Uniform velocity is
     * only the null-centre fallback and does not represent a real explosion.
     */
    static void applyBlastKick(Fixture fixture, Vector3f kick, Vector3f blastCentre) {
        int count = fixture.parts.size();
        float speed = kick.length();
        if (blastCentre == null || speed < 1.0e-4f) {
            applyGlobalKick(fixture, kick);
            return;
        }
        Vector3f heading = new Vector3f(kick);
        heading.scale(1f / speed);
        float[] distance = new float[count];
        float[] mass = new float[count];
        Vector3f[] outward = new Vector3f[count];
        float totalMass = 0f;
        float massDistance = 0f;
        for (int i = 0; i < count; i++) {
            PhysicsBody body = fixture.parts.get(i);
            Vector3f away = new Vector3f();
            body.getCenterOfMassPosition(away);
            away.sub(blastCentre);
            float length = away.length();
            if (length > 1.0e-4f) away.scale(1f / length);
            else away.set(heading);
            outward[i] = away;
            distance[i] = Math.max(0.25f, length);
            float invMass = body.getInvMass();
            mass[i] = invMass > 0f ? 1f / invMass : 0f;
            totalMass += mass[i];
            massDistance += mass[i] * distance[i];
        }
        float meanDistance = massDistance / totalMass;
        float[] share = new float[count];
        float sharedMass = 0f;
        for (int i = 0; i < count; i++) {
            share[i] = Math.max(0.5f, Math.min(1.6f, meanDistance / distance[i]));
            sharedMass += mass[i] * share[i];
        }
        float keepMomentum = sharedMass > 0f ? totalMass / sharedMass : 1f;
        Vector3f partKick = new Vector3f();
        for (int i = 0; i < count; i++) {
            partKick.scale(0.65f, heading);
            partKick.scaleAdd(0.35f, outward[i], partKick);
            float length = partKick.length();
            if (length < 1.0e-4f) partKick.set(heading);
            else partKick.scale(1f / length);
            partKick.scale(speed * share[i] * keepMomentum);
            PhysicsBody body = fixture.parts.get(i);
            Vector3f velocity = new Vector3f();
            body.getLinearVelocity(velocity);
            velocity.add(partKick);
            body.setLinearVelocity(velocity);
            body.activate();
        }
    }

    static MobPoseCapture.MobPose fullPoseOf(Fixture source) {
        Map<RagdollPart, MobPoseCapture.PartTransform> transforms = new EnumMap<>(RagdollPart.class);
        PhysTransform transform = new PhysTransform();
        for (int i = 0; i < source.parts.size(); i++) {
            source.parts.get(i).getWorldTransform(transform);
            Vector3f half = new Vector3f();
            source.parts.get(i).getShape().getHalfExtents(half);
            transforms.put(RagdollPart.byIndex(i), new MobPoseCapture.PartTransform(
                    new Vector3f(transform.origin), transform.getRotation(new Quat4f()), half));
        }
        return new MobPoseCapture.MobPose(new EnumMap<>(RagdollPart.class), transforms, new Vector3f());
    }

    private static void append(StringBuilder out, int tick, Sample sample, Vector3f position) {
        out.append(tick).append(',').append(sample.torsoY()).append(',').append(sample.torsoUpY()).append(',')
                .append(sample.lowestY()).append(',').append(position.x).append(',').append(position.z).append('\n');
    }

    /*
     * Kept below the real factory assertions: this overload also protects the centre/rotation
     * parity check from accidentally testing two independently recomputed layouts.
     */
    private static void assertSameInitialPose(Fixture expected, Fixture actual) {
        for (int i = 0; i < expected.parts.size(); i++) {
            PhysTransform a = new PhysTransform();
            PhysTransform b = new PhysTransform();
            expected.parts.get(i).getWorldTransform(a);
            actual.parts.get(i).getWorldTransform(b);
            Vector3f centreDelta = new Vector3f(a.origin);
            centreDelta.sub(b.origin);
            assertEquals(0f, centreDelta.length(), 1.0e-5f, "centre " + i);
            Quat4f qa = a.getRotation(new Quat4f());
            Quat4f qb = b.getRotation(new Quat4f());
            float dot = qa.x * qb.x + qa.y * qb.y + qa.z * qb.z + qa.w * qb.w;
            assertTrue(Math.abs(dot) > 0.99999f, "orientation " + i);
        }
    }

    static MobPoseCapture.MobPose pose(float torsoX, float armX, float legX, float headX) {
        Map<RagdollPart, MobPoseCapture.PartPose> poses = new EnumMap<>(RagdollPart.class);
        for (RagdollPart part : RagdollPart.values()) {
            float x = switch (part) {
                case TORSO -> torsoX;
                case HEAD -> headX;
                case LEFT_ARM, RIGHT_ARM -> armX;
                case LEFT_LEG, RIGHT_LEG -> legX;
                default -> 0f;
            };
            poses.put(part, new MobPoseCapture.PartPose((float) Math.toRadians(x), 0f, 0f));
        }
        return new MobPoseCapture.MobPose(poses);
    }

    record Sample(float torsoY, float torsoUpY, float lowestY) {}

    static final class Fixture {
        final PhysicsWorld world = new JBulletWorld();
        final List<PhysicsBody> parts = new ArrayList<>(6);
        final List<PhysicsConstraint> joints = new ArrayList<>(5);
        final PhysicsBody floor;
        final PhysicsBody wall;
        final Vector3f wallCentre = new Vector3f();
        final Vector3f wallHalf = new Vector3f();

        Fixture(MobPoseCapture.MobPose pose, Vector3f velocity) {
            this(pose, velocity, false);
        }

        Fixture(MobPoseCapture.MobPose pose, Vector3f velocity, boolean withWall) {
            this(pose, velocity, withWall, 0.70f);
        }

        Fixture(MobPoseCapture.MobPose pose, Vector3f velocity, boolean withWall, float wallNearZ) {
            world.setGravity(0f, -15f, 0f);
            world.setStaticFriction(0.65f);
            PhysTransform ground = new PhysTransform();
            ground.origin.set(0f, -0.05f, 0f);
            floor = RagdollBodyFactory.makeStaticBody(world, world.createBoxShape(5f, 0.05f, 5f), ground);
            if (withWall) {
                // Near face at z=+0.70, tall enough for a standing/leaning body.
                wallHalf.set(2f, 1.25f, 0.10f);
                wallCentre.set(0f, 1.25f, wallNearZ + wallHalf.z);
                PhysTransform wallTransform = new PhysTransform();
                wallTransform.origin.set(wallCentre);
                wall = RagdollBodyFactory.makeStaticBody(world,
                        world.createBoxShape(wallHalf.x, wallHalf.y, wallHalf.z), wallTransform);
            } else {
                wall = null;
            }
            RagdollBodyFactory.build(world, parts, joints, MobModelHelper.ModelType.HUMANOID_STANDARD,
                    new Vector3f(0f, 1.2f, 0f), new Quat4f(0f, 1f, 0f, 0f), 1f,
                    velocity, pose);
        }

        boolean hasWall() {
            return wall != null;
        }

        float wallNearZ() {
            return wallCentre.z - wallHalf.z;
        }

        void step() {
            world.step(DT, StepQuality.BALANCED);
        }

        Vector3f torsoPosition() {
            PhysTransform transform = new PhysTransform();
            parts.get(RagdollPart.TORSO.index).getWorldTransform(transform);
            return new Vector3f(transform.origin);
        }

        Sample sample() {
            PhysTransform transform = new PhysTransform();
            parts.get(RagdollPart.TORSO.index).getWorldTransform(transform);
            Vector3f up = RagdollBodyFactory.rotQ(transform.getRotation(new Quat4f()), new Vector3f(0f, 1f, 0f));
            float lowest = Float.POSITIVE_INFINITY;
            Vector3f min = new Vector3f();
            Vector3f max = new Vector3f();
            for (PhysicsBody part : parts) {
                part.getWorldAabb(min, max);
                lowest = Math.min(lowest, min.y);
            }
            return new Sample(transform.origin.y, up.y, lowest);
        }
    }
}
