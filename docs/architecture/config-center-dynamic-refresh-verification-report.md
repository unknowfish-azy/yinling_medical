# 阶段 2 动态刷新改造验证报告

- 版本：V1.1
- 日期：2026-12-15
- 分支：`poc/config-center`
- 关联文档：[改造方案](config-center-dynamic-refresh-plan.md)、[迁移台账](config-center-migration-ledger.md)、[阶段 2 总结报告](config-center-stage2-summary-report.md)

## 1. 验证环境与方式

| 项 | 值 |
| --- | --- |
| 运行环境 | Windows / JDK 17 / Spring Boot 3.3.5 |
| 配置中心 | Nacos 2.3.2 standalone，`127.0.0.1:8848`，账号 `nacos/nacos`，readiness 200 |
| 构建命令 | `mvn -o -B clean test`（离线） |
| 全量结果 | `Tests run: 1612, Failures: 0, Errors: 0, Skipped: 2`，BUILD SUCCESS |
| 跳过说明 | 2 项为外部依赖用例（Flyway 建库、OCR 基准），与本次改造无关 |

## 2. 改造功能点清单与验证结果

| 编号 | 功能点 | 落地实现 | 验证用例 | 结果 |
| --- | --- | --- | --- | --- |
| F1 | `@Value` 注入点全量扫描与待改造清单 | 方案附录 A：190 处注入点 = 131 字段注入 + 59 构造器注入 | 静态扫描（见方案附录 A） | 通过 |
| F2 | 配置变更事件监听与触发 | `RefreshableValueBeanPostProcessor` 监听 `EnvironmentChangeEvent`；`ConfigChangePublisher` 转译并发布 `ConfigChangeEvent`，回调 `ConfigChangeListener`（异常隔离） | `RefreshableValueBeanPostProcessorTest`「配置变更事件被发布…」 | 通过 |
| F3 | `@Value` 字段不重启热更 | 注册表单例 Bean 的非 static/final `@Value` 字段，按原表达式经 `resolveEmbeddedValue` + `TypeConverter` 重注入；`ReentrantLock` 串行化 | `RefreshableValueBeanPostProcessorTest` 9 例；`ConfigDynamicRefreshIntegrationTest` 2 例；`NacosEndToEndConfigRefreshTest` 3 例 | 通过 |
| F4 | 兼容原有注入规则与默认值 | 保留 `${...:默认值}` 语义与嵌套占位符解析；解析/转换失败保留旧值并告警，上下文保持可用 | 「初始注入沿用默认值」「嵌套默认值按环境变量解析」「异常容错：非法类型保留旧值」 | 通过 |
| F5 | 单元 / 集成 / 边界 / 容错测试 | 单测 9 + 集成 16 + POC 2 + 压测 1（共 28 例），覆盖 Nacos 隔离（唯一 dataId、快照清理、用后删除） | 见 §2.1、§3 | 通过 |
| F6 | 功能与性能验证 | 全量回归 0 失败 0 错误；200 字段连续 100 轮刷新 | `DynamicRefreshPerformanceTest` + 独立计时（§4） | 通过 |
| F7 | 技术文档与改造说明同步 | 方案 §4.5/§8 修正与补实测；台账 §4/§4.1/§6 更新 | 本文档 + 台账 | 通过 |

### 2.1 相关测试类明细

| 测试类 | 用例数 | 覆盖重点 |
| --- | --- | --- |
| `RefreshableValueBeanPostProcessorTest` | 9 | 默认值、int/double/boolean/String 热更、嵌套默认值、非法值容错、static/原型/final 边界、父类字段继承、事件发布、并发读+反复刷新 |
| `ConfigDynamicRefreshIntegrationTest` | 2 | Nacos 推送 → `@Value` 与 `@ConfigurationProperties` 同步更新 + 事件捕获；非法值保留旧值并可恢复 |
| `NacosEndToEndConfigRefreshTest` | 3 | 服务端→客户端推送、导入可见性、`@RefreshScope` Bean 自动跟随 |
| `NacosRealConfigImportTest` | 3 | 真实 `application.yml` + dev profile 导入、本地声明回落、Nacos 不可达时不阻断启动 |
| `NacosNonCoreConfigMigrationTest` | 3 | 迁移项防漂移、可导入、Nacos 值覆盖本地声明 |
| `NacosConfigPriorityTest` | 5 | 优先级链：命令行 > Nacos > 本地声明 > 代码默认 |
| `NacosConfigPocTest` | 2 | 轻量上下文 POC 断言 |
| `DynamicRefreshPerformanceTest` | 1 | 200 字段 × 100 轮刷新耗时与注册表规模 |

配置包回归：`Tests run: 48, Failures: 0, Errors: 0, Skipped: 0`。

## 3. 问题记录与修复情况

| 编号 | 问题 | 根因 | 修复 | 状态 |
| --- | --- | --- | --- | --- |
| I1 | 4 个用例报 `ConfigDataResourceNotFound: file [nacos:<dataId>] ... cannot be found`，或导入成功但属性为 `null`/`8`（本地兜底值） | 命令行 `spring.config.import=nacos:...` 的导入在 ConfigData 的 **profile 阶段**解析，该阶段先于 `application-dev.yml` 加载；此时 profile 中的开关与连接参数尚未生效，`NacosConfigDataLocationResolver.isResolvable` 判定失败而跳过导入，回退到 Standard 解析器把 `nacos:` 当文件路径 | 4 处测试统一以命令行（最高优先级）显式传 `--spring.cloud.nacos.config.enabled=true` 与 `--spring.cloud.nacos.config.server-addr=...`；并在方案/台账记录该约束 | 已修复 |
| I2 | 端到端用例偶发断言失败（属性为空串/null），单独重跑又通过 | `NacosTestServer.publish` 仅判断 Open API 返回 `true`，写入请求被接受后客户端可能仍读到空配置（发布/读取竞态） | `publish` 增加最多 5 s 的可见性轮询，确认配置可读后再返回 | 已修复（连续三轮稳定通过） |
| I3 | 全量构建中偶发 `ClassNotFoundException: ManyValues`、`KeyVaultCryptoTest.wrongKekCannotDecrypt` 失败 | 工作区存在**并发构建进程**，`target/classes`、`target/test-classes` 在测试执行期间被重建，导致类加载不完整 | 非代码缺陷；单独重跑两类均通过，干净 `clean test` 后全量通过 | 已澄清（环境干扰） |
| I4 | 早期：FactoryBean 场景注册阶段循环引用 | 注册时用 `getBean` 判断单例会提前触发 FactoryBean 创建 | 改为读取 `BeanDefinition`（`beanFactory.isSingleton`） | 已修复（随阶段 2 实现落地） |
| I5 | 早期：测试上下文被 Flyway/Datasource 拉起导致启动失败 | 测试未排除数据源等自动配置 | 统一传入 `--spring.autoconfigure.exclude=...`（单参数写法） | 已修复 |
| I6 | 早期：同 JVM 用例间读到上一用例遗留的旧配置 | nacos-client 本地快照与服务端残留 | 每用例唯一 dataId + `@BeforeEach clearClientSnapshots()` + `@AfterEach remove(dataId)` | 已修复 |

## 4. 性能与稳定性实测

- 单次全量刷新（200 个 `@Value` 字段）：**≈1.3 ms**（连续 100 轮共 130 ms）。
- 连续 100 次刷新后注册数恒为 **200**，无对象堆积，无内存泄漏迹象。
- 并发读 + 反复刷新用例无异常，最终值与最后一次刷新一致。
- 批次 C 复跑（2026-12-15）：`DynamicRefreshPerformanceTest` 通过（详见[压测报告](config-center-stage2-performance-report.md)）。

## 5. 验证结论

阶段 2 的 7 项要求全部落地并通过验证：`@Value` 字段注入具备**不重启热更**能力，原有注入语义与默认值完全兼容，非法值容错不影响上下文可用性；配置包 48 个用例与全量 1612 个用例均为 0 失败 0 错误。

遗留事项（非本阶段范围）：

1. ~~59 处构造器注入无法回写~~ 已消除：批次 B 已迁移 55 处至 `@ConfigurationProperties`（B3 华为云凭据仅收敛不热更；P3 路径/密钥环类 4 处按方案不迁移）。
2. 阶段 3（生产 Nacos 实例、namespace 隔离、监控告警、回滚预案）未启动，见台账 §4.2。
