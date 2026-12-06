package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

/** 诊断：z=0.2 的"厚度缝隙"射线在站立形状上是否命中。 */
class GapRayDiagTest {
    @Test
    void dump() {
        RigTemplate t = BuiltinRig.baked();
        HitRigBuilder b = new HitRigBuilder(t);
        b.reset();
        HitRig rig = b.rebuild();
        boolean hit = rig.raycastSegment(-2, 1.0, 0.2, 3, 1.0, 0.2, 0.0);
        System.out.println("[gap] z=0.2 hit=" + hit
                + (hit ? " part=" + rig.hitPart() + " t=" + rig.hitT() : ""));
        boolean hit2 = rig.raycastSegment(-2, 1.0, 0.0, 3, 1.0, 0.0, 0.0);
        System.out.println("[gap] z=0.0 hit=" + hit2
                + (hit2 ? " part=" + rig.hitPart() : ""));
    }
}
