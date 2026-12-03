package com.kinetic.hitbox;

/**
 * 一根骨骼：名字、父骨骼下标、静止姿态下的枢轴与自身旋转。
 *
 * <p>坐标已经在**渲染空间**里，不是模型 JSON 里的原始数值：渲染侧对 Bedrock 数据做了
 * X 镜像与 {@code rx/ry} 取反（见格式层的几何与关键帧构建），命中骨架必须做同一套变换，
 * 否则"前倾"会变成"后仰"。这些变换由烘焙完成，运行期只管按渲染空间的角求值。
 *
 * <p>{@code parent < 0} 表示根。
 */
public record RigBone(String name, int parent,
                      double pivotX, double pivotY, double pivotZ,
                      double restRotX, double restRotY, double restRotZ) {

    public static final int ROOT = -1;

    public RigBone {
        if (name == null || name.isEmpty()) {
            throw new IllegalArgumentException("bone name is required");
        }
    }
}
