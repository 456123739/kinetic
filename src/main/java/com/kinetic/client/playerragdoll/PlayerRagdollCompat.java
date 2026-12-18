package com.kinetic.client.playerragdoll;

import net.minecraft.world.entity.player.Player;
import net.minecraftforge.fml.loading.LoadingModList;

/**
 * 「玩家自研布娃娃物理」的存在性门：只有 Zarith 装了才会加载 {@link PlayerRagdollService}。
 *
 * <p>本类刻意不引用 joltjni（以及任何 Zarith 类型）——类一加载就会去解析那些类型，
 * 模组缺席时会把启动带崩。真正使用 Zarith 的代码全部在 {@link PlayerRagdollService} 里，
 * 并且只在 {@code installed} 为真之后才被调用。
 */
public final class PlayerRagdollCompat {
    private static final String ZARITH_MOD_ID = "zarith";
    private static boolean installed;
    private static boolean initialised;
    /** 只有客户端初始化完成之后才允许接管；mixin 也可能在更早的配置读取里被调到。 */
    private static volatile boolean active;

    private PlayerRagdollCompat() {
    }

    /** 只查 FML 的模组列表，不加载 Zarith 的类。可重复调用。 */
    public static void init() {
        if (initialised) {
            return;
        }
        initialised = true;
        var modList = LoadingModList.get();
        installed = modList != null && modList.getModFileById(ZARITH_MOD_ID) != null;
    }

    public static boolean isInstalled() {
        init();
        return installed;
    }

    /** 客户端初始化（ClientSetupEvent）里调用：解析 Jolt 加载器并注册渲染/死亡监听。 */
    public static void initRuntime() {
        init();
        if (!installed) {
            return;
        }
        PlayerRagdollService.init();
        active = PlayerRagdollService.isReady();
    }

    /** 客户端每 tick：观察死亡并推进生命周期。 */
    public static void tick() {
        if (!active) {
            return;
        }
        PlayerRagdollService.tick();
    }

    /** 这一帧是不是由我们的玩家布娃娃接管了这具尸体的死亡表现。 */
    public static boolean shouldYieldDeathAnimation(Player player) {
        return active && PlayerRagdollService.shouldYieldDeathAnimation(player);
    }

    /** 玩家布娃娃是否由 KINETIC 自己的物理接管（Ragdollified 的玩家布娃娃必须让位）。 */
    public static boolean ownsPlayerDeaths() {
        return active && PlayerRagdollService.ownsPlayerDeaths();
    }

    /** 客户端收到一个方块爆炸（{@code ClientboundExplodePacket}）：把冲量传给活着的玩家布娃娃。 */
    public static void explosion(double x, double y, double z, float power) {
        if (!active) {
            return;
        }
        PlayerRagdollService.applyExplosion(x, y, z, power);
    }
}
