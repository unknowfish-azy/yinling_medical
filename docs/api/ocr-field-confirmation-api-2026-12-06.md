# OCR 字段确认与药品标准化接口文档

- 版本：1.0
- 日期：2026-12-06
- 适用模块：`OcrRecognitionController`、`MedicationStandardizationController`、`OcrRecognitionService`、`DrugStandardizationService`
- 兼容性：`POST /api/ocr` 与 `POST /api/ocr/structured` 均保持不变；本文接口为新增能力

## 1. 设计边界

1. OCR 识别成功只代表图片中读到了文字，**不等于药品身份已核验，也不等于有效医嘱**。
2. 低置信度字段 100% 进入待确认状态；确认前不得用于创建或启用用药计划。
3. 人工确认保留原值、归一值、修正值、操作人、时间与备注；已确认字段不可就地覆盖。
4. 药品标准化只在命中药品主数据或内置词典时返回 `STANDARDIZED`，未命中返回 `UNSTANDARDIZED`，不猜通用名。
5. 确认动作写入审计日志（`ocr.field.confirm`），审计详情只记录数量，不记录完整处方内容。

## 2. 上传并落库识别任务

```http
POST /api/ocr/recognize
Content-Type: multipart/form-data
Authorization: Bearer <token>
```

| 参数 | 类型 | 必填 | 说明 |
| --- | --- | --- | --- |
| `file` | file | 是 | 药盒/说明书/处方图片，建议 JPG/PNG，单张不超过 10MB |
| `elderId` | long | 是 | 关联老人；老人本人或已绑定家属可调用 |

响应：

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "recognition": {
      "recognitionId": "OCR-20261206-a1b2c3d4",
      "elderId": 12,
      "documentType": "DRUG_BOX",
      "documentTypeConfidence": 0.86,
      "imageWidth": 1200,
      "imageHeight": 1600,
      "blockCount": 18,
      "warningText": "MISSING_REQUIRED_FIELD:drug_name",
      "reviewStatus": "PENDING_REVIEW",
      "createdRole": "family",
      "createdAt": "2026-12-06 10:00:00"
    },
    "fields": [
      {
        "fieldKey": "drug_name",
        "fieldLabel": "药品名称",
        "rawValue": "药品名称:苯磺酸氨氯地平片",
        "normalizedValue": "苯磺酸氨氯地平片",
        "confidence": 0.62,
        "sourceBlockIds": "0,1",
        "regionX": 120,
        "regionY": 200,
        "regionWidth": 360,
        "regionHeight": 28,
        "status": "PENDING",
        "requiresReview": true,
        "standardizedName": "苯磺酸氨氯地平",
        "ingredient": "氨氯地平",
        "standardizationStatus": "STANDARDIZED"
      }
    ]
  }
}
```

### 字段状态

| 状态 | 含义 |
| --- | --- |
| `AUTO_ACCEPTED` | 置信度达到 `auto-accept`，不强制复核，但仍需用户显式提交确认 |
| `PENDING` | 置信度低于 `auto-accept`，必须人工确认 |
| `CONFIRMED` | 人工确认，值与 OCR 归一值一致 |
| `CORRECTED` | 人工修正，值与 OCR 归一值不同 |
| `REJECTED` | 人工判定该字段不可用 |

### 识别任务状态

| 状态 | 含义 |
| --- | --- |
| `AUTO_ACCEPTED` | 全部字段高置信度，尚未人工提交确认 |
| `PENDING_REVIEW` | 存在待确认字段，进入队列 |
| `CONFIRMED` | 所有字段已完成确认/修正/驳回 |
| `EMPTY` | 未识别到任何字段 |

### 阈值配置

```yaml
care:
  ocr:
    confidence:
      auto-accept: ${CARE_OCR_CONFIDENCE_AUTO_ACCEPT:0.90}
      review: ${CARE_OCR_CONFIDENCE_REVIEW:0.75}
```

当前实现以 `auto-accept` 作为"是否强制复核"的分界；`review` 预留给后续分级提示。阈值非法（<0、>1 或 auto-accept < review）时回退默认值。

## 3. 识别任务详情

```http
GET /api/ocr/recognitions/{recognitionId}
```

返回结构同上传接口的 `data`。老人本人只能读取自己的任务，家属只能读取已绑定老人的任务。

## 4. 待确认队列

```http
GET /api/ocr/recognitions/pending?elderId={elderId}
```

只返回 `reviewStatus = PENDING_REVIEW` 的任务，按创建时间倒序。

## 5. 逐字段确认

```http
POST /api/ocr/recognitions/{recognitionId}/confirm
Content-Type: application/json
Authorization: Bearer <token>
```

请求体为数组，每个字段一条：

```json
[
  {
    "fieldKey": "drug_name",
    "correctedValue": "络活喜",
    "reject": false,
    "remark": "按药盒实物修正"
  },
  {
    "fieldKey": "approval_number",
    "correctedValue": "",
    "reject": true,
    "remark": "图片遮挡无法确认"
  }
]
```

| 字段 | 说明 |
| --- | --- |
| `fieldKey` | 必填，必须存在于该识别任务 |
| `correctedValue` | 为空表示接受 OCR 归一值；非空时与归一值不同则记为 `CORRECTED` |
| `reject` | 为 `true` 时驳回该字段，清空标准化结果 |
| `remark` | 可选，最长 255 字符 |

约束：

- 重复提交相同结论视为幂等，不重复写库；
- 已确认字段提交**不同**结论时返回业务错误，需新建识别任务；
- 提交后若仍有 `PENDING` 字段，任务保持 `PENDING_REVIEW`；全部字段已决则变为 `CONFIRMED`。

## 6. 药品名称标准化

```http
POST /api/medications/normalize
Content-Type: application/json

{ "name": "苯磺酸氨氯地平片" }
```

响应：

```json
{
  "code": 0,
  "message": "success",
  "data": {
    "status": "STANDARDIZED",
    "query": "苯磺酸氨氯地平片",
    "source": "DRUG_MASTER",
    "drugId": 3,
    "genericName": "苯磺酸氨氯地平",
    "ingredient": "氨氯地平",
    "criticality": "L2"
  }
}
```

| 来源 | 含义 |
| --- | --- |
| `DRUG_MASTER` | 命中 `drug` 药品主数据（通用名/成分/别名归一后完全相等） |
| `BUILTIN_CATALOG` | 命中内置药品词典 |
| `NONE` | 未命中，`status = UNSTANDARDIZED` |

## 7. 错误语义

| 场景 | 返回 |
| --- | --- |
| 未登录 / 令牌失效 | HTTP 401 |
| 未绑定老人或老人访问他人数据 | HTTP 403 或 `code = 1` |
| 图片为空 | HTTP 400 |
| 识别任务不存在 | `code = 1`，`message = 识别任务不存在` |
| 已确认字段被改写 | `code = 1`，提示新建识别任务 |
| OCR 服务异常 | HTTP 500，不泄露上游细节 |

## 8. 明确不做

1. 不在本接口内创建、启用或修改用药计划。
2. 不把 OCR 原始图片通过公开 URL 暴露。
3. 不用相似度算法为未命中药品编造通用名。
4. 不把 `AUTO_ACCEPTED` 等同于"已核验药品事实"。