# TaCZ Mesh Addon 验证证据

更新时间：2026-11-26

## 模块边界

TaCZ 静态网格已拆到 `tacz-kinetic-addon/`，独立 mod id 为 `kinetic_tacz`，独立 JAR 与 `kinetic_tacz-client.toml` 配置。Kinetic 主模组保留原有 TaCZ 动画/状态兼容，不再包含静态 mesh Mixin、缓存或配置。Addon's mixin 插件只在客户端且 Kinetic、TaCZ 均已加载时返回目标 Mixin；发现旧版 Kinetic mesh 类时拒绝注册，避免双重 hook。

## Addon 自动验证

命令：

```bash
./gradlew -p tacz-kinetic-addon test jar verifyAddonIsolation --offline --console=plain
```

本次拆分后的 addon 构建和测试通过：`test=20`、0 失败、0 错误、0 跳过；`jar` 与 `verifyAddonIsolation` 也通过。当前 addon JAR `tacz-kinetic-addon-0.1.0-forge+mc1.20.1.jar` SHA-256 为 `d8df526b00585293ae5cbc22d3b441e6f90403b91d2281363c3a4ac02f4bc338`。隔离任务验证 addon JAR 不包含 Kinetic 主模组类、TaCZ 类或 MixinExtras 类，并验证 manifest/refmap 元数据；配置回归也确认 `rendering.staticGunMesh` 默认开启。真实客户端 Mixin apply 尚未运行。

Addon 的自动测试覆盖：

- NEW_ENTITY 顶点格式完整性和遗漏 overlay 的快速失败；
- TaCZ 实际枪械几何的父空间/模型空间逐顶点等价 fixture（若提供夹具）；
- 19 个骨骼状态字段覆盖、整模型一次替换 gate、renderer 不兼容阻断；
- pending FIFO/移除、批量 cleanup 和旧 level unload 身份门禁。

缺少可选枪械夹具时，相关真实模型测试会 assume-skip；历史 benchmark 不作为 addon 的性能验收或 FPS 结论。

## Kinetic 主模组构建状态

拆分后的 Kinetic 完整 `test shadowJar checkShadedContainerSchema` 已通过：`test=856`、0 失败、0 错误、11 跳过；`processorTest=11`、0 失败。合计 867 个测试，跳过项仍是环境能力限制。当前 Kinetic JAR `kinetic-3.0-dev-forge+mc1.20.1.jar` SHA-256 为 `516097748fa62bba2b76b21e5f035786214577e2ec49df31b768a2f92d7b2d32`；重建可能因归档时间变化。主 JAR manifest 仍仅注册 `kinetic.mixins.json`，不含旧 TaCZ static-mesh 类。

## 仍必须在真实客户端完成

使用 Forge 1.20.1 + TaCZ 1.2.0-hotfix + 已拆分的 Kinetic 与 addon：

1. 使用支持的硬件 OpenGL vanilla-buffer renderer，以 addon 的 `rendering.staticGunMesh=false/true` 分开跑性能 A/B。
2. 记录主菜单、进世界、首次持枪、多枪预热的首帧/稳态 frame time、1% low、CPU/GPU frame time。
3. 检查拉栓、换弹、开镜、附件/瞄具/激光/透明层、光照、切枪、退出世界和 logout 清理。
4. Embeddium/Oculus 单独验安全回退，不能作为补丁启用态收益数据。
5. 每次实验保存 `latest.log`、JVM startup-memory 样本、OS `rss.csv`、帧时间/FPS 记录与版本/GPU/驱动/渲染器/配置摘要。

内存采集命令与比较器见 [Kinetic 构建/采集指南](../build.md#客户端内存证据采集linuxwindows)；mesh 的开关位于 addon 配置，不属于 Kinetic 配置。

## 证据口径限制

旧的 llvmpipe smoke、CPU microbenchmark 和 sampler 自测不提供硬件 GPU/FPS 或 TaCZ 客户端 RSS A/B 证据。真实客户端数据缺席时，只能称此功能为“实验性 addon、自动测试通过、真实客户端待验收”；不得声称提升 FPS 或解决 13.5 GB 峰值。
