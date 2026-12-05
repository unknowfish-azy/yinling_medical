# OCR 结构化识别接口文档

- 版本：1.0
- 日期：2026-12-05
- 适用模块：`OcrController`、`HuaweiOcrService`、`OcrStructureService`
- 兼容性：原 `POST /api/ocr` 保持不变，新能力通过 `POST /api/ocr/structured` 提供

## 1. 接口

```http
POST /api/ocr/structured
Content-Type: multipart/form-data
Authorization: Bearer <token>
```

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `file` | file | 是 | 图片文件，建议 JPG/PNG，单张不超过 5MB |

生产环境经 Nginx 前缀访问时路径为 `/backend/api/ocr/structured`。

## 2. 响应结构

```json
{
  "code": 0,
  "message": "ok",
  "data": {
    "version": "1.0",
    "documentType": "DRUG_BOX",
    "documentTypeConfidence": 0.86,
    "imageWidth": 1200,
    "imageHeight": 1600,
    "blocks": [
      {
        "id": 0,
        "text": "药品名称:苯磺酸氨氯地平片",
        "confidence": 0.98,
        "x": 120,
        "y": 200,
        "width": 360,
        "height": 28,
        "polygon": [[120, 200], [480, 200], [480, 228], [120, 228]],
        "lineIndex": 0,
        "paragraphIndex": 0
      }
    ],
    "lines": [
      {
        "index": 0,
        "text": "药品名称:苯磺酸氨氯地平片",
        "confidence": 0.98,
        "x": 120,
        "y": 200,
        "width": 360,
        "height": 28,
        "blockIds": [0]
      }
    ],
    "paragraphs": [
      {
        "index": 0,
        "text": "药品名称:苯磺酸氨氯地平片\n国药准字H20051234",
        "x": 120,
        "y": 200,
        "width": 360,
        "height": 80,
        "lineIndexes": [0, 1]
      }
    ],
    "fields": [
      {
        "key": "drug_name",
        "label": "药品名称",
        "value": "药品名称：苯磺酸氨氯地平片",
        "normalizedValue": "苯磺酸氨氯地平片",
        "confidence": 0.95,
        "sourceBlockIds": [0],
        "x": 120,
        "y": 200,
        "width": 360,
        "height": 28
      }
    ],
    "tags": ["DRUG_BOX", "MEDICATION"],
    "warnings": []
  }
}
```

## 3. 字段说明

### 3.1 文档类型

| 值 | 含义 | 典型字段 |
| --- | --- | --- |
| `DRUG_BOX` | 药盒/说明书 | 药品名称、规格、批准文号、生产企业、有效期、批号、用法用量 |
| `ID_CARD` | 身份证件 | 姓名、性别、民族、出生日期、住址、身份证号、签发机关、有效期限 |
| `RECEIPT` | 票据/发票 | 发票代码、发票号码、开票日期、购买方、销售方、价税合计、税号 |
| `DOCUMENT` | 普通文档 | 标题、日期、签字/盖章、段落 |
| `UNKNOWN` | 证据不足，未强行归类 | 仅保留原文与版式 |

### 3.2 通用结构

| 字段 | 说明 |
| --- | --- |
| `blocks` | OCR 文字块，保留四点 `polygon`、外接框、置信度与所属行列 |
| `lines` | 按纵坐标聚合后的文字行，`blockIds` 指回 `blocks[].id` |
| `paragraphs` | 按行间距分段，`lineIndexes` 指回 `lines[].index` |
| `fields` | 关键字段，含原文 `value` 与归一化 `normalizedValue`，坐标指向所在行 |
| `tags` | 类型标签与质量标签：`MEDICATION/IDENTITY/FINANCE/TEXT`、`LOW_CONFIDENCE`、`MULTI_PARAGRAPH`、`FIELD_INCOMPLETE` |
| `warnings` | 质量提示，见下方错误与警告 |

### 3.3 置信度

- 取值 0.00–1.00，两位小数。
- 块置信度来自华为云 OCR；字段置信度由所在行置信度与规则强度共同决定。
- 规则强匹配（批准文号、身份证号、金额等）置信度不低于 0.90；启发式匹配不高于 0.85。
- `confidence` 只表示文本/字段识别可靠度，不代表医学判断。

## 4. 错误与警告

| 场景 | HTTP | 返回 |
| --- | --- | --- |
| 未登录或 token 失效 | 401 | 统一鉴权失败 |
| 文件为空 | 400 | `图片不能为空` |
| 未配置华为云 AK/SK/ProjectId | 500 | `未配置 huawei.cloud.ak / sk / project-id` |
| 云 OCR 超时或 5xx | 500 | `OCR 服务返回异常: HTTP xxx` |
| 图片无可识别文字 | 200 | `warnings: ["EMPTY_OCR"]` |
| 无法归类 | 200 | `documentType=UNKNOWN`，`warnings: ["UNKNOWN_DOCUMENT"]` |
| 存在低置信度块 | 200 | `warnings: ["LOW_CONFIDENCE_BLOCK"]` |
| 必填字段缺失 | 200 | `warnings: ["MISSING_REQUIRED_FIELD:drug_name"]` 等 |

必填字段：药盒 `drug_name`、证件 `id_number`、票据 `invoice_number`；文档不设必填。

## 5. 调用示例

```bash
BASE="https://your-domain/backend"
TOKEN="<登录返回的 token>"

curl -sS -X POST "$BASE/api/ocr/structured" \
  -H "Authorization: Bearer $TOKEN" \
  -F "file=@/path/to/medicine-box.jpg" | python3 -m json.tool
```

## 6. 集成说明

1. 前端先展示 `blocks` 的坐标框与 `fields` 的置信度；低于 0.75 的字段高亮为“需人工确认”。
2. 人工修正字段后，以 `sourceBlockIds` 定位原文，保留修正前后值用于审计。
3. 结构化结果只是草稿，不得直接启用用药计划；计划创建仍走现有 `createIfAbsent` 与二次确认。
4. 原 `POST /api/ocr` 仅返回文字，历史调用方无需改动；新页面建议直接使用结构化接口。

## 7. 测试与准确率

```bash
mvn -B "-Dtest=OcrTextCleanerTest,OcrLayoutAnalyzerTest,OcrDocumentClassifierTest,OcrStructuredAccuracyTest,OcrStructuredDocumentJsonTest" test
```

当前结果：13 条测试全部通过；四类标注样本 24 个字段全部命中，字段级准确率 100%，满足 ≥95% 的验收要求。

说明：该准确率来自离线标注集，不代表真实照片的最终效果。真实药盒/证件/票据需另建评测集，按字段统计准确率与低置信度召回率。