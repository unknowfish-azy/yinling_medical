# 药物图片素材库规范

- 版本：v1.1
- 建立时间：2026-12-07
- 最近更新：2026-12-08
- 维护责任：项目组（素材采集与授权复核）
- 数据来源：Wikimedia Commons（https://commons.wikimedia.org）
- 覆盖范围：`DrugCatalog` 中全部 72 款药物

## 1. 目的与范围

为网站「用药知识库」及后续智能体药物介绍提供**可合规使用**的药物图片素材，建立
「药物通用名 → 图片 → 授权信息」的标准化映射，满足：

1. 图片清晰、与药物本身对应；
2. 来源可追溯、授权可证明；
3. 结构标准化，供前端与智能体直接消费。

本库**不收录**来源不明、带水印、版权保留或仅声明合理使用（fair use）的图片。
无法获取合规图片的药物保留条目并标记 `status=missing`，由后续人工兜底补充。

## 2. 目录结构

```
src/main/resources/static/drug-assets/
├── manifest.json              # 映射清单（唯一数据源）
└── images/                    # 图片文件，按 slug 命名
    ├── aspirin.jpg
    ├── warfarin.jpg
    └── ...
docs/drug-assets/
├── README.md                  # 本规范
└── 待补充清单.md              # status != ok 的药物清单
```

- 图片随静态资源自动对外提供：`/drug-assets/manifest.json`、`/drug-assets/images/<slug>.<ext>`
- 图片**不入库**到应用配置或数据库，避免与业务数据耦合

## 3. 命名规则

| 项 | 规则 | 示例 |
| --- | --- | --- |
| 文件名 | `<slug>.<ext>`，slug 取自 `scripts/tools/drug_en_names.csv` | `metoprolol.jpg` |
| slug | 英文通用名小写，空格与斜杠转 `-` | `isosorbide-mononitrate`、`sodium-valproate` |
| 扩展名 | 与源文件 MIME 一致（jpg/png/webp/svg） | `.jpg` |
| 通用名 | 与 `DrugCatalog` 中的 `ingredient` 完全一致 | `阿司匹林` |
| 目录 | 统一置于 `images/`，不使用子分类 | — |

## 4. manifest.json 结构

```json
{
  "schemaVersion": "1.0",
  "updatedAt": "2026-12-07T...",
  "source": "Wikimedia Commons",
  "licensePolicy": "仅收录自由授权（CC0/CC BY/CC BY-SA/GFDL/PD），逐条记录授权与作者",
  "verified": false,
  "total": 72,
  "available": 72,
  "missing": 0,
  "items": [
    {
      "ingredient": "阿司匹林",
      "en": "Aspirin",
      "slug": "aspirin",
      "status": "ok",
      "image": "/drug-assets/images/aspirin.jpg",
      "sourceUrl": "https://commons.wikimedia.org/wiki/File:...",
      "fileUrl": "https://upload.wikimedia.org/...",
      "license": "CC BY-SA 4.0",
      "author": "...",
      "credit": "...",
      "width": 800,
      "height": 600,
      "sizeBytes": 147456,
      "verified": false,
      "sourceTitle": "File:Aspirin tablets.jpg"
    }
  ]
}
```

### 字段说明

| 字段 | 必填 | 说明 |
| --- | --- | --- |
| `ingredient` | 是 | 中文通用名，须与 `DrugCatalog` 一致，作为匹配主键 |
| `en` | 是 | 英文通用名，用于检索与人工核对 |
| `slug` | 是 | 文件名主体 |
| `status` | 是 | `ok` / `missing` / `failed` |
| `image` | `ok` 时必填 | 站点内可访问路径；缺失时为 `null` |
| `sourceUrl` | 建议 | Commons 文件页，便于复核授权 |
| `fileUrl` | 建议 | 原始文件地址 |
| `license` | `ok` 时必填 | 授权标识，须为自由授权 |
| `author` / `credit` | 建议 | 作者与署名信息，用于页脚署名 |
| `width` / `height` / `sizeBytes` | 建议 | 规格信息 |
| `verified` | 是 | 是否已人工复核（默认 `false`） |
| `kind` | 否 | 图片类型：`制剂照片` / `化学结构式`；缺制剂图时以结构式补充 |
| `reason` | 缺失时 | 未命中原因 |
| `summary` / `indications` / `usage` / `risks` | 否 | **预留扩展位**：供智能体后续写入药物详解 |

### 预留扩展位约定（智能体内容接入）

`items[]` 预留以下可选字段，供后续智能体为每个药物生成详解后写入，前端与接口无需改造即可展示：

| 字段 | 类型 | 用途 |
| --- | --- | --- |
| `summary` | string | 一句话概述 |
| `indications` | string[] | 适应证 |
| `usage` | string | 用法用量要点 |
| `risks` | string[] | 主要风险与禁忌 |
| `evidenceLevel` | string | 证据等级（A/B/C，见知识证据分级） |
| `reviewedBy` | string | 内容复核人 |
| `updatedAt` | string | 内容更新时间 |

写入扩展字段时**不得修改** `ingredient`、`slug`、`image`、`license` 等素材溯源字段。

## 5. 前端接入

```js
// 1) 读取映射（静态资源，无需鉴权）
const manifest = await fetch('/drug-assets/manifest.json').then(r => r.json())
const byIngredient = new Map(manifest.items.map(i => [i.ingredient, i]))

// 2) 渲染时匹配；缺失时显示占位
const item = byIngredient.get(drug.ingredient)
const src = item?.status === 'ok' ? item.image : '/drug-assets/images/placeholder.svg'
```

- 匹配失败或 `status != ok` 时必须回退占位图，不得请求外部图片域名
- 图片建议加 `loading="lazy"` 与 `alt="<通用名> 药品图片"`

## 6. 智能体接入

智能体可通过同一清单按 `ingredient` 检索药物素材与授权信息，并在生成详解时：

1. 读取 `license`/`author`，在回答中保留署名提示；
2. 写入 `summary`/`indications`/`usage`/`risks` 等预留字段；
3. 更新 `updatedAt` 与 `reviewedBy`，并将 `verified` 置为 `true` 前须经人工复核。

接口约定：

| 用途 | 方式 |
| --- | --- |
| 读取全量映射 | `GET /drug-assets/manifest.json` |
| 读取单张图片 | `GET /drug-assets/images/<slug>.<ext>` |
| 写入详解 | 修改 manifest 对应 `items[]` 后提交，禁止改动溯源字段 |

## 7. 采集与补充流程

```bash
# 全量采集（仅自由授权来源）
python scripts/tools/fetch_drug_images.py

# 对未命中项换词重试
python scripts/tools/fetch_drug_images.py --retry-missing

# 仅探测不下载
python scripts/tools/fetch_drug_images.py --dry-run
```

人工兜底步骤：

1. 在 `docs/drug-assets/待补充清单.md` 中认领药物；
2. 提供自由授权来源链接与授权证明（或项目组自摄）；
3. 按命名规则放入 `images/`，更新 manifest 条目并设 `verified=true`；
4. 在清单中标记完成。

缺制剂照片时，可用 Wikimedia Commons 上的化学结构式（2D skeletal / structure）补充，
在条目 `kind` 记为 `化学结构式`，授权与溯源字段照常填写。

## 8. 合规声明

- 所有已收录图片均来自 Wikimedia Commons 且经授权字段过滤，**逐条记录授权与作者**；
- 采集脚本拒绝 fair use、non-free、版权保留等结果；
- 图片仅用于本站药物科普展示，不用于任何商业再分发；
- `verified=false` 表示尚未人工复核，不得作为最终对外材料批量引用；
- 若权利人对已收录图片提出异议，应即时下架并替换为占位图。
