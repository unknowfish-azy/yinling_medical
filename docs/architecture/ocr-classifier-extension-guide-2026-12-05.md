# OCR 分类器扩展标准操作手册

- 版本：1.0
- 日期：2026-12-05
- 适用代码：`com.example.ylysh.service.ocr`、`com.example.ylysh.service.ocr.classifier`
- 目标：新增 `documentType` 时，通用识别层零改动、既有类型零回归、分类器可独立开发与测试

## 0. 架构与边界

```text
HuaweiOcrService（通用 OCR 调用）
        │  仅输出文字 + 坐标 + 置信度
        ▼
OcrTextBlock / OcrLayoutAnalyzer（通用清洗与版式）
        │  只输出 blocks / lines / paragraphs
        ▼
OcrDocumentClassifier（类型判定）
        │  输出 documentType + 置信度
        ▼
OcrStructureService（编排：校验、计时、异常降级）
        │  不包含任何业务字段规则
        ▼
OcrClassifierRegistry（唯一分发点）
        ├── DrugBoxTypeClassifier
        ├── IdCardTypeClassifier
        ├── ReceiptTypeClassifier
        ├── GeneralDocumentTypeClassifier
        └── 新增 XxxTypeClassifier（本手册目标）
```

| 层 | 允许职责 | 禁止职责 |
| --- | --- | --- |
| 通用识别层 | 调 OCR、清洗、坐标、聚行分段、类型判定、统一 JSON 组装 | 识别药名、证件号、发票号等业务字段；判断业务必填项 |
| 业务分类器层 | 从 `OcrLayoutAnalyzer.Result` 读取文字行，抽取本类型字段、标签、必填项 | 修改文字块/坐标/原文；再次调用 OCR；访问数据库、缓存、文件系统；调用其他分类器 |
| 注册表层 | 按 `documentType` 查找分类器、未知类型降级、重复注册校验 | 包含具体字段规则或业务判断 |

强制依赖方向：`OcrStructureService → OcrClassifierRegistry → OcrTypeClassifier`。反向依赖、跨分类器依赖一律拒绝。

## 1. 新增 documentType 前置依赖检查清单

编码前逐项确认，全部通过才进入开发：

| 编号 | 检查项 | 必须产物 | 校验方式 | 责任人 |
| --- | --- | --- | --- | --- |
| P-01 | 类型标识唯一 | `OcrDocumentClassifier` 新增 `public static final String XXX = "XXX";` | `grep` 确认无重复字符串 | 分类器负责人 |
| P-02 | 类型判定规则 | 关键词、权重、优先级、冲突消解说明 | 与现有四类做交叉样本测试 | 分类器负责人 |
| P-03 | 分类器实现 | `class XxxTypeClassifier implements OcrTypeClassifier`，标注 `@Component` | `documentType()` 返回 P-01 的值 | 分类器负责人 |
| P-04 | 字段规范 | 字段 `key`、中文 `label`、是否必填、归一化规则 | 字段表评审通过 | 业务负责人 |
| P-05 | 测试样本 | 每类 ≥20 条正样本、≥10 条负样本、≥5 条歧义样本 | 样本标注双人复核 | QA |
| P-06 | 路由注册 | 不改 `OcrStructureService`；Spring 自动注入 | 启动日志/注册表测试可见新类型 | 分类器负责人 |
| P-07 | 兼容性基线 | 现有 852 条测试全绿、响应 Schema 快照 | 第 4 节命令 | QA |
| P-08 | 性能预算 | 单类型分类 P95 ≤20ms（500 行以内） | 本地基准记录 | 分类器负责人 |
| P-09 | 可观测性 | 日志包含 `documentType`、字段数、耗时 | 联调日志抽查 | 后端负责人 |
| P-10 | 回滚方案 | 删除 `@Component` 或回退提交即可停止路由 | 预发演练 | 发布负责人 |

字段规范示例（写入设计评审）：

| 字段 key | label | 必填 | 归一化 |
| --- | --- | --- | --- |
| `report_date` | 报告日期 | 是 | `yyyy-MM-dd` |
| `patient_name` | 姓名 | 是 | 去空格 |
| `result_value` | 结果值 | 否 | 保留单位 |

## 2. 分步接入操作指南

