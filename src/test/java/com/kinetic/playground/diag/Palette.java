package com.kinetic.playground.diag;

import java.awt.Color;
import java.util.HashMap;
import java.util.Map;

/**
 * 稳定的、互不撞色的调色板。
 *
 * <p>规则：**颜色只用来区分类别，不用来表达含义**。含义一律用形状（×、○）与图层（灰/彩）表达——
 * 因为按名字散列出来的颜色不可控，任何"洋红=漏判"之类的约定都可能与某个类别的颜色撞车，
 * 一旦撞车，看图的人会把正常结构读成缺陷。这个错误在本项目里发生过两次。
 *
 * <p>色相按黄金角推进并做饱和/明度限制，保证相邻取到的颜色差异足够大。
 */
public final class Palette {

    private static final double GOLDEN = 0.6180339887498949;
    private final Map<String, Color> assigned = new HashMap<>();
    private double cursor;

    public Color of(String key) {
        Color existing = assigned.get(key);
        if (existing != null) {
            return existing;
        }
        if ("hitbox".equals(key)) {
            // 受击箱轮廓固定用高对比白：它是实体图上唯一需要立刻辨认的元素，
            // 交给散列分配会被某个骨骼色吃掉。
            Color white = new Color(0xf2, 0xf6, 0xff);
            assigned.put(key, white);
            return white;
        }
        cursor += GOLDEN;
        cursor -= Math.floor(cursor);
        // 饱和度与明度夹在中间区段：太浅在白底看不见，太深在暗底发黑。
        Color color = Color.getHSBColor((float) cursor, 0.58f, 0.95f);
        assigned.put(key, color);
        return color;
    }
}
