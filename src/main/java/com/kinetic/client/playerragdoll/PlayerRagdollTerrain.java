package com.kinetic.client.playerragdoll;

import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.shapes.VoxelShape;

import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;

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
    /** 不同尸体经常遇到相同的方块形状；几何只按 identity 缓存，不引用 Level。 */
    private static final int MAX_CACHED_SHAPES = 512;
    private static final Map<VoxelShape, float[]> SHAPE_GEOMETRY = new IdentityHashMap<>(256);

    private final Level level;
    private final LongOpenHashSet scanned = new LongOpenHashSet();
    private int boxes;
    /** 距离上次 optimizeBroadPhase 又加了多少静态盒。 */
    private int pendingOptimize;
    private int lastX = Integer.MIN_VALUE;
    private int lastY;
    private int lastZ;
    /** 上次扫描遇到过未加载区块；同格也允许低频重试。 */
    private boolean incomplete;
    private int retryDelay;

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
        boolean sameCell = cx == lastX && cy == lastY && cz == lastZ;
        if (sameCell && !incomplete) {
            return 0;
        }
        if (sameCell && retryDelay-- > 0) {
            return 0;
        }
        lastX = cx;
        lastY = cy;
        lastZ = cz;
        retryDelay = 20;
        int minY = Math.max(level.getMinBuildHeight(), cy - BELOW);
        int maxY = Math.min(level.getMaxBuildHeight() - 1, cy + ABOVE);
        var pos = new BlockPos.MutableBlockPos();
        int added = 0;
        incomplete = false;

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
                        incomplete = true;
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
        float[] geometry = shapeGeometry(shape);
        for (int i = 0; i < geometry.length; i += 6) {
            simulation.addStaticBox(
                    bx + geometry[i], by + geometry[i + 1], bz + geometry[i + 2],
                    geometry[i + 3], geometry[i + 4], geometry[i + 5]);
        }
        return geometry.length / 6;
    }

    /**
     * 形状局部几何：每盒 6 个 float（中心 xyz、半尺寸 xyz）。同一 VoxelShape 实例在所有
     * 尸体之间共享这份只读数组，避免反复 toAabbs 和分配 AABB 列表。
     */
    static float[] shapeGeometry(VoxelShape shape) {
        float[] cached = SHAPE_GEOMETRY.get(shape);
        if (cached != null) {
            return cached;
        }
        List<AABB> aabbs = shape.toAabbs();
        if (aabbs.size() > MAX_BOXES_PER_BLOCK) {
            aabbs = List.of(shape.bounds());
        }
        float[] geometry = new float[aabbs.size() * 6];
        int i = 0;
        for (AABB box : aabbs) {
            geometry[i++] = (float) (box.minX + box.maxX) * 0.5f;
            geometry[i++] = (float) (box.minY + box.maxY) * 0.5f;
            geometry[i++] = (float) (box.minZ + box.maxZ) * 0.5f;
            geometry[i++] = (float) (box.maxX - box.minX) * 0.5f;
            geometry[i++] = (float) (box.maxY - box.minY) * 0.5f;
            geometry[i++] = (float) (box.maxZ - box.minZ) * 0.5f;
        }
        if (SHAPE_GEOMETRY.size() >= MAX_CACHED_SHAPES) {
            SHAPE_GEOMETRY.clear();
        }
        SHAPE_GEOMETRY.put(shape, geometry);
        return geometry;
    }
}
