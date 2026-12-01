package com.kinetic.taczaddon;

import com.kinetic.taczaddon.mesh.PartStateFields;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.LinkedHashSet;
import java.util.Set;
import org.joml.Quaternionf;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 静止指纹必须覆盖 TaCZ 骨骼上**所有**会影响几何的字段。
 *
 * <p>这条测试直接反射真实的 {@code BedrockPart}：一旦 TaCZ 增加了新的变换字段而我们没跟进，
 * 它就会失败——而不是等到玩家发现某个动画被冻结在烘焙那一刻。
 */
class PartStateFieldsCoverageTest {

    @Test
    void fingerprintCoversEveryGeometryAffectingField() throws Exception {
        var loader = new TaczDevRemapper(PartStateFieldsCoverageTest.class.getClassLoader());
        var partClass = loader.loadClass("com.tacz.guns.client.model.bedrock.BedrockPart");

        Set<String> required = new LinkedHashSet<>();
        for (Field field : partClass.getDeclaredFields()) {
            if (Modifier.isStatic(field.getModifiers()) || field.isSynthetic()) {
                continue;
            }
            Class<?> type = field.getType();
            if (type == float.class || type == boolean.class) {
                required.add(field.getName());
            } else if (type == Quaternionf.class) {
                required.add(field.getName() + ".x");
                required.add(field.getName() + ".y");
                required.add(field.getName() + ".z");
                required.add(field.getName() + ".w");
            }
        }

        // initRotX/Y/Z 是模型里写死的静止角度，只通过 getter 暴露给动画层
        // （ModelRendererWrapper#getInitRotateAngleX 就是直接转发），
        // 而 translateAndRotateAndScale 的字节码只读
        // offsetX/Y/Z、x/y/z、zRot/yRot/xRot、additionalQuaternion、xScale/yScale/zScale——
        // 不含 initRot。任何"回到静止姿态"的动画最终都会写进 xRot/yRot/zRot，已被覆盖。
        Set<String> nonGeometry = Set.of("initRotX", "initRotY", "initRotZ");
        required.removeAll(nonGeometry);

        Set<String> covered = new LinkedHashSet<>(Arrays.asList(PartStateFields.NAMES));
        Set<String> missing = new LinkedHashSet<>(required);
        missing.removeAll(covered);
        assertTrue(missing.isEmpty(),
                "静止指纹漏掉这些会影响几何的字段，动画会被冻结： " + missing);
        assertEquals(PartStateFields.FLOATS_PER_BONE, covered.size(),
                "NAMES 的数量必须等于 FLOATS_PER_BONE，否则指纹数组会错位");
    }
}
