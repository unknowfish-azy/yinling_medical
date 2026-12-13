# 灵犀守护 `index.html` 技术文档（配置 · 环境依赖 · 运行验证 · 交付标准）

> 适用项目：灵犀守护（银铃药守）· 仓库 `E:\ICT\Medical`
> 文档对象：家属端入口页 `index.html` 及其完整配置链、运行依赖与验证流程
> 交付目标：使用方按本文档可独立完成「环境搭建 → 配置修改 → 运行验证」全流程
> 编写日期：2026-12-13

---

## 目录

1. [概述与文件定位](#1-概述与文件定位)
2. [完整配置说明](#2-完整配置说明)
3. [环境依赖要求](#3-环境依赖要求)
4. [运行验证步骤](#4-运行验证步骤)
5. [交付标准](#5-交付标准)

---

## 1. 概述与文件定位

### 1.1 `index.html` 的两处实体

本项目存在两个 `index.html`，职责完全不同，修改前必须先区分：

| 实体 | 路径 | 角色 | 是否可手工编辑 |
| --- | --- | --- | --- |
| 源码模板（入口） | [ylysh-web/index.html](file:///E:/ICT/Medical/ylysh-web/index.html) | Vite 构建入口，开发服务器直接加载，构建时被加工为产物 | 可编辑（配置应改这里） |
| 构建产物（对外服务） | [src/main/resources/static/index.html](file:///E:/ICT/Medical/src/main/resources/static/index.html) | 由 `npm run build` 生成，经同步脚本落入后端静态目录，最终被 Spring Boot / Nginx 对外提供 | **不可手工编辑**（会被下次构建覆盖） |

**关键约束（务必先读）**：

- 产物 `index.html` 中的 `assets/index-*.js`、`assets/vue-*.js`、`assets/element-plus-*.css` 等文件名带内容哈希，由 Vite 在构建时生成。手工改动这些引用，**下一次 `npm run build` 会全部覆盖**，且旧哈希文件会被同步脚本清理。
- 因此，任何「资源路径、功能开关、环境标识、接口地址」类配置，都应通过**源码模板**与**构建/环境配置文件**调整，而不是改产物。
- 产物文件仅用于「验证构建结果」与「线上排错」，不作为配置入口。

### 1.2 现行产物结构（参考）

产物 [src/main/resources/static/index.html](file:///E:/ICT/Medical/src/main/resources/static/index.html) 现行内容（26 行）：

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
    <script type="module" crossorigin src="/assets/index-CONeIr1D.js"></script>
    <link rel="modulepreload" crossorigin href="/assets/vue-Q-IvORPk.js">
    <link rel="modulepreload" crossorigin href="/assets/element-plus-CrNAFmSw.js">
    <link rel="stylesheet" crossorigin href="/assets/element-plus-CM6NoYC6.css">
    <link rel="stylesheet" crossorigin href="/assets/index-CspeuyS8.css">
  </head>
  <body>
    <div id="app"></div>
  </body>
</html>
```

> 上述哈希值为当前构建的快照，仅作示意；实际值以你本地最近一次构建为准。

### 1.3 构建与同步链（配置生效路径）

```
ylysh-web/index.html（源码模板）
        │  npm run build = vite build && node scripts/sync-dist.mjs
        ▼
ylysh-web/dist/                       （Vite 产物，含 assets/ 与注入后的 index.html）
        │  sync-dist.mjs 复制
        ▼
src/main/resources/static/            （Spring Boot 对外静态目录，入库）
        │  sync-dist.mjs 再次复制
        ▼
target/classes/static/                （运行时 classpath 静态目录）
```

- 同步脚本：[ylysh-web/scripts/sync-dist.mjs](file:///E:/ICT/Medical/ylysh-web/scripts/sync-dist.mjs)，复制前会清理目标目录中的 `assets`、`index.html`、`sw.js`。
- 生产部署时 Nginx 以站点根提供 `src/main/resources/static`（或构建产物目录）中的静态文件，见 [nginx.conf](file:///E:/ICT/Medical/nginx.conf)。
- 因此 `index.html` 中所有静态资源必须使用**根绝对路径** `/assets/...`，不能使用相对路径，否则客户端路由刷新时会 404（详见 2.2）。

### 1.4 相关文件速查

| 文件 | 作用 |
| --- | --- |
| [ylysh-web/index.html](file:///E:/ICT/Medical/ylysh-web/index.html) | 源码模板，配置入口 |
| [src/main/resources/static/index.html](file:///E:/ICT/Medical/src/main/resources/static/index.html) | 对外服务产物 |
| [ylysh-web/vite.config.js](file:///E:/ICT/Medical/ylysh-web/vite.config.js) | 构建与开发服务器配置 |
| [ylysh-web/src/config.js](file:///E:/ICT/Medical/ylysh-web/src/config.js) | 前端运行时开关与接口前缀 |
| [ylysh-web/src/main.js](file:///E:/ICT/Medical/ylysh-web/src/main.js) | 应用挂载与 Service Worker 注册 |
| [ylysh-web/public/assets/manifest.webmanifest](file:///E:/ICT/Medical/ylysh-web/public/assets/manifest.webmanifest) | PWA 清单 |
| [ylysh-web/public/sw.js](file:///E:/ICT/Medical/ylysh-web/public/sw.js) / [src/main/resources/static/sw.js](file:///E:/ICT/Medical/src/main/resources/static/sw.js) | Service Worker（两份保持一致） |
| [nginx.conf](file:///E:/ICT/Medical/nginx.conf) | 生产静态托管与 `/backend` 反代 |
| [scripts/start-app.ps1](file:///E:/ICT/Medical/scripts/start-app.ps1) / [scripts/start-app.sh](file:///E:/ICT/Medical/scripts/start-app.sh) | 后端启动器 |
| [scripts/env.example](file:///E:/ICT/Medical/scripts/env.example) | 后端环境变量模板 |

---

## 2. 完整配置说明

本节按「参数名称 → 类型 → 取值范围 → 默认值与默认行为 → 作用 → 使用场景 → 配置不当影响」逐项说明。配置分为七层：

- **A. `index.html` 可配置参数（逐项详解）**（2.1）
- **B. 资源路径规范**（2.2）
- **C. 构建配置 `vite.config.js`**（2.3）
- **D. 前端功能开关与环境标识**（2.4）
- **E. 接口地址映射**（2.5）
- **F. PWA 配置**（2.6）
- **G. 后端 / 部署环境变量**（2.7）

### 2.1 `index.html` 可配置参数逐项说明

> 表格化速查版见 [index-html-config-reference.md](file:///E:/ICT/Medical/docs/index-html-config-reference.md)（25 个参数总表 + 分模块详表）。

**适用范围与约定**

- 适用对象：源码模板 [ylysh-web/index.html](file:///E:/ICT/Medical/ylysh-web/index.html) 与构建产物 [src/main/resources/static/index.html](file:///E:/ICT/Medical/src/main/resources/static/index.html)。
- 每一项统一给出：**参数名称 / 类型 / 取值范围 / 项目默认值与默认行为 / 作用 / 使用场景 / 配置不当影响**。
- 「默认值」区分两层：**项目默认值**（仓库当前实际取值）与**未配置时的标准默认行为**（浏览器/HTML 规范默认）。
- 重要前提：产物中带哈希的资源名（`index-*.js`、`element-plus-*.css` 等）由 Vite 构建注入，手工修改会在下次 `npm run build` 时被覆盖，配置应改源码模板与构建/环境文件（见 2.2、2.3）。

#### 2.1.1 文档与语言模块

**`lang`（`<html>` 属性）**
- 类型：字符串（BCP 47 语言标签）
- 取值范围：`zh-CN`、`zh`、`en-US` 等合法标签；非法值浏览器回退处理
- 项目默认值：`zh-CN`；未配置时浏览器按内容与系统语言推断
- 作用：声明文档主语言，影响翻译提示、读屏发音、字体回退
- 使用场景：多语言站点切换；本项目固定中文
- 配置不当影响：语言标注错误会导致读屏发音错误、SEO 语言识别偏差；不影响业务功能

#### 2.1.2 字符编码模块

**`charset`（`<meta charset>` 属性）**
- 类型：字符串（字符编码名）
- 取值范围：`UTF-8`（推荐）、`UTF-16`、`GBK` 等
- 项目默认值：`UTF-8`；未配置且服务端未发 `charset` 头时，HTML 规范默认按 `windows-1252` 解码
- 作用：声明文档编码，浏览器据此解码字节流
- 使用场景：全站统一 UTF-8
- 配置不当影响：与真实编码不一致会出现中文乱码；与服务端响应头冲突时以文档声明为准

#### 2.1.3 视口与响应式模块

**`viewport`（`<meta name="viewport">` 的 `content`）**，可拆为 3 个参数：

1. **`width`**
   - 类型：整数或 `device-width`
   - 取值范围：`device-width` 或正整数像素值
   - 项目默认值：`device-width`；未配置 viewport 时移动端按约 980px 布局视口渲染（页面整体缩小）
   - 作用：设定布局视口宽度
   - 使用场景：移动端自适应
   - 配置不当影响：设为固定像素会导致小屏横向滚动或大屏留白
2. **`initial-scale`**
   - 类型：数值
   - 取值范围：≥ 0，常用 `1.0`（规范允许 0.1–10）
   - 项目默认值：`1.0`；未配置默认 1
   - 作用：首屏初始缩放比例
   - 配置不当影响：大于 1 放大首屏，小于 1 缩小首屏
3. **`viewport-fit`**
   - 类型：枚举
   - 取值范围：`cover` / `contain` / `auto`
   - 项目默认值：`cover`；标准默认 `auto`（内容不延伸到刘海/圆角区）
   - 作用：控制内容是否延伸到屏幕刘海区，配合 `env(safe-area-inset-*)` 使用
   - 配置不当影响：`contain` 在刘海屏会留黑边；缺失时安全区变量为 0

**适老化约束**：不得添加 `user-scalable=no` 或 `maximum-scale=1`，否则老人无法放大字体，违反适老化要求。

#### 2.1.4 主题与配色模块

**`theme-color`（`<meta name="theme-color">` 的 `content`）**
- 类型：CSS 颜色值
- 取值范围：`#rgb`、`#rrggbb`、`rgba()`、颜色关键字
- 项目默认值：`#f2f2f7`；未配置时浏览器使用默认主题色
- 作用：浏览器工具栏 / PWA 标题栏颜色
- 使用场景：品牌视觉统一
- 配置不当影响：与 `manifest.webmanifest` 的 `theme_color` 不一致会出现两处颜色不同；非法值被忽略

**`color-scheme`**
- 类型：枚举组合
- 取值范围：`light` / `dark` / `light dark`（可加 `only` 前缀）
- 项目默认值：`light dark`；未配置默认 `normal`（不声明偏好）
- 作用：声明支持的颜色方案，影响表单控件、滚动条及 CSS `color-scheme`
- 使用场景：暗色模式适配
- 配置不当影响：声明 `dark` 但样式未适配会导致控件对比度过低

#### 2.1.5 SEO 与描述模块

**`description`（`<meta name="description">` 的 `content`）**
- 类型：文本
- 取值范围：建议 50–160 字
- 项目默认值：`灵犀守护：面向全人群、全场景的多模态 AI 健康照护与用药安全平台`；未配置则无描述
- 作用：搜索结果摘要、社交分享卡片描述
- 使用场景：对外宣传与分享
- 配置不当影响：过长被截断、过短信息不足；不影响页面功能

**`title`（`<title>` 内容）**
- 类型：文本
- 取值范围：任意文本，建议 ≤ 60 字
- 项目默认值：`灵犀守护 · 家属看板`；未配置时浏览器显示 URL 或文件名
- 作用：标签页标题、书签名称、SEO 标题
- 使用场景：品牌展示；也是构建产物验收标志（见 4.7）
- 配置不当影响：标题错误影响品牌与验收判定

#### 2.1.6 PWA 与移动 Web App 模块

**`rel="manifest"` 的 `href`**
- 类型：URL
- 取值范围：站内绝对或相对路径，指向 JSON 清单
- 项目默认值：`/assets/manifest.webmanifest`；未配置则不触发「添加到主屏」
- 作用：关联 PWA 清单（名称、图标、启动行为等，详见 2.6.1）
- 使用场景：PWA 安装
- 配置不当影响：路径错误导致清单 404、安装不可用；相对路径在子路由下可能解析错误（须用根绝对路径，见 2.2）

**`rel="icon"` 的 `type` 与 `href`**
- 类型：MIME 字符串 + URL
- 取值范围：`image/png`、`image/svg+xml` 等；建议提供 192/512 尺寸
- 项目默认值：`type="image/png"`、`href="/assets/icons/icon-192.png"`
- 作用：浏览器标签页图标，也参与 PWA 图标
- 使用场景：标签图标、收藏夹图标
- 配置不当影响：MIME 与实际格式不符可能不显示；路径错误导致图标 404

**`rel="apple-touch-icon"` 的 `href`**
- 类型：URL
- 取值范围：建议 180×180 PNG
- 项目默认值：`/assets/icons/icon-192.png`
- 作用：iOS「添加到主屏」图标
- 使用场景：iOS PWA 安装
- 配置不当影响：尺寸过小会模糊；路径错误导致主屏无图标

**`apple-mobile-web-app-capable`（`content`）**
- 类型：枚举
- 取值范围：`yes` / `no`
- 项目默认值：`yes`；未配置默认 `no`
- 作用：iOS 是否以独立全屏 Web App 模式打开
- 使用场景：隐藏 Safari 工具栏
- 配置不当影响：设为 `no` 会保留 Safari 工具栏与地址栏

**`mobile-web-app-capable`（`content`）**
- 类型：枚举
- 取值范围：`yes` / `no`
- 项目默认值：`yes`；未配置默认 `no`
- 作用：Android Chrome 是否以全屏模式打开
- 使用场景：Android PWA 体验
- 配置不当影响：设为 `no` 会保留浏览器 UI

**`apple-mobile-web-app-title`（`content`）**
- 类型：文本
- 取值范围：建议 ≤ 12 字
- 项目默认值：`灵犀守护`
- 作用：iOS 主屏图标下方名称
- 使用场景：PWA 安装命名
- 配置不当影响：过长会被系统截断

**`apple-mobile-web-app-status-bar-style`（`content`）**
- 类型：枚举
- 取值范围：`default` / `black` / `black-translucent`
- 项目默认值：`default`；未配置默认 `default`
- 作用：iOS 状态栏样式
- 使用场景：全屏模式下的状态栏视觉
- 配置不当影响：`black-translucent` 会让内容延伸到状态栏，需额外留白

#### 2.1.7 资源加载与构建注入模块

**入口 `<script>` 的 `type`**
- 类型：MIME / 模块标识
- 取值范围：`module` / `text/javascript` / 空
- 项目默认值：`module`；未配置按经典脚本解析
- 作用：以 ES Module 方式加载入口，支持 `import` 与顶层 `await`
- 使用场景：Vue 3 + Vite 工程
- 配置不当影响：改为经典脚本会导致 `import` 语法报错、白屏

**入口 `<script>` 的 `src`**
- 类型：URL
- 取值范围：模块文件路径
- 项目默认值：源码态为 `/src/main.js`；产物态为 `/assets/index-CONeIr1D.js`（哈希随构建变化）
- 作用：应用入口脚本
- 使用场景：构建产物验收
- 配置不当影响：路径错误导致白屏；产物态手工改哈希会被下次构建覆盖

**入口 `<script>` 的 `crossorigin`**
- 类型：CORS 枚举 / 布尔属性
- 取值范围：`anonymous` / `use-credentials` / 空属性
- 项目默认值：产物态由 Vite 注入 `crossorigin`（即 `anonymous`）；源码态无
- 作用：跨域加载模块时的 CORS 模式，保证模块错误可被捕获
- 使用场景：跨域部署
- 配置不当影响：跨域部署缺失该属性可能导致模块加载失败

**`<link rel="modulepreload">` 的 `rel` / `crossorigin` / `href`**
- 类型：关系类型 / CORS 枚举 / URL
- 取值范围：`rel="modulepreload"`；`href` 为构建生成的框架分包
- 项目默认值：产物态注入 2 条（`/assets/vue-*.js`、`/assets/element-plus-*.js`）
- 作用：提前拉取框架分包，加速首屏与路由切换
- 使用场景：性能优化
- 配置不当影响：手工改哈希会 404；删除会退化首屏性能

**`<link rel="stylesheet">` 的 `rel` / `crossorigin` / `href`**
- 类型：关系类型 / CORS 枚举 / URL
- 取值范围：`rel="stylesheet"`；`href` 为构建生成的样式文件
- 项目默认值：产物态注入 2 条（`/assets/element-plus-*.css`、`/assets/index-*.css`）
- 作用：加载框架与业务样式
- 使用场景：页面样式
- 配置不当影响：顺序错误可能造成样式覆盖异常；哈希错误导致样式丢失

#### 2.1.8 应用挂载模块

**`#app`（`<div id="app">` 的 `id`）**
- 类型：DOM `id`
- 取值范围：文档内唯一 id
- 项目默认值：`app`
- 作用：Vue 应用挂载目标（`app.mount('#app')`）
- 使用场景：初始化挂载
- 配置不当影响：与 [main.js](file:///E:/ICT/Medical/ylysh-web/src/main.js) 中挂载选择器不一致会导致应用不挂载、页面白屏
- 备注：**不可修改**

#### 2.1.9 关于全局变量、配置对象、`data-*` 属性与初始化参数

- 当前 `index.html` 中**不存在**：内联 `<script>`、`window.*` 全局变量、配置对象字面量、`data-*` 属性。
- 「初始化参数」在 `index.html` 中的唯一体现是资源标签的加载属性（`type` / `src` / `rel` / `crossorigin` / `href`），已在 2.1.7 说明。
- 项目级的全局变量与配置对象位于以下文件，`index.html` 只负责按路径引用它们：
  - [src/config.js](file:///E:/ICT/Medical/ylysh-web/src/config.js)：`USE_MOCK`、`DEMO_MODE`、`API_BASE`、`AMAP_KEY`、`AMAP_SECURITY_CODE`、`AMAP_ENABLED`（详见 2.4.1）
  - [manifest.webmanifest](file:///E:/ICT/Medical/ylysh-web/public/assets/manifest.webmanifest)：PWA 配置对象（详见 2.6.1）
  - [sw.js](file:///E:/ICT/Medical/ylysh-web/public/sw.js)：`CACHE_NAME`、`PRECACHE_URLS`（详见 2.6.2）
  - [vite.config.js](file:///E:/ICT/Medical/ylysh-web/vite.config.js)：构建配置对象（详见 2.3）
- 若后续需要按环境注入运行时配置（如动态切换接口地址），推荐做法：由后端在服务端渲染时注入 `window.__APP_CONFIG__`，或在 `main.js` 中读取 `import.meta.env`；**不要**在产物 `index.html` 中硬编码。

### 2.2 资源路径配置

#### 2.2.1 路径规范：必须使用根绝对路径 `/assets/...`

现行规范：所有静态资源引用统一为 `/assets/<文件>`，例如：

- `/assets/index-CONeIr1D.js`
- `/assets/vue-Q-IvORPk.js`
- `/assets/element-plus-CM6NoYC6.css`
- `/assets/manifest.webmanifest`
- `/assets/icons/icon-192.png`

**原因**（部署架构决定）：

1. 生产由 Nginx 在**站点根**提供静态文件：`root /usr/share/nginx/html`（见 [nginx.conf](file:///E:/ICT/Medical/nginx.conf)）。
2. `location /` 配置了 SPA 回退 `try_files $uri $uri/ /index.html;`，即 `/plan`、`/alerts` 等前端路由刷新时都由 `index.html` 承接。
3. 若资源用相对路径（如 `assets/index-xxx.js`），在 `/plan` 这类二级路由下刷新，浏览器会请求 `/plan/assets/index-xxx.js`，命中不到文件而 404。根绝对路径则始终解析到站点根，与当前路由无关。

**结论**：新增资源引用时一律写 `/assets/...`；不要写 `./assets/...` 或 `assets/...`。历史遗留的 `/icons/...`、`/manifest.webmanifest` 已统一迁移为 `/assets/icons/...`、`/assets/manifest.webmanifest`。

#### 2.2.2 静态资源目录结构

构建产物静态根目录：[src/main/resources/static/](file:///E:/ICT/Medical/src/main/resources/static)

```
src/main/resources/static/
├── index.html                     # 入口页
├── sw.js                          # Service Worker
├── assets/                        # 构建产物与公共静态资源
│   ├── index-*.js / index-*.css   # 业务入口
│   ├── vue-*.js                   # 框架分包
│   ├── element-plus-*.js / *.css  # UI 库分包
│   ├── echarts-*.js               # 图表分包（按需加载）
│   ├── *-*.js / *-*.css           # 各页面按需分包
│   ├── manifest.webmanifest       # PWA 清单
│   └── icons/
│       ├── icon-192.png
│       └── icon-512.png
├── digital-human/                 # 3D 数字人模型与场景资源（public 原样复制）
└── drug-assets/                   # 药物图片素材
```

> `digital-human/`、`drug-assets/` 由 `ylysh-web/public/` 原样复制到产物根，不经 `assets/`，代码中引用其根绝对路径（如 `/digital-human/...`、`/drug-assets/...`）。

#### 2.2.3 子路径部署（可选，慎用）

若必须把应用部署到子路径（如 `https://host/ylysh/`），需同时修改：

1. [vite.config.js](file:///E:/ICT/Medical/ylysh-web/vite.config.js) 的 `base`（当前未设置，Vite 默认为 `'/'`）；
2. `index.html` 中所有根绝对路径改为带子路径前缀；
3. `manifest.webmanifest` 的 `start_url` / `scope`；
4. Nginx `location` 与 `try_files` 规则。

**当前项目的标准部署方式是站点根部署**，除非有明确子路径需求，否则不要设置 `base`。

### 2.3 构建配置 `vite.config.js`

文件：[ylysh-web/vite.config.js](file:///E:/ICT/Medical/ylysh-web/vite.config.js)

| 配置项 | 当前值 | 作用 | 修改方法 |
| --- | --- | --- | --- |
| `base` | 未设置（Vite 默认 `'/'`） | 资源公共基础路径 | 需要子路径部署时设为 `'/ylysh/'`（见 2.2.3） |
| `plugins` | `[vue()]` | 启用 Vue 单文件组件编译 | 一般不改 |
| `build.rollupOptions.output.manualChunks` | 手动分包：`echarts`/`zrender`→`echarts`；`element-plus`→`element-plus`；`vue-router`/`@vue/`/`vue`→`vue` | 控制首屏加载体积，ECharts 仅大屏页按需加载 | 调整分包归属；改动会改变构建注入的 `modulepreload` 列表 |
| `server.port` | `5173` | 开发服务器端口 | 改端口后需同步访问地址 |
| `server.open` | `true` | 启动后自动打开浏览器 | 按需设 `false` |
| `server.proxy['/backend']` | `target: http://localhost:8080`，`changeOrigin: true`，`rewrite` 去掉 `/backend` 前缀 | 开发态把 `/backend/**` 代理到后端，规避跨域 | 后端端口变化时改 `target`；接口前缀变化时改 key 与 `rewrite` |

**接口代理映射示例**（当前配置）：

```
/backend/plan/list          -> http://localhost:8080/plan/list
/backend/api/record/alerts  -> http://localhost:8080/api/record/alerts
```

### 2.4 前端功能开关与环境标识

前端运行时可配项集中在 [ylysh-web/src/config.js](file:///E:/ICT/Medical/ylysh-web/src/config.js)，环境变量通过 Vite 的 `import.meta.env` 在**构建期**注入，变量名必须以 `VITE_` 开头。

#### 2.4.1 全局开关

| 变量 / 常量 | 作用 | 取值范围 | 默认值 | 修改方法 |
| --- | --- | --- | --- | --- |
| `USE_MOCK` | 是否所有接口走本地模拟数据 | `true` / `false` | `false`（硬编码） | **当前为硬编码 `false`**，即始终请求后端。如需mock，需改代码（注释已说明预留 `VITE_USE_MOCK`，但尚未启用） |
| `DEMO_MODE` | 登录页是否展示演示账号、一键填充与管理后台入口 | 由 `VITE_DEMO_MODE` 决定 | 未设置时为 `true`（`!== 'false'` 即真） | 设 `VITE_DEMO_MODE=false` 可隐藏；**生产环境必须设为 `false`** |
| `API_BASE` | 接口前缀 | 路径串或完整 URL | `/backend` | 见 2.5；同域部署可改 `''`，跨域部署改为后端完整地址 |
| `AMAP_KEY` / `AMAP_SECURITY_CODE` | 高德地图 Web 端 Key 与安全密钥 | 字符串 | 空（未配置） | 在 `ylysh-web/.env.local` 中设置 `VITE_AMAP_KEY` / `VITE_AMAP_SECURITY_CODE`；两者齐全才启用高德底图，否则自动降级为 ECharts 自绘轨迹 |
| `AMAP_ENABLED` | 是否启用高德底图 | `true` / `false` | 由上面两项推导 | 无需直接改 |

#### 2.4.2 环境变量文件

Vite 按以下顺序加载环境文件（位于 `ylysh-web/` 目录）：

| 文件 | 是否入库 | 用途 |
| --- | --- | --- |
| `.env.local` | 否（`.gitignore` 忽略 `.env.*`） | 本地高德 Key 等私有配置，需自行创建 |
| `.env.rolloutoff` | 否 | 数字人灰度全关：`ENABLED=false`、`PERCENT=0` |
| `.env.rollout1` | 否 | 灰度 1% |
| `.env.rollout5` | 否 | 灰度 5% |
| `.env.rollout20` | 否 | 灰度 20% |
| `.env.rollout50` | 否 | 灰度 50% |
| `.env.rollout100` | 否 | 灰度 100% |

> 这些文件已被 `.gitignore` 忽略，新环境需从同目录示例或本文档复制创建。修改 `.env.local` 后需**重启 `npm run dev`** 才生效。

#### 2.4.3 数字人外壳轨灰度开关（3D 加载通道）

灰度规则实现见 [ylysh-web/src/three/guardianTwin/loader/rollout.js](file:///E:/ICT/Medical/ylysh-web/src/three/guardianTwin/loader/rollout.js)，通过构建期环境变量控制：

| 变量 | 作用 | 取值范围 | 默认值 | 修改方法 |
| --- | --- | --- | --- | --- |
| `VITE_TWIN_ROLLOUT_ENABLED` | 灰度总开关 | 字符串 `'true'`（仅此值视为开启，其余一律关闭） | `false` | 设 `'true'` |
| `VITE_TWIN_ROLLOUT_PERCENT` | 放量百分比，按用户稳定哈希分桶 | 0–100 整数（超出夹取，非法回落 0） | `0` | 设 `1/5/10/20/50/100` |
| `VITE_TWIN_ROLLOUT_WHITELIST` | 白名单（命中即启用，优先级高于百分比） | 逗号分隔字符串或数组 | 空 | 如 `'user-a,user-b'` |
| `VITE_TWIN_ROLLOUT_QUERY_KEY` | URL 查询参数名，取 `1` 时强制启用（验收用） | 非空字符串，≤64 字符 | `twinLoader` | 如访问 `?twinLoader=1` 强制开启 |

**优先级**（由低到高）：构建期环境变量 < 运行时 `useGuardianTwin` 的 `options.rollout`。判定顺序：URL 参数强制命中 > 白名单 > 百分比。

### 2.5 接口地址映射

#### 2.5.1 映射规则

| 场景 | 前端请求 | 代理/转发 | 最终后端地址 |
| --- | --- | --- | --- |
| 开发（`npm run dev`） | `/backend/<path>` | `vite.config.js` 代理，去掉 `/backend` 前缀 | `http://localhost:8080/<path>` |
| 生产（Nginx） | `/backend/<path>` | `nginx.conf` 的 `location /backend/` 反代到 `http://api:8080/` | 后端服务 `<path>` |

#### 2.5.2 配置项

| 配置项 | 位置 | 默认值 | 说明 |
| --- | --- | --- | --- |
| `API_BASE` | [src/config.js](file:///E:/ICT/Medical/ylysh-web/src/config.js) | `/backend` | axios `baseURL` 与手写 `fetch` 共用 |
| 代理目标 | [vite.config.js](file:///E:/ICT/Medical/ylysh-web/vite.config.js) | `http://localhost:8080` | 后端 `SERVER_PORT` 变化时同步修改 |
| 反代目标 | [nginx.conf](file:///E:/ICT/Medical/nginx.conf) | `http://api:8080/` | Docker 服务名 `api`；传统主机部署改为实际地址 |
| `SERVER_PORT` | `scripts/env` / `.env` | `8080` | 后端监听端口 |

#### 2.5.3 跨域 / 同域部署调整

- **同域部署（前后端同域名，推荐）**：保持 `API_BASE='/backend'`，由 Nginx 反代即可。
- **跨域部署（前端与后端不同域名）**：把 `API_BASE` 改为后端完整地址（如 `https://api.example.com`），并在后端配置 CORS；此时不能再用 `/backend` 前缀。
- **前后端完全分离且不经过 Nginx**：开发态依赖 Vite 代理，生产态必须解决跨域，否则浏览器拦截。

> 修改 `API_BASE` 后需重新构建，并在目标环境验证 `/backend/actuator/health` 可达。

### 2.6 PWA 配置

#### 2.6.1 清单 `manifest.webmanifest`

文件：[ylysh-web/public/assets/manifest.webmanifest](file:///E:/ICT/Medical/ylysh-web/public/assets/manifest.webmanifest)（构建后位于 `/assets/manifest.webmanifest`）。

| 字段 | 作用 | 当前值 | 修改方法 |
| --- | --- | --- | --- |
| `name` / `short_name` | 应用全称 / 短名 | `灵犀守护 · 全人群健康照护与用药安全平台` / `灵犀守护` | 直接改 JSON |
| `description` | 应用描述 | 平台描述文本 | 直接改 |
| `lang` | 语言 | `zh-CN` | 直接改 |
| `start_url` | 启动地址 | `/` | 子路径部署时改为子路径 |
| `scope` | 作用域 | `/` | 与 `start_url` 一致 |
| `display` | 显示模式 | `standalone` | `standalone` / `fullscreen` / `minimal-ui` |
| `orientation` | 方向锁定 | `portrait` | `portrait` / `landscape` / `any` |
| `background_color` / `theme_color` | 启动屏背景 / 主题色 | `#f2f2f7` | 与 `index.html` 的 `theme-color` 保持一致 |
| `shortcuts` | 主屏快捷方式（用药记录 / 预警中心 / 照护智能体） | 三个入口，图标 `/assets/icons/icon-192.png` | 增删条目；图标路径保持 `/assets/...` |
| `icons` | 应用图标 | 192 / 512 PNG，`purpose: any maskable` | 替换图片文件即可，路径保持 `/assets/icons/...` |

#### 2.6.2 Service Worker `sw.js`

文件：[ylysh-web/public/sw.js](file:///E:/ICT/Medical/ylysh-web/public/sw.js) 与 [src/main/resources/static/sw.js](file:///E:/ICT/Medical/src/main/resources/static/sw.js)（两份内容一致）。

| 配置项 | 作用 | 当前值 | 修改方法 |
| --- | --- | --- | --- |
| `CACHE_NAME` | 缓存桶名，改名即强制刷新缓存 | `lingxi-shell-v1` | 发版若需清缓存可递增版本号 |
| `PRECACHE_URLS` | 安装时预缓存的静态资源 | `/assets/manifest.webmanifest`、`/assets/icons/icon-192.png`、`/assets/icons/icon-512.png` | 增删条目；路径保持 `/assets/...` |
| 导航请求策略 | 页面导航网络优先，失败回退缓存 `/` | — | 一般不改 |
| 静态资源策略 | 网络优先，失败回退缓存（保证发版立即生效） | — | 一般不改 |
| 通知图标 | `showNotification` 的 `icon`/`badge` | `/assets/icons/icon-192.png` | 改路径 |

**注册逻辑**（[src/main.js](file:///E:/ICT/Medical/ylysh-web/src/main.js)）：`window.load` 后 `navigator.serviceWorker.register('/sw.js')`；浏览器不支持或非安全上下文时静默降级，不影响主流程。

> **安全上下文要求**：Service Worker 仅在 `https://` 或 `http://localhost` / `http://127.0.0.1` 下可用。局域网 IP 或自定义域名需配好 HTTPS 才能启用离线缓存与添加到主屏。

### 2.7 后端 / 部署环境变量

以下变量不直接写在 `index.html`，但决定页面能否正常拿到数据，属于「运行该页面所需的配置」。模板见 [scripts/env.example](file:///E:/ICT/Medical/scripts/env.example)，优先级：**进程环境变量 > `--env-file` 指定文件 > `scripts/env` > 根目录 `.env`**。

| 变量 | 必填 | 默认 | 作用与修改方法 |
| --- | --- | --- | --- |
| `APP_PROFILE` | 否 | `prod` | 运行环境标识：`dev` / `prod` / `eval`，可用逗号组合（如 `dev,eval`）。本地联调用 `dev`，生产用 `prod` |
| `SERVER_PORT` | 否 | `8080` | 后端端口；修改后需同步 `vite.config.js` 代理与 `nginx.conf` 反代 |
| `JAVA_OPTS` | 否 | `-Xms512m -Xmx1024m -Dfile.encoding=UTF-8` | JVM 参数 |
| `DB_HOST` / `DB_PORT` / `DB_NAME` | 二选一 | `127.0.0.1` / `3306` / `ylysh_db` | 拆分式数据库配置，启动器自动拼接 JDBC URL |
| `DB_URL` | 二选一 | 空 | 完整 JDBC 串，**优先级高于**拆分参数（云数据库推荐） |
| `DB_USERNAME` / `DB_PASSWORD` | 是 | — | 数据库账号；禁止提交仓库，写入 `scripts/env` 或根 `.env` |
| `DB_PARAMS` | 否 | `useUnicode=true&characterEncoding=utf8&serverTimezone=Asia/Shanghai&useSSL=false&allowPublicKeyRetrieval=true` | 连接参数 |
| `DB_POOL_SIZE` / `DB_POOL_MIN_IDLE` | 否 | `20` / `5` | Hikari 连接池 |
| `JWT_SECRET` | prod 必填 | — | ≥32 位随机串（`openssl rand -base64 48`）；`prod` 下脚本强制校验，占位符会被拒绝 |
| `LOG_FILE` / `LOG_LEVEL` / `APP_LOG_LEVEL` | 否 | `./logs/yinling-medguard.log` / `info` / `info` | 日志配置 |
| `HUAWEI_REGION` / `PROJECT_ID` / `AK` / `SK` | 否 | 空 | 华为云 SIS/OCR/Moderation 凭证；留空自动降级，不影响页面启动 |
| `AGENT_LLM_ENABLED` / `AGENT_LLM_ENDPOINT` / `_API_KEY` / `_MODEL` / `_MODEL_LIGHT` / `_ROUTING` | 否 | 注释态（关闭） | 大模型通道；未配置则智能体走本地规则引擎 |
| `VOICE_UPLOAD_DIR` / `HUAWEI_TTS_OUTPUT_DIR` | 否 | — | 录音与语音合成产物目录 |

**安全约定**：`.env`、`scripts/env`、`config/application-dev.yml`、`.deploy/` 已在 [.gitignore](file:///E:/ICT/Medical/.gitignore) 中忽略；`scripts/env.example` 可入库但不含真实密钥。生产建议由 KMS / Vault / 容器 Secret 注入。

---

## 3. 环境依赖要求

### 3.1 浏览器版本兼容要求

项目**未设置** `browserslist`、`.browserslistrc` 或 `package.json#engines`，因此没有仓库级声明的最低浏览器版本。按技术栈与实测情况，要求如下：

| 浏览器 | 要求 | 说明 |
| --- | --- | --- |
| Chrome / Edge | 近两年版本（Chromium 100+ 推荐） | 主测浏览器，覆盖全部功能与 3D 数字人 |
| Firefox | 近两年版本 | 抽测通过 |
| Safari（WebKit） | 近两年版本（macOS 12+ / iOS 15+） | 同源/WebKit 实测通过；iOS 主屏图标与全屏由 `apple-*` meta 控制 |
| IE | **不支持** | Vue 3、ES Modules、`import.meta`、Service Worker 均不兼容 |

**特性依赖**：

- ES Modules、`import.meta`（构建期由 Vite 处理，最终产物无残留）；
- Service Worker / Cache API：需安全上下文（HTTPS 或 localhost）；
- WebGL：仅 3D 数字人需要，不可用时自动降级为 2D 形象，不影响主流程；
- 可选 `prefers-reduced-motion`：应用遵循系统减少动效设置。

**实测覆盖矩阵**（来自项目验收记录）：Chrome / Edge / Firefox / WebKit(Safari 同源) × 1440×900、820×1180、390×844 分辨率，页面无溢出、无重叠、无孤字。

### 3.2 Node.js 版本要求

| 项 | 要求 | 来源 |
| --- | --- | --- |
| Node.js | **18+，推荐 20+** | [README](file:///E:/ICT/Medical/README.md) 5.1；Vite 6 官方要求 Node `^18.0.0 \|\| ^20.0.0 \|\| >=22.0.0` |
| npm | **9+** | 随 Node 18/20 自带即可 |
| `engines` 字段 | 无 | `ylysh-web/package.json` 未声明，仓库不做强制校验 |

> 仓库无 `.nvmrc` / `.node-version`，请自行保证 Node 主版本满足要求。建议用 `node -v`、`npm -v` 自检。

### 3.3 全局依赖组件

| 依赖 | 版本要求 | 用途 | 是否必需 |
| --- | --- | --- | --- |
| JDK | **17+**（`JAVA_HOME` 指向 JDK 17） | 运行 Spring Boot 后端 | 是（部署/联调整体时） |
| Maven | **3.9+** | 后端构建 | 是（后端） |
| MySQL | **8.0+**（utf8mb4） | 业务数据库 | 是（后端） |
| Docker | **24+**，Compose v2 | 一键编排启动 | 可选 |
| Python | **3.8+** | 远程运维脚本 `scripts/remote_ops.py` | 可选 |
| Paramiko | 与 Python 匹配 | SSH 运维依赖 | 可选 |
| Nginx | 现代版本 | 生产静态托管与反代 | 生产部署必需 |

> 仅做「前端页面本地预览」时，可不安装 JDK/Maven/MySQL，直接用 `npm run dev`；但接口数据需后端或 mock 支持。

### 3.4 第三方库版本约束

**前端**（以 [ylysh-web/package.json](file:///E:/ICT/Medical/ylysh-web/package.json) 为准）：

| 依赖 | 版本 | 类别 |
| --- | --- | --- |
| `vue` | `^3.5.13` | dependencies |
| `vue-router` | `^4.5.0` | dependencies |
| `element-plus` | `^2.9.3` | dependencies |
| `axios` | `^1.7.9` | dependencies |
| `echarts` | `^6.1.0` | dependencies |
| `three` | `^0.187.0` | dependencies |
| `vite` | `^6.0.7` | devDependencies |
| `@vitejs/plugin-vue` | `^5.2.1` | devDependencies |
| `vitest` | `^3.2.4` | devDependencies |
| `@vitest/coverage-v8` | `^3.2.7` | devDependencies |
| `@vue/test-utils` | `^2.6.0` | devDependencies |
| `axe-core` | `^4.14.1` | devDependencies |
| `happy-dom` | `^21.0.4` | devDependencies |
| `playwright-core` | `^1.65.1` | devDependencies |
| `@resvg/resvg-js` | `^2.6.2` | devDependencies |

**后端**（以 [pom.xml](file:///E:/ICT/Medical/pom.xml) 为准）：

| 依赖 | 版本 |
| --- | --- |
| Spring Boot | `3.3.5` |
| Java | `17` |
| MyBatis-Plus | `3.5.7`（`mybatis-plus-spring-boot3-starter`） |
| 华为云 SDK | `3.1.221`（core / sis / ocr / moderation 版本一致） |
| jjwt | `0.12.6` |
| MySQL 驱动 | `mysql-connector-j`，版本由 Spring Boot BOM 管理 |
| Flyway | 由 Spring Boot BOM 管理 |

> `^` 表示允许同主版本内的次要/补丁升级；实际安装版本以 `package-lock.json` / Maven 解析结果为准。

### 3.5 开发环境与生产环境差异化依赖

| 维度 | 开发环境 | 生产环境 |
| --- | --- | --- |
| 前端启动方式 | `npm run dev`（Vite dev server，端口 5173） | `npm run build` 产物 + Nginx 静态托管 |
| 接口代理 | `vite.config.js` 代理 `/backend` → `localhost:8080` | `nginx.conf` 反代 `/backend/` → 后端服务 |
| 环境变量文件 | `ylysh-web/.env.local`（高德 Key 等） | 部署环境变量 / `scripts/env` / `.env`（真实密钥） |
| 演示模式 `DEMO_MODE` | 默认开启（未设置即 `true`），便于演示 | **必须设 `VITE_DEMO_MODE=false`** 隐藏演示入口 |
| 数字人灰度 | 可用 `.env.rollout*` 控制，或 `?twinLoader=1` 强制开启 | 通过环境变量按百分比/白名单放量 |
| Service Worker | localhost 下可注册，支持离线缓存 | 必须 HTTPS（或受信任域）才能注册 |
| 高德地图 | `.env.local` 配置 Key | 同样需要 Key，且建议配置域名白名单并定期轮换 |
| 后端 profile | `dev`（或 `dev,eval` 独立 3307 库） | `prod`（强制 `JWT_SECRET` ≥32 位） |
| 源码映射 | Vite 默认带 sourcemap，便于调试 | 构建产物，通常不暴露 sourcemap |

---

## 4. 运行验证步骤

以下步骤按「环境准备 → 依赖安装 → 本地启动 → 构建同步 → 功能验证 → 异常排查」顺序给出，每一步都包含**预期输出**与**判定标准**。

### 4.1 步骤一：环境准备与自检

**操作**

```powershell
# 在仓库根目录 E:\ICT\Medical 执行
node -v          # 预期：v18+ / v20+
npm -v           # 预期：9+
java -version    # 预期：17+
mvn -v           # 预期：3.9+
mysql --version  # 预期：8.0+（如需本地库）
```

**判定标准**：以上命令均正常返回且版本满足 3.1–3.3 要求。

**常见问题**

- `node` 不是内部命令：安装 Node.js 18+ 并重启终端。
- `java -version` 报版本过低：设置 `JAVA_HOME` 指向 JDK 17，并把它加入 `PATH`。
- `mvn` 缺失：安装 Maven 3.9+。

### 4.2 步骤二：准备数据库（后端联调必需）

**操作**

```sql
CREATE DATABASE ylysh_db DEFAULT CHARACTER SET utf8mb4 COLLATE utf8mb4_unicode_ci;
```

```bash
# Linux/macOS
cp scripts/env.example scripts/env
chmod 600 scripts/env
vi scripts/env            # 填入 DB_* 与 JWT_SECRET
```

```powershell
# Windows
Copy-Item scripts\env.example scripts\env
notepad scripts\env       # 填入 DB_* 与 JWT_SECRET
```

生成 JWT 密钥（`prod` 必填，≥32 位）：

```bash
openssl rand -base64 48
```

**预期输出 / 判定标准**：`scripts/env` 存在且不再含 `change-me` / `replace-with...` 等占位符；数据库 `ylysh_db` 可连接。表结构由 Flyway 在启动时自动创建。

### 4.3 步骤三：安装依赖

**后端**

```powershell
mvn -DskipTests package
```

**预期输出**：`BUILD SUCCESS`，生成 `target/yinling-medguard-1.0.0-SNAPSHOT.jar`。

**前端**

```powershell
cd ylysh-web
npm install
```

**预期输出**：依赖安装完成，生成 `node_modules/` 与 `package-lock.json`。

**判定标准**：两条命令退出码为 0，无 `npm ERR!` / Maven `BUILD FAILURE`。

**常见问题**

- `npm install` 报 Node 版本不兼容：升级 Node 到 18+/20+。
- Maven 下载依赖慢/失败：配置国内镜像（如阿里云 Maven 镜像）。

### 4.4 步骤四：启动后端

```powershell
# 本地联调（dev profile）
$env:APP_PROFILE='dev'; .\scripts\start-app.ps1
# 或指定配置：.\scripts\start-app.ps1 -EnvFile D:\cfg\prod.env
# 缺少 jar 时自动打包：.\scripts\start-app.ps1 -Build
```

**预期输出**（启动器分 8 步打印）：

```
==> 1/8 加载环境变量
   已加载 ...\scripts\env
==> 2/8 校验配置（profile=dev port=8080）
   数据源：jdbc:mysql://...
==> 3/8 检查 Java 运行时
   Java 17（...）
==> 4/8 检查应用产物
   jar：...\target\yinling-medguard-1.0.0-SNAPSHOT.jar
==> 5/8 检查端口
   端口 8080 空闲
==> 6/8 数据库连通性与凭据校验
   ...
==> 7/8 启动应用
   PID=...，日志：...\logs\app-....out.log
==> 8/8 等待健康检查（最多 120 秒）
   服务已就绪：http://127.0.0.1:8080
   健康检查：http://127.0.0.1:8080/actuator/health
   停止服务：.\scripts\stop-app.ps1 -Port 8080
```

**判定标准**：退出码 `0`，且 `http://127.0.0.1:8080/actuator/health` 返回 `{"status":"UP",...}`。

**退出码对照**：`0` 成功；`1` 配置错误；`2` 依赖/端口错误；`3` 数据库校验失败；`4` 启动后健康检查失败。详见 [docs/runbook-startup.md](file:///E:/ICT/Medical/docs/runbook-startup.md)。

### 4.5 步骤五：启动前端（开发模式）

```powershell
cd ylysh-web
npm run dev
```

**预期输出**：

```
  VITE v6.x  ready in xxx ms
  ➜  Local:   http://localhost:5173/
  ➜  Network: ...
```

**判定标准**：浏览器自动打开 `http://localhost:5173/`，页面显示家属端登录界面，无控制台报错。

**接口连通验证**：登录或打开需要数据的页面时，浏览器 Network 中 `/backend/api/...` 请求应返回 200 或业务码；若 502/404，说明后端未启动或代理目标错误。

### 4.6 步骤六：构建与产物同步（部署前必做）

```powershell
cd ylysh-web
npm run build
```

**预期输出**：Vite 打印构建摘要（各分包体积），随后 `sync-dist.mjs` 静默完成复制，无报错。

**判定标准**：

1. `ylysh-web/dist/index.html` 生成，且其中资源引用为 `/assets/...`；
2. [src/main/resources/static/index.html](file:///E:/ICT/Medical/src/main/resources/static/index.html) 与 `dist/index.html` 一致（哈希文件名相同）；
3. `src/main/resources/static/assets/` 下存在最新哈希产物；
4. 旧哈希产物已被 `sync-dist.mjs` 清理（目标目录仅保留本次构建文件）。

**校验命令**（可选）：

```powershell
# 对比两份 index.html 是否一致
fc.exe ylysh-web\dist\index.html src\main\resources\static\index.html
```

### 4.7 步骤七：功能验证（判定标准）

按以下清单逐项验收，全部通过即视为页面可交付：

| 验证项 | 操作 | 通过标准 |
| --- | --- | --- |
| 入口加载 | 访问 `http://localhost:5173/` 或后端静态地址 | 返回 HTML，`<title>` 为「灵犀守护 · 家属看板」，`<div id="app">` 被挂载 |
| 资源 200 | 浏览器 DevTools → Network | 无 404；`/assets/*.js`、`/assets/*.css`、`/assets/icons/*.png`、`/assets/manifest.webmanifest` 均 200 |
| 路由刷新 | 进入 `/plan` 等二级路由后按 F5 | 不 404，页面正常（依赖 Nginx `try_files` 或 Vite history fallback） |
| 接口连通 | 登录后查看看板数据 | `/backend/api/...` 返回正常，无 401/403/502 |
| PWA 清单 | DevTools → Application → Manifest | 能读取到名称、图标、`start_url` |
| Service Worker | DevTools → Application → Service Workers | localhost/HTTPS 下状态为「activated」；非安全上下文下降级属正常 |
| 添加到主屏 | 移动端浏览器菜单 | 图标为 `icon-192.png`，标题为「灵犀守护」 |
| 适老化 | 老人端 `/elderly` | 大字卡片正常渲染，语音/确认交互可用 |

### 4.8 常见异常排查

| 现象 | 可能原因 | 排查与处理 |
| --- | --- | --- |
| 页面白屏，控制台报 `Failed to load module script` | `index.html` 引用路径错误或产物未同步 | 确认引用为 `/assets/...`；重新 `npm run build`；检查 Network 中具体 404 文件 |
| 刷新二级路由 404 | 相对路径资源或缺少 SPA 回退 | 资源必须用根绝对路径；Nginx 需配置 `try_files $uri $uri/ /index.html;` |
| `/assets/...` 全部 404 | 部署时目录结构错误或 base 设置错误 | 确认 `root` 指向含 `assets/` 的目录；未做子路径部署时 `base` 应为 `'/'` |
| 接口 404 / 502 | 后端未启动或代理目标错误 | 确认 `:8080/actuator/health` 为 UP；检查 `vite.config.js` 代理与 `nginx.conf` 反代 |
| 接口 403 且响应头含非本项目字段 | 8080 被其他项目占用 | 用 `Get-NetTCPConnection -LocalPort 8080 -State Listen` 查占用进程，停止后重启本项目 |
| 端口 8080 被占用 | 旧实例未停 | `.\scripts\stop-app.ps1 -Port 8080`，或 `kill $(cat logs/app.pid)` |
| 登录提示「权限不足或安全令牌已失效」 | JWT 配置问题或端口被占 | 核对 `JWT_SECRET` 与 profile；确认 8080 是本项目 |
| `JWT_SECRET 必须是...` | 未填或仍是占位符 | `openssl rand -base64 48` 生成后填入 `scripts/env` |
| `Unknown database 'ylysh_db'` | 库未创建 | 执行 `CREATE DATABASE ylysh_db ...` |
| `Access denied for user` | 账号/密码错误或无权限 | 用 `mysql -u<user> -p` 手工验证；核对 `scripts/env` |
| 构建产物与 static 不一致 | 构建中断或未执行同步 | 重新 `npm run build`；对比两份 `index.html` |
| Service Worker 不注册 | 非安全上下文 | localhost 可注册；局域网/自定义域需 HTTPS |
| 高德底图空白 | Key 或安全密钥缺失 | 在 `.env.local` 补齐 `VITE_AMAP_KEY` 与 `VITE_AMAP_SECURITY_CODE`，重启 dev |
| 智能体回答退化为规则结果 | 未配置大模型 | 配置 `AGENT_LLM_*`，或接受本地规则引擎降级 |
| 3D 数字人不显示 | 灰度未命中或 WebGL 不可用 | 确认 `VITE_TWIN_ROLLOUT_*`，或用 `?twinLoader=1` 强制开启；WebGL 不可用时自动降级 2D |

---

## 5. 交付标准

### 5.1 文档质量要求

- **结构清晰**：按「配置说明 / 环境依赖 / 运行验证 / 交付标准」四部分组织，可按目录跳转。
- **表述准确**：所有默认值、路径、变量名、命令均来自仓库实际文件，不使用「大概」「可能」等模糊措辞描述确定配置。
- **可独立操作**：使用方无需额外口头说明即可完成环境搭建、配置修改与运行验证。
- **可追溯**：关键文件均给出仓库内路径链接；配置项标注来源文件。

### 5.2 交付物清单

| 交付物 | 路径 | 说明 |
| --- | --- | --- |
| 本文档 | [docs/index-html-delivery-guide.md](file:///E:/ICT/Medical/docs/index-html-delivery-guide.md) | 配置 / 环境 / 验证 / 交付标准 |
| 入口页源码模板 | [ylysh-web/index.html](file:///E:/ICT/Medical/ylysh-web/index.html) | 配置修改入口 |
| 入口页产物 | [src/main/resources/static/index.html](file:///E:/ICT/Medical/src/main/resources/static/index.html) | 对外服务与验收对象 |
| 构建配置 | [ylysh-web/vite.config.js](file:///E:/ICT/Medical/ylysh-web/vite.config.js) | base / 代理 / 分包 |
| 前端开关 | [ylysh-web/src/config.js](file:///E:/ICT/Medical/ylysh-web/src/config.js) | 接口前缀 / 演示模式 / 高德 |
| 后端配置模板 | [scripts/env.example](file:///E:/ICT/Medical/scripts/env.example) | 环境变量模板 |
| 启动手册 | [docs/runbook-startup.md](file:///E:/ICT/Medical/docs/runbook-startup.md) | 退出码与排错 |
| 生产代理配置 | [nginx.conf](file:///E:/ICT/Medical/nginx.conf) | 静态托管与 `/backend` 反代 |

### 5.3 交付验收清单

使用方完成部署后，应逐项确认以下标准（全部满足方可交付）：

- [ ] 环境自检通过：Node 18+、npm 9+、JDK 17+、Maven 3.9+、MySQL 8.0+（版本以实际安装为准）。
- [ ] 数据库已创建且 Flyway 迁移成功，`/actuator/health` 返回 `UP`。
- [ ] 后端按预期 profile 启动（本地 `dev`，生产 `prod` 且 `JWT_SECRET` 合规）。
- [ ] 前端 `npm install` 无错误，`npm run build` 成功。
- [ ] 构建产物已同步到 `src/main/resources/static`，两份 `index.html` 一致。
- [ ] `index.html` 所有静态资源引用为 `/assets/...`，Network 无 404。
- [ ] 客户端路由刷新不 404（SPA 回退生效）。
- [ ] 接口经 `/backend` 代理/反代可达，页面数据正常。
- [ ] 生产环境已设 `VITE_DEMO_MODE=false`；PWA 在 HTTPS 下可注册。
- [ ] 数字人灰度按发布策略配置（默认全关，按需放量）。
- [ ] 无真实密钥进入仓库（`.env`、`scripts/env` 已忽略）。

### 5.4 变更追溯约定

- 修改 `index.html` 相关配置时，**只改源码模板与构建/环境配置**，不改产物哈希引用。
- 每次构建后记录产物哈希与提交对应关系，便于回溯。
- 发版若需刷新 PWA 缓存，递增 `sw.js` 中 `CACHE_NAME` 版本号。
- 本文档随项目演进更新；若配置项发生变化，须同步修订第 2 节对应表格。

---

> 本文档基于仓库 `E:\ICT\Medical` 现行文件编写。若实际文件与本文档不一致，以仓库现行文件为准，并回溯修订本文档。
