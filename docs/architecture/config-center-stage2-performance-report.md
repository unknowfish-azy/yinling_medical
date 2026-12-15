# 配置中心阶段 2：动态刷新性能压测报告

- 版本：V1.0
- 日期：2026-12-15
- 分支：`poc/config-center`
- 关联文档：[改造方案](config-center-dynamic-refresh-plan.md)、[动态刷新验证报告](config-center-dynamic-refresh-verification-report.md)、[阶段 2 总结报告](config-center-stage2-summary-report.md)、[迁移台账](config-center-migration-ledger.md)

## 1. 压测目标与验收指标

阶段 2 引入 `RefreshableValueBeanPostProcessor`，在 `EnvironmentChangeEvent` 时按原表达式重注入全部单例 `@Value` 字段。为避免刷新路径成为性能瓶颈或产生对象堆积，设定如下指标（方案 §8）：

| 指标 | 目标 |
| --- | --- |
| 单次全量刷新耗时（200 字段） | < 500 ms |
| 反复刷新后注册表规模 | 不增长（无内存泄漏） |
| 并发读 + 刷新 | 无异常、最终一致 |

## 2. 测试方法

测试类：`src/test/java/com/example/ylysh/config/DynamicRefreshPerformanceTest.java`（1 例）。

- 以 `AnnotationConfigApplicationContext` 注册 `RefreshableValueBeanPostProcessor` 与含 200 个 `@Value` 字段的 `ManyValues` Bean（略多于项目实际字段注入总量 131）；
- 通过 `MapPropertySource` 动态改值，连续发布 100 轮 `EnvironmentChangeEvent`（每轮 200 个 key）；
- 断言：注册数恒为 200、单次刷新耗时 < 500 ms、最终字段值与最后一轮一致。

## 3. 实测结果

| 项 | 目标 | 实测 | 结论 |
| --- | --- | --- | --- |
| 单次全量刷新耗时 | < 500 ms | **≈1.3 ms**（连续 100 轮共 130 ms） | 通过 |
| 反复刷新后注册表规模 | 不增长 | 连续 100 次刷新后注册数恒为 **200** | 通过（无泄漏） |
| 最终一致性 | 与最后一次刷新一致 | `f0`、`f199` 均等于最后一轮值 | 通过 |
| 并发读 + 刷新 | 无异常 | 并发用例无异常，最终值一致 | 通过 |

> 净刷新耗时实测取自阶段 2 验证报告 §4；批次 B 迁移仅调整配置注入方式（构造器注入改为 `@ConfigurationProperties`），未变更注册器刷新逻辑，指标仍然适用。

## 4. 批次 C 复跑

- 日期：2026-12-15
- 命令：`mvn -o -B test -Dtest=DynamicRefreshPerformanceTest`
- 结果：`Tests run: 1, Failures: 0, Errors: 0, Skipped: 0`，BUILD SUCCESS（方法耗时 1.183 s，含测试上下文启动）

## 5. 结论

动态刷新路径性能可控：200 字段单次全量刷新约 1.3 ms，远低于 500 ms 门槛；反复刷新不产生注册累积，无内存泄漏迹象；并发读与刷新最终一致。满足方案 §8 全部验收指标。
