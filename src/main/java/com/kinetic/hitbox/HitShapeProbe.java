package com.kinetic.hitbox;

/**
 * 供自检读取"最近一次形状命中的分区"。
 *
 * <p>为什么需要：{@code EntityHitResult} 只带实体与坐标，不带分区。
 * 而内置模型前后近似对称，仅靠几何位置无法区分"头朝前"还是"头朝后"——
 * 只有分区（HEAD/BODY）会随方向翻转而互换，所以必须把分区暴露出来做断言。
 *
 * <p>仅服务端命中检测线程写入，自检在同一线程读取。
 */
public final class HitShapeProbe {

    /** 热路径诊断默认关闭；服务器自检按需启用。 */
    public static volatile boolean enabled;

    /** 最近一次命中的分区；未命中为 null。 */
    public static volatile HitPart lastPart;

    /** 最近一次形状查询是否走了卧姿分支。 */
    public static volatile boolean lastProne;

    /** 最近一次形状查询实际收到的候选实体数量。 */
    public static volatile int lastCandidateCount;

    /** 最近一次 TaCZ 注入体里被吞掉的异常（诊断用，不再静默）。 */
    public static volatile String lastError;

    /** 最近一次 TaCZ 注入走了哪条分支（诊断用）。 */
    public static volatile String lastBranch;

    /** 最近一次形状查询的局部射线（诊断用）。 */
    public static volatile String lastTransform;

    /** 调试：最近一次玩家候选的局部射线端点（6 个数）与是否命中。 */
    public static final double[] lastLocal = new double[6];
    public static volatile boolean lastHit;

    private HitShapeProbe() {
    }
}
