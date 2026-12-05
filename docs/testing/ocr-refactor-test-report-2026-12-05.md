# OCR 流程重构单元测试报告

- 日期：2026-12-05
- 范围：`OcrController`、`OcrStructureService` 及其依赖的 OCR 结构化组件
- 测试框架：JUnit 5 + Mockito + Spring Test
- 覆盖率工具：JaCoCo 0.8.12

## 1. 测试范围与隔离方式

| 被测对象 | 测试类 | 外部依赖处理 |
| --- | --- | --- |
| `OcrController` | `OcrControllerTest` | Mock `HuaweiOcrService`、`OcrStructureService`，不触达云 OCR |
| `OcrStructureService` | `OcrStructureServiceRoutingTest` | 纯内存文字块，无外部依赖 |
| `OcrClassifierRegistry` 与四类分类器 | `OcrClassifierRegistryTest` | 独立构造分类器，不启动 Spring |
| `HuaweiOcrService` | `HuaweiOcrServiceTest` | Mock `OcrClient`，不发起网络请求 |
| 清洗/版式/分类/字段抽取 | `OcrHelperEdgeCaseTest` 等 | 纯函数输入，无外部依赖 |
| 鉴权拦截 | `AuthPathExclusionTest` | Mock 用户服务与 JWT |

当前 OCR 流程没有存储服务、缓存组件和备用引擎，因此不存在对应的 Mock 对象；未伪造这些依赖的测试。

## 2. 路由与异常分支覆盖

| 分支 | 测试方法 | 预期 |
| --- | --- | --- |
| 成功路径 | `shouldCallOcrOnceAndPassSameBlocks` | 200；OCR 只调用一次；同一份 blocks 传入结构化服务 |
| 参数校验失败 | `shouldRejectNullFileForStructured`、`shouldRejectEmptyFileForStructured` | 400，提示图片不能为空，不调用服务 |
| 读取文件失败 | `shouldReturn500WhenReadingFileFails` | 500，提示读取图片失败 |
| OCR 引擎异常 | `shouldReturn500WhenOcrEngineFails` | 500，透传引擎错误信息 |
| 结构化解析异常 | `shouldReturn500WhenStructureFails` | 500，透传解析错误信息 |
| 旧接口成功/异常 | `shouldReturnMedicineName`、`shouldReturn500WhenRecognizeReadFails`、`shouldReturn500WhenRecognizeOcrFails` | 与改造前一致 |
| 权限校验失败 | `ocrStructuredRequiresAuthentication` | 无 token 返回 401 |
| DRUG_BOX 路由 | `shouldRouteToDrugBox` | 进入药盒分支，命中 `drug_name` |
| ID_CARD 路由 | `shouldRouteToIdCard` | 进入证件分支，命中 `id_number` |
| RECEIPT 路由 | `shouldRouteToReceipt` | 进入票据分支，命中 `invoice_number` |
| DOCUMENT 路由 | `shouldRouteToDocument` | 进入文档分支，标签含 `TEXT` |
| UNKNOWN 降级 | `shouldFallbackToUnknown` | 保留原文，无业务字段，warning 含 `UNKNOWN_DOCUMENT` |
| documentType=null 防御 | `shouldFallbackWhenDocumentTypeIsNull` | 反射调用私有路由，按 UNKNOWN 处理 |
| 空白/非法 documentType | `shouldRejectBlankOrIllegalDocumentType` | 空串、空白、FOO 均按 UNKNOWN 降级 |
| 分类器异常 | `shouldFallbackWhenClassifierThrows` | 分类器异常被捕获、记录错误日志并降级为 UNKNOWN |
| 注册表未知类型 | `shouldReturnUnknownForUnregisteredType` | 未注册类型返回 UNKNOWN |
| 注册表重复类型 | `shouldRejectDuplicateDocumentType` | 启动/构造时拒绝重复注册 |
| 分类器独立组合 | `shouldSupportIndependentComposition` | 单分类器可独立部署，其他类型降级 |
| 低置信度 | `shouldFlagLowConfidenceBlocks` | 标签 `LOW_CONFIDENCE`，warning `LOW_CONFIDENCE_BLOCK` |
| 必填字段缺失 | `shouldWarnMissingRequiredField` | 标签 `FIELD_INCOMPLETE`，warning 指明缺失字段 |
| 空输入/空行 | `shouldReturnEmptyForBlankInputs`、`shouldHandleBlankStructureText`、`shouldSkipBlankLinesInStructureText` | 不抛异常，返回 `EMPTY_OCR` 或跳过空行 |
| 无坐标文字块 | `shouldHandleBlocksWithoutGeometry` | 仍可分类抽字段，坐标归零 |

## 3. 覆盖率结果

