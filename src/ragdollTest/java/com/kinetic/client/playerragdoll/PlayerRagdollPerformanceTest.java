package com.kinetic.client.playerragdoll;

import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

import net.minecraft.world.phys.shapes.Shapes;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 多人死亡场景的离线物理压力夹具：32 具真实 15 刚体 Steve 布娃娃同时生成、落地、休眠。
 *
 * <p>这不是 GPU/Forge 端到端基准，也不以墙钟耗时作为通过条件；输出的毫秒数只用于同机
 * 优化前后对照。功能断言保证优化不能把「睡着」偷换成停止落地或丢失姿态。
 */
class PlayerRagdollPerformanceTest {
    private static final int CORPSES = 32;
    private static final int ACTIVE_FRAMES = 180;
    private static final int SETTLE_FRAMES = 900;
    private static final int SLEEP_POLLS = 1000;
    /** 生产 7×7×6 扫描在平地上会加 3 层实心方块：3×7×7=147 个静态盒。 */
    private static final int TERRAIN_BLOCKS_PER_CORPSE = 3 * 7 * 7;

    @BeforeAll
    static void setUp() throws Exception {
        PlayerRagdollPhysicsTest.setUp();
    }

    @Test
    void thirtyTwoCorpsesSettleAndSleepingPollIsCheap() throws Exception {
        // 先让 JIT 与 Jolt 原生路径热起来，避免把第一段解释执行算进集中生成数据。
        List<PlayerRagdollInstance> warmup = createCorpses(4);
        try {
            advance(warmup, 240);
        } finally {
            closeAll(warmup);
        }

        long createStart = System.nanoTime();
        List<PlayerRagdollInstance> corpses = createCorpses(CORPSES);
        long createNanos = System.nanoTime() - createStart;
        try {
            long activeStart = System.nanoTime();
            int advanced = advance(corpses, ACTIVE_FRAMES);
            long activeNanos = System.nanoTime() - activeStart;

            advance(corpses, SETTLE_FRAMES);
            for (PlayerRagdollInstance corpse : corpses) {
                assertTrue(corpse.asleep(), "every corpse in the multiplayer burst must settle");
                assertTrue(PlayerRagdollPhysicsTest.lowestCorner(corpse) > -0.06f,
                        "a performance fixture corpse fell through the ground");
            }

            long sleepStart = System.nanoTime();
            for (int poll = 0; poll < SLEEP_POLLS; poll++) {
                for (PlayerRagdollInstance corpse : corpses) {
                    assertTrue(corpse.asleep(), "a settled corpse woke without an impulse");
                }
            }
            long sleepNanos = System.nanoTime() - sleepStart;

            double activeMsPerFrame = activeNanos / 1.0e6 / ACTIVE_FRAMES;
            double createMsPerCorpse = createNanos / 1.0e6 / CORPSES;
            double activeUsPerAdvance = activeNanos / 1.0e3 / Math.max(1, advanced);
            double sleepUsPerCorpseFrame = sleepNanos / 1.0e3 / CORPSES / SLEEP_POLLS;
            String report = String.format(java.util.Locale.ROOT,
                    "corpses=%d%nactiveFrames=%d%nadvanced=%d%ncreateMsPerCorpse=%.3f%n"
                            + "activeMsPerFrame=%.3f%nactiveUsPerAdvance=%.3f%n"
                            + "sleepUsPerCorpseFrame=%.4f%n",
                    CORPSES, ACTIVE_FRAMES, advanced, createMsPerCorpse, activeMsPerFrame,
                    activeUsPerAdvance, sleepUsPerCorpseFrame);
            Path output = Path.of("build", "verification", "player-ragdoll", "performance-latest.txt");
            Files.createDirectories(output.getParent());
            Files.writeString(output, report);
            System.out.println("[player ragdoll stress] " + report.replace('\n', ' '));
        } finally {
            closeAll(corpses);
        }

        // 8 具近景全速率 + 24 具超额 20 Hz，对应生产服务的多人调度预算。
        List<PlayerRagdollInstance> scheduled = createCorpses(CORPSES);
        try {
            long scheduledStart = System.nanoTime();
            int scheduledAdvances = 0;
            for (int frame = 0; frame < ACTIVE_FRAMES; frame++) {
                for (int i = 0; i < scheduled.size(); i++) {
                    PlayerRagdollInstance corpse = scheduled.get(i);
                    if (!corpse.asleep() && corpse.advance(1f / 60f, i >= 8)) {
                        scheduledAdvances++;
                    }
                }
            }
            long scheduledNanos = System.nanoTime() - scheduledStart;
            String report = String.format(java.util.Locale.ROOT,
                    "fullRateCorpses=8%ncoarseCorpses=24%nscheduledAdvances=%d%nscheduledMsPerFrame=%.3f%n",
                    scheduledAdvances, scheduledNanos / 1.0e6 / ACTIVE_FRAMES);
            Files.writeString(Path.of("build", "verification", "player-ragdoll",
                    "performance-scheduled-latest.txt"), report);
            System.out.println("[player ragdoll scheduled] " + report.replace('\n', ' '));
        } finally {
            closeAll(scheduled);
        }

        // 分离 Jolt update 与骨骼姿态反解/extract，避免把优化收益归因错层。
        List<PlayerRagdollInstance> breakdown = createCorpses(CORPSES);
        try {
            long physicsStart = System.nanoTime();
            for (int frame = 0; frame < ACTIVE_FRAMES; frame++) {
                for (PlayerRagdollInstance corpse : breakdown) {
                    corpse.simulation().step(1f / 60f);
                }
            }
            long physicsNanos = System.nanoTime() - physicsStart;
            long poseStart = System.nanoTime();
            for (int frame = 0; frame < ACTIVE_FRAMES; frame++) {
                for (PlayerRagdollInstance corpse : breakdown) {
                    corpse.rebuildPose();
                }
            }
            long poseNanos = System.nanoTime() - poseStart;
            String report = String.format(java.util.Locale.ROOT,
                    "physicsMsPerFrame=%.3f%nposeMsPerFrame=%.3f%n",
                    physicsNanos / 1.0e6 / ACTIVE_FRAMES, poseNanos / 1.0e6 / ACTIVE_FRAMES);
            Files.writeString(Path.of("build", "verification", "player-ragdoll",
                    "performance-breakdown-latest.txt"), report);
            System.out.println("[player ragdoll breakdown] " + report.replace('\n', ' '));
        } finally {
            closeAll(breakdown);
        }
    }

    @Test
    void multiCorpseTerrainCreationUsesRealBlockBoxes() throws Exception {
        List<PlayerRagdollInstance> warmup = createCorpsesWithBlocks(4);
        try {
            advance(warmup, 240);
        } finally {
            closeAll(warmup);
        }
        long createStart = System.nanoTime();
        List<PlayerRagdollInstance> corpses = createCorpsesWithBlocks(CORPSES);
        long createNanos = System.nanoTime() - createStart;
        try {
            long activeStart = System.nanoTime();
            int advanced = advance(corpses, ACTIVE_FRAMES);
            long activeNanos = System.nanoTime() - activeStart;
            assertTrue(advanced > 0, "the terrain fixture must actually step its corpses");
            for (PlayerRagdollInstance corpse : corpses) {
                float lowest = PlayerRagdollPhysicsTest.lowestCorner(corpse);
                assertTrue(lowest > -0.06f, "terrain fixture fell through its ground: " + lowest);
                assertTrue(lowest < 0.05f, "terrain fixture is not resting on its ground: " + lowest);
            }
            String report = String.format(java.util.Locale.ROOT,
                    "terrainCorpses=%d%nterrainBlocksPerCorpse=%d%n"
                            + "terrainCreateMsPerCorpse=%.3f%nterrainActiveMsPerFrame=%.3f%n"
                            + "terrainAdvanced=%d%n",
                    CORPSES, TERRAIN_BLOCKS_PER_CORPSE, createNanos / 1.0e6 / CORPSES,
                    activeNanos / 1.0e6 / ACTIVE_FRAMES, advanced);
            Path output = Path.of("build", "verification", "player-ragdoll",
                    "performance-terrain-latest.txt");
            Files.createDirectories(output.getParent());
            Files.writeString(output, report);
            System.out.println("[player ragdoll terrain] " + report.replace('\n', ' '));
        } finally {
            closeAll(corpses);
        }
    }

    private static List<PlayerRagdollInstance> createCorpses(int count) {
        List<PlayerRagdollInstance> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            result.add(PlayerRagdollPhysicsTest.grounded(PlayerRagdollPhysicsTest.deathPose()));
        }
        return result;
    }

    /**
     * 生产 7×7×6 扫描在平地上的 3 层实心方块（147 个静态盒/具），而不是一块 60×60 大盒。
     * 真实 Level 的 hasChunkAt/getCollisionShape 扫描仍需 Minecraft 运行时，离线夹具只覆盖静态盒创建。
     */
    private static List<PlayerRagdollInstance> createCorpsesWithBlocks(int count) {
        List<PlayerRagdollInstance> result = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            PlayerRagdollInstance instance = PlayerRagdollPhysicsTest.instance(
                    PlayerRagdollPhysicsTest.deathPose());
            int added = 0;
            for (int layer = 0; layer < 3; layer++) {
                for (int bx = -3; bx <= 3; bx++) {
                    for (int bz = -3; bz <= 3; bz++) {
                        added += PlayerRagdollTerrain.addShape(instance.simulation(),
                                Shapes.block(), bx, -1 - layer, bz);
                    }
                }
            }
            assertEquals(TERRAIN_BLOCKS_PER_CORPSE, added,
                    "terrain fixture must add every flat-ground block box");
            result.add(instance);
        }
        return result;
    }

    private static int advance(List<PlayerRagdollInstance> corpses, int frames) {
        int advanced = 0;
        for (int frame = 0; frame < frames; frame++) {
            for (PlayerRagdollInstance corpse : corpses) {
                if (!corpse.asleep() && corpse.advance(1f / 60f)) {
                    advanced++;
                }
            }
        }
        return advanced;
    }

    private static void closeAll(List<PlayerRagdollInstance> corpses) {
        for (PlayerRagdollInstance corpse : corpses) {
            corpse.close();
        }
    }
}
