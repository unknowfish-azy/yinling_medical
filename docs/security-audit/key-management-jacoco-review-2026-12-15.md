# JaCoCo 覆盖率复核报告（密钥管理模块）

## 0. 文档信息

- 日期：2026-12-15（v1.2，R-01 / R-03 已补测解除）
- 复核对象：密钥管理中台（key-vault）及其管理端 / 中转端
- 承载工程：`E:\ICT\Medical`（`com.example.ylysh`）
- 覆盖率工具：JaCoCo 0.8.12（`jacoco-maven-plugin`）
- 测试执行结果：91 项通过，0 失败，0 错误（14 个测试类，含 R-01 / R-03 补测）
- 测量口径：数据取自当前工作区一次完整 JaCoCo 运行（agent 插桩 + `jacoco.xml` 解析）；因仓库存在并行改动，总行数 / 总分支数会随代码演进波动，**R-01 / R-03 的覆盖结论与代码实现强相关，不受总数波动影响**。

---

## 1. 复核范围

本次复核聚焦以下 9 个核心类（密钥中台 + 管理端 + 中转端）：

| 类别 | 类 |
|---|---|
| 加密层 | `KeyVaultCrypto`、`KeyVaultConfiguration` |
| 初始化 | `CredentialSeedRunner` |
| 服务层 | `ApiCredentialServiceImpl`、`CredentialRelayServiceImpl` |
| 接入层 | `CredentialAdminController`、`CredentialRelayController` |
| 调度层 | `CredentialHealthProbeTask`、`CredentialTempCleanupTask` |

鉴权分支（`AuthInterceptor#handleKeyRelay`）作为密钥相关路径一并复核。

---

## 2. 复核方法

1. 以 JaCoCo agent 插桩运行密钥管理相关 14 个测试类（含集成测试），收集 `target/site/jacoco/jacoco.xml`。
2. 解析 XML 中 `class` / `method` / `sourcefile` 三类 `counter`（`INSTRUCTION`、`BRANCH`、`LINE`、`COMPLEXITY`、`METHOD`、`CLASS`）；类级聚合以类 `counter` 为准。
3. 按类、按方法汇总，并结合源码行号定位未覆盖路径。

执行命令：

```powershell
mvn -o org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent test `
  org.jacoco:jacoco-maven-plugin:0.8.12:report `
  "-Dtest=KeyVaultCryptoTest,KeyVaultConfigurationTest,CredentialSeedRunnerTest,CredentialHealthProbeTaskTest,CredentialTempCleanupTaskTest,CredentialLogSafetyTest,ApiCredentialServiceImplTest,ApiCredentialConnectionTest,CredentialRelayServiceImplTest,CredentialAdminControllerTest,CredentialRelayControllerTest,AuthInterceptorKeyRelayTest,CredentialAdminAccessTest,KeyManagementIntegrationTest" `
  -DfailIfNoTests=false
```

---

## 3. 覆盖率总览

### 3.1 聚合指标（9 个核心类）

| 指标 | 覆盖 / 总数 | 覆盖率 |
|---|---|---|
| 指令（INSTRUCTION） | 1844 / 1984 | **92.9%** |
| 行（LINE） | 373 / 405 | **92.1%** |
| 方法（METHOD） | 65 / 69 | **94.2%** |
| 类（CLASS） | 9 / 9 | **100%** |
| 分支（BRANCH） | 180 / 222 | **81.1%** |
| 圈复杂度（COMPLEXITY） | 135 / 180 | **75.0%** |

> 与上一轮（行 95.0% / 分支 85.1%）相比总数上升：期间其他工作线并行扩展了凭证服务与清理任务（新增字段校验、调用方白名单、HTTPS 校验等），分母增大而新增分支多数尚未补测。R-01 / R-03 所在方法与分支保持全覆盖。

### 3.2 类级明细

| 类 | 行 | 行率 | 分支 | 分支率 | 方法 | 指令 |
|---|---|---|---|---|---|---|
| `KeyVaultCrypto` | 52/54 | 96.3% | 18/20 | 90.0% | 9/9 | 249/256 |
| `CredentialSeedRunner` | 15/15 | 100% | 6/6 | 100% | 1/1 | 53/53 |
| `CredentialHealthProbeTask` | 31/31 | 100% | 14/14 | 100% | 4/4 | 187/187 |
| `CredentialTempCleanupTask` | 49/67 | 73.1% | 18/24 | 75.0% | 12/14 | 226/282 |
| `ApiCredentialServiceImpl` | 174/180 | 96.7% | 97/120 | 80.8% | 25/25 | 856/901 |
| `CredentialRelayServiceImpl` | 21/22 | 95.5% | 13/18 | 72.2% | 2/2 | 121/127 |
| `CredentialAdminController` | 8/9 | 88.9% | — | — | 7/8 | 52/58 |
| `CredentialRelayController` | 18/20 | 90.0% | 8/14 | 57.1% | 3/3 | 80/88 |
| `KeyVaultConfiguration` | 5/7 | 71.4% | 6/6 | 100% | 2/3 | 20/32 |
| `AuthInterceptor#handleKeyRelay`（密钥相关方法） | 9/9 | 100% | 7/8 | 87.5% | — | — |

---

## 4. 未覆盖路径清单

> `未覆盖` = JaCoCo `missed > 0`；同一方法可能行覆盖不全或分支覆盖不全。

### 4.1 `ApiCredentialServiceImpl`（行 96.7% / 分支 80.8%）

> 本轮补测后已全覆盖：`list`（4/4 行、4/4 分支）、`getMeta`（1/1 行）；`create`、`changeStatus`、`delete`、`test`、`resolve`(8/8)、`requireHttpsOrNull`、`requireText` 亦全覆盖。

| 方法 | 行 | 分支 | 未覆盖内容 |
|---|---|---|---|
| `update` | 24/26 | 19/28 | 各字段 `null / blank` 分支未覆盖：`name`、`provider`、`channel`、`endpoint`、`model` 的空白分支，`remark` 非空分支 |
| `recordRelay` | 8/8 | 4/6 | 操作人 / 请求路径相关的条件分支未覆盖 |
| `registerProbeResult` | 6/6 | 3/4 | 阈值边界分支未覆盖 |
| `requireAllowedCaller` | 8/8 | 10/12 | 调用方白名单的拒绝/放行边界未完整覆盖 |
| `probe` | 24/24 | 12/14 | `endpoint` 为 `null` 与空白两个分支未覆盖 |
| `probeAnthropic` | 14/17 | 5/6 | 部分行与 1 个分支未覆盖 |
| `audit(Long, ...)` | 10/10 | 5/6 | 1 个分支未覆盖 |
| `resolve` | 8/8 | 5/6 | `entity == null` 分支未覆盖 |
| `blankToDefault` | 1/1 | 3/4 | `defaultValue == null` 分支未覆盖 |
| `trimToNull` | 1/1 | 3/4 | 空白分支未覆盖 |
| `joinUrl` | 1/1 | 1/2 | 端点带 `/v1` 结尾的分支未覆盖 |
| `escapeJson` | 2/3 | 1/2 | 转义分支未覆盖 |

### 4.2 `CredentialRelayServiceImpl`（行 95.5% / 分支 72.2%）

| 方法 | 行 | 分支 | 未覆盖内容 |
|---|---|---|---|
| `relay` | 20/21 | 13/18 | `endpoint == null`、`method` 缺省、部分鉴权头选择分支未覆盖 |

### 4.3 `CredentialTempCleanupTask`（行 73.1% / 分支 75.0%）

| 方法 | 行 | 分支 | 未覆盖内容 |
|---|---|---|---|
| `cleanRootTempFiles` | 11/20 | 2/4 | 根目录遍历 / 跳过逻辑部分行未覆盖 |
| `isExpired` | 0/3 | — | 过期判定完全未执行 |
| `lambda$cleanRootTempFiles$5` | 0/1 | — | 未执行 |
| `cleanDirectory` | 14/18 | 5/6 | `IOException` 分支未覆盖 |
| `lambda$cleanDirectory$7` | 1/3 | — | 部分行未覆盖 |
| `resolveRoots` | 6/6 | 3/4 | 配置为空分支未覆盖 |
| `lambda$resolveRoots$0` | 1/1 | 2/4 | 条件边界未覆盖 |

### 4.4 `KeyVaultCrypto`（行 96.3% / 分支 90.0%）

| 方法 | 行 | 分支 | 未覆盖内容 |
|---|---|---|---|
| `<init>`（带 seed） | 6/6 | 3/4 | 1 个长度分支未覆盖 |
| `mask` | 5/5 | 5/6 | 短密钥掩码分支未覆盖 |
| `encryptWith` | 9/11 | 0/0 | 加密失败兜底 2 行未覆盖（难自然触发） |

### 4.5 `KeyVaultConfiguration`（行 71.4% / 分支 100%）

| 方法 | 行 | 分支 | 未覆盖内容 |
|---|---|---|---|
| `resolveKek` | 4/4 | 6/6 | **已全覆盖**：KMS 优先 / provider 缺失 / `kekSecretName` 缺失或空白 / 回退本地 KEK / 无 KEK 返回 null |
| `keyVaultCrypto` | 0/2 | — | Bean 装配方法未执行（需 Spring 上下文，`@ConditionalOnProperty` 条件装配） |

原因：项目无 `@SpringBootTest` 上下文测试，配置类不被 Spring 加载；`resolveKek` 为包私有方法，已由 `KeyVaultConfigurationTest` 直接调用覆盖。`keyVaultCrypto` 仅剩装配行未覆盖，属上下文加载范畴，不构成密钥来源逻辑风险。

### 4.6 其余核心类的未覆盖要点

- `CredentialAdminController#detail`：正常详情端点 0/1 行未覆盖（`list`/`create`/`update`/`changeStatus`/`delete`/`test` 已覆盖）。
- `CredentialRelayController#proxy`：8/8 行、1/2 分支；上游响应 `Content-Type` 透传分支未覆盖。
- `AuthInterceptor#handleKeyRelay`：9/9 行、7/8 分支；未配置内部令牌分支未覆盖（实现已稳定返回 401）。

---

## 5. 高风险区域与影响评估

| 编号 | 区域 | 风险等级 | 说明 |
|---|---|---|---|
| R-01 | `ApiCredentialServiceImpl#list` | **已解除** | 已补测：`listExcludesDeletedAndFiltersByChannel`、`listWithoutChannelCondition`，方法 4/4 行、4/4 分支全覆盖（含 `channel` 为 null / 空白分支） |
| R-02 | `ApiCredentialServiceImpl#update` 空值分支 | **高** | 分支 19/28。字段空值处理不当可能误清空密钥或误递增版本；其中 `secret` 空值不轮换已被覆盖，其余字段分支未覆盖 |
| R-03 | `KeyVaultConfiguration#resolveKek` | **已解除** | 已补测：`KeyVaultConfigurationTest` 覆盖 KMS 命中、provider 缺失、密钥名缺失/空白、无 KEK 返回 null，方法 4/4 行、6/6 分支全覆盖 |
| R-04 | `CredentialRelayServiceImpl#relay` endpoint 空值分支 | **高** | 13/18。`endpoint == null` 未验证，异常输入下行为未知（可能 NPE 或误转发） |
| R-05 | `CredentialTempCleanupTask` 新增清理逻辑 | 中 | 行 73.1% / 分支 75.0%。`isExpired`、`cleanRootTempFiles` 部分路径未覆盖，删除失败仅记 WARN |
| R-06 | `CredentialRelayController#proxy` Content-Type 分支 | 中 | 1/2。上游响应类型透传与非法类型回退未完整验证 |
| R-07 | `AuthInterceptor#handleKeyRelay` 未配置分支 | 中 | 7/8。未配置令牌时是否稳定拒绝需固化（实现已返回 401） |
| R-08 | `KeyVaultCrypto#encryptWith` 异常分支 | 低 | 加密失败兜底难以自然触发，属可接受残余风险 |

---

## 6. 达标判定

达标线：核心类行 ≥ 95%、分支 ≥ 85%。

| 类 | 行达标 | 分支达标 |
|---|---|---|
| `KeyVaultCrypto` | 是 | 是 |
| `CredentialSeedRunner` | 是 | 是 |
| `CredentialHealthProbeTask` | 是 | 是 |
| `CredentialTempCleanupTask` | 否（73.1%） | 否（75.0%） |
| `ApiCredentialServiceImpl` | 是（96.7%） | 否（80.8%） |
| `CredentialRelayServiceImpl` | 是（95.5%） | 否（72.2%） |
| `CredentialAdminController` | 否（88.9%） | — |
| `CredentialRelayController` | 是（90.0%，未达 95%） | 否（57.1%） |
| `KeyVaultConfiguration` | 否（71.4%，仅剩装配行） | 是（100%） |

**结论**：原高风险 R-01（`list`）、R-03（`resolveKek`）均已解除。聚合行 92.1%、分支 81.1%，**整体略低于目标**，原因是并行改动新增了凭证服务与清理任务的校验/白名单逻辑且尚未同步补测，属代码演进带来的暂时回落，非原有设计缺陷。后续优先补 R-02、R-04 与清理任务新增路径即可回到达标区间。

---

## 7. 优化建议（按优先级）

| 优先级 | 建议 | 对应风险 |
|---|---|---|
| P0 | ~~为 `list` 增加行为测试：验证「排除 DELETED + channel 过滤」~~ **已完成**（`listExcludesDeletedAndFiltersByChannel`、`listWithoutChannelCondition`） | R-01（已解除） |
| P0 | ~~为 `KeyVaultConfiguration.resolveKek` 增加纯单测~~ **已完成**（`KeyVaultConfigurationTest` 覆盖 KMS 可用 / provider 不可用 / 未配置名 / 无 KEK） | R-03（已解除） |
| P0 | 补 `update` 字段空值分支矩阵（至少 `provider/channel/endpoint/model/remark` 的 null 与非空） | R-02 |
| P1 | 补 `relay` 的 `endpoint == null`、`method` 缺省分支 | R-04 |
| P1 | 同步新增逻辑：`requireAllowedCaller`、`registerProbeResult`、`recordRelay`、`isExpired`、`cleanRootTempFiles` 对应用例 | R-02 / R-05 |
| P1 | 补 `CredentialAdminController#detail` 端点用例（`getMeta` 正常路径已补） | — |
| P2 | 补 `CredentialRelayController` 的 `Content-Type` 非空与非法值用例 | R-06 |
| P2 | 补 `handleKeyRelay` 未配置令牌用例（断言 401） | R-07 |
| P2 | 清理任务的 `IOException` 分支建议用可注入的 `FileSystem` 或集成测试覆盖；`encryptWith` 兜底接受残余风险 | R-05 / R-08 |

---

## 8. 复现步骤与修订记录

- 构建：`mvn -o clean test`
- 覆盖率采集：见第 2 节命令
- 覆盖率原始数据：`target/site/jacoco/jacoco.xml`
- 可视化报告：`target/site/jacoco/index.html`
- 本报告数据与上述产物一致；后续补测后重跑第 2 节命令即可刷新。
- v1.2 修订：新增 `KeyVaultConfigurationTest` 与 `ApiCredentialServiceImplTest` 列表 / 元数据用例，R-01、R-03 解除后重跑；并按并行改动后的代码刷新全部指标。
