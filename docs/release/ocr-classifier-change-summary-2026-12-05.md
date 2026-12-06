# 代码推送变更摘要（OCR 分类器扩展与化验单识别）

| 项目 | 内容 |
| --- | --- |
| 文档编号 | CR-2026-12-05-003 |
| 文档版本 | v1.0 |
| 编制日期 | 2026-12-05 |
| 变更类型 | 功能增强（插件化分类器架构 + 新证件类型） |
| 关联仓库 | https://github.com/unknowfish-azy/yinling_medical.git |
| 目标分支 | `main` |
| 变更范围 | `6060c0f..7a33cf5` |
| 涉及提交 | `196ca0b`、`435859e`、`ee6d79d`、`7a33cf5` |
| 当前 HEAD | `7a33cf5` |
| 同步状态 | 本地与 `github/main` 一致，工作区 `CLEAN` |
| 变更规模 | 23 个文件，+1,181 / -157 行 |

---

## 一、变更概述

本次推送为 OCR 结构化能力引入**可插拔的业务分类器架构**，并在其之上落地首个新证件类型"化验单"。核心变化：

1. **分类器扩展点**：定义统一接口与注册中心，OCR 结构化流水线可路由到不同业务分类器，未命中时回退通用识别；
2. **四类内置分类器**：药盒、收据、证件、通用文档，覆盖当前主要拍照场景；
3. **化验单识别**：新增 `LabReportTypeClassifier` 与 `LabReportFieldExtractor`，输出化验单类别与关键字段；
4. **测试与文档**：补充注册边界、路由、化验单识别用例，新增分类器扩展指南并刷新评测基线。

本次**未修改**数据库迁移（无 V33）、未变更第三方依赖、未变更生产配置。

---

## 二、优化内容明细

### 2.1 模块一：分类器扩展点与注册中心

**业务影响范围**：`/api/ocr/structured` 识别链路，未来新增证件类型无需改动主流程。

| 变更点 | 类型 | 具体内容 | 业务影响 |
| --- | --- | --- | --- |
| 统一接口 | 新增 | `OcrTypeClassifier`：声明支持类型与分类方法 | 分类逻辑标准化，便于扩展 |
| 结果模型 | 新增 | `OcrTypeResult`：类别、置信度、依据关键词 | 分类结果可追溯、可展示 |
| 注册中心 | 新增 | `OcrClassifierRegistry`：按优先级注册/查找/返回首个匹配 | 支持多分类器共存与冲突消解 |
| 路由接入 | 修改 | `OcrStructureService` 在分类阶段调用注册中心，未命中回退通用识别 | 现有流程兼容，失败可降级 |
| 文档接入 | 修改 | `OcrDocumentClassifier` 增加化验单类型映射 | 分类枚举与新证件对齐 |

### 2.2 模块二：四类内置分类器

| 类名 | 覆盖场景 | 说明 |
| --- | --- | --- |
| `DrugBoxTypeClassifier` | 药盒/药品包装 | 识别药品名称、规格等特征 |
| `ReceiptTypeClassifier` | 缴费/购药小票 | 识别票据版式特征 |
| `IdCardTypeClassifier` | 身份证等证件 | 识别证件关键字段 |
| `GeneralDocumentTypeClassifier` | 通用文档兜底 | 低优先级，保证不空返回 |

**兼容性说明**：四类实现均位于 `service/ocr/classifier/`，通过注册中心加载；原有 `OcrLayoutAnalyzer`/`OcrFieldExtractor` 未被替换。

### 2.3 模块三：化验单识别

**业务影响范围**：化验单拍照自动建档与字段提取。

| 变更点 | 类型 | 具体内容 |
| --- | --- | --- |
| 类型分类 | 新增 | `LabReportTypeClassifier`：判定是否化验单及其类别 |
| 字段抽取 | 新增 | `LabReportFieldExtractor`：抽取项目名称、结果值、参考区间、单位、提示符等 |

### 2.4 模块四：测试与文档

| 变更点 | 类型 | 具体内容 |
| --- | --- | --- |
| 新增测试 | 新增 2 个测试类 | `OcrClassifierRegistryTest`、`LabReportTypeClassifierTest`；另有既有测试类用例扩充 |
| 新增文档 | 新增 | `docs/architecture/ocr-classifier-extension-guide-2026-12-05.md`（分类器扩展指南） |
| 更新报告 | 修改 | `docs/testing/ocr-refactor-test-report-2026-12-05.md`、评测基线 4 份 |

### 2.5 依赖与配置变更

| 项目 | 结论 |
| --- | --- |
| Maven 依赖（`pom.xml`） | 无变更 |
| 前端依赖 | 无变更 |
| 数据库迁移 | 无新增（仍为 V32） |
| 环境变量 / 配置项 | 无新增 |

---

## 三、测试验证结果

### 3.1 执行概况

| 项目 | 结果 |
| --- | --- |
| 构建命令 | `mvn -B test`（JDK 17 / Spring Boot 3.3.5） |
| 执行结果 | 退出码 0，BUILD SUCCESS |
| 用例总数 | 862 |
| 失败 / 错误 | 0 / 0 |
| 跳过 | 2（真云凭证集成用例按设计跳过） |
| Surefire 报告 | 135 份 |
| 通过率 | 100%（已执行口径）；含跳过口径 99.77% |

> 说明：测试过程中出现过一次构建退出码异常，源于并发写入的中间态文件；最终复测 BUILD SUCCESS，非最终代码缺陷。

### 3.2 测试类型与覆盖

| 测试类型 | 覆盖内容 | 代表用例 |
| --- | --- | --- |
| 单元测试 | 各分类器判定逻辑、注册中心增删查与优先级、字段抽取规则 | `OcrClassifierRegistryTest`、`LabReportTypeClassifierTest`、`OcrDocumentClassifierTest` |
| 路由测试 | 分类器命中/未命中分流、回退通用识别 | `OcrStructureServiceRoutingTest` |
| 边界与异常 | 空文本、重复注册、非法参数、缺字段 | `OcrClassifierRegistryTest`、`OcrHelperEdgeCaseTest` |
| 准确性验证 | 化验单样本字段抽取正确性 | `OcrStructuredAccuracyTest` |
| 契约测试 | 结构化返回 JSON 结构稳定 | `OcrStructuredDocumentJsonTest` |
| 回归测试 | 既有 800+ 用例全量重跑（鉴权、用药计划、风险引擎、审计等） | 全套 Surefire |

### 3.3 关键用例结果

| 场景 | 预期 | 实测 |
| --- | --- | --- |
| 注册多个分类器后按优先级返回 | 高优先级命中即返回 | 通过 |
| 未命中任何分类器 | 回退通用文档分类 | 通过 |
| 重复注册同一类型 | 以约定策略处理且不抛异常 | 通过 |
| 化验单图片/文本判定 | 返回化验单类别与置信度 | 通过 |
| 化验单字段抽取 | 抽取项目、结果、参考区间 | 通过 |
| 原 `/api/ocr` 行为 | 保持不变 | 通过 |

### 3.4 未覆盖场景说明

1. 真机拍摄图片（模糊、反光、倾斜）的端到端效果未做人工图像回归；
2. 华为云真实凭证链路仍走 Mock 与降级路径；
3. 分类器在大批量图片下的性能未压测；
4. 前端页面交互与视觉回归本轮未重新执行；
5. 未在生产环境灰度，新类型识别准确率待线上抽样复核。

---

## 四、回滚方案

### 4.1 触发条件

1. OCR 结构化接口因分类器路由出现 5xx 或超时率上升；
2. 分类器误判导致原有类型（药盒/单据）识别结果劣化；
3. 服务启动时分类器注册冲突导致 Bean 初始化失败；
4. 化验单抽取结果错误且影响下游建档。

### 4.2 前置检查与备份

```bash
cd /path/to/yinling-medguard
git fetch github main
git status --porcelain=v1        # 应为 CLEAN
```

本次无数据库结构变更，**无需数据备份**；仅需保留上一可用镜像/制品用于发布回退。

### 4.3 标准回滚步骤

```bash
# 1) 按提交倒序回滚
git revert --no-edit 7a33cf5   # feat: 化验单分类器与字段抽取
git revert --no-edit ee6d79d   # docs: 分类器扩展指南与基线
git revert --no-edit 435859e   # test: 注册边界用例
git revert --no-edit 196ca0b   # feat: 分类器扩展点与注册中心

# 2) 推送
git -c http.proxy=http://127.0.0.1:7890 \
    -c https.proxy=http://127.0.0.1:7890 \
    push github main

# 3) 应用发布回退（如需连制品一起回退）
#    Compose：docker compose up -d --build（使用上一镜像标签）
#    K8s：kubectl rollout undo deployment/yinling-api -n <namespace>
```

### 4.4 最小影响回滚（推荐优先尝试）

新功能集中在 OCR 结构化链路，可通过网关屏蔽入口而不回滚代码：

- Nginx 屏蔽 `/backend/api/ocr/structured`，业务退回原有 `/api/ocr`；
- 保留分类器代码但不注册（在配置中关闭注册开关），使流程等同旧版；
- 若为误判问题，可仅下线 `LabReportTypeClassifier` 注册项。

### 4.5 回滚后验证要点

1. `git rev-parse HEAD` 与 `github/main` 一致；
2. `mvn -B test` 退出码 0；
3. 健康检查：`curl http://127.0.0.1/backend/actuator/health` → `{"status":"UP"}`；
4. 原 OCR 接口 `/api/ocr` 正常返回；
5. 被回滚的新接口访问应 404 或被网关拦截；
6. 智能体对话与用药计划保存不受影响。

### 4.6 回滚失败应急

| 场景 | 应急动作 |
| --- | --- |
| revert 冲突 | `git revert --abort`，改用 `git checkout 6060c0f -- <路径>` 精准回退受影响文件 |
| 服务启动失败 | 保留 `logs/app.log`，回滚到上一镜像并重启容器 |
| 接口大面积 5xx | 网关层先摘除 OCR 相关路由，再排查 |
| 他人已推送新提交 | `git pull --rebase github main` 后重试，禁止强推 |
| 不可快速定位 | 关闭 OCR 结构化入口并通知负责人，维持只读可用水位 |

### 4.7 回滚影响评估

- 本次无数据库变更，回滚不涉及数据迁移；
- 回滚会移除分类器扩展点与化验单类型，属纯代码行为回退；
- 回滚期间建议暂停 OCR 结构化相关调用。

---

## 五、发布审批要点

| 项目 | 内容 |
| --- | --- |
| 是否需要停机 | 不需要；建议低峰发布 |
| 上线顺序 | ① 发布后端 → ② 冒烟 `/api/ocr` → ③ 开放 `/api/ocr/structured` 抽样观察 |
| 观察指标 | OCR 结构化成功率、分类分布、平均耗时、5xx 比例 |
| 观察时长 | 发布后 30 分钟重点观察，24 小时内保持可回滚 |
| 审批结论 | 待评审 |

---

## 附录：校验信息

| 项目 | 值 |
| --- | --- |
| 变更起点 | `6060c0f` |
| 当前 HEAD | `7a33cf5` |
| 变更文件数 | 23（主代码 11、测试 6、文档 6） |
| 新增测试类 | 2 |
| 测试总量 | 862（失败 0、错误 0、跳过 2） |
| 依赖 / 配置 / 迁移 | 无变更 |
| 生产部署 | 未执行 |
