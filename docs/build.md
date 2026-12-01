# 构建指南

当前 Java 工程依赖单独构建的 native 库。Native 与 JAR 的构建和打包流程近期会集成到 GitHub CI；在此之前，本地运行和构建都需要手动准备 native 库。

## 开发环境运行

1. 按照 native 仓库中的 `docs/build_cn.md` 构建当前平台的 native 库。
2. 在 Java 项目根目录修改 `local.properties`，将 `kinetic.native_path` 设置为生成的 native 库的绝对路径。
    - 如果该文件尚不存在，先执行一次下一步的 `runClient`；Gradle 会在首次运行时自动生成该文件，修改后再重新运行。
    - `local.properties` 仅保存本机开发配置，已被 Git 忽略，不会被版本控制追踪。
    - Windows 路径建议使用 `/`，避免 `.properties` 文件将反斜杠解释为转义字符。
3. 在 Java 项目根目录运行客户端：

   ```bash
   ./gradlew runClient
   ```

   Windows PowerShell 使用：

   ```powershell
   .\gradlew.bat runClient
   ```

## 客户端内存证据采集（Linux/Windows）

启动实际游戏后尽快从独立终端启动采样器，采集已出现的 Java PID；当前采样器不等待尚未创建的进程，因此 sampled peak 可能漏掉启动早期峰值。`VmHWM`/`PeakWorkingSet64` 是进程生命周期峰值，可补充覆盖采样开始前发生的峰值。采样器在目标进程退出后结束，不覆盖现有输出文件；每轮应使用全新的 run-off/run-on 目录或先确认目标 CSV 不存在。若测试 TaCZ 附属模组，请按仓库 `tacz-kinetic-addon/README.md` 设置 `config/kinetic_tacz-client.toml` 的 `rendering.staticGunMesh`，不要在 Kinetic 配置中寻找该项。同时将启动参数 `-Dkinetic.debug.startupMemory=true` 放入该客户端 JVM 参数，并保存 `logs/latest.log`。JVM 快照和 OS 进程内存必须分开分析；固定 Minecraft/Java/显卡驱动、分辨率、资源包、枪械、附件、地图、视角与采样时长。记录首次启动/首次持枪及热缓存状态，不要将 llvmpipe 样本当成硬件 GPU 性能数据。

Linux：客户端启动后立即用 `pgrep -n -f 'net.minecraft.client.main.Main|ModLauncher'` 或 `ps` 查找并人工确认最终 Java PID，随后启动采样器，避免采到 Gradle/launch wrapper。每秒记录 RSS、进程生命周期峰值 RSS（`VmHWM`）、私有页（`smaps_rollup`）和 swap：

```bash
# addon rendering.staticGunMesh=false run
scripts/sample-process-memory.sh <java-pid> evidence/run-off/rss.csv 1
# addon rendering.staticGunMesh=true run
scripts/sample-process-memory.sh <java-pid> evidence/run-on/rss.csv 1
```

Windows PowerShell：用任务管理器或 `Get-Process java` 确认 PID；每秒记录 working set、峰值 working set、private bytes 和 paged bytes：

```powershell
# addon rendering.staticGunMesh=false run
.\scripts\sample-process-memory.ps1 <java-pid> evidence\run-off\rss.csv 1
# addon rendering.staticGunMesh=true run
.\scripts\sample-process-memory.ps1 <java-pid> evidence\run-on\rss.csv 1
```

Linux 比较器可用 `python3 -m unittest scripts/test_compare_memory_samples.py -v` 运行自动回归；仓库的 `verify` GitHub Actions workflow 也会在 Gradle 构建前执行比较器和 Linux sampler 回归，覆盖 Linux/Windows schema、BOM、`NA`、缺列/坏数值、混合平台、样本数不匹配、PID 一致性、elapsed 单调性和采样跨度。Linux 采样器回归可运行 `bash scripts/test-sample-process-memory.sh`；它使用短命子进程验证 CSV header、7 列有效样本、新嵌套目录创建和拒绝覆盖输出，并将真实采样 CSV 及其 private=`NA` 变体交给比较器做端到端解析，验证 coverage warning 不影响 RSS 输出；两次 sampler 调用各有 10 秒超时以避免 CI 挂死；Linux 输出文件使用原子 noclobber 创建；回归验证拒绝覆盖时 sentinel 内容不变、并发创建最终只有一个 CSV header。此 smoke 只验证工具互操作，不是客户端 A/B。读取 `/proc` 的退出竞态会安全结束采样；检测到 zombie 状态也会停止，不写入空 RSS 行。Windows 采样器设计为逐行 flush，elapsed 与字节字段使用 invariant culture 以避免区域设置破坏 CSV，private 字段不可用时保留 `NA`；当前工作环境没有 PowerShell，尚未在 Windows 上动态执行；Python 静态契约测试确认进程读取与 CSV 写入分离、CreateNew/FileShare.Read、invariant 字段、常见进程退出异常处理和 nested dispose 资源清理。Windows CSV 的 BOM、bytes 列和 `NA` private 值已用 Linux 比较器兼容测试验证。两个工具本身都不证明游戏内存改善。CSV 的 timestamp 只作记录字段，不用于跨运行排序或对齐；比较器使用每份文件内单调的 elapsed_seconds 和两组采样跨度。采样结束后可运行 `python3 scripts/compare-memory-samples.py evidence/run-off/rss.csv evidence/run-on/rss.csv`，输出两组的 elapsed span、RSS/working-set 与 private memory sampled peak/median，并显示 `VmHWM`/`PeakWorkingSet64` 报告的 OS lifetime peak；比较器会拒绝重复/缺失列、空 timestamp、未知 schema、CSV 行宽异常、单份 CSV 内 PID 混合或 PID 非正整数、必需数值（含 swap/paged）缺失/非法/非 finite/为负、elapsed 非单调、off/on 行数或采样跨度明显不同，或 Linux/Windows 混合单位；private 为 `NA` 时保留 RSS 样本并报告 private 有效样本数与覆盖率，`NA` 不会被当作 0；off/on 覆盖率不同时会先警告不要直接比较 private 指标，再输出 RSS/working-set 统计。它会先完成两组输入的完整校验（包括行数和采样跨度接近），再统一输出统计，避免错误输入留下半份结果；真实实验应确认样本数大于 1 且 elapsed span 覆盖预定场景，单样本/零跨度输出只能作为工具 smoke；只做单位统一和统计，不自动判定收益。采样器和比较器测试不会启动 Minecraft，也不能替代真实客户端证据。

## 启动内存归因（跨平台，先启动脚本再开游戏）

上面的采样器只记总 RSS，无法回答“内存为什么没降、启动为什么变慢”。`scripts/profile-java-memory.py`
在**启动游戏之前**运行，自动等待 MC 进程出现，然后：

- 记录 OS 内存（Windows：working set / peak / private；Linux：`VmRSS` / `VmHWM` / `smaps_rollup`）；
- 每 5 秒用 `jcmd GC.heap_info` 记录堆、元空间、class space、code cache；
- 结束时（回车 / `--stop-file` / Ctrl+C）用 `GC.class_histogram` 取存活对象直方图，并按包聚合，
  直接给出 `com.kinetic.*` 占存活集的比例；
- 输出 `memory-samples.csv`、`report.md`、`report.json`（`--jfr` 还会录一份 `startup.jfr`）。

```bash
# 自动等待；超时或识别不到时会列出 Java 进程让你手选
python3 scripts/profile-java-memory.py --out evidence/startup-on

# 直接手动：列出所有 Java 进程（GraalVM 的启动器是 java.exe / javaw.exe）
python3 scripts/profile-java-memory.py --manual --out evidence/startup-on

# 已知道 PID，选好即开始
python3 scripts/profile-java-memory.py --pid 12345 --auto-start --out evidence/startup-on
```

