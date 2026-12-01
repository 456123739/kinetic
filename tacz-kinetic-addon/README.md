# Kinetic TaCZ Mesh Addon

独立 Forge 1.20.1 附属模组，为 TaCZ `1.2.0-hotfix` 提供实验性静态枪械骨骼网格缓存。它不会把 TaCZ 渲染代码、Mixin 或配置装入 Kinetic 主模组。

## 安装与冲突保护

- 安装顺序不限；同时安装 Kinetic 3.x、TaCZ 1.2.0-hotfix 与本 addon。Forge 依赖声明会保证 Kinetic/TaCZ 在 addon 前加载。
- addon 仅加载于客户端。缺少依赖或服务端环境不注册客户端 Mixin。
- addon 含自身的 config、Mixin 和日志命名空间，不引用 Kinetic 内部类。
- 若检测到旧版 Kinetic JAR 仍包含旧 mesh 实现，addon 会拒绝注册 Mixin 并记录错误，防止重复接管；请先替换旧 Kinetic JAR。注意同一个 jar 里同时装新旧 addon 版本也应避免。

## 自动启用与配置

安装后静态网格路径默认开启。配置位于 `config/kinetic_tacz-client.toml`：

```toml
[rendering]
staticGunMesh = true
```

设为 `false` 可关闭优化，TaCZ 原渲染仍保持可用。Kinetic 自身的 TaCZ 动画、换弹、持枪状态兼容不受此配置影响。

## 回退策略

Embeddium、Sodium、Oculus、Iris、Accelerated Rendering、透明层、动画骨骼变动、未知缓冲与上下文均回退 TaCZ 原路径。VBO 创建/绘制失败会关闭本次客户端会话的替换路径；level unload/logout 在 render thread 清理缓存。Addon 不修改 TaCZ 玩法逻辑或碰撞。

## 诊断

日志器名为 `Kinetic TaCZ Addon`，可用 `grep -E "\[TaCZ\]|Kinetic TaCZ Addon" logs/latest.log` 过滤：

| 日志 | 含义 |
|---|---|
| `static part mesh active; first replacement draw completed` | 优化已接管渲染（每次启动最多一条） |
| `geometry-only part mesh disabled: shader pack or accelerated rendering is present` | 检测到 Embeddium/Oculus 等，整体回退 TaCZ |
| `Legacy Kinetic TaCZ mesh code is still present` | 安装了仍内置 mesh 的旧 Kinetic，addon 主动停用 |
| `MixinExtras is unavailable from the Kinetic host` | 宿主未提供 MixinExtras，addon 不注册 Mixin |
| 其他 `... failed ...; keeping TaCZ rendering` | 单次失败已回退；同一会话不再启用 |

看不到 `active` 行且无上述警告时，通常说明还没有实际持有并渲染枪械。

## 构建与验证

从仓库根目录运行：

```bash
./gradlew -p tacz-kinetic-addon test jar verifyAddonIsolation --offline --console=plain
```

测试覆盖 helper、顶点空间等价和顶点布局。`verifyAddonIsolation` 检查 JAR 不含 Kinetic 主模组类。自动测试不是客户端 Mixin apply 或真实 GPU 验收；真实客户端动作、附件/瞄具顺序、首次持枪卡顿和硬件帧时间仍需用户测试。
