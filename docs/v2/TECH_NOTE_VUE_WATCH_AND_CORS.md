# 技术说明：AiRobot `watch` 告警与 CORS 配置

> 适用项目：银铃药守（ylysh）
> 涉及模块：`ylysh-web`（Vue 3 + Vite）、`src/main/java/.../config/CorsConfig.java`、`nginx.conf`
> 文档目的：指导开发人员定位并修复 `Invalid watch source` 告警与跨域（CORS）配置问题
> 状态：**说明文档**（文中给出的代码修复建议尚未落地，需评审后实施）

---

## 第一部分　AiRobot 的 `Invalid watch source` 告警

### 1.1 现象

本地站点验证时，浏览器控制台在 `/home` 页面打印：

```
[Vue warn]: Invalid watch source: /home
```

### 1.2 定位（本项目实际根因）

- 文件：[AiRobot.vue](file:///e:/ICT/Medical/ylysh-web/src/components/AiRobot.vue#L991-L1001)
- 问题代码（第 991 行）：

```js
watch(route.path, () => {
  backendSuggestions.value = []
  quickMenuOpen.value = false
  settingsOpen.value = false
  selectedText.value = ''
  refreshPendingAlerts().then(() => showPageHint(pageHint()))
  scheduleWakeStart()
})
```

`route.path` 是**取值表达式**：在 `watch()` 被调用时，它先被求值为字符串 `'/home'`，再传给 `watch`。Vue 收到的「数据源」是一个**普通字符串**，不是响应式引用、也不是 getter 函数，因此判定为无效数据源并告警。

对照同文件第 896 行的**正确写法**：

```js
watch(() => route.path, () => { ... })
```

### 1.3 告警含义

`Invalid watch source` 表示 `watch` 的第一个参数（数据源）无法被 Vue 的响应式系统追踪，**监听不会按预期触发**。它不是运行时异常，不会导致崩溃，但会让依赖该监听的副作用静默失效。

本项目中受影响的行为：**切换路由时**（第 991 行监听器）本应执行「清空后端建议、收起浮层、刷新待处理预警、展示页面提示、重启唤醒监听」。由于监听无效，这些动作只会在组件首次创建时执行一次，跨页切换时不再触发，可能导致：

- 浮层（快捷菜单/设置）在切页后仍保持展开；
- 新页面的主动提示缺失；
- `backendSuggestions` 未清空，残留上一页面上下文。

### 1.4 触发场景

满足以下任一条件即触发：

| 场景 | 示例 | 是否有效 |
| --- | --- | --- |
| 传入**基本类型值** | `watch(route.path, cb)`、`watch('foo', cb)`、`watch(1, cb)` | ❌ 无效 |
| 传入 `ref` 的**当前值** | `watch(count.value, cb)` | ❌ 无效 |
| 传入**普通对象/数组字面量** | `watch({ a: 1 }, cb)` | ❌ 无效（每次都是新对象） |
| 传入 `ref` | `watch(count, cb)` | ✅ 有效 |
| 传入 `reactive` 对象 | `watch(state, cb)`（隐式 deep） | ✅ 有效 |
| 传入 **getter 函数** | `watch(() => route.path, cb)` | ✅ 有效 |
| 传入**数组（混合来源）** | `watch([a, () => b], cb)` | ✅ 有效 |

关键判定规则：**数据源必须是「响应式引用」或「返回值的函数」**。直接写属性路径（`route.path`）属于取值，不是来源。

### 1.5 常见原因

1. **把属性访问当成数据源**：`watch(route.path, cb)`、`watch(props.row.id, cb)`。
2. **在 `ref` 上多点了一层 `.value`**：`watch(count.value, cb)`（模板里可省 `.value`，但传给 `watch` 时不能带 `.value`）。
3. **把字符串常量当数据源**：`watch(pageName, cb)`，而 `pageName` 只是普通变量。
4. **watch 的目标是 props 里的原始类型且直接传值**：应改为 `watch(() => props.id, cb)`。
5. **拼写/作用域错误导致传入了意外值**：变量名写错时，可能传入 `undefined` 或字符串，同样报此告警（注意告警会打印实际传入值，可据此反推）。
6. **Vue 2 迁移遗留**：Vue 2 允许 `watch` 字符串指向 `this.$data` 路径，Vue 3 组合式 API 不支持，迁移时易误留。

### 1.6 排查步骤

1. **读取告警中的实际值**：`Invalid watch source: /home` 中的 `/home` 就是被传入的值，据此定位到具体表达式。
2. **在控制台复现**：
   ```js
   import { watch } from 'vue'
   const route = useRoute()
   watch(route.path, () => {})   // 复现：打印 Invalid watch source: /home
   ```
3. **全局检索同类写法**（本项目方法）：
   ```bash
   grep -rn "watch(" ylysh-web/src --include=*.vue --include=*.js
   ```
   逐条确认首参是 `() => ...`、`ref`、`reactive` 或数组。
4. **确认监听是否真的失效**：在回调中加 `console.log`，切换路由观察是否触发。
5. **检查 DevTools**：Vue Devtools 的「Components → Setup」可查看响应式引用，确认目标是否为 `ref`/`reactive`。

### 1.7 解决方法

**原则**：把「取值」改为「来源」。

```js
// ❌ 错误
watch(route.path, () => { ... })

// ✅ 正确：getter 形式
watch(() => route.path, () => { ... })

// ✅ 也可用 computed 作为来源
const path = computed(() => route.path)
watch(path, () => { ... })
```

本项目修复（[AiRobot.vue](file:///e:/ICT/Medical/ylysh-web/src/components/AiRobot.vue#L991-L1001)）：

```diff
- watch(route.path, () => {
+ watch(() => route.path, () => {
    backendSuggestions.value = []
    quickMenuOpen.value = false
    settingsOpen.value = false
    selectedText.value = ''
    refreshPendingAlerts().then(() => showPageHint(pageHint()))
    scheduleWakeStart()
  })
```

> 说明：第 896 行已是 `watch(() => route.path, ...)`，说明该文件同时存在正确与错误两种写法，修复时不要误改正确的那处。

### 1.8 验证方法

| 步骤 | 判据 |
| --- | --- |
| 1. 重新加载 `/home` | 控制台不再出现 `Invalid watch source` |
| 2. 手动切页（如 `/home` → `/plan`） | 浮层收起、页面提示更新为 plan 文案 |
| 3. 检查预警刷新 | 切页后待处理预警数量与页面一致 |
| 4. 回归测试 | `npx vitest run`（470 用例）保持通过 |

### 1.9 延伸：相关但不同的告警

| 告警 | 含义 | 处理 |
| --- | --- | --- |
| `Invalid watch source: xxx` | 数据源不可追踪 | 改为 getter/ref |
| `Maximum recursive updates exceeded` | 副作用里改写被监听值，循环触发 | 消除循环依赖或加守卫 |
| `Watch source must be declared...`（lint） | ESLint 规则提示 | 同上使用 getter |
| 监听「不触发」但无告警 | 浅监听未覆盖嵌套变更 | 加 `{ deep: true }`（注意性能） |

---

## 第二部分　CORS 跨域配置

### 2.1 请求链路与「谁在跨域」

本项目有两条链路，CORS 判定取决于**浏览器看到的 `Origin`**：

```text
链路 A（开发）
  浏览器 http://127.0.0.1:5173  ──/backend/**──▶  Vite 代理  ──▶  127.0.0.1:8080
  浏览器的 Origin = http://127.0.0.1:5173

链路 B（生产）
  浏览器 http://<站点域名>/  ──/backend/**──▶  nginx  ──▶  api:8080
  浏览器的 Origin = http://<站点域名>
```

**关键点**：Vite 代理与 nginx 转发时，默认**保留浏览器的 `Origin` 头**。因此后端收到的 `Origin` 始终是浏览器地址栏的源，而不是代理的源。这正是「同源 GET 正常、POST 被拒」的根因——**GET 简单请求不校验也可渲染，带 `Origin` 的 POST 必须通过预检/校验**。

### 2.2 核心机制

| 概念 | 说明 |
| --- | --- |
| 简单请求 | 方法为 GET/HEAD/POST，且 `Content-Type` 为 `text/plain`/`multipart/form-data`/`application/x-www-form-urlencoded`，无自定义头。**不触发预检**，但浏览器仍会检查响应的 `Access-Control-Allow-Origin`。 |
| 预检请求（Preflight） | 非简单请求（如 `Content-Type: application/json` 的 POST）先发 `OPTIONS`，带 `Access-Control-Request-Method` / `Access-Control-Request-Headers`。 |
| `Origin` | 浏览器自动添加，格式为 `协议://主机:端口`，**端口不同即不同源**。 |
| 凭证模式 | `withCredentials`/`mode: 'include'` 时，服务端**不得**用 `*` 通配，必须回显具体 Origin。 |
| 预检缓存 | `Access-Control-Max-Age`（本项目 3600s）内复用预检结果。 |

### 2.3 本项目配置现状

**后端** [CorsConfig.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/config/CorsConfig.java)：

```java
@Configuration
public class CorsConfig implements WebMvcConfigurer {
    private final String[] allowedOrigins;
    public CorsConfig(@Value("${app.cors.allowed-origins}") String allowedOrigins) { ... }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOrigins(allowedOrigins)
                .allowCredentials(true)
                .allowedMethods("GET", "HEAD", "POST", "PUT", "DELETE")
                .allowedHeaders("Origin", "Content-Type", "Accept")
                .maxAge(3600);
    }
}
```

**配置项** [application.yml](file:///e:/ICT/Medical/src/main/resources/application.yml#L291-L296)：

```yaml
app:
  cors:
    allowed-origins: ${APP_CORS_ALLOWED_ORIGINS:http://localhost:5173,http://127.0.0.1:5173}
```

**前端代理** [vite.config.js](file:///e:/ICT/Medical/ylysh-web/vite.config.js#L24-L36)：

```js
server: {
  port: 5173,
  proxy: { '/backend': { target: 'http://127.0.0.1:8080', changeOrigin: false } }
}
```

**生产 nginx** [nginx.conf](file:///e:/ICT/Medical/nginx.conf#L20-L34)：`location /backend/ { proxy_pass http://api:8080/; }`，未改写 `Origin`。

### 2.4 正确配置步骤

**第 1 步：确定所有合法 Origin**
枚举前端所有访问入口（开发端口、生产域名、可能的 IP 访问），例如：

```
http://localhost:5173,http://127.0.0.1:5173,http://<生产域名>
```

**第 2 步：后端注入白名单**
- 本地默认值写在 `application.yml`；
- 部署时用环境变量覆盖（**不要写死到代码**）：
  ```bash
  APP_CORS_ALLOWED_ORIGINS=http://localhost:5173,http://127.0.0.1:5173,http://<生产域名>
  ```

**第 3 步：确认 `allowCredentials` 与白名单匹配**
本项目需要凭证（登录态），必须：
- 使用**具体 Origin 列表**（`allowedOrigins`），不可用 `*`；
- `allowCredentials(true)` 与具体 Origin 共存是安全的。

**第 4 步：代理层与后端一致**
- Vite 代理保留 `Origin`（`changeOrigin: false`）时，后端白名单必须包含**浏览器源**；
- 若改用 `changeOrigin: true`，后端将只看到 `Origin: http://127.0.0.1:8080`，需把该源加入白名单——**不推荐**，会掩盖真实来源且与 nginx 行为不一致。

**第 5 步：预检与响应头对齐**
- `allowedHeaders` 必须覆盖前端实际发送的自定义头（如 `Authorization`、`X-Requested-With`）；
- 若前端读取自定义响应头，需 `exposedHeaders`；
- 需要 Cookie 时确认 `Access-Control-Allow-Credentials: true`。

### 2.5 常见配置错误场景

| # | 错误场景 | 报错 / 表现 | 修正 |
| --- | --- | --- | --- |
| E1 | 端口未加白名单（如仅 5173，实际用 5175） | `403 Invalid CORS request`（Spring 默认文案） | 将该 Origin 加入白名单 |
| E2 | `allowedOrigins("*")` + `allowCredentials(true)` | `Value '*' cannot be used with allowCredentials` 或浏览器报 `wildcard origin not allowed` | 改为具体 Origin 列表 |
| E3 | 白名单含尾部斜杠 `http://x:5173/` | Origin 不匹配，静默拒绝 | 去掉 `/` |
| E4 | 只配 `allowedOriginPatterns("*")` 未回显 Origin | 响应缺少 `ACAO` | 用 `allowedOrigins` 精确回显 |
| E5 | 预检 404（`OPTIONS` 未被映射/被安全框架拦截） | `Preflight response doesn't pass access control check` | 确保 `/**` 覆盖 `OPTIONS`，并放行 |
| E6 | `allowedHeaders` 未含 `Content-Type` | 预检失败，提示 `header not allowed` | 补充头部清单 |
| E7 | 多套 CORS 配置冲突（`@CrossOrigin` + 全局 + 安全框架） | 响应头重复或缺失 | 只保留一处全局配置 |
| E8 | 生产用 `http`、白名单写 `https`（或反之） | 跨源判定失败 | 协议严格一致 |
| E9 | 前端 `baseURL` 与代理前缀不一致（如 `/api` 直连） | 请求根本没走代理，直连 8080 被拒 | 统一走 `/backend` |
| E10 | 开发服务器重启后端口漂移（5173→5175） | 突然 403 | 固定端口或把漂移端口加入白名单 |

### 2.6 验证配置有效性的方法

**① 预检请求（最关键）**

```bash
curl -i -X OPTIONS 'http://127.0.0.1:8080/api/auth/login' \
  -H 'Origin: http://127.0.0.1:5173' \
  -H 'Access-Control-Request-Method: POST' \
  -H 'Access-Control-Request-Headers: content-type'
```

期望响应：

```http
HTTP/1.1 200
Access-Control-Allow-Origin: http://127.0.0.1:5173
Access-Control-Allow-Methods: GET,HEAD,POST,PUT,DELETE
Access-Control-Allow-Headers: Origin,Content-Type,Accept
Access-Control-Allow-Credentials: true
Access-Control-Max-Age: 3600
```

**② 未授权 Origin（应被拒绝）**

```bash
curl -i -X OPTIONS 'http://127.0.0.1:8080/api/auth/login' \
  -H 'Origin: http://127.0.0.1:5175' \
  -H 'Access-Control-Request-Method: POST'
```

期望：`403` 且响应体含 `Invalid CORS request`（这正是 5175 的表现）。

**③ 浏览器 DevTools 核对清单**

| 检查项 | 判据 |
| --- | --- |
| 请求头 | 是否带 `Origin` |
| 响应头 | 是否回显 `Access-Control-Allow-Origin`（值 = 请求 Origin） |
| 预检 | `OPTIONS` 是否 200，`ACAM`/`ACAH` 是否含实际方法与头 |
| Console | 是否出现 CORS 相关红色报错 |
| Network | 失败请求的 Status 与 Response |

**④ 端到端冒烟**
在页面上执行一次**写操作**（登录、补记已服、发送消息），确认无 403 且数据落库。

### 2.7 配置不当引发的典型报错

| 报错文案 | 触发原因 | 定位方向 |
| --- | --- | --- |
| `Invalid CORS request`（403） | Origin 不在白名单 | 查 `APP_CORS_ALLOWED_ORIGINS` 是否含浏览器源（含端口） |
| `Access-Control-Allow-Origin header is missing` | 白名单不匹配或配置未生效 | 同上；确认配置类被 Spring 加载 |
| `The value '*' cannot be used for Access-Control-Allow-Origin when credentials flag is true` | 通配 + 凭证 | 改为具体 Origin |
| `Preflight response is not successful` / `StatusCode 405` | `OPTIONS` 未放行 | 确认 `/**` 映射、无安全框架拦截 |
| `Request header field xxx is not allowed` | `allowedHeaders` 缺项 | 补充自定义头 |
| `Cannot use wildcard in Access-Control-Allow-Origin` | 浏览器侧校验失败 | 服务端改具体 Origin |
| `Blocked by CORS policy: No 'Access-Control-Allow-Origin'`（GET 也失败） | 响应未回显 | 查过滤器顺序/代理是否剥离响应头 |

### 2.8 本项目实测案例（5175）

**现象**：dev server 因 5173/5174 被占用自动漂移到 **5175**；页面渲染与 GET 数据加载全部正常，但 `POST /backend/api/auth/login` 返回 `403 Invalid CORS request`。

**根因**：
- 后端白名单仅 `http://localhost:5173,http://127.0.0.1:5173`（[application.yml](file:///e:/ICT/Medical/src/main/resources/application.yml#L296)）；
- Vite 代理保留浏览器 `Origin: http://127.0.0.1:5175`；
- 5175 不在白名单 → Spring 的 `CorsFilter` 拒绝。

**两种修法（二选一）**：

```bash
# 方案 A（推荐）：固定使用配置端口 5173，或在 5173 被占用时释放端口
# 方案 B：把漂移端口纳入白名单（本地临时）
APP_CORS_ALLOWED_ORIGINS=http://localhost:5173,http://127.0.0.1:5173,http://127.0.0.1:5175
```

**长期建议**：在 `.env`/启动脚本中固定 Vite 端口，或在代理层统一 `Origin` 处理，避免端口漂移导致环境差异。

---

## 第三部分　检查清单（速查）

### watch 告警

- [ ] 告警中的值是否等于某个属性路径的当前值？
- [ ] `watch` 首参是否为 `() => ...` / `ref` / `reactive` / 数组？
- [ ] 是否存在 `watch(xxx.value, ...)`？
- [ ] 切页/改值后回调是否真的触发？
- [ ] 同文件是否还有正确写法被误改？

### CORS

- [ ] 浏览器 `Origin` 是否在白名单内（**含端口、含协议**）？
- [ ] 是否误用 `*` 与凭证共存？
- [ ] `OPTIONS` 预检是否返回 200 且带回显 Origin？
- [ ] `allowedHeaders` 是否覆盖前端自定义头？
- [ ] 是否存在多处 CORS 配置冲突？
- [ ] 生产域名是否已加入白名单并通过环境变量注入？
- [ ] 代理（Vite/nginx）是否意外改写或剥离 `Origin`/响应头？

---

## 变更记录

| 日期 | 变更 | 说明 |
| --- | --- | --- |
| 2026-12-07 | 建立文档 | 基于本地站点验证发现的 `Invalid watch source` 与 5175 CORS 实测案例整理 |
