package com.kinetic.taczaddon.mesh;

import com.kinetic.taczaddon.TaczKineticAddon;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.vertex.BufferBuilder;
import com.mojang.blaze3d.vertex.DefaultVertexFormat;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexBuffer;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.blaze3d.vertex.VertexFormat;
import com.tacz.guns.client.model.bedrock.BedrockPart;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.world.item.ItemDisplayContext;
import org.joml.Matrix4f;

/**
 * 几何-only 替换：只接管"某个骨骼子树的顶点发射"，其余一切保持 TaCZ 原样。
 *
 * <p>挂点在 {@code BedrockModel#render} 里唯一的 {@code BedrockPart#render} 调用上，
 * 因此附件、激光、瞄具模板、功能渲染器（枪口火焰/弹壳/手/文字）全部不受影响。
 *
 * <p><b>空间契约</b>：调用点传入的 {@code pose} 是这块骨骼的**父空间**；烘焙时用空的
 * {@code PoseStack} 调 {@code part.render}，得到的顶点也在这个父空间。于是每帧只需
 * {@code pose × vertex}，<b>不能再乘任何骨骼矩阵</b>——否则就是双变换。
 *
 * <p><b>顺序契约</b>：绘制前必须把同一 {@code RenderType} 已排队的顶点 flush 掉，否则会把
 * 我们的几何插到"前面那些还没画"的顶点之前，破坏模板/透明顺序。这里只对**确定为不透明**的
 * 渲染层启用（见 {@link #isOpaqueLayer}），透明层一律回退。
 *
 * <p><b>预算契约</b>：CPU 烘焙与显存上传各自有时隙限制，一次渲染不重复烘；未就绪一律走原路径。
 */
public final class TaczPartMesh {
    private static final int FLOATS_PER_VERTEX = 16;
    /** GPU 交错格式（NEW_ENTITY）每顶点字节数。 */
    private static final int GPU_BYTES_PER_VERTEX = 36;
    /** CPU 保留的 float[16] 每顶点字节数——与 GPU 口径差 1.8 倍，必须分开算。 */
    private static final int CPU_BYTES_PER_VERTEX = 64;
    /** 不透明渲染层白名单：只有这些层允许"先 flush 再画"。 */
    private static final String[] OPAQUE_LAYERS = {
            "entitySolid", "entityCutout", "entityCutoutNoCull",
    };
    private static final long PREPARE_GAP_NANOS = 50_000_000L;
    private static final long MAX_CPU_BYTES = 16L * 1024 * 1024;
    private static final long MAX_GPU_BYTES = 8L * 1024 * 1024;

    private static final ThreadLocal<float[]> SCRATCH = ThreadLocal.withInitial(() -> new float[256]);
    private static final ThreadLocal<List<BedrockPart>> BONE_SCRATCH =
            ThreadLocal.withInitial(() -> new ArrayList<>(64));
    private static Object lastLevel;

    private static final Map<BedrockPart, Entry> ENTRIES = new LinkedHashMap<>(64, 0.75f, true);
    private static final PendingUploadQueue<Entry> PENDING_UPLOAD = new PendingUploadQueue<>();
    private static long cpuBytes;
    private static long gpuBytes;
    private static long lastPrepareNanos;
    private static long lastUploadNanos;
    /**
     * 本次 {@code BedrockModel#render} 将要渲染的全部骨骼。
     *
     * <p>为什么需要整份清单：模型在循环**之前**就取好了 {@code VertexConsumer}，循环里所有骨骼
     * 都往同一个 builder 写。一旦我们在中途 {@code endBatch}，那个 sink 就作废了，后面没被替换的
     * 兄弟骨骼再写就会写进已结束的 builder。所以只有"整份清单全部就绪"时才允许 flush 一次并
     * 全部替换；只要有一个没就绪，本次渲染一律不 flush、不替换。
     */
    private static final Map<Object, ModelState> STATES = new java.util.WeakHashMap<>();

    /** 一次 {@code BedrockModel#render} 的决策状态。按模型对象隔离，嵌套渲染不会互相覆盖。 */
    private static final class ModelState {
        final List<BedrockPart> parts;
        final PartMeshGate gate = new PartMeshGate();

        ModelState(List<BedrockPart> parts) {
            this.parts = parts;
        }
    }
    private static boolean disabled;
    private static boolean unavailableLogged;
    /** 首次真正用烘焙网格画完一帧后记一次，便于用户确认优化确实接管了渲染。 */
    private static boolean activeLogged;

