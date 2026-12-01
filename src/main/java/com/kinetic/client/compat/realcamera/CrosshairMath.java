package com.kinetic.client.compat.realcamera;

import org.joml.Matrix4f;
import org.joml.Vector3f;
import org.joml.Vector4f;

/**
 * 把「玩家实际弹道方向上的一个世界点」投影成 GUI 像素偏移。
 *
 * <p>真实相机会把相机移到一个绑定点上，而 TACZ 腰射的弹道仍从玩家眼睛出发。两者位置不同时，
 * 屏幕中心的准星并不落在弹道线上；这里按真实相机自己的做法，把弹道目标点投影到当前相机画面，
 * 得到准星需要平移的像素量。纯函数，便于在不启动客户端的情况下验证符号与边界。
 */
public final class CrosshairMath {
    /** 防止目标点落在相机背后时产生巨大/翻转的偏移。 */
    private static final float MIN_DEPTH = 1.0e-3f;

    private CrosshairMath() {
    }

    /**
     * @param cameraPosition 相机世界坐标
     * @param forward        相机前方单位向量（Minecraft 相机看向自身 -Z）
     * @param up             相机上方单位向量
     * @param left           相机左方单位向量
     * @param target         玩家弹道上的世界点
     * @param projection     当前帧投影矩阵
     * @param guiWidth       缩放后的 GUI 宽度
     * @param guiHeight      缩放后的 GUI 高度
     * @return {@code {x, y}} GUI 像素偏移；目标在相机背后或非有限时返回 {@code {0, 0}}
     */
    public static float[] offset(Vector3f cameraPosition, Vector3f forward,
                                 Vector3f up, Vector3f left, Vector3f target,
                                 Matrix4f projection, float guiWidth, float guiHeight) {
        if (cameraPosition == null || forward == null || up == null || left == null
                || target == null || projection == null
                || !(guiWidth > 0) || !(guiHeight > 0)) {
            return new float[]{0f, 0f};
        }
        var relative = new Vector3f(target).sub(cameraPosition);
        // 相机空间：+X 右、+Y 上、-Z 前方。left 指向 -X，因此右方向取反。
        var local = new Vector3f(
                -relative.dot(left),
                relative.dot(up),
                -relative.dot(forward));
        if (!(local.z < -MIN_DEPTH)) {
            return new float[]{0f, 0f};
        }
        var clip = projection.transform(new Vector4f(local.x, local.y, local.z, 1f));
        if (!(clip.w > MIN_DEPTH)) {
            return new float[]{0f, 0f};
        }
        var ndcX = clip.x / clip.w;
        var ndcY = clip.y / clip.w;
        if (!Float.isFinite(ndcX) || !Float.isFinite(ndcY)) {
            return new float[]{0f, 0f};
        }
        // NDC 的 +Y 向上，GUI 的 +Y 向下。
        var x = ndcX * guiWidth * 0.5f;
        var y = -ndcY * guiHeight * 0.5f;
        // 只在屏幕范围内校准；超出说明目标点或相机状态异常，宁可不动准星。
        if (Math.abs(x) > guiWidth * 0.5f || Math.abs(y) > guiHeight * 0.5f) {
            return new float[]{0f, 0f};
        }
        return new float[]{x, y};
    }
}
