package com.kinetic.taczaddon.mesh;

/**
 * 决定一段几何是否"仍然静止"的状态字段清单，以及它的指纹计算。
 *
 * <p>这个类**刻意不引用任何 TaCZ 类型**：它可以在纯 JVM 单测里加载，用来验证
 * "清单是否覆盖了 {@code BedrockPart} 上所有会影响几何的字段"。
 *
 * <p>为什么是这 19 个量：TaCZ 的 {@code BedrockPart#translateAndRotateAndScale} 依次施加
 * {@code offsetX/Y/Z} → {@code x/y/z} → {@code rotateZ/Y/X} → {@code additionalQuaternion}
 * → {@code xScale/yScale/zScale}；{@code render} 入口还会看 {@code visible}，
 * {@code illuminated} 会切换成不受光消费者，{@code mirror} 影响面朝向。
 * 少任何一个，动画都会在烘焙网格上被冻结。
 */
public final class PartStateFields {
    /** 每个骨骼参与指纹的 float 数量。 */
    public static final int FLOATS_PER_BONE = 19;

    /** 字段顺序；与 {@code com.kinetic.taczaddon.mesh.TaczPartMesh#writeState} 的写入顺序必须一致。 */
    public static final String[] NAMES = {
            "x", "y", "z",
            "xRot", "yRot", "zRot",
            "offsetX", "offsetY", "offsetZ",
            "xScale", "yScale", "zScale",
            "additionalQuaternion.x", "additionalQuaternion.y",
            "additionalQuaternion.z", "additionalQuaternion.w",
            "visible", "illuminated", "mirror",
    };

    private PartStateFields() {
    }

    /** FNV-1a 变体：对float 的位模式求指纹，避免浮点相等带来的 NaN/-0 陷阱。 */
    public static long fingerprint(float[] state, int count) {
        long hash = 0xcbf29ce484222325L;
        for (int i = 0; i < count; i++) {
            int bits = Float.floatToIntBits(state[i]);
            hash ^= bits & 0xffffffffL;
            hash *= 0x100000001b3L;
        }
        return hash;
    }
}
