package com.kinetic.hitbox;

/**
 * 一块命中盒：挂在某根骨骼上，坐标写在**模型静止空间**（1 单位 = 1/16 格，Y 向上，-Z 为正面）。
 *
 * <p>为什么是盒而不是胶囊或凸包：人形模型的部件本身就是长方体，盒能与之**逐块重合**，
 * 不存在"用圆柱逼近方块"留下的四角空洞；求交也是最便宜的一档（三个 slab 裁剪），
 * 比胶囊少两次开方、比任意朝向的通用包围盒少一次矩阵求逆。
 *
 * <p>盒没有自己的欧拉角。它的朝向完全来自所属骨骼的矩阵：骨骼怎么转，盒就怎么转，
 * 因此命中形状与画出来的几何永远同源，不需要在网络上同步第二套姿态。
 */
public record RigBox(int bone,
                     double cx, double cy, double cz,
                     double hx, double hy, double hz,
                     HitPart part) {

    public RigBox {
        if (bone < 0) {
            throw new IllegalArgumentException("bone must be >= 0: " + bone);
        }
        if (!(hx > 0) || !(hy > 0) || !(hz > 0)) {
            throw new IllegalArgumentException("half extents must be positive");
        }
        if (part == null) {
            throw new IllegalArgumentException("part");
        }
    }

    public double volume() {
        return 8.0 * hx * hy * hz;
    }
}
