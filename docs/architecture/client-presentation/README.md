# 客户端展示

> **适用问题**：模型选择之后的客户端展示、资源需求与失败边界；**不包含**：服务端授权、网络分片协议和共享资源的物理回收。
> **2026-11-30 更新**：模型列表、贴图选择、下载/导入与预览界面已按产品决策整体删除；本页只描述仍然存在的选择与资源需求。

## 选择与显示的分离

模型选择与展示已经解耦：客户端不提供选择界面，选择只来自皮肤适配或服务端；展示只消费裁决结果。下方为当前形态。

## 当前形态

- 客户端**不再提供**浏览、翻页、卡片、预览或手动切换模型的界面；相关 GUI 类、页面资源 owner 与预览资源链已删除。
- 玩家模型由**皮肤适配**自动选择：本地是内置默认且皮肤要求另一种手臂时，发送一次 `SelectModelRequest`，目标仍是本地 steve/alex；服务端照常裁决。
- 其他选择只由**服务端命令或强制指定**发起；客户端不提供入口，也不会因为打开任何界面而加载模型内容。
- 服务端裁决与 PlayerState 顺序见[玩家状态与控制](../network/player-state.md)；选择权限见[model-authorization](../../product-decisions/decisions/model-authorization.md)。

## 资源需求

- Remote entity 的运行资源仍由 `LocalPlayerDemand` 按连续意图计时：缺件且前项持续不超过 0.7 秒时，新项需连续停留严格超过 0.7 秒才发出资源请求；首次无前项、前项已持续更久或已有有效内容立即推进。
- Local player 与每个 remote entity 各自计时，互不阻塞；selection 的发送终态不成为资源请求的门禁。
- 资源取得、cache 与 lease 的物理边界见[Storage 与 cache](../model-management/storage-and-cache.md)，失败传播见[失败处理](../model-management/failure-and-recovery.md)。

## 页面与资源 owner

（2026-11-30 已删除。）模型列表/预览界面删除后，原页面 owner（`PlayerModelScreen`、`CatalogDemandTracker`、`CatalogBrowserState`、`CatalogModelCardState`）不再存在；仅保留 remote entity 的运行资源需求。

## 已删除的界面范围

`PlayerModelScreen`、`ModelInfoScreen`、`PlayerTextureScreen`、`DownloadScreen`、`OpenModelFolderScreen`、`ConfigScreen`、女仆模型/贴图界面、catalog 浏览器与卡片状态、`CatalogDemandTracker`、`CatalogModelCardState`、`CatalogBrowserState` 及其按钮/事件均已删除。预览协议与 `PreviewStore`/`ClientPreviewGenerator` 的删除按网络计划 P4b 继续。

创作与选择的产品语义见[创作与选择需求](../../product-decisions/requirements/req-create-and-select-models.md)。
