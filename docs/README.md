# 总览

## 文档目录

- [构建指南](build.md)：配置本地 native 库、运行开发客户端和构建最终 JAR。
- [迁移概览](migration-overview.md)：旧版架构困境、迁移方向与当前进度。
- [术语表](glossary.md) / [文档政策](governance/documentation-policy.md)：统一名称与信息取舍规则。
- [产品决策](product-decisions/README.md)：声明范围内产品目标、需求、业务约束、领域决策、理由与稳定行为契约的 Root Authority。
- [复杂度地图](complexity-map/README.md)：当前机制的因果来源、高扇出决策、归约支点与待裁决缺口；不拥有产品或架构决策权威。
- [模型兼容与容器语义冻结](concepts/model-compatibility.md)：旧模型单向迁移目标、raw export 的语义边界与 representation normalization 原则。
- [模型管理概念](concepts/model-management.md)：catalog、远端 activation 与共享资源 lease 的概念目标。
- [网络系统概念](concepts/network.md)：单 wire path、业务本地 owner 与 exact connection retirement 的概念目标。
- [扩展模组兼容性检测](extension-compatibility.md)：扩展入口注解处理器、生成的启动期 checker、检测范围与 `@KineticEventHandler` 自动注册。
- [独立格式标准](standards/README.md)
- [架构总览](architecture/README.md) / [运行模型](architecture/runtime-model.md)：跨语言职责、问题定位、side、线程与生命周期。
- [当前支持状态](status/support-and-verification.md)
- [联机网络基线](status/network-baseline.md)：实测包大小与加入期包数，作为网络预算的对照
- [交付验证台账](status/verification-ledger.md)
- 未来方向：
  - [独立 Backend](future/independent-backend.md)
  - [外部模型源](future/external-model-sources.md)
  - [模组动画联动](future/mod-animation-integration.md)
  - [联机网络预算与优化计划](future/network-bandwidth-budget.md)
  - [GPU Compute Renderer](future/gpu-compute-renderer.md)
  - [玩家受击箱实验计划](future/hit-shape.md)
  - [普适命中层调查记录](future/universal-hit-layer.md)
  - [受击形状诊断图规范](future/diagnostic-figures.md)
  - [精确命中设计研究](future/hit-detection-research.md)
  - [专用服务器启动基线](future/server-boot-baseline.md)
  - [枪械 LOD 裁决材料](future/gun-lod-decision.md)
  - [TaCZ 渲染优化实验与验收背景](future/tacz-render-optimization.md)
  - 当前独立 TaCZ 附属模组位于 `tacz-kinetic-addon/README.md`；[实机清单](future/tacz-mesh-handoff.md)与[证据矩阵](future/tacz-render-evidence.md)记录本仓验收边界

<a id="subsystem-overviews"></a>

## 文档检查

修改文档后运行 `python3 docs/tools/check_docs.py`（从仓库根目录执行）。
