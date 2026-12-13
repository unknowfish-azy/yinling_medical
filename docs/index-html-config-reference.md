# `index.html` 可配置参数参考文档

> 项目：灵犀守护（银铃药守）· 仓库 `E:\ICT\Medical`
> 对象：家属端入口页 `index.html` 的全部对外可配置参数
> 配套文档：[index-html-delivery-guide.md](file:///E:/ICT/Medical/docs/index-html-delivery-guide.md)（配置说明 / 环境依赖 / 运行验证 / 交付标准）
> 编写日期：2026-12-13

---

## 1. 文档说明

### 1.1 适用对象

| 实体 | 路径 | 角色 |
| --- | --- | --- |
| 源码模板（配置入口） | [ylysh-web/index.html](file:///E:/ICT/Medical/ylysh-web/index.html) | 手工修改此处，构建后生效 |
| 构建产物（对外服务） | [src/main/resources/static/index.html](file:///E:/ICT/Medical/src/main/resources/static/index.html) | 由 `npm run build` 生成，**不可手工改** |

### 1.2 参数分类

- **A. 源码可配参数**：直接写在源码模板中，共 20 项，可手工修改。
- **B. 构建注入参数**：源码模板中不存在，由 Vite 在构建时注入产物，共 5 项，**不可手工修改**（改源码模板无效，会被覆盖）。

### 1.3 默认值约定

- **项目默认值**：仓库当前实际取值。
- **标准默认行为**：未配置时浏览器 / HTML 规范的默认处理方式。
- 两者可能不同（如 `viewport-fit` 项目设为 `cover`，标准默认 `auto`）。

### 1.4 重要约束

- 产物中带哈希的资源名（如 `index-CONeIr1D.js`）随构建变化，任何手工改动会在下次构建被覆盖。
- 所有静态资源路径必须使用根绝对路径 `/assets/...`（见 delivery-guide 2.2）。
- `index.html` 中**不存在**全局变量、配置对象、`data-*` 属性与内联初始化脚本（见第 5 节）。

---

## 2. 参数速查表

下表为全部 25 个参数的速查索引，详细取值与说明见第 3 节。

| 序号 | 参数名称 | 所属模块 | 类型 | 项目默认值 | 作用简述 |
| --- | --- | --- | --- | --- | --- |
| 1 | `lang` | 文档与语言 | 字符串（BCP 47） | `zh-CN` | 文档主语言 |
| 2 | `charset` | 字符编码 | 字符串（编码名） | `UTF-8` | 文档编码 |
| 3 | `viewport.width` | 视口与响应式 | 整数 / `device-width` | `device-width` | 布局视口宽度 |
| 4 | `viewport.initial-scale` | 视口与响应式 | 数值（≥0） | `1.0` | 初始缩放 |
| 5 | `viewport.viewport-fit` | 视口与响应式 | 枚举 | `cover` | 刘海区延伸 |
| 6 | `theme-color` | 主题与配色 | CSS 颜色 | `#f2f2f7` | 工具栏/PWA 主题色 |
| 7 | `color-scheme` | 主题与配色 | 枚举组合 | `light dark` | 支持的颜色方案 |
| 8 | `description` | SEO 与描述 | 文本 | 平台描述文本 | 搜索/分享描述 |
| 9 | `title` | SEO 与描述 | 文本 | `灵犀守护 · 家属看板` | 标签页/SEO 标题 |
| 10 | `manifest.href` | PWA 与移动 Web App | URL | `/assets/manifest.webmanifest` | 关联 PWA 清单 |
| 11 | `icon.type` | PWA 与移动 Web App | MIME | `image/png` | 图标 MIME |
| 12 | `icon.href` | PWA 与移动 Web App | URL | `/assets/icons/icon-192.png` | 标签图标 |
| 13 | `apple-touch-icon.href` | PWA 与移动 Web App | URL | `/assets/icons/icon-192.png` | iOS 主屏图标 |
| 14 | `apple-mobile-web-app-capable` | PWA 与移动 Web App | 枚举 | `yes` | iOS 全屏开关 |
| 15 | `mobile-web-app-capable` | PWA 与移动 Web App | 枚举 | `yes` | Android 全屏开关 |
| 16 | `apple-mobile-web-app-title` | PWA 与移动 Web App | 文本 | `灵犀守护` | iOS 主屏名称 |
| 17 | `apple-mobile-web-app-status-bar-style` | PWA 与移动 Web App | 枚举 | `default` | iOS 状态栏样式 |
| 18 | `script.type` | 资源加载 | MIME/模块标识 | `module` | 入口加载方式 |
| 19 | `script.src` | 资源加载 | URL | 源码 `/src/main.js`；产物 `/assets/index-CONeIr1D.js` | 应用入口 |
| 20 | `#app`（挂载点 id） | 应用挂载 | DOM id | `app` | Vue 挂载目标 |
| 21 | `script.crossorigin` | 构建注入 | CORS 枚举 | 产物注入 `anonymous` | 模块 CORS 模式 |
| 22 | `modulepreload.crossorigin` | 构建注入 | CORS 枚举 | 产物注入 `anonymous` | 预加载 CORS 模式 |
| 23 | `modulepreload.href` | 构建注入 | URL | 构建生成（`vue-*.js`、`element-plus-*.js`） | 框架分包预加载 |
| 24 | `stylesheet.crossorigin` | 构建注入 | CORS 枚举 | 产物注入 `anonymous` | 样式 CORS 模式 |
| 25 | `stylesheet.href` | 构建注入 | URL | 构建生成（`element-plus-*.css`、`index-*.css`） | 样式文件 |

---

## 3. 完整参数表（按模块）

### 3.1 文档与语言模块

| 参数名称 | 类型 | 合法取值范围 | 项目默认值 | 默认行为 / 作用 | 注意事项 |
| --- | --- | --- | --- | --- | --- |
| `lang`（`<html lang>`） | 字符串（BCP 47） | `zh-CN`、`zh`、`en-US` 等合法标签；非法值浏览器回退 | `zh-CN` | 声明文档主语言，影响翻译提示、读屏发音、字体回退；未配置时按内容与系统语言推断 | 多语言站点按需切换；本项目固定中文 |

### 3.2 字符编码模块

| 参数名称 | 类型 | 合法取值范围 | 项目默认值 | 默认行为 / 作用 | 注意事项 |
| --- | --- | --- | --- | --- | --- |
| `charset`（`<meta charset>`） | 字符串（编码名） | `UTF-8`（推荐）、`UTF-16`、`GBK` 等 | `UTF-8` | 声明文档编码；未配置且服务端未发 `charset` 头时按 `windows-1252` 解码 | 须与真实编码一致，否则中文乱码 |

### 3.3 视口与响应式模块

| 参数名称 | 类型 | 合法取值范围 | 项目默认值 | 默认行为 / 作用 | 注意事项 |
| --- | --- | --- | --- | --- | --- |
| `viewport.width` | 整数 / `device-width` | `device-width` 或正整数像素 | `device-width` | 布局视口宽度；未配置 viewport 时移动端按约 980px 渲染（页面缩小） | 设固定像素会导致小屏横向滚动 / 大屏留白 |
| `viewport.initial-scale` | 数值 | ≥ 0，常用 `1.0`（规范 0.1–10） | `1.0` | 首屏初始缩放；未配置默认 1 | >1 放大首屏，<1 缩小首屏 |
| `viewport.viewport-fit` | 枚举 | `cover` / `contain` / `auto` | `cover` | 控制内容是否延伸进刘海区，配合 `env(safe-area-inset-*)`；标准默认 `auto` | `contain` 在刘海屏留黑边；缺失则安全区变量为 0 |

> **适老化约束**：不得添加 `user-scalable=no` 或 `maximum-scale=1`，否则老人无法放大字体。

### 3.4 主题与配色模块

| 参数名称 | 类型 | 合法取值范围 | 项目默认值 | 默认行为 / 作用 | 注意事项 |
| --- | --- | --- | --- | --- | --- |
| `theme-color` | CSS 颜色值 | `#rgb`、`#rrggbb`、`rgba()`、颜色关键字 | `#f2f2f7` | 浏览器工具栏 / PWA 标题栏颜色；未配置用浏览器默认色 | 须与 `manifest.webmanifest` 的 `theme_color` 一致 |
| `color-scheme` | 枚举组合 | `light` / `dark` / `light dark`（可加 `only` 前缀） | `light dark` | 声明支持的颜色方案，影响控件/滚动条；未配置默认 `normal` | 声明 `dark` 但样式未适配会对比度过低 |

### 3.5 SEO 与描述模块

| 参数名称 | 类型 | 合法取值范围 | 项目默认值 | 默认行为 / 作用 | 注意事项 |
| --- | --- | --- | --- | --- | --- |
| `description` | 文本 | 建议 50–160 字 | `灵犀守护：面向全人群、全场景的多模态 AI 健康照护与用药安全平台` | 搜索结果摘要、分享卡片描述；未配置则无描述 | 过长截断、过短信息不足；不影响功能 |
| `title`（`<title>`） | 文本 | 任意，建议 ≤ 60 字 | `灵犀守护 · 家属看板` | 标签页标题、书签、SEO 标题；未配置显示 URL/文件名 | 构建产物验收标志（见 delivery-guide 4.7） |

### 3.6 PWA 与移动 Web App 模块

| 参数名称 | 类型 | 合法取值范围 | 项目默认值 | 默认行为 / 作用 | 注意事项 |
| --- | --- | --- | --- | --- | --- |
| `manifest.href`（`<link rel="manifest">`） | URL | 站内绝对/相对路径，指向 JSON | `/assets/manifest.webmanifest` | 关联 PWA 清单；未配置则不触发安装 | 必须根绝对路径，否则子路由下可能 404 |
| `icon.type` | MIME | `image/png`、`image/svg+xml` 等 | `image/png` | 声明图标格式 | 与实际格式不符可能不显示 |
| `icon.href` | URL | 图片路径，建议 192/512 | `/assets/icons/icon-192.png` | 标签页图标、PWA 图标 | 路径错误导致 404 |
| `apple-touch-icon.href` | URL | 图片路径，建议 180×180 PNG | `/assets/icons/icon-192.png` | iOS「添加到主屏」图标 | 尺寸过小会模糊 |
| `apple-mobile-web-app-capable` | 枚举 | `yes` / `no` | `yes` | iOS 独立全屏模式；未配置默认 `no` | 设 `no` 保留 Safari 工具栏 |
| `mobile-web-app-capable` | 枚举 | `yes` / `no` | `yes` | Android Chrome 全屏；未配置默认 `no` | 设 `no` 保留浏览器 UI |
| `apple-mobile-web-app-title` | 文本 | 建议 ≤ 12 字 | `灵犀守护` | iOS 主屏图标名称 | 过长被系统截断 |
| `apple-mobile-web-app-status-bar-style` | 枚举 | `default` / `black` / `black-translucent` | `default` | iOS 状态栏样式；未配置默认 `default` | `black-translucent` 需额外留白 |

### 3.7 资源加载模块（源码可配）

| 参数名称 | 类型 | 合法取值范围 | 项目默认值 | 默认行为 / 作用 | 注意事项 |
| --- | --- | --- | --- | --- | --- |
| `script.type`（入口 `<script>`） | MIME / 模块标识 | `module` / `text/javascript` / 空 | `module` | 以 ES Module 加载，支持 `import`；未配置按经典脚本解析 | 改经典脚本会导致 `import` 语法报错、白屏 |
| `script.src` | URL | 模块文件路径 | 源码态 `/src/main.js`；产物态 `/assets/index-CONeIr1D.js`（哈希随构建变化） | 应用入口脚本 | 路径错误白屏；产物态手改会被构建覆盖 |

### 3.8 应用挂载模块

| 参数名称 | 类型 | 合法取值范围 | 项目默认值 | 默认行为 / 作用 | 注意事项 |
| --- | --- | --- | --- | --- | --- |
| `#app`（`<div id="app">`） | DOM id | 文档内唯一 id | `app` | Vue 挂载目标（`app.mount('#app')`） | **不可修改**；与 [main.js](file:///E:/ICT/Medical/ylysh-web/src/main.js) 选择器不一致会白屏 |

### 3.9 构建注入模块（不可手工修改）

| 参数名称 | 类型 | 合法取值范围 | 项目默认值 | 默认行为 / 作用 | 注意事项 |
| --- | --- | --- | --- | --- | --- |
| `script.crossorigin` | CORS 枚举 | `anonymous` / `use-credentials` / 空 | 产物注入 `anonymous`（即 `crossorigin`） | 跨域加载模块的 CORS 模式 | 跨域部署缺失可能加载失败；源码态无此属性 |
| `modulepreload.crossorigin` | CORS 枚举 | 同上 | 产物注入 `anonymous` | 预加载分包的 CORS 模式 | 由 Vite 生成 |
| `modulepreload.href` | URL | 构建生成的分包路径 | `/assets/vue-*.js`、`/assets/element-plus-*.js` | 提前拉取框架分包，加速首屏 | 手改哈希会 404 |
| `stylesheet.crossorigin` | CORS 枚举 | 同上 | 产物注入 `anonymous` | 样式 CORS 模式 | 由 Vite 生成 |
| `stylesheet.href` | URL | 构建生成的样式路径 | `/assets/element-plus-*.css`、`/assets/index-*.css` | 加载框架与业务样式 | 顺序错误可能样式覆盖异常；哈希错误样式丢失 |

### 3.10 参数使用示例（按模块）

#### 文档与语言 / 字符编码

```html
<html lang="zh-CN">
  <head>
    <meta charset="UTF-8" />
```

#### 视口与响应式

```html
<!-- 默认：宽度自适应、初始缩放 1、延伸到刘海区 -->
<meta name="viewport" content="width=device-width, initial-scale=1.0, viewport-fit=cover" />
```

#### 主题与配色

```html
<meta name="theme-color" content="#f2f2f7" />
<meta name="color-scheme" content="light dark" />
```

#### SEO 与描述

```html
<meta name="description" content="灵犀守护：面向全人群、全场景的多模态 AI 健康照护与用药安全平台" />
<title>灵犀守护 · 家属看板</title>
```

#### PWA 与移动 Web App

```html
<link rel="manifest" href="/assets/manifest.webmanifest" />
<link rel="icon" type="image/png" href="/assets/icons/icon-192.png" />
<link rel="apple-touch-icon" href="/assets/icons/icon-192.png" />
<meta name="apple-mobile-web-app-capable" content="yes" />
<meta name="mobile-web-app-capable" content="yes" />
<meta name="apple-mobile-web-app-title" content="灵犀守护" />
<meta name="apple-mobile-web-app-status-bar-style" content="default" />
```

#### 资源加载（源码态）

```html
<script type="module" src="/src/main.js"></script>
```

#### 资源加载（构建产物态，自动生成，勿手改）

```html
<script type="module" crossorigin src="/assets/index-CONeIr1D.js"></script>
<link rel="modulepreload" crossorigin href="/assets/vue-Q-IvORPk.js">
<link rel="modulepreload" crossorigin href="/assets/element-plus-CrNAFmSw.js">
<link rel="stylesheet" crossorigin href="/assets/element-plus-CM6NoYC6.css">
<link rel="stylesheet" crossorigin href="/assets/index-CspeuyS8.css">
```

#### 应用挂载

```html
<body>
  <div id="app"></div>
</body>
```

#### 完整 `<head>` 参考（源码模板）

```html
<!DOCTYPE html>
<html lang="zh-CN">
  <head>
    <meta charset="UTF-8" />
    <meta name="viewport" content="width=device-width, initial-scale=1.0, viewport-fit=cover" />
    <meta name="theme-color" content="#f2f2f7" />
    <meta name="color-scheme" content="light dark" />
    <meta name="description" content="灵犀守护：面向全人群、全场景的多模态 AI 健康照护与用药安全平台" />
    <link rel="manifest" href="/assets/manifest.webmanifest" />
    <link rel="icon" type="image/png" href="/assets/icons/icon-192.png" />
    <link rel="apple-touch-icon" href="/assets/icons/icon-192.png" />
    <meta name="apple-mobile-web-app-capable" content="yes" />
    <meta name="mobile-web-app-capable" content="yes" />
    <meta name="apple-mobile-web-app-title" content="灵犀守护" />
    <meta name="apple-mobile-web-app-status-bar-style" content="default" />
    <title>灵犀守护 · 家属看板</title>
    <script type="module" src="/src/main.js"></script>
  </head>
  <body>
    <div id="app"></div>
  </body>
</html>
```

> 示例中产物态哈希仅为当前构建值，实际以构建结果为准。

---

## 4. 特殊参数使用说明

| 参数 | 特殊场景 / 依赖关系 | 使用说明 |
| --- | --- | --- |
| `viewport.viewport-fit=cover` | 依赖 CSS `env(safe-area-inset-*)` | 启用后须在样式中使用安全区变量，否则刘海屏内容被遮挡 |
| `theme-color` | 依赖 `manifest.webmanifest` 的 `theme_color` | 两处应保持一致，避免工具栏与启动屏颜色不同 |
| `manifest.href` / `icon.*` / `apple-touch-icon` | 依赖 `/assets/` 目录结构 | 资源迁移到 `assets/` 后路径须同步更新，且用根绝对路径 |
| `script.type=module` | 依赖现代浏览器对 ES Module 的支持 | IE 不支持；老旧浏览器会静默失败 |
| `script.crossorigin` / `modulepreload.crossorigin` / `stylesheet.crossorigin` | 依赖部署是否跨域 | 同域部署可省略；跨域部署必须保留，否则模块/样式加载失败 |
| `script.src`（产物态） | 依赖 Vite 构建与 `sync-dist.mjs` 同步 | 修改须改源码模板后重新 `npm run build`，勿改产物 |
| `#app` | 依赖 `main.js` 的挂载选择器 | 两者必须一致，改动需同步 |
| 数字人 / 接口 / 演示模式等运行时开关 | 不在 `index.html` | 见 [config.js](file:///E:/ICT/Medical/ylysh-web/src/config.js)（delivery-guide 2.4） |

---

## 5. 关于全局变量、配置对象与 `data-*` 属性

经逐一核对源码模板与产物，`index.html` 中**不存在**以下配置载体：

| 类别 | 是否存在 | 说明 |
| --- | --- | --- |
| 内联 `<script>`（初始化脚本） | 否 | 仅有 `<script type="module" src="/src/main.js">` 外部入口 |
| `window.*` 全局变量 | 否 | 无内联赋值 |
| 配置对象字面量 | 否 | 无 `const config = {...}` 之类 |
| `data-*` 属性 | 否 | 全文件无 `data-` 前缀属性 |
| 运行时初始化参数 | 否 | 仅体现为资源标签加载属性（`type`/`src`/`rel`/`crossorigin`/`href`） |

项目级全局变量与配置对象实际位于：

| 文件 | 内容 | 参考章节 |
| --- | --- | --- |
| [src/config.js](file:///E:/ICT/Medical/ylysh-web/src/config.js) | `USE_MOCK`、`DEMO_MODE`、`API_BASE`、`AMAP_*` | delivery-guide 2.4 |
| [manifest.webmanifest](file:///E:/ICT/Medical/ylysh-web/public/assets/manifest.webmanifest) | PWA 配置对象 | delivery-guide 2.6.1 |
| [sw.js](file:///E:/ICT/Medical/ylysh-web/public/sw.js) | `CACHE_NAME`、`PRECACHE_URLS` | delivery-guide 2.6.2 |
| [vite.config.js](file:///E:/ICT/Medical/ylysh-web/vite.config.js) | 构建配置对象 | delivery-guide 2.3 |

> 若需按环境注入运行时配置，推荐在 `main.js` 读取 `import.meta.env`，或由后端渲染时注入 `window.__APP_CONFIG__`；**不要**在产物 `index.html` 中硬编码。

---

## 6. 修改与生效方式

| 目标 | 修改位置 | 生效方式 |
| --- | --- | --- |
| 源码可配参数（第 1–20 项） | [ylysh-web/index.html](file:///E:/ICT/Medical/ylysh-web/index.html) | 重新 `npm run build`，产物与 static 同步更新 |
| 构建注入参数（第 21–25 项） | 不可改；如需调整分包/加载行为，改 [vite.config.js](file:///E:/ICT/Medical/ylysh-web/vite.config.js) 的 `manualChunks` | 重新 `npm run build` |
| 应用挂载点 | 不可改（须与 `main.js` 一致） | — |
| 运行时开关 / 接口地址 | [src/config.js](file:///E:/ICT/Medical/ylysh-web/src/config.js) 或 `VITE_*` 环境变量 | 重新构建或重启 dev |

---

## 7. 参数与实现位置对照

| 参数 | 源码模板 | 构建产物 |
| --- | --- | --- |
| `lang` / `charset` / `viewport` / `theme-color` / `color-scheme` / `description` | 可配 | 原样保留 |
| `title` | 可配 | 原样保留 |
| `manifest.href` / `icon.*` / `apple-touch-icon.*` / `apple-mobile-web-app-*` | 可配 | 原样保留 |
| `script.type` / `script.src` | 可配（`src=/src/main.js`） | `src` 替换为带哈希路径，新增 `crossorigin` |
| `modulepreload.*` / `stylesheet.*` | 不存在 | 构建注入 |
| `#app` | 可配（不可改） | 原样保留 |

---

> 本文档基于仓库现行 [ylysh-web/index.html](file:///E:/ICT/Medical/ylysh-web/index.html) 与 [src/main/resources/static/index.html](file:///E:/ICT/Medical/src/main/resources/static/index.html) 编写，共枚举 25 个参数（20 个源码可配 + 5 个构建注入）。若实际文件变化，以仓库现行文件为准并同步修订本文档。
