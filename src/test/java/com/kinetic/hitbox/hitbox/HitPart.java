package com.kinetic.hitbox;

/**
 * 命中分区。
 *
 * <p>当前只区分"爆头"与"躯体"两档，因为玩法契约要求保持单一玩家血量：分区只选择伤害倍率，
 * 不引入分部位血量。四肢与躯干同属 {@link #BODY}，但骨架里仍然分根挂载，命中点因此正确，
 * 只是不会因为打中腿而变成"没打中"或"爆头"。
 */
public enum HitPart {
    /** 头部：使用枪械自身的爆头倍率。 */
    HEAD,
    /** 躯体（含四肢）：不额外加成。 */
    BODY;

    private static final HitPart[] VALUES = values();

    /** 按序数取枚举；{@code values()} 每次克隆数组，热路径改用这个。 */
    public static HitPart of(int ordinal) {
        return VALUES[ordinal];
    }
}
