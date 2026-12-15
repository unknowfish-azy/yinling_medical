# 阶段 2 批次 B3 华为云凭据收敛记录

- 执行日期：2026-12-15
- 分支：`poc/config-center`
- 依据：`docs/architecture/config-center-dynamic-refresh-plan.md` §3.2 批次 B（华为云凭据）与 §4
- 目标：把华为云凭据（AK/SK/项目/区域/临时令牌）与 OCR 区域、TTS 输出目录收敛到统一配置类，**仅收敛、不热更**

## 1. 收敛范围（4 个文件，20 处构造器参数）

| 文件 | 处数 | 配置键 |
|---|---|---|
| `service/HuaweiCloudService.java` | 6 | `huawei.cloud.ak/sk/project-id/region/security-token/tts.output-dir` |
| `service/ModerationService.java` | 5 | `huawei.cloud.ak/sk/project-id/region/security-token` |
| `service/CloudCapabilityService.java` | 5 | 同上 |
| `service/HuaweiOcrService.java` | 4 | `huawei.cloud.ak/sk/project-id/ocr.region` |

## 2. 新增配置类

`config/HuaweiCloudProperties.java`（`@ConfigurationProperties(prefix = "huawei.cloud")`），字段：
`ak`、`sk`、`projectId`、`region`（默认 `cn-north-4`）、`securityToken`、`ttsOutputDir`、`ocrRegion`（默认 `cn-north-4`）。

注册于 `config/ConfigCenterPropertiesConfiguration.java`。

## 3. 收敛方式与「不热更」口径

- 4 个服务的主构造器改为注入 `HuaweiCloudProperties`，在**构造时读取并固化**为 `final` 字段。
- 凭据属敏感配置，只从环境变量/Secret/KMS 注入，**不纳入 Nacos 动态刷新**；服务不随配置事件重建，避免运行期凭据轮换导致的客户端重建与请求中断。
- 保留原参数签名作为**包私有测试构造器**（去掉 `@Value`，内部构建等价配置），既有单元测试调用点零改动（`CloudCapabilityServiceTest`、`HuaweiOcrServiceTest` 等）。
- `HuaweiCloudService` 的 `care.agent.persona.tts-*`（音色/语速/音调/音量）属批次 A 字段注入，保持不变。

## 4. 验证结果

| 项目 | 命令 | 结果 |
|---|---|---|
| 测试编译 | `mvn -o -q test-compile` | EXIT=0 |
| B3 定向测试 | `mvn -o test -Dtest=HuaweiOcrServiceTest,CloudCapabilityServiceTest,...` | Tests run 21, Failures 0, Errors 0 |
| 全量回归 | `mvn -o test` | Tests run 1754, Failures 0, Errors 0, Skipped 2, BUILD SUCCESS |

> 备注：期间一次全量运行出现 157 个 `NoClassDefFoundError`/Mockito 报错，经排查为并行会话同时构建导致 `target` 类产物瞬时缺失，非本次改动引入；重跑后全部通过。

## 5. 业务逻辑完整性说明

- 未新增功能、未改变对外行为与接口契约。
- 凭据读取、空值告警、`configured` 判定、OCR/TTS 区域默认值等逻辑与原实现逐条一致，仅把「分散的构造器 `@Value`」收敛为「统一配置类 + 构造时固化」。
- 未改动 `application.yml` 中任何明文/占位配置，凭据仍只走环境变量/Secret。

## 6. 后续

- 批次 B 全部完成（B1 eda.*、B2 P2 构造器、B3 华为云凭据收敛）。
- 剩余未迁移项仅 P3 路径/密钥环类（方案 §3.2 已标注不迁移）。
