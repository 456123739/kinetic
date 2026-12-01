package com.kinetic.format.schema.model;

import com.kinetic.format.container.AssetContainerReader;
import com.kinetic.model.domain.ModelFileIdentity;
import java.nio.channels.SeekableByteChannel;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

/**
 * 预构建容器的 schema 必须**严格等于** {@link ModelFileConstant#SCHEMA_ID}。
 *
 * <p>事故背景：Shadow 默认会把字符串常量里的包路径前缀一起改写，正式包里的
 * {@code SCHEMA_ID} 变成 {@code com/ns/mixel/character}，而容器由未 relocate 的产物生成、
 * 写的是 {@code mixel/character}。严格相等因此失败 → 每次启动退回解析原始资源重新生成内置
 * 默认模型。修复在构建侧（{@code relocate(...) { skipStringConstants = true }}），
 * 协议边界不放宽：这里继续按严格相等验证。
 */
class ModelFileSchemaCompatibilityTest {

    @Test
    void packagedContainerSchemaEqualsCanonicalSchemaId() throws Exception {
        var container = Path.of("build", "resources", "main", "assets", "kinetic", "builtin-default.kinetic");
        assumeTrue(Files.isRegularFile(container), "没有生成预构建容器");

        try (SeekableByteChannel channel = Files.newByteChannel(container)) {
            var view = AssetContainerReader.read(channel);
            assertEquals(ModelFileConstant.SCHEMA_ID, view.getSchema(),
                    "容器 schema 必须与运行时常量逐字相同（relocate 不得改写字符串常量）");
        }
    }

    @Test
    void packagedContainerYieldsIdentity() throws Exception {
        var container = Path.of("build", "resources", "main", "assets", "kinetic", "builtin-default.kinetic");
        assumeTrue(Files.isRegularFile(container), "没有生成预构建容器");

        ModelFileIdentity identity;
        try (SeekableByteChannel channel = Files.newByteChannel(container)) {
            identity = ModelFileIdentityReader.read(channel);
        }
        assertNotNull(identity);
        assertNotNull(identity.modelId());
    }
}
