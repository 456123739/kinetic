package com.kinetic.client.playerragdoll;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.List;

/**
 * 玩家布娃娃的地形静态盒：把尸体周围方块的碰撞形状（{@link BlockState#getCollisionShape}）
 * 转成 Jolt 世界的静态盒。
 *
 * <p>每具布娃娃一个实例，只在客户端主线程调用。死亡时以骨盆为中心扫一圈，之后随尸体移动
 * 继续把新进入的方块补进来（扫过的方块记在 {@link #scanned} 里，不会重复添加）。方块形状
 * 为空（空气、草、火把……）就跳过；单块拆出很多 AABB 时退化成该形状的整体包围盒（与 Zarith
 * 的 {@code BlockBodies} 同策）。总盒数有预算——Jolt 的 {@code maxBodies} 扣掉 15 个刚体后
 * 只剩有限余量，超出的方块不再添加。
 */
final class PlayerRagdollTerrain {
    /** 以查询点为中心扫描的水平半径（格）。 */
    private static final int RADIUS = 3;
    /** 相对查询点向下/向上扫描多少格。 */
    private static final int BELOW = 3;
    private static final int ABOVE = 2;
    /** 一块形状最多拆多少 AABB，超过就退回整体包围盒。 */
    private static final int MAX_BOXES_PER_BLOCK = 8;
    /** 一具布娃娃最多添加的静态盒数（Jolt maxBodies 512 扣除 15 个刚体后留足余量）。 */
    private static final int MAX_BOXES = 320;

    private final Level level;
    private final LongOpenHashSet scanned = new LongOpenHashSet();
    private int boxes;
    /** 距离上次 optimizeBroadPhase 又加了多少静态盒。 */
    private int pendingOptimize;

    PlayerRagdollTerrain(Level level) {
        this.level = level;
    }

    /**
     * 以 (x,y,z) 为中心补齐还没扫过的方块；返回本次新增的静态盒数。
     * 新增累计到阈值后重建一次 broadphase（与 Zarith 在大量静态体后的做法一致）。
     */
    int ensure(PlayerRagdollSimulation simulation, double x, double y, double z) {
        if (boxes >= MAX_BOXES) {
            return 0;
        }
        int cx = Mth.floor(x);
        int cy = Mth.floor(y);
        int cz = Mth.floor(z);
        int minY = Math.max(level.getMinBuildHeight(), cy - BELOW);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, cy + ABOVE);
        var pos = new BlockPos.MutableBlockPos();
        int added = 0;

        outer:
        for (int bx = cx - RADIUS; bx <= cx + RADIUS; bx++) {
            for (int bz = cz - RADIUS; bz <= cz + RADIUS; bz++) {
                for (int by = minY; by <= maxY; by++) {
                    pos.set(bx, by, bz);
                    long key = pos.asLong();
                    if (scanned.contains(key)) {
                        continue;
                    }
                    // 未加载的区块先不记入 scanned：加载后再补这里的方块。
                    if (!level.hasChunkAt(pos)) {
                        continue;
                    }
                    scanned.add(key);
                    BlockState state = level.getBlockState(pos);
                    if (state.isAir()) {
                        continue;
                    }
                    VoxelShape shape = state.getCollisionShape(level, pos);
                    if (shape.isEmpty()) {
                        continue;
                    }
                    int count = addShape(simulation, shape, bx, by, bz);
                    added += count;
                    boxes += count;
                    if (boxes >= MAX_BOXES) {
                        break outer;
                    }
                }
            }
        }
        pendingOptimize += added;
        if (pendingOptimize >= 64) {
            simulation.optimizeBroadPhase();
            pendingOptimize = 0;
        }
        return added;
    }

    /**
     * 把一个方块碰撞形状（局部坐标 0..1）在方块 (bx,by,bz) 处的 AABB 加成静态盒。
     *
     * @return 添加的静态盒数
     */
    static int addShape(PlayerRagdollSimulation simulation, VoxelShape shape, int bx, int by, int bz) {
        List<AABB> aabbs = shape.toAabbs();
        if (aabbs.size() > MAX_BOXES_PER_BLOCK) {
            aabbs = List.of(shape.bounds());
        }
        for (AABB box : aabbs) {
            simulation.addStaticBox(
                    bx + (float) (box.minX + box.maxX) * 0.5f,
                    by + (float) (box.minY + box.maxY) * 0.5f,
                    bz + (float) (box.minZ + box.maxZ) * 0.5f,
                    (float) (box.maxX - box.minX) * 0.5f,
                    (float) (box.maxY - box.minY) * 0.5f,
                    (float) (box.maxZ - box.minZ) * 0.5f);
        }
        return aabbs.size();
    }
}