### 步骤 1：登记类型与判定规则

文件：`src/main/java/com/example/ylysh/service/ocr/OcrDocumentClassifier.java`

```java
public static final String LAB_REPORT = "LAB_REPORT";
```

在 `classify` 的评分表中增加独立词表，并明确优先级。新类型必须满足：

- 与现有四类同时命中时，按“强特征优先、类型专属词优先”排序；
- 不能仅凭“日期”“姓名”等通用词命中；
- 无法判定时仍返回 `UNKNOWN`，不得强行归类。

校验节点：用 10 条现有类型样本 + 10 条新类型样本跑分类测试，确认无误判。

### 步骤 2：实现独立分类器

文件：`src/main/java/com/example/ylysh/service/ocr/classifier/LabReportTypeClassifier.java`

```java
package com.example.ylysh.service.ocr.classifier;

import com.example.ylysh.service.ocr.OcrDocumentClassifier;
import com.example.ylysh.service.ocr.OcrLayoutAnalyzer;
import com.example.ylysh.service.ocr.OcrStructuredDocument;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
public class LabReportTypeClassifier implements OcrTypeClassifier {

    @Override
    public String documentType() {
        return OcrDocumentClassifier.LAB_REPORT;
    }

    @Override
    public OcrTypeResult classify(OcrLayoutAnalyzer.Result layout) {
        // 只读 layout.lines()，不得修改文字块或坐标
        OcrStructuredDocument.Field reportDate = extractDate(layout);
        List<OcrStructuredDocument.Field> fields =
                reportDate == null ? List.of() : List.of(reportDate);
        return new OcrTypeResult(documentType(), fields, List.of("LAB"), "report_date");
    }

    private OcrStructuredDocument.Field extractDate(OcrLayoutAnalyzer.Result layout) {
        // 本类型专属规则；不要修改 OcrFieldExtractor 的既有分支
        return null;
    }
}
```

参考实现（本手册示例已落地）：

- `src/main/java/com/example/ylysh/service/ocr/classifier/LabReportTypeClassifier.java`
- `src/main/java/com/example/ylysh/service/ocr/classifier/LabReportFieldExtractor.java`
- `src/test/java/com/example/ylysh/service/ocr/classifier/LabReportTypeClassifierTest.java`

规则：

- 新类型优先实现专属抽取；如复用 `OcrFieldExtractor`，只能新增独立分支，禁止改动既有四类分支。
- 必填字段通过 `OcrTypeResult.requiredField` 返回，缺失时编排层自动产生 `MISSING_REQUIRED_FIELD:<key>` 警告。
- 分类器不得捕获异常后返回空结果；应让异常抛出，由编排层统一记录并按 `UNKNOWN` 降级。

### 步骤 3：注册与启动校验

- Spring 环境：`@Component` 会被 `OcrClassifierRegistry` 自动收集，**不修改** `OcrStructureService`、不新增 switch。
- 非 Spring/离线工具：仅在 `OcrClassifierRegistry.defaultRegistry()` 的组合根中追加新分类器。
- 重复 `documentType` 会在启动时抛 `IllegalStateException`，必须立即修正。

校验节点：

```bash
mvn -B "-Dtest=OcrClassifierRegistryTest" test
```

预期：`supports("LAB_REPORT") == true`，`supportedTypes()` 包含新类型，未知类型仍返回 `UNKNOWN`。

### 步骤 4：单元测试

新增 `LabReportTypeClassifierTest`，至少覆盖：

| 场景 | 输入 | 预期 |
| --- | --- | --- |
| 正常 | 完整报告 | 命中必填字段、标签 `LAB` |
| 缺必填 | 无报告日期 | `requiredField` 非空，字段列表为空 |
| 低置信度 | 文字块 confidence=0.5 | 原样返回字段；编排层打 `LOW_CONFIDENCE` |
| 噪声 | 只有通用词 | 不误抽字段 |
| 空输入 | 空 lines | 返回空字段，不抛异常 |

同时补：

- `OcrClassifierRegistryTest`：新类型可查、重复注册被拒、未知类型降级。
- `OcrStructureServiceRoutingTest`：新类型经 `/api/ocr/structured` 路由后可返回；既有四类结果不变。
- 准确率测试：≥50 条标注样本，字段级准确率 ≥95%。

