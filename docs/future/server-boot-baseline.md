# 专用服务器启动基线

用于验证 KINETIC 能在真实 Forge 服务端环境加载。**这不是受击箱的验收**，
它只证明"模组能在服务端起得来"，是接入前的第一个前置条件。

## 结论

`./gradlew runServer` 在**排除全部外部附属**后启动成功：

```
[Server thread/INFO] [minecraft/DedicatedServer]: Starting minecraft server version 1.20.1
[Server thread/INFO] [minecraft/DedicatedServer]: Preparing level "world"
[Server thread/INFO] [minecraft/DedicatedServer]: Done (6.797s)! For help, type "help"
```

同时可见 Kinetic 自身初始化完成：

```
[kinetic/]: Loading native lib: .../META-INF/native/libkinetic.so   （三次：构建/索引/启动）
Generated builtin model index from content hashes: models=2 defaultAnimations=363
```

## 为什么必须排除附属

未排除时，服务器在 Kinetic 之前就被第三方模组的 mixin 打崩，与本项目改动无关：

| 模组 | 失败形态 |
|---|---|
| `slashblade-resharped` | `@Shadow method m_7160_ ... was not located in BlockBehaviour$BlockStateBase` |
| `irons_spellbooks` | `@Shadow method m_20229_ ... was not located in Entity` |

两者都是"附属模组针对别的映射/版本编译，@Shadow 目标不存在"。
按 human 指示（本次任务与附属无关，附属出问题可暂时移除），用 init script 只从
`runtimeClasspath` 排除，**不动 Gradle 缓存、不改 build.gradle**：

```groovy
allprojects {
    configurations.matching { it.name == 'runtimeClasspath' }.configureEach { c ->
        c.exclude group: 'maven.modrinth'
        c.exclude group: 'curse.maven'
        c.exclude group: 'top.theillusivec4.curios'
        c.exclude group: 'libs'
    }
}
```

运行时：
```
./gradlew runServer --offline -I /tmp/local-repo-init.gradle -I /tmp/no-collab.gradle --no-build-cache
```

注意：**只能排除 runtimeClasspath**。若连同 compileClasspath 一起排除，
`src/main/java/com/kinetic/client/compat/slashblade/` 会编译失败（它确实引用了该模组的类）。

## 这证明了什么 / 没证明什么

**证明**：Kinetic 能在 Forge 47.4.3 专用服务端完成模组加载、原生库加载、内置资源索引构建并开服。

**没证明**：受击箱仍未接线（`src/main` 无 `com.kinetic.hitbox` 引用，JAR 内 0 个 hitbox 类）；
没有玩家、没有射击、没有 TaCZ、没有世界变换与姿态来源。开服成功离"打得到人"还很远。

## 下一步（按依赖顺序）

1. 把形状层接进 TaCZ 的候选/结算路径，开关默认关闭；
2. 解决服务端姿态来源（`yHeadRot − yBodyRot`、动画相位能否确定性重建）；
3. 起服务器 + 假人/连接客户端做真实射击验证。客户端在本机起不来，需另想办法。