选中进程后，脚本会等一次回车才开始采样（可以把游戏开到主菜单再按），再按一次回车结束；
需要脚本化时用 `--auto-start --no-enter --stop-file <文件>`。任务管理器里的 “Java(TM) SE Binary”
就是 `java.exe` / `javaw.exe`，手动列表按这个镜像名扫描，GraalVM 25 也在其中。
`jcmd` 优先从**目标进程自身的** `java.exe` 旁边查找——GraalVM 25 与系统里的其他 JDK 常常并存，
用错版本的 `jps/jcmd` 会看不到对方进程；两者都找不到时自动退化为只采 OS 内存，并在报告里写明。

报告里的**启动平台期**是“此后 RSS 不再增长超过 `--plateau-mb`（默认 32 MiB）”的时刻，应作为启动耗时的
比较口径；只看任务管理器的瞬时值会把 GC 波动误当成差异。`--no-enter` 便于脚本化，`--pid` 可附加到已运行的
进程。该脚本只用标准库；缺少 JDK 时自动退化为仅 OS 采样，并在报告的“说明与跳过项”里写明。

## spark 报告离线分析

`scripts/analyze-spark.py` 直接解码 spark 的 bytebin protobuf（viewer 用的同一份数据），输出 self-time
热点、按包聚合与关注前缀占比：

```bash
python3 scripts/analyze-spark.py --url https://spark.lucko.me/XXXXXXXX --out spark.md
python3 scripts/analyze-spark.py --file profile.spark --top 40 --prefix com.kinetic
```

报告顶部会标出采样线程数与聚合器设置。**只有 1 个线程**或**只统计超过 N ms 的 tick** 这两种情况
必须显式提示：前者不能代表渲染/客户端帧耗时，后者不是平均值采样。需要定位客户端帧耗时时应记录
`/spark profiler start --thread * --timeout 60`；需要内存时应使用 `--alloc` 或上面的内存脚本。

## 构建 JAR

1. 按照同一份 native 构建指南，构建需要支持的各平台 native 库。
2. 将这些库放入 `src/main/resources/META-INF/native/`。当前运行时使用的资源文件名为：Windows x86_64 的 `kinetic.dll`、GNU/Linux x86_64 的 `libkinetic.so`，以及 Android arm64 的 `libkinetic-android.so`。Android 构建生成的 `libkinetic.so` 需要以 `libkinetic-android.so` 放入该目录。
3. 在 Java 项目根目录运行：

   ```bash
   ./gradlew shadowJar
   ```

   Windows PowerShell 使用：

   ```powershell
   .\gradlew.bat shadowJar
   ```

最终 JAR 位于 `build/libs/`。

### 定长头部字段与 Shadow relocate

model 容器的 schema 标识写在**定长 32 字节**的头部字段里
（`AssetContainerConstant.HEADER_SCHEMA_SIZE`）。Shadow 的 `relocate` 默认连字符串常量里
「形如包路径」的前缀一起改写，于是正式 JAR 里的 `ModelFileConstant.SCHEMA_ID` 会变成
`<relocate 目标>/character`；而预构建容器由**未 relocate** 的产物生成，头部写的是 canonical
的 `mixel/character`。两者不等时，运行时的严格相等判定（`ModelFileIdentityReader`）失败，
内置默认模型每次启动都退回解析原始资源重新生成——表现为启动变慢、瞬时堆升高，日志里只有一行
warn，很难联想到打包。

因此：

- `shadowJar` 里对 `mixel` 的 relocate **显式关闭字符串常量改写**：
  `relocate('mixel', MIXEL_RELOCATE_TARGET) { skipStringConstants = true }`。
  类名与资源路径照常 relocate，wire 上的 schema 标识保持 canonical。协议边界不放宽——
  reader 仍然做严格相等比较；
- `checkShadedSchemaLength` 仍按 Shadow 的改写规则算一遍长度：一旦有人重新打开字符串改写，
  目标包名过长就会在构建期直接失败（已挂在 `check` 上）；
- `checkShadedContainerSchema` 直接检查**最终 Shadow JAR**：`ModelFileConstant` 常量与随包
  容器头部必须都是 canonical，且不得出现 relocate 形态。它依赖内置模型生成任务（需要 native
  库），因此**不挂在 `check` 上**，按需执行：
  `./gradlew shadowJar checkShadedContainerSchema -x verifyBuiltinModelIndex`。

## 推送源码仓库

源码仓库是 `456123739/kinetic`（private，默认分支 `main`）；改名前叫 `ysm`，GitHub 会自动重定向旧地址。

本机全局 git 配置里有一条 `url.<代理>.insteadOf https://github.com/` 规则，会把所有 GitHub URL
改写到代理；该代理由此在 `git push` 这类大 POST 上返回 **429**。可用的做法是绕开它、走工作区的
CONNECT 隧道（见 `tools/gh-tunnel.py`），并显式指定 HTTP/1.1：

```bash
nohup python3 tools/gh-tunnel.py 18443 &
PROXY_PREFIX='https://gitproxy.mrhjx.cn/https://github.com/'
git config --global --unset "url.${PROXY_PREFIX}.insteadof"
git -c http.proxy=http://127.0.0.1:18443 -c http.version=HTTP/1.1 \
    push https://github.com/456123739/kinetic.git main
git config --global --add "url.${PROXY_PREFIX}.insteadof" "https://github.com/"   # 记得恢复
```

不要只设 `HTTPS_PROXY`：git 在存在 `insteadOf` 时仍会走被改写的代理地址；也不要只去掉
`insteadOf` 用默认 HTTP/2，隧道下大 push 会以 `Empty reply from server` 结束。

## 发布与校验

发布到 `456123739/kinetic-releases`，上传后必须回读远端制品并核对大小与 SHA-256，不能只看上传命令退出码：

```bash
gh release upload v3.0-dev build/libs/kinetic-3.0-dev-forge+mc1.20.1.jar \
    --repo 456123739/kinetic-releases --clobber
```

**回读优先走镜像，不要直连 GitHub。** 本机对 `github.com` 的 release 直链下载不可用（`raw.githubusercontent.com` 同样不通），
直连会一直挂住。首选 `ghfast.top`；`gh-proxy.com` 也通但会限流，返回 37 字节的
`Access to this resource is forbidden.`，遇到就换：

```bash
curl -sL -o /tmp/relverify/kinetic.jar \
    "https://ghfast.top/https://github.com/456123739/kinetic-releases/releases/latest/download/kinetic-3.0-dev-forge%2Bmc1.20.1.jar"
sha256sum /tmp/relverify/kinetic.jar   # 必须与 build/libs/ 下同名校验和一致
```

镜像整体不可用时才退到 GitHub API 核对制品的 `size` 与 `digest`（权威来源，不需要下载，但不是首选）：

```bash
curl -s https://api.github.com/repos/456123739/kinetic-releases/releases/tags/v3.0-dev \
  | python3 -c 'import json,sys; [print(a["name"], a["size"], a.get("digest")) for a in json.load(sys.stdin)["assets"] if a["name"].startswith("kinetic-3.0-dev-forge")]'
```

内嵌 native 的校验和是随源码提交的固定值，重建后应保持不变：`kinetic.dll`
`5d698db97477e418ce88aeef441473649c939adf172b883bfef9dcf6c816170e`、`libkinetic.so`
`519b21cf1bdc0dfd3275479af361bc1a92421a6a1f7b240f8723cb5aa231d546`。

这两个二进制由上游 native 工程构建，其中用于 `FindClass` + `RegisterNatives` 的 Java 类描述符
串已按本模组的包名就地改写（`com/elfmcys/ysm/natives` → `com/kinetic/natives`，串只变短，不移动
任何字节），文件内的 SONAME 与库名同步改写。**其余 `ysm::` 拼写是编译进符号表与 RTTI 的 C++ 命名
空间**（以及 iguana 反射类型名、legacy `.ysm` 扩展名），改动它们会破坏动态链接与 legacy 导入，
因此保持不变；它们不可见于任何 Mod 界面、配置或日志。

## protoc 与离线构建

`generateProto` 需要 protoc 3.21.12。仓库在 `libs/protoc-3.21.12-linux-x86_64.exe` 放了一份（flatDir 仓库会按 `名称-版本-分类器.扩展名` 解析到它），因此没有网络也能构建；删掉这个文件则回退到插件默认行为——从 mavenCentral 下载对应平台的可执行文件。