命令：

```bash
mvn -B "-Dtest=LabReportTypeClassifierTest,OcrClassifierRegistryTest,OcrStructureServiceRoutingTest" test
```

### 步骤 5：联调验证

```bash
BASE="https://your-domain/backend"
TOKEN="<token>"

curl -sS -X POST "$BASE/api/ocr/structured" \
  -H "Authorization: Bearer $TOKEN" \
  -F "file=@/path/to/lab-report.jpg" | python3 -m json.tool
```

校验节点：

- `data.documentType == "LAB_REPORT"`；
- `data.fields[].key` 包含设计评审中的字段；
- 响应仍为 `version/documentType/documentTypeConfidence/imageWidth/imageHeight/blocks/lines/paragraphs/fields/tags/warnings`，字段顺序不变；
- 日志出现 `OCR 分类器完成：documentType=LAB_REPORT` 与耗时。

### 步骤 6：回归与发布

```bash
mvn -B test
```

通过标准：全量测试 0 失败；既有四类样本的 `documentType`、字段集合、标签、警告与重构前一致。

发布顺序：

1. 合并前完成第 1-5 步与代码评审；
2. 预发部署，抽样 50 张新类型图片；
3. 生产部署后观察 30 分钟错误日志与 P95 耗时；
4. 异常时移除新分类器的 `@Component` 并重新部署，既有类型不受影响。

## 3. 解耦边界约束规则

| 约束 | 强制要求 | 校验方式 |
| --- | --- | --- |
| 通用层不得引用业务抽取器 | `OcrStructureService` 禁止 `import ...OcrFieldExtractor` 或具体分类器实现 | `Select-String` 检查 |
| 分类器不得修改底层结果 | 只读 `OcrLayoutAnalyzer.Result`；禁止 setter/反射修改 blocks | 代码评审 + 只读接口 |
| 分类器不得重复调 OCR | 禁止注入 `HuaweiOcrService`、`OcrController` | 依赖检查 |
| 分类器不得访问外部资源 | 禁止 DB、Redis、文件、HTTP 调用 | 代码评审 |
| 分类器之间不得互相调用 | 禁止注入其他 `OcrTypeClassifier` | 构造器检查 |
| 类型唯一 | 同一 `documentType` 只能有一个 `@Component` | 注册表启动校验 |
| 响应契约不变 | 不得新增/删除/重排 `OcrStructuredDocument` 字段 | Schema 快照对比 |
| 失败必须降级 | 分类器异常由编排层捕获并返回 `UNKNOWN`，保留 blocks | 异常用例 |

可直接执行的边界检查（PowerShell）：

```powershell
# 1. 编排层不得引用业务抽取器
Select-String -Path "src\main\java\com\example\ylysh\service\ocr\OcrStructureService.java" `
  -Pattern "OcrFieldExtractor|DrugBoxTypeClassifier|IdCardTypeClassifier|ReceiptTypeClassifier|GeneralDocumentTypeClassifier"
# 预期：无输出

# 2. 分类器不得引用 OCR 引擎或控制器
Get-ChildItem "src\main\java\com\example\ylysh\service\ocr\classifier" -Filter *.java |
  Select-String -Pattern "HuaweiOcrService|OcrController"
# 预期：无输出
```

## 4. 兼容性验证标准

| 编号 | 验证项 | 通过标准 | 命令/方法 |
| --- | --- | --- | --- |
| C-01 | 既有类型回归 | DRUG_BOX/ID_CARD/RECEIPT/DOCUMENT 的字段、标签、警告完全一致 | `mvn -B test` |
| C-02 | 响应 Schema | 顶层字段与 `fields[].key` 集合无差异、顺序不变 | 快照对比脚本 |
| C-03 | 未知类型 | 返回 `UNKNOWN`，保留 blocks/lines/paragraphs，含 `UNKNOWN_DOCUMENT` | `OcrStructureServiceRoutingTest` |
| C-04 | 异常降级 | 分类器异常返回 `UNKNOWN`，HTTP 仍为 200 | 异常用例 |
| C-05 | 空输入 | 返回 `EMPTY_OCR`，不抛异常 | 空输入用例 |
| C-06 | 低置信度 | 打 `LOW_CONFIDENCE` 与 `LOW_CONFIDENCE_BLOCK`，字段不被篡改 | 低置信度用例 |
| C-07 | 接口契约 | 路径、入参、返回类型、错误码不变 | `OcrControllerTest` |
| C-08 | 全量测试 | 0 失败、0 错误 | `mvn -B test` |

Schema 快照对比（对同一张图，重构前后各保存一次响应）：

```powershell
$before = Get-Content "baseline-before.json" -Raw | ConvertFrom-Json
$after  = Get-Content "baseline-after.json"  -Raw | ConvertFrom-Json

