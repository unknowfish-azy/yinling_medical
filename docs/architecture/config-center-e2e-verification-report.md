# 配置中心端到端刷新与配置优先级验证报告

- 版本：V1.0
- 日期：2026-12-14
- 分支：`poc/config-center`
- 关联文档：[配置中心接入成本评估](config-center-integration-cost-assessment.md)、[阶段 0 POC 报告](config-center-poc-report.md)、[迁移台账与进度](config-center-migration-ledger.md)

## 1. 验证目标

1. 在真实 Nacos 服务端环境下，验证「服务端变更 → 客户端感知 → Spring 环境刷新 → Bean 读到新值」的完整链路。
2. 实测配置来源优先级，作为迁移规范的依据。
3. 验证阶段 1 非核心配置迁移后：配置可被导入、可覆盖本地默认、且与本地默认保持一致（零行为变化）。
4. 验证 Nacos 不可达时的降级行为，确保启动不失败、业务回落本地配置。
5. 全量回归确认迁移不影响现有业务功能。

## 2. 验证环境

| 项 | 值 |
| --- | --- |
| Nacos 服务端 | 2.3.2 standalone（`startup.cmd -m standalone`），`127.0.0.1:8848` |
| 健康检查 | `GET /nacos/v1/console/health/readiness` 返回 `200 OK`（首次启动约需 40s） |
| 鉴权 | 未启用（`/nacos/v1/auth/login` 返回 `AUTH_DISABLED`），发布走 Open API |
| 配置读写 | `POST/GET /nacos/v1/cs/configs`（form：`dataId`/`group`/`type`/`content`/`tenant`） |
| 客户端 | `spring-cloud-starter-alibaba-nacos-config` 2023.0.1.0（nacos-client 2.3.2） |
| JDK / 平台 | Java 17.0.2 / Windows（默认字符集 GBK，见 §8.1） |
| 构建 | `mvn -o -s .tmp\maven-https-settings.xml -B test` |

服务端部署位置：`E:\ICT\tools\nacos`（仓库外，仅本机验证用）。

## 3. 端到端配置刷新验证

测试类：[NacosEndToEndConfigRefreshTest.java](../../src/test/java/com/example/ylysh/config/NacosEndToEndConfigRefreshTest.java)

| 用例 | 步骤 | 预期 | 结果 |
| --- | --- | --- | --- |
| `nacosClientReceivesConfigPush` | `ConfigService.addListener` 后通过 Open API 发布新值 | 监听器 15s 内收到新内容 | 通过 |
| `importedConfigVisibleInSpringEnvironment` | `spring.config.import=nacos:<dataId>` 启动上下文 | `Environment` 读到导入值，且存在 nacos 属性源 | 通过 |
| `refreshScopeBeanFollowsServerChange` | 真实 `SpringApplication` 启动（`WebApplicationType.NONE`，排除中间件自动配置）→ 发布新值 → 轮询 20s | `@RefreshScope` Bean 与 `Environment` 均变为新值 | 通过 |

机制说明（实测确认）：

- 启动阶段由 `NacosConfigDataLocationResolver` / `NacosConfigDataLoader` 通过 `spring.config.import` 拉取配置并注册为属性源；
- 就绪后由 `NacosContextRefresher` 注册 Nacos 监听，服务端变更触发 `ContextRefresher.refresh()`；
- 刷新日志证据：`Refresh keys changed: [poc.e2e.value]`；
- `@RefreshScope` Bean 的 `@Bean` 方法重新执行，`@Value` 重新注入，调用方读到新值。

限制与说明：`@Value` 直接注入到普通单例 Bean 的字段本身不会热更新，需改为 `@ConfigurationProperties` 或 `@RefreshScope`。本项目 EDA 参数目前均为 `@Value` 注入，动态刷新改造列入阶段 1 收尾/阶段 2（见台账）。

## 4. 配置优先级验证

测试类：[NacosConfigPriorityTest.java](../../src/test/java/com/example/ylysh/config/NacosConfigPriorityTest.java)

实测优先级（从高到低）：

| 优先级 | 配置来源 | 说明 |
| --- | --- | --- |
| 1 | 系统属性 / 环境变量 | 部署期注入，最高优先级，用于应急覆盖 |
| 2 | Nacos 导入（`spring.config.import`） | 高于导入方（本地 `application.yml`） |
| 3 | 本地 `application.yml` | 兜底真相源，Nacos 不可达时生效 |
| 4 | 代码内默认值（`@Value("${x:default}")`） | 最后兜底 |

| 用例 | 场景 | 预期 | 结果 |
| --- | --- | --- | --- |
| `nacosImportWinsOverLocalDeclaration` | 本地声明 `from-local` + Nacos `from-nacos` | 取 `from-nacos` | 通过 |
| `systemPropertyWinsOverNacosImport` | 系统属性 + Nacos + 本地三者同名 | 取系统属性 | 通过 |
| `nacosValueOverridesCodeDefault` | 本地不声明 + Nacos 有值 | 取 Nacos 值 | 通过 |
| `fallsBackToLocalWhenNacosUnavailable` | Nacos 指向未监听端口 + 本地声明 | 取本地值，启动不失败 | 通过 |
| `codeDefaultUsedWhenNothingConfigured` | Nacos 不可达 + 本地不声明 | 取代码默认值 | 通过 |

结论：本地 `application.yml` 保留同名默认值不会遮蔽 Nacos 下发值，因此迁移可以采用「本地保留默认 + Nacos 覆盖」的零行为变化方案，且 Nacos 不可达时自动降级。

## 5. 阶段 1 非核心配置迁移验证

测试类：[NacosNonCoreConfigMigrationTest.java](../../src/test/java/com/example/ylysh/config/NacosNonCoreConfigMigrationTest.java)

- dataId：`yinling-medguard-noncored.yml`（group `DEFAULT_GROUP`）
- 内容模板：[deploy/nacos/yinling-medguard-noncored.yml](../../deploy/nacos/yinling-medguard-noncored.yml)
- 发布脚本：[deploy/nacos/publish-noncored-config.ps1](../../deploy/nacos/publish-noncored-config.ps1)（含回读校验）

| 用例 | 内容 | 结果 |
| --- | --- | --- |
| `nacosValuesMatchLocalDefaults` | 17 个关键项与 `application.yml` 默认值逐项比对（防漂移） | 通过 |
| `migratedConfigVisibleInEnvironment` | 发布 `threads=99`（与本地默认 8 不同）后导入，验证值来自 Nacos | 通过 |
| `nacosValueOverridesLocalDeclaration` | 本地声明 `threads=8` + Nacos `threads=99`，验证覆盖生效 | 通过 |

## 6. 降级验证

- `spring.config.import` 使用 `optional:` 前缀，且 `spring.cloud.nacos.config.import-check.enabled=false`；
- 服务端不可达时启动成功，属性回落本地 `application.yml`（§4 `fallsBackToLocalWhenNacosUnavailable`）；
- 拉取超时 3000ms，避免 Nacos 故障拖慢启动。

## 7. 全量回归

| 指标 | 值 |
| --- | --- |
| 测试类 | 226 |
| 用例总数 | 1559 |
| 通过 | 1557 |
| 失败 / 错误 | 0 / 0 |
| 跳过 | 2（依赖 Docker/Testcontainers 的用例） |

命令：`mvn -o -s .tmp\maven-https-settings.xml -B test`，结果 `BUILD SUCCESS`。

## 8. 发现的工程问题与处置

### 8.1 中文 YAML 在 Windows 默认字符集下解析失败

- 现象：Nacos 配置内容含中文注释时，客户端报 `java.nio.charset.MalformedInputException: Input length = 1`。
- 原因：nacos-client 2.3.2 解析 YAML 使用平台默认字符集，本项目 Windows 环境默认 GBK，中文 UTF-8 字节被误判。
- 处置：**Nacos 配置内容保持纯 ASCII**（中文说明只存在于本地文件、台账与本报告中）；本地 `application.yml` 不受影响。
- 后续可选加固：容器/JVM 统一 `-Dfile.encoding=UTF-8`，或对 Nacos 内容做 Base64 传输，但不在阶段 1 范围内。

### 8.2 nacos-client 本地快照导致测试用例相互污染

- 现象：同一 dataId 在多个用例间复用，客户端启动时可能读到 `~/nacos/config` 快照中的旧值，用例单独运行通过、全量运行失败。
- 处置：测试用例通过 Open API 发布后，在 `@BeforeEach` 调用 `NacosTestServer.clearClientSnapshots()` 清理快照；同时各用例尽量使用独立 dataId。
- 生产含义：快照是 nacos-client 的 failover 机制，服务端不可达时可回退旧值，符合降级预期，无需关闭。

### 8.3 环境变量会遮蔽 Nacos 值

- 现象：ConfigMap 注入的 `EDA_*` 环境变量优先级高于 Nacos，导致已迁移项无法通过 Nacos 调整。
- 处置：执行 ConfigMap 瘦身，移除与本地默认值一致的已迁移项（详见台账）；对存在环境差异的 `EDA_EVAL_EXECUTE` 暂不迁移，保留在 ConfigMap。

## 9. 结论

1. 端到端刷新链路在真实 Nacos 2.3.2 环境下可用，机制与阶段 0 设计一致。
2. 优先级实测为 `系统属性/环境变量 > Nacos 导入 > 本地 application.yml > 代码默认`，支持「本地默认兜底 + Nacos 覆盖」的安全迁移方式。
3. 阶段 1 非核心配置已完成迁移（69 项）并通过防漂移、可导入、可覆盖三项验证。
4. Nacos 不可达时降级正常，全量回归 1559 项零失败，迁移不影响现有业务功能。
5. 退出条件（评估 §5.2）已满足：非核心链路无回归、配置来源可追踪（见台账）。

## 10. 复现方式

```powershell
# 1. 启动 Nacos standalone（仓库外目录）
E:\ICT\tools\nacos\bin\startup.cmd -m standalone

# 2. 发布阶段 1 非核心配置（含回读校验）
pwsh -NoProfile -File deploy\nacos\publish-noncored-config.ps1

# 3. 运行验证测试（Nacos 未启动时自动跳过）
mvn -o -s .tmp\maven-https-settings.xml -B test "-Dtest=NacosEndToEndConfigRefreshTest,NacosConfigPriorityTest,NacosNonCoreConfigMigrationTest"

# 4. 全量回归
mvn -o -s .tmp\maven-https-settings.xml -B test
```
