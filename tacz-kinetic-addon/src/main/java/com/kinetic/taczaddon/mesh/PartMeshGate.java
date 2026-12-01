package com.kinetic.taczaddon.mesh;

/**
 * 一次模型渲染内的替换闸门：all-or-nothing 决策 + "全部块只画一次"。
 *
 * <p>把它单独抽出来（不引用任何 TaCZ / Minecraft 类型）是为了能在普通 JVM 测试里
 * **数调用次数**：N 个骨骼的循环里，{@link #shouldDraw} 必须只在第一个骨骼上返回 true，
 * 其余全部返回 false，且 {@link #drawAllCalls()} 恒等于 1。否则就是 N 次全量绘制。
 */
public final class PartMeshGate {
    private Boolean replaceWhole;
    private Object drawnType;
    private int drawAllCalls;

    public void reset() {
        replaceWhole = null;
        drawnType = null;
        drawAllCalls = 0;
    }

    /**
     * 第一次询问时固化决策；之后一律返回同一个结果。
     *
     * <p>调用者必须保证：为 {@code false} 时**还没有**发生任何 {@code endBatch}。
     */
    public boolean preflight(boolean allReady) {
        if (replaceWhole == null) {
            replaceWhole = allReady;
        }
        return replaceWhole;
    }

    /** 是否已经做过决策（用于避免每次 part 调用都重算一遍就绪判定）。 */
    public boolean decided() {
        return replaceWhole != null;
    }

    public boolean replacing() {
        return Boolean.TRUE.equals(replaceWhole);
    }

    /**
     * 本骨骼是否需要执行"画全部块"。
     *
     * @return true 只对同一 {@code renderType} 的第一次调用返回；之后恒为 false。
     */
    public boolean shouldDraw(Object renderType) {
        if (drawnType == renderType) {
            return false;
        }
        drawnType = renderType;
        drawAllCalls++;
        return true;
    }

    public int drawAllCalls() {
        return drawAllCalls;
    }
}
