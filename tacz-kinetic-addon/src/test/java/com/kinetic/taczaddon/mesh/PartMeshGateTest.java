package com.kinetic.taczaddon.mesh;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 闸门的调用次数语义：N 个骨骼的循环里"画全部块"只能发生一次。
 *
 * <p>这条测试直接对应一次真实的实现缺陷：{@code replaceWhole=true} 时每个骨骼都调了一次
 * drawAll，N 个骨骼就是 N 次全量绘制（N×N 顶点提交），比原路径慢得多。
 */
class PartMeshGateTest {

    /** 全部就绪：第一个骨骼画一次，其余全部跳过；原路径一次都不走。 */
    @Test
    void drawsAllExactlyOncePerModelRender() {
        for (int parts = 1; parts <= 40; parts++) {
            var gate = new PartMeshGate();
            gate.reset();
            assertTrue(gate.preflight(true), "全部就绪时应当进入替换");

            Object renderType = new Object();
            int drawn = 0;
            int original = 0;
            for (int i = 0; i < parts; i++) {
                if (gate.shouldDraw(renderType)) {
                    drawn++;
                } else {
                    original++; // 这里表示"跳过原路径"，被计入 skip
                }
            }
            assertEquals(1, drawn, "只允许画一次（parts=" + parts + "）");
            assertEquals(1, gate.drawAllCalls(), "drawAll 调用次数必须恒为 1");
            assertEquals(parts - 1, original, "其余骨骼只跳过");
        }
    }

    /** 有骨骼未就绪：一次都不画，全部走原路径。 */
    @Test
    void notReadyDrawsNothing() {
        var gate = new PartMeshGate();
        gate.reset();
        assertFalse(gate.preflight(false), "只要有一块没就绪就不能替换");
        for (int i = 0; i < 20; i++) {
            assertFalse(gate.replacing());
        }
        assertEquals(0, gate.drawAllCalls(), "未就绪时不得发生任何绘制");
    }

    /** 不同 RenderType 各自画一次（同一模型可能被多个渲染层复用）。 */
    @Test
    void differentRenderTypesDrawOnceEach() {
        var gate = new PartMeshGate();
        gate.reset();
        gate.preflight(true);
        Object opaque = new Object();
        Object second = new Object();
        assertTrue(gate.shouldDraw(opaque));
        assertFalse(gate.shouldDraw(opaque));
        assertTrue(gate.shouldDraw(second));
        assertEquals(2, gate.drawAllCalls());
    }
}
