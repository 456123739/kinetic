package com.kinetic.hitbox;

import org.junit.jupiter.api.Test;

/** 诊断：打印烘焙形状各分区的包围盒，用于对照渲染模型。 */
class ShapeExtentDiagTest {

    @Test
    void dumpExtents() {
        RigTemplate t = BuiltinRig.baked();
        HitRig rig = new HitRigBuilder(t).rebuild();
        double[] all = {1e9, 1e9, 1e9, -1e9, -1e9, -1e9};
        double[] head = all.clone();
        double[] body = all.clone();
        int hc = 0;
        int bc = 0;
        for (int i = 0; i < rig.boxCount(); i++) {
            for (int sx = -1; sx <= 1; sx += 2) {
                for (int sy = -1; sy <= 1; sy += 2) {
                    for (int sz = -1; sz <= 1; sz += 2) {
                        double[] c = rig.boxCorner(i, sx, sy, sz);
                        boolean isHead = rig.boxPart(i) == HitPart.HEAD;
                        for (int k = 0; k < 3; k++) {
                            all[k] = Math.min(all[k], c[k]);
                            all[k + 3] = Math.max(all[k + 3], c[k]);
                            if (isHead) {
                                head[k] = Math.min(head[k], c[k]);
                                head[k + 3] = Math.max(head[k + 3], c[k]);
                            } else {
                                body[k] = Math.min(body[k], c[k]);
                                body[k + 3] = Math.max(body[k + 3], c[k]);
                            }
                        }
                    }
                }
            }
            if (rig.boxPart(i) == HitPart.HEAD) {
                hc++;
            } else {
                bc++;
            }
        }
        System.out.println("[diag] boxes=" + rig.boxCount() + " head=" + hc + " body=" + bc);
        System.out.println("[diag] ALL  " + fmt(all));
        System.out.println("[diag] HEAD " + fmt(head));
        System.out.println("[diag] BODY " + fmt(body));
    }

    private static String fmt(double[] b) {
        return String.format("x[%.4f,%.4f] y[%.4f,%.4f] z[%.4f,%.4f] h=%.4f w=%.4f",
                b[0], b[3], b[1], b[4], b[2], b[5], b[4] - b[1], b[3] - b[0]);
    }
}
