package com.kinetic.client.renderer.layer;

import net.minecraft.util.Mth;

/**
 * 原版披风的摆动角度（{@code CapeLayer} 的几何，逐项照抄）。
 *
 * <p>单独抽出来是为了**能测**：这里只吃数字、只吐三个角度，不碰 {@code Entity}、不碰渲染栈，
 * 因此可以用固定输入直接和原版公式对账，而不需要起客户端。
 *
 * <p>原版按"披风位置相对上一 tick 的位移"来算：竖直方向决定向后抬的角度，水平方向按身体朝向
 * 分解成一个前后分量（{@code f2}）和一个左右分量（{@code f3}）。另外叠加步行摆动与蹲伏的 25°。
 */
public final class CapeSwing {

    /** 原版三个角度的最终值（度）。 */
    public record Angles(float xRot, float zRot, float yRot) {
    }

    private CapeSwing() {
    }

    /**
     * @param partialTick 渲染插值
     * @param xCloakO/xCloak/…  披风锚点的上一 tick / 当前坐标（原版 {@code xCloak} 等字段）
     * @param oBob/bob          视角高度摆动
     * @param walkDistO/walkDist 步行距离
     * @param crouching         是否蹲伏
     */
    public static Angles compute(float partialTick,
                                 double xCloakO, double xCloak, double xo, double x,
                                 double yCloakO, double yCloak, double yo, double y,
                                 double zCloakO, double zCloak, double zo, double z,
                                 float yBodyRotO, float yBodyRot,
                                 float oBob, float bob,
                                 float walkDistO, float walkDist,
                                 boolean crouching) {
        double dx = Mth.lerp(partialTick, xCloakO, xCloak) - Mth.lerp(partialTick, xo, x);
        double dy = Mth.lerp(partialTick, yCloakO, yCloak) - Mth.lerp(partialTick, yo, y);
        double dz = Mth.lerp(partialTick, zCloakO, zCloak) - Mth.lerp(partialTick, zo, z);

        float bodyRot = Mth.rotLerp(partialTick, yBodyRotO, yBodyRot);
        double sin = Mth.sin(bodyRot * ((float) Math.PI / 180F));
        double cos = -Mth.cos(bodyRot * ((float) Math.PI / 180F));

        float lift = (float) dy * 10.0F;
        lift = Mth.clamp(lift, -6.0F, 32.0F);
        float forward = (float) (dx * sin + dz * cos) * 100.0F;
        forward = Mth.clamp(forward, 0.0F, 150.0F);
        float sideways = (float) (dx * cos - dz * sin) * 100.0F;
        sideways = Mth.clamp(sideways, -20.0F, 20.0F);
        if (forward < 0.0F) {
            forward = 0.0F;
        }

        float bobLerp = Mth.lerp(partialTick, oBob, bob);
        lift += Mth.sin(Mth.lerp(partialTick, walkDistO, walkDist) * 6.0F) * 32.0F * bobLerp;
        if (crouching) {
            lift += 25.0F;
        }

        return new Angles(6.0F + forward / 2.0F + lift,
                sideways / 2.0F,
                180.0F - sideways / 2.0F);
    }
}