Compare-Object ($before.data.PSObject.Properties.Name) ($after.data.PSObject.Properties.Name)
Compare-Object ($before.data.fields.key | Sort-Object) ($after.data.fields.key | Sort-Object)
```

两项均无输出即通过；任何输出都视为兼容性失败，必须修复后再发布。

## 5. 上线前性能与准确率验收指标

### 5.1 准确率

| 指标 | 阈值 | 样本要求 | 统计方式 |
| --- | --- | --- | --- |
| 新类型字段准确率 | ≥95% | ≥50 条标注样本 | 字段值完全匹配 / 应抽字段总数 |
| 新类型必填字段召回 | ≥99% | ≥50 条 | 命中必填字段样本 / 应有必填字段样本 |
| 既有类型准确率回退 | ≤1 个百分点 | 现有标注集 | 与重构前基线对比 |
| 误抽率 | ≤2% | 负样本 ≥10 条 | 不应出现字段却被抽出 / 负样本数 |
| 未知类型降级正确率 | 100% | ≥10 条未知样本 | 返回 `UNKNOWN` 且不抛异常 |

### 5.2 性能

| 指标 | 阈值 | 测量点 |
| --- | --- | --- |
| 分类器耗时 P95 | ≤20ms | `OcrStructureService` 分支日志 |
| 结构化总耗时 P95（不含云 OCR 网络） | ≤100ms | `OCR 结构化结束` 日志 |
| 结构化总耗时 P99 | ≤200ms | 同上 |
| 单请求 OCR 调用次数 | 恰好 1 次 | Mock/埋点计数 |
| 连续 1000 次调用内存增长 | <10% | 压测前后堆内存 |
| 错误率 | <0.1% | 生产日志 `OCR 分类器异常` |

验收流程：

1. 用预发环境跑 50 张新类型 + 50 张既有类型图片；
2. 从日志统计 P95/P99 与 OCR 调用次数；
3. 用标注集跑准确率脚本，生成字段级报告；
4. 四项全部达标后由 QA、后端负责人、发布负责人三方签字。

## 6. 责任边界与校验节点

| 阶段 | 分类器负责人 | OCR 平台负责人 | QA | 发布负责人 |
| --- | --- | --- | --- | --- |
| 需求与字段评审 | 主责 | 评审边界 | 评审样本 | 知会 |
| 类型判定规则 | 主责 | 评审通用层影响 | 交叉样本验证 | - |
| 分类器实现 | 主责 | 评审注册与异常处理 | 单测抽查 | - |
| 联调 | 主责 | 提供日志/监控 | 主责验证 | 知会 |
| 兼容性回归 | 配合 | 确认通用层未变 | 主责 | 审批 |
| 性能与准确率 | 主责 | 提供压测环境 | 主责验收 | 审批 |
| 上线与回滚 | 配合 | 配合 | 回归确认 | 主责 |

校验节点固定为五个：**PR 评审 → 单测通过 → 联调通过 → 兼容性回归通过 → 性能/准确率签字**。任一节点未通过不得进入下一节点。

## 7. 回滚与故障处理

- 新分类器异常：编排层自动降级为 `UNKNOWN`，不会影响既有类型；同时 ERROR 日志会记录 `documentType` 与耗时。
- 新类型误路由：移除该分类器的 `@Component` 或回退提交，注册表不再包含该类型，自动走 `UNKNOWN`。
- 通用层未改动，回滚新分类器不需要回滚 OCR 客户端、数据库或前端。
- 回滚后必须重跑：

```bash
mvn -B "-Dtest=OcrClassifierRegistryTest,OcrStructureServiceRoutingTest,OcrControllerTest" test
```

确认既有四类与未知降级全部通过，再恢复流量。