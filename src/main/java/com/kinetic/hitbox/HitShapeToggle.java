package com.kinetic.hitbox;

/**
 * 命中形状层的运行时开关。
 *
 * <p>唯一用途：让自检能在同一场景下测"开/关的差值"，得到本功能的**净成本**。
 * 整条查询的绝对值里包含 {@code level.getEntities} 等原版固有开销，不能直接拿来比预算。
 *
 * <p>生产默认 {@code false}，即形状层正常工作。
 */
public final class HitShapeToggle {

    /** true 时 mixin 立即放行，等价于原版行为。 */
    public static volatile boolean disabled;

    private HitShapeToggle() {
    }
}
