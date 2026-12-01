# selection-and-attribution

- Requirement: [REQ.create-and-select-models](../requirements/req-create-and-select-models.md#reqcreate-and-select-models)
- Select: 自动选择（皮肤适配）、服务端命令/强制指定与创作者署名
- Needs:
  - 处理模型许可与内容责任: [DD.mod-and-model-licenses-are-independent](content-rights.md#ddmod-and-model-licenses-are-independent)
  - 联机浏览或选择: [DD.selection-permission-is-separate-from-asset-access](model-authorization.md#ddselection-permission-is-separate-from-asset-access)
  - 选择当前模型: [DD.single-current-catalog](catalog-publication.md#ddsingle-current-catalog)
  - 保留模型声明语义: [DD.semantic-freeze-at-export](model-compatibility.md#ddsemantic-freeze-at-export)
  - GUI 工作与失败: [DD.local-failure-degradation](failure-isolation.md#ddlocal-failure-degradation)
- Landing:
  - [standard](../../standards/model-schema/manifest-and-identity.md#info-与展示信息)
  - [architecture](../../architecture/network/catalog-sync.md#selection-与-request-admission)
  - [architecture](../../architecture/client-presentation/README.md)

## DD.visual-model-selection

- Claim: 模型选择不由玩家 GUI 发起；普通玩家的内置宽/细模型由客户端皮肤适配自动选择，其余选择由服务端命令或强制指定决定。
- Rationale: 所有者决策（2026-11-30）：模型列表、预览与手动切换界面已整体删除，避免界面驱动的带宽、页面状态与维护复杂度。皮肤适配必须保留，因为服务端无法读取 1.20.1 的皮肤模型名。

### BC.selection-is-automatic-or-server-driven

- Claim: 客户端只在“本地是内置默认模型且皮肤要求另一种手臂”时发送一次自动选择，目标仍是本地 steve/alex；不提供浏览、翻页、预览或手动切换入口。其余选择只由服务端命令或强制指定发起，客户端不枚举可选列表，也不因打开界面加载模型内容。

### BC.continuous-intent-still-bounds-resource-requests

- Claim: 选择以外的 remote entity 资源请求仍按连续意图计时：缺件且前项持续不超过 0.7 秒时，新项必须连续停留严格超过 0.7 秒才发出资源请求；首次无前项、前项已持续更久或已有有效内容立即推进。Local player 与每个 remote entity 独立计时；selection 的发送终态不成为资源请求门禁。

模型展示、资产取得和自行选择的权限见[分发与选择权限](model-authorization.md#ddselection-permission-is-separate-from-asset-access)。界面已删除，因此不存在“把可浏览模型误示为可选择”的 GUI 风险。

## DD.visible-creator-attribution

- Claim: 模型的来源创作者信息必须随模型向玩家展示，并在模组可影响的处理和呈现范围内保持不被篡改或丢失。
- Rationale: 自定义内容来自独立创作者，模型分享和选择不能切断作品与创作者之间的关联；只有显示入口而处理过程中允许署名被覆盖，仍会使作品失去归属。保护已有声明可以复用模型信息的保留与传递，不要求制作组承担作者身份认证或模组外部文件的防篡改保证。

### BC.attribution-travels-with-model

- Claim: 对输入中已有的来源创作者署名，模组控制的导入、转换、加载、导出、分享和任何玩家可见展示必须保留其归属含义，不得擅自改写、替换、丢弃或让无关设置与内容覆盖；内部表示变化不能成为丢失署名的理由。

### BC.attribution-protection-has-an-input-boundary

- Claim: 署名保护以模组取得的输入声明为边界，不认证声明者身份或作品权属，也不保证阻止外部工具修改文件。输入已缺失或在模组外部被篡改时，不承诺恢复真实署名，不得以猜测作者或改署制作组来补齐信息。
