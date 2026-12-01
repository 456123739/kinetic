# Kinetic TaCZ Mesh Addon：实机验证清单

静态网格优化已从 Kinetic 主模组拆出，独立工程位于 [`tacz-kinetic-addon`](../../tacz-kinetic-addon/README.md)，发布 mod id 为 `kinetic_tacz`。它不包含 Kinetic 内部类；Kinetic 仍保留 TaCZ 的枪械状态、换弹和角色动画兼容，但不再内置静态网格 Mixin。

## 安装与配置

同时安装 Kinetic、TaCZ 1.2.0-hotfix 和 `tacz-kinetic-addon`。Addon 默认开启，配置文件为 `config/kinetic_tacz-client.toml`：

```toml
[rendering]
staticGunMesh = true
```

设为 `false` 可关闭优化，不影响 Kinetic 的 TaCZ 动画兼容，也不需要移除模组。旧版 Kinetic 若仍包含内置 mesh 类，addon 会拒绝注册 Mixin，防止双重渲染；请使用已拆分的 Kinetic 构建。

## 当前实现

Addon 在 TaCZ `BedrockModel#render` 中只接管单个 `BedrockPart#render` 的几何发射：

- 整份骨骼清单全部 ready 后才 `endBatch` 并一次性绘制，未就绪时保持 TaCZ 原路径；
- 附件、激光、瞄具模板、枪口火焰、弹壳和其他功能渲染器继续由 TaCZ 执行；
- CPU 缓存 16 MiB、GPU/VBO 8 MiB，独立记账并按 LRU 淘汰；
- 骨骼状态指纹变化时回退当前帧；拉栓、换弹、开镜、后坐等不得冻结在旧网格；
- 仅支持明确不透明的 vanilla buffer RenderType；透明层、Embeddium/Sodium/Oculus/Iris/Accelerated Rendering 自动回退；
- addon 自己处理 level unload/logout 的 render-thread 清理；错误只停用该优化或回退 TaCZ，不阻断 Minecraft。

## 实机必须验证

1. `staticGunMesh=false` 与 `true` 各跑一次，场景、版本、资源包、GPU/驱动、分辨率保持一致。
2. 首次持枪、多把枪预热，记录首帧卡顿和稳态帧时间；不要把 CPU benchmark 当 FPS。
3. 逐项检查拉栓、换弹、开镜、瞄具/激光/透明层、光照切换、切枪、多枪同屏。
4. Embeddium/Oculus 只做自动回退兼容性检查，不把该组合当作启用态收益。
5. 退出世界/登出后观察缓存是否回落；保存 `latest.log`、JVM sampler、OS `rss.csv` 和帧时间记录。

## 自动验证边界

独立 addon 的 `./gradlew -p tacz-kinetic-addon test jar verifyAddonIsolation --offline --console=plain` 已通过；它覆盖顶点格式、空间等价、状态指纹、闸门、队列和清理 helper，并检查 JAR 不打入 Kinetic 内部类。该回归不证明真实客户端 Mixin apply、视觉正确性或 GPU/FPS 收益。