    private TaczPartMesh() {
    }

    /** 每次 {@code BedrockModel#render} 开始时调用：记下本次要渲染的骨骼清单并重置决策。 */
    public static void beginModel(Object model, List<BedrockPart> parts) {
        try {
            forgetStaleLevel();
            STATES.put(model, new ModelState(parts == null ? List.of() : parts));
        } catch (RuntimeException | LinkageError failure) {
            disabled = true;
            TaczKineticAddon.LOGGER.warn("[TaCZ] failed to initialize mesh state; keeping TaCZ rendering", failure);
        }
    }

    /**
     * 换世界/退出世界时释放全部 VBO。
     *
     * <p>没有额外的注册点可用，所以就在每次模型渲染入口比一次当前 level 的身份：
     * 变化即视为换了场景，整表释放。比"永远不清理"安全得多，成本只有一次引用比较。
     */
    private static void forgetStaleLevel() {
        Object level;
        try {
            level = net.minecraft.client.Minecraft.getInstance().level;
        } catch (RuntimeException | LinkageError ignored) {
            return;
        }
        if (level != lastLevel) {
            if (lastLevel != null) {
                clear();
            }
            lastLevel = level;
        }
    }

    /**
     * @return true = 已经由烘焙网格画完，调用方必须跳过原始 {@code part.render}
     */
    public static boolean tryReplace(Object model, BedrockPart part, PoseStack pose, ItemDisplayContext context,
                                     VertexConsumer sink, int light, int overlay,
                                     float red, float green, float blue, float alpha,
                                     RenderType renderType, MultiBufferSource buffers) {
        try {
            return tryReplaceInternal(model, part, pose, context, sink, light, overlay,
                    red, green, blue, alpha, renderType, buffers);
        } catch (RuntimeException | LinkageError failure) {
            disabled = true;
            TaczKineticAddon.LOGGER.warn("[TaCZ] mesh decision failed; keeping TaCZ rendering", failure);
            return false;
        }
    }

    private static boolean tryReplaceInternal(Object model, BedrockPart part, PoseStack pose,
                                              ItemDisplayContext context, VertexConsumer sink,
                                              int light, int overlay, float red, float green,
                                              float blue, float alpha, RenderType renderType,
                                              MultiBufferSource buffers) {
        if (!enabled() || renderType == null || !(buffers instanceof MultiBufferSource.BufferSource source)) {
            return false;
        }
        if (!isOpaqueLayer(renderType) || renderType.format() != DefaultVertexFormat.NEW_ENTITY) {
            return false;
        }
        var state = STATES.get(model);
        if (state == null) {
            return false;
        }
        if (!state.gate.decided()) {
            // 只在第一次询问时做一次就绪判定：此时**还没有任何 flush**，决策是纯查询。
            // 不能每次 part 都重算——那会变成每帧 O(N²) 的指纹遍历。
            state.gate.preflight(ready(state, renderType, context, light, overlay,
                    red, green, blue, alpha));
        }
        if (!state.gate.replacing()) {
            uploadPending();
            // Prepare the next missing part from this model's stable ordered list, not the
            // first invocation repeatedly. Otherwise every frame replaces the same entry and
            // a model with more than one part can never satisfy the all-ready gate.
            var next = nextMissingPart(state, renderType, context, light, overlay,
                    red, green, blue, alpha);
            if (next != null) {
                prepare(next, context, light, overlay, red, green, blue, alpha, renderType);
            }
            return false;
        }
        // 从这里开始，一旦 endBatch 发生过，sink 就作废了：**绝不能再返回 false** 让原路径
        // 往已结束的 builder 里写。宁可这一帧少画，也不能污染缓冲。
        boolean alreadyDrawn = state.gate.drawAllCalls() > 0;
        if (!alreadyDrawn && state.gate.shouldDraw(renderType)) {
            // 同一次模型渲染里所有骨骼共享同一个模型空间 pose，所以"全部块"只在第一次
            // 触发时画一遍；后续骨骼只负责跳过，不能再画，否则就是 N 倍的重复绘制。
            try {
                source.endBatch(renderType);
                drawAll(state, pose, renderType);
            } catch (RuntimeException | LinkageError failure) {
                TaczKineticAddon.LOGGER.warn("[TaCZ] geometry-only draw failed; disabling for this session", failure);
                disable();
            }
            if (!activeLogged) {
                activeLogged = true;
                TaczKineticAddon.LOGGER.info(
                        "[TaCZ] static part mesh active; first replacement draw completed");
            }
        }
        // 已经 endBatch 过：无论上面是否出错，都必须继续跳过原路径，
        // 否则原路径会把顶点写进已经结束的 builder。
        return true;
    }