| 类 | 行覆盖 | 分支覆盖 |
| --- | --- | --- |
| `OcrController` | 100.0%（27/27） | 100.0%（8/8） |
| `OcrStructureService` | 100.0%（105/105） | 100.0%（44/44） |
| `OcrClassifierRegistry` | 100.0%（16/16） | 100.0%（10/10） |
| `DrugBoxTypeClassifier` | 100.0%（5/5） | 100.0% |
| `IdCardTypeClassifier` | 100.0%（5/5） | 100.0% |
| `ReceiptTypeClassifier` | 100.0%（5/5） | 100.0% |
| `GeneralDocumentTypeClassifier` | 100.0%（5/5） | 100.0% |
| `OcrDocumentClassifier` | 100.0%（50/50） | 100.0%（28/28） |
| `OcrTextBlock` | 100.0%（16/16） | 100.0%（10/10） |
| `OcrStructuredDocument` | 100.0%（8/8） | 100.0%（12/12） |
| `OcrLayoutAnalyzer` | 100.0%（81/81） | 92.9%（39/42） |
| `OcrFieldExtractor` | 95.7%（201/210） | 71.8%（117/163） |
| `OcrTextCleaner` | 93.2%（82/88） | 88.5%（46/52） |
| `HuaweiOcrService` | 85.0%（113/133） | 68.6%（70/102） |

报告位置：`target/site/jacoco/index.html`；原始数据：`target/site/jacoco/jacoco.csv`。

### 3.1 未覆盖项说明

| 类 | 未覆盖内容 | 原因 |
| --- | --- | --- |
| `HuaweiOcrService` | `client()` 懒加载建连（约 L167-L176） | 测试通过反射注入 Mock 客户端，避免构造真实 SDK 客户端；建连代码不参与结构化路由 |
| `HuaweiOcrService` | `extractMedicineName` 的部分评分/回退分支（约 L192-L271） | 旧版药名识别路径，结构化流程不使用；已覆盖药名成功、空块、无有效药名三类主路径 |
| `OcrFieldExtractor` | 收据日期回退、部分标签回退与空值返回分支 | 属于可选格式与防御性回退，需要更多非标准票据样本才能自然覆盖 |
| `OcrTextCleaner` | `NumberFormatException` 的 3 处 catch（L74-L75、L144-L145、L156-L157） | 正则已保证传入 catch 的是数字，正常输入不可达；为纯防御代码 |
| `OcrLayoutAnalyzer` | 3 个短路分支 | 行合并条件的组合分支，已有同线、跨行、无坐标三类主路径 |

没有为了凑覆盖率而使用反射构造不可达输入或真实网络客户端；这些缺口在报告中保留，便于后续按真实样本补充。

## 4. 关于“超时/备用引擎/存储/缓存”降级

当前实现的实际能力：

- OCR 超时或引擎不可用：适配层不捕获，异常向上传递，Controller 返回 500；**没有自动降级或备用引擎切换**。
- 低置信度：结构化服务打 `LOW_CONFIDENCE` 标签和 `LOW_CONFIDENCE_BLOCK` 警告，**不自动切换引擎**。
- 存储/缓存：OCR 流程不依赖对象存储或缓存组件。

因此测试只验证了“异常正确向上传递”“低置信度正确标记”“无 token 返回 401”，没有为不存在的备用引擎或存储 Mock 编写虚假用例。若需要真正的超时降级与备用引擎，应先补生产实现（客户端工厂注入、超时配置、备用供应商策略），再补对应测试。

## 5. 执行方式

```bash
# 仅跑 OCR 相关测试
mvn -B "-Dtest=OcrControllerTest,OcrStructureServiceRoutingTest,HuaweiOcrServiceTest,OcrHelperEdgeCaseTest,AuthPathExclusionTest,OcrTextCleanerTest,OcrLayoutAnalyzerTest,OcrDocumentClassifierTest,OcrStructuredAccuracyTest,OcrStructuredDocumentJsonTest" test

# 生成覆盖率报告（PowerShell 单行执行）
mvn -B org.jacoco:jacoco-maven-plugin:0.8.12:prepare-agent "-Dtest=OcrControllerTest,OcrStructureServiceRoutingTest,HuaweiOcrServiceTest,OcrHelperEdgeCaseTest,AuthPathExclusionTest,OcrTextCleanerTest,OcrLayoutAnalyzerTest,OcrDocumentClassifierTest,OcrStructuredAccuracyTest,OcrStructuredDocumentJsonTest" -DfailIfNoTests=false test org.jacoco:jacoco-maven-plugin:0.8.12:report
```

测试全部使用内存输入与 Mock，不依赖网络、数据库、对象存储或真实 OCR 账号，可重复执行。

## 6. 测试命名规范

- 方法名统一 `should<预期行为><条件>`，如 `shouldFallbackToUnknown`。
- 每个方法配 `@DisplayName`，描述业务场景。
- 关键用例使用 Javadoc 固定四段：场景、前置条件、输入参数、预期结果。
- 一个方法只验证一个场景，异常与正常路径分开。