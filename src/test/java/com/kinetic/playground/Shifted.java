package com.kinetic.playground;

import com.kinetic.hitbox.HitRig;
import com.kinetic.hitbox.RigTemplate;
import com.kinetic.hitbox.RigBone;
import com.kinetic.hitbox.RigBox;
import com.kinetic.hitbox.HitPart;

import java.util.ArrayList;
import java.util.List;

/** 把一整副形状沿 X 平移，用于生成"必然有差异"的对照面板。 */
final class Shifted {

    private Shifted() {
    }

    static HitRig of(HitRig source, double dx) {
        List<RigBox> boxes = new ArrayList<>();
        for (int i = 0; i < source.boxCount(); i++) {
            boxes.add(new RigBox(0,
                    source.boxCenterX(i) + dx, source.boxCenterY(i), source.boxCenterZ(i),
                    source.boxHalfX(i), source.boxHalfY(i), source.boxHalfZ(i),
                    source.boxPart(i) == HitPart.HEAD ? HitPart.HEAD : HitPart.BODY));
        }
        RigTemplate template = new RigTemplate("shifted",
                List.of(new RigBone("Only", RigBone.ROOT, 0, 0, 0, 0, 0, 0)),
                boxes, 1, 1, 1);
        return new com.kinetic.hitbox.HitRigBuilder(template).rebuild();
    }
}