    private static boolean ready(ModelState state, RenderType renderType, ItemDisplayContext context,
                                 int light, int overlay, float red, float green, float blue, float alpha) {
        try {
            return decide(state, renderType, context, light, overlay, red, green, blue, alpha);
        } catch (RuntimeException | LinkageError failure) {
            TaczKineticAddon.LOGGER.warn("[TaCZ] geometry preflight failed; this model keeps TaCZ's path", failure);
            return false;
        }
    }

    /** 整份清单是否全部就绪（同一个 RenderType/上下文/统一量、指纹一致且已上传）。 */
    private static BedrockPart nextMissingPart(ModelState state, RenderType renderType,
                                              ItemDisplayContext context, int light, int overlay,
                                              float red, float green, float blue, float alpha) {
        for (var part : state.parts) {
            var entry = ENTRIES.get(part);
            if (entry == null || entry.renderType != renderType || entry.context != context
                    || entry.light != light || entry.overlay != overlay || entry.red != red
                    || entry.green != green || entry.blue != blue || entry.alpha != alpha
                    || entry.fingerprint != fingerprint(part)) {
                return part;
            }
        }
        return null;
    }

    private static boolean decide(ModelState state, RenderType renderType, ItemDisplayContext context,
                                  int light, int overlay,
                                  float red, float green, float blue, float alpha) {
        if (state.parts.isEmpty()) {
            return false;
        }
        for (var part : state.parts) {
            var entry = ENTRIES.get(part);
            if (entry == null || !entry.uploaded || entry.renderType != renderType
                    || entry.context != context || entry.light != light || entry.overlay != overlay
                    || entry.red != red || entry.green != green || entry.blue != blue || entry.alpha != alpha
                    || entry.fingerprint != fingerprint(part)) {
                return false;
            }
        }
        return true;
    }

    private static void drawAll(ModelState state, PoseStack pose, RenderType renderType) {
        var matrix = pose.last().pose();
        renderType.setupRenderState();
        try {
            for (var part : state.parts) {
                var entry = ENTRIES.get(part);
                if (entry.buffer == null) {
                    continue;
                }
                entry.buffer.bind();
                try {
                    entry.buffer.drawWithShader(matrix, RenderSystem.getProjectionMatrix(),
                            RenderSystem.getShader());
                } finally {
                    VertexBuffer.unbind();
                }
            }
        } finally {
            renderType.clearRenderState();
        }
    }

    // ---------------------------------------------------------------- 准备与上传

    private static void prepare(BedrockPart part, ItemDisplayContext context, int light, int overlay,
                                float red, float green, float blue, float alpha, RenderType renderType) {
        long now = System.nanoTime();
        if (now - lastPrepareNanos < PREPARE_GAP_NANOS) {
            return;
        }
        lastPrepareNanos = now;
        var capture = new Capture();
        try {
            // 空 PoseStack：顶点落在该骨骼的父空间，与调用点传入的 pose 同空间。
            part.render(new PoseStack(), context, capture, light, overlay, red, green, blue, alpha, null);
        } catch (RuntimeException | LinkageError failure) {
            TaczKineticAddon.LOGGER.warn("[TaCZ] failed to bake a gun part; that part keeps using TaCZ's path", failure);
            return;
        }
        float[] vertices = capture.toArray();
        var entry = new Entry(vertices, renderType, context, light, overlay,
                red, green, blue, alpha, fingerprint(part));
        var previous = ENTRIES.put(part, entry);
        if (previous != null) {
            // 同一根骨骼换姿态后重新烘焙：旧的 VBO 与字节计数必须先释放，否则显存与预算一起漂移。
            // 旧项也可能尚未上传；不能让已从 map 淘汰的 pending entry 后续再占用显存。
            PENDING_UPLOAD.remove(previous);
            release(previous);
        }
        if (vertices.length == 0) {
            // 隐藏骨骼（visible=false）不会发射任何顶点：它不是"没就绪"，而是"本来就空"。
            // 必须把它记为已就绪，否则只要有隐藏骨骼，整个模型永远无法进入替换分支。
            entry.uploaded = true;
            return;
        }
        PENDING_UPLOAD.add(entry);
        cpuBytes += (long) entry.vertexCount() * CPU_BYTES_PER_VERTEX;
        evictIfNeeded();
    }

    private static void uploadPending() {
        long now = System.nanoTime();
        if (PENDING_UPLOAD.isEmpty() || now - lastUploadNanos < PREPARE_GAP_NANOS) {
            return;
        }
        lastUploadNanos = now;
        var entry = PENDING_UPLOAD.poll();
        if (entry == null) {
            return;
        }
        var buffer = new VertexBuffer(VertexBuffer.Usage.STATIC);
        try {
            buffer.bind();
            try {
                var data = build(entry);
                try {
                    buffer.upload(data);
                } finally {
                    // RenderedBuffer 持有直接内存，必须显式 release，否则每次上传都漏一块 native 内存。
                    data.release();
                }
            } finally {
                VertexBuffer.unbind();
            }
        } catch (RuntimeException | LinkageError failure) {
            TaczKineticAddon.LOGGER.warn("[TaCZ] failed to upload a baked gun part", failure);
            try {
                buffer.close();
            } catch (RuntimeException closeFailure) {
                failure.addSuppressed(closeFailure);
            } finally {
                ENTRIES.values().remove(entry);
                PENDING_UPLOAD.remove(entry);
                release(entry);
            }
            return;
        }
        entry.buffer = buffer;
        entry.uploaded = true;
        gpuBytes += (long) entry.vertexCount() * GPU_BYTES_PER_VERTEX;
    }

    private static BufferBuilder.RenderedBuffer build(Entry entry) {
        // 容量按字节给足：按顶点数 × 40，避免反复扩容拷贝。
        var builder = new BufferBuilder(Math.max(1024, entry.vertexCount() * 40));
        builder.begin(VertexFormat.Mode.QUADS, DefaultVertexFormat.NEW_ENTITY);
        float[] v = entry.vertices;
        for (int i = 0; i + FLOATS_PER_VERTEX <= v.length; i += FLOATS_PER_VERTEX) {
            builder.vertex(v[i], v[i + 1], v[i + 2])
                    .color(v[i + 3], v[i + 4], v[i + 5], v[i + 6])
                    .uv(v[i + 7], v[i + 8])
                    .overlayCoords((int) v[i + 11], (int) v[i + 12])
                    .uv2((int) v[i + 9], (int) v[i + 10])
                    .normal(v[i + 13], v[i + 14], v[i + 15])
                    .endVertex();
        }
        return builder.end();
    }

    // ---------------------------------------------------------------- 静止指纹

    /**
     * 子树里所有骨骼的 19 个量求指纹；任一变化即视为"动过"，本帧回退原路径。
     *
     * <p>每帧都会调用，因此这里复用线程私有的 scratch 数组，避免每骨骼每帧 new 一个大数组。
     */
    public static long fingerprint(BedrockPart root) {
        var scratch = SCRATCH.get();
        int needed = countBones(root) * PartStateFields.FLOATS_PER_BONE;
        if (scratch.length < needed) {
            scratch = new float[Math.max(needed, scratch.length * 2)];
            SCRATCH.set(scratch);
        }
        int at = 0;
        for (var bone : collectInto(root, BONE_SCRATCH.get())) {
            at = writeState(bone, scratch, at);
        }
        return PartStateFields.fingerprint(scratch, at);
    }

    private static int countBones(BedrockPart part) {
        int total = 1;
        for (var child : part.children) {
            total += countBones(child);
        }
        return total;
    }

    private static List<BedrockPart> collectInto(BedrockPart root, List<BedrockPart> out) {
        out.clear();
        collect(root, out);
        return out;
    }

    private static void collect(BedrockPart part, List<BedrockPart> out) {
        out.add(part);
        for (var child : part.children) {
            collect(child, out);
        }
    }

    private static int writeState(BedrockPart bone, float[] out, int at) {
        out[at++] = bone.x;
        out[at++] = bone.y;
        out[at++] = bone.z;
        out[at++] = bone.xRot;
        out[at++] = bone.yRot;
        out[at++] = bone.zRot;
        out[at++] = bone.offsetX;
        out[at++] = bone.offsetY;
        out[at++] = bone.offsetZ;
        out[at++] = bone.xScale;
        out[at++] = bone.yScale;
        out[at++] = bone.zScale;
        var q = bone.additionalQuaternion;
        out[at++] = q == null ? 0f : q.x;
        out[at++] = q == null ? 0f : q.y;
        out[at++] = q == null ? 0f : q.z;
        out[at++] = q == null ? 0f : q.w;
        out[at++] = bone.visible ? 1f : 0f;
        // illuminated 会把消费者换成不受光的实现、mirror 会翻转面朝向：两者都改变顶点内容，
        // 必须参与指纹，否则切换时画面会停在烘焙那一刻的样子。
        out[at++] = bone.illuminated ? 1f : 0f;
        out[at++] = bone.mirror ? 1f : 0f;
        return at;
    }

    private static void evictIfNeeded() {
        var iterator = ENTRIES.entrySet().iterator();
        while ((cpuBytes > MAX_CPU_BYTES || gpuBytes > MAX_GPU_BYTES) && iterator.hasNext()) {
            var entry = iterator.next().getValue();
            iterator.remove();
            PENDING_UPLOAD.remove(entry);
            release(entry);
        }
    }

    private static void release(Entry entry) {
        int vertices = entry.vertexCount();
        cpuBytes -= (long) vertices * CPU_BYTES_PER_VERTEX;
        if (entry.buffer != null) {
            var buffer = entry.buffer;
            entry.buffer = null;
            try {
                buffer.close();
            } catch (RuntimeException | LinkageError failure) {
                TaczKineticAddon.LOGGER.warn("[TaCZ] failed to close a baked gun VBO", failure);
            } finally {
                gpuBytes -= (long) vertices * GPU_BYTES_PER_VERTEX;
            }
        }
        entry.uploaded = false;
    }

    /** 世界卸载/资源重载时调用；VBO 必须在渲染线程释放。 */
    public static void clear() {
        var failure = MeshEntryCleanup.releaseAll(ENTRIES.values(), TaczPartMesh::release);
        ENTRIES.clear();
        PENDING_UPLOAD.clear();
        STATES.clear();
        cpuBytes = 0;
        gpuBytes = 0;
        if (failure != null) {
            TaczKineticAddon.LOGGER.warn("[TaCZ] one or more cached gun mesh entries failed cleanup", failure);
        }
    }

    /** Clear only if the queued unload still refers to the level that owns this cache. */
    public static void levelUnloaded(Object unloadingLevel) {
        if (LevelCleanupPolicy.shouldClear(lastLevel, unloadingLevel)) {
            worldUnloaded();
        }
    }

    /** Clear both cached GL resources and the strong level identity at session retirement. */
    public static void worldUnloaded() {
        clear();
        lastLevel = null;
    }

    // ---------------------------------------------------------------- 环境判定

    private static boolean enabled() {
        if (disabled) {
            return false;
        }
        try {
            if (!TaczKineticAddon.CONFIG.staticMesh.get()) {
                return false;
            }
        } catch (RuntimeException | LinkageError ignored) {
            return false;
        }
        if (blockedByRenderMods()) {
            if (!unavailableLogged) {
                unavailableLogged = true;
                TaczKineticAddon.LOGGER.info("[TaCZ] geometry-only part mesh disabled: shader pack or accelerated "
                        + "rendering is present, buffer ordering cannot be guaranteed");
            }
            return false;
        }
        return true;
    }

    /**
     * 光影包与加速渲染会换成自己的缓冲实现与顶点格式；那种情况下"先 flush 再自绘"的顺序
     * 无法证明安全，直接整体回退，不做任何猜测性适配。
     */
    private static boolean blockedByRenderMods() {
        try {
            var mods = net.minecraftforge.fml.ModList.get();
            if (mods == null) {
                return true;
            }
            var loaded = new java.util.HashSet<String>();
            for (var modId : java.util.List.of(
                    "embeddium", "sodium", "oculus", "iris", "acceleratedrendering")) {
                if (mods.isLoaded(modId)) {
                    loaded.add(modId);
                }
            }
            return PartMeshRenderModPolicy.blocksGeometryReplacement(loaded);
        } catch (RuntimeException | LinkageError ignored) {
            return true;
        }
    }

    private static void disable() {
        disabled = true;
        clear();
    }

    /**
     * 只对确定不透明的层启用；透明/附加混合层一律回退。
     *
     * <p>{@code RenderType#toString()} 不保证只返回裸名字（可能带 state 后缀），所以先归一化到
     * 第一个分隔符之前再精确比对——否则会全部匹配失败、功能静默变成"永远回退"。
     */
    private static boolean isOpaqueLayer(RenderType renderType) {
        String name = normalizeLayerName(String.valueOf(renderType));
        for (String opaque : OPAQUE_LAYERS) {
            if (opaque.equals(name)) {
                return true;
            }
        }
        return false;
    }

    private static String normalizeLayerName(String raw) {
        int cut = raw.length();
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (c == '[' || c == ':' || c == ' ' || c == '{' || c == '(') {
                cut = i;
                break;
            }
        }
        return raw.substring(0, cut).trim();
    }

    /** 一段烘焙结果。{@code buffer} 为空表示还在等待上传窗口。 */
    private static final class Entry {
        // 刻意不存 BedrockPart：它的键就是 WeakHashMap 的 key，value 反向强引用会让条目永不回收。
        final float[] vertices;
        final RenderType renderType;
        final ItemDisplayContext context;
        final int light;
        final int overlay;
        final float red;
        final float green;
        final float blue;
        final float alpha;
        final long fingerprint;
        VertexBuffer buffer;
        boolean uploaded;

        Entry(float[] vertices, RenderType renderType, ItemDisplayContext context,
              int light, int overlay, float red, float green, float blue, float alpha, long fingerprint) {
            this.vertices = vertices;
            this.renderType = renderType;
            this.context = context;
            this.light = light;
            this.overlay = overlay;
            this.red = red;
            this.green = green;
            this.blue = blue;
            this.alpha = alpha;
            this.fingerprint = fingerprint;
        }

        int vertexCount() {
            return vertices.length / FLOATS_PER_VERTEX;
        }
    }

    /** 记录 TaCZ 发射的顶点（位置/颜色/uv/光照/法线）。 */
    private static final class Capture implements VertexConsumer {
        private float[] data = new float[1 << 13];
        private int size;
        private float x;
        private float y;
        private float z;
        private float r = 1f;
        private float g = 1f;
        private float b = 1f;
        private float a = 1f;
        private float u;
        private float v;
        private float lightU;
        private float lightV;
        private float overlayU;
        private float overlayV;
        private float nx;
        private float ny;
        private float nz;

        float[] toArray() {
            return java.util.Arrays.copyOf(data, size);
        }

        @Override
        public VertexConsumer vertex(double px, double py, double pz) {
            x = (float) px;
            y = (float) py;
            z = (float) pz;
            return this;
        }

        @Override
        public VertexConsumer color(int red, int green, int blue, int alpha) {
            r = red / 255f;
            g = green / 255f;
            b = blue / 255f;
            a = alpha / 255f;
            return this;
        }

        @Override
        public VertexConsumer uv(float uu, float vv) {
            u = uu;
            v = vv;
            return this;
        }

        @Override
        public VertexConsumer overlayCoords(int uu, int vv) {
            // NEW_ENTITY 必须写满 overlay，否则 BufferBuilder#endVertex 会抛
            // "Not filled all elements of the vertex"——这正是旧实现崩溃的根因。
            overlayU = uu;
            overlayV = vv;
            return this;
        }

        @Override
        public VertexConsumer uv2(int uu, int vv) {
            lightU = uu;
            lightV = vv;
            return this;
        }

        @Override
        public VertexConsumer normal(float ax, float ay, float az) {
            nx = ax;
            ny = ay;
            nz = az;
            return this;
        }

        @Override
        public void endVertex() {
            if (size + FLOATS_PER_VERTEX > data.length) {
                data = java.util.Arrays.copyOf(data, data.length * 2);
            }
            data[size] = x;
            data[size + 1] = y;
            data[size + 2] = z;
            data[size + 3] = r;
            data[size + 4] = g;
            data[size + 5] = b;
            data[size + 6] = a;
            data[size + 7] = u;
            data[size + 8] = v;
            data[size + 9] = lightU;
            data[size + 10] = lightV;
            data[size + 11] = overlayU;
            data[size + 12] = overlayV;
            data[size + 13] = nx;
            data[size + 14] = ny;
            data[size + 15] = nz;
            size += FLOATS_PER_VERTEX;
        }

        @Override
        public void defaultColor(int red, int green, int blue, int alpha) {
            r = red / 255f;
            g = green / 255f;
            b = blue / 255f;
            a = alpha / 255f;
        }

        @Override
        public void unsetDefaultColor() {
            r = 1f;
            g = 1f;
            b = 1f;
            a = 1f;
        }
    }
}
