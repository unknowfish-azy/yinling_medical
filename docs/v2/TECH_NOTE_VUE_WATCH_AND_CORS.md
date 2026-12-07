# 技术说明：AiRobot `watch` 告警与 CORS 配置

> 适用项目：银铃药守（ylysh）
> 涉及模块：`ylysh-web/src/components/AiRobot.vue`、`ylysh-web/src/api/agent.js`、`ylysh-web/src/api/request.js`、`src/main/java/.../config/CorsConfig.java`、`nginx.conf`
> 文档目的：从源码层面解释 `Invalid watch source` 告警的触发机制与排查方法，并给出 AiRobot 请求链路上 CORS 的作用范围、错误类型与可落地的配置/校验步骤
> 状态：**说明文档**（watch 问题已修复，见 1.7；CORS 为架构性说明）
> 取证版本：Vue **3.5.44**（`vue` 与 `@vue/reactivity` 均为 3.5.44）、Spring Boot 3.3.5 / Spring Framework **6.1.14**

---

## 第一部分　AiRobot 的 `Invalid watch source` 告警

### 1.1 现象与完整文案

本地站点验证时，浏览器控制台在 `/home` 页面打印：

```
[Vue warn]: Invalid watch source: /home
A watch source can only be a getter/effect function, a ref, a reactive object, or an array of these types.
```

这段文案由 `@vue/reactivity` 的 `warnInvalidSource` 生成，**两行**：第一行打印被传入的「数据源」实际值，第二行是固定说明。告警中 `/home` 就是 `watch()` 实际收到的那个值。

### 1.2 技术含义

`Invalid watch source` 表示 `watch()` 的**第一个参数（数据源）无法被响应式系统追踪**，因此：

- 监听器**不会按预期触发**（回调永不执行，或只在 `immediate` 时执行一次）；
- 它不是运行时异常，不会导致崩溃或报错堆栈；
- 危害是**静默失效**：依赖该监听的副作用全部丢失，且没有任何后续报错提示。

在本项目中，受影响的是 AiRobot 切页时的清理与刷新逻辑（详见 1.4）。

### 1.3 底层触发机制（Vue 3.5.44 源码）

Vue 的 `watch` 分为两层：`@vue/runtime-core` 负责调度（`flush`/job），`@vue/reactivity` 负责依赖收集与触发判定。告警发生在**第二层**。

#### 1.3.1 runtime-core：`watch` 只是转发

`node_modules/@vue/runtime-core/dist/runtime-core.esm-bundler.js`：

```js
// L875-L882
function watch(source, cb, options) {
  if (__DEV__) {
    if (isRef(source)) console.warn(`\`watch(ref)\` ...`);
    // ... 签名提示
  }
  return doWatch(source, cb, options);
}
```

`doWatch`（L883 起）在 DEV 下注入告警回调，再委托给 `@vue/reactivity` 的 `watch`：

```js
// L902-L903
const baseWatchOptions = {
  ...options,
  onWarn: warn$1
};
// L949
const watchHandle = watch$1(source, cb, baseWatchOptions); // watch$1 即 @vue/reactivity 的 watch
```

`onWarn` 会被透传到 `warnInvalidSource`（见下），这就是告警最终打印到控制台的原因。

#### 1.3.2 reactivity：数据源判定树与 `warnInvalidSource`

`node_modules/@vue/reactivity/dist/reactivity.cjs.js` 中 `watch` 起始行为：

```js
// L1848-L1854
const warnInvalidSource = (s) => {
  (options.onWarn || warn)(
    'Invalid watch source: ',
    s,
    'A watch source can only be a getter/effect function, a ref, a reactive object, or an array of these types.'
  );
};
```

`watch` 内部按**固定顺序**判定数据源类型（L1867 起）：

| 顺序 | 判定 | getter 取值 | `forceTrigger` |
| --- | --- | --- | --- |
| 1 | `isRef(source)` | `() => source.value` | `isShallow(source)` |
| 2 | `isReactive(source)` | `reactiveGetter` | **`true`** |
| 3 | `isArray(source)`（多源） | 逐元素：ref→`.value`；reactive→`reactiveGetter`；function→调用；**否则 `warnInvalidSource(s)` 并返回 `undefined`** | `source.some(s => isReactive(s) \|\| isShallow(s))` |
| 4 | `isFunction(source)` | 有 cb 时 `() => source()`（带调用上下文） | — |
| 5 | 其它（字符串、数字、普通对象字面量……） | `getter = NOOP`，并调用 `warnInvalidSource(source)` | — |

对应源码片段：

```js
// L1867-L1872  ref / reactive
if (isRef(source)) {
  getter = () => source.value;
  forceTrigger = isShallow(source);
} else if (isReactive(source)) {
  getter = reactiveGetter(source);
  forceTrigger = true;
}
// L1873-L1886  数组多源：非法元素逐个告警
else if (isArray(source)) {
  forceTrigger = source.some((s) => isReactive(s) || isShallow(s));
  getter = () => source.map((s) => {
    if (isRef(s)) return s.value;
    else if (isReactive(s)) return reactiveGetter(s);
    else if (isFunction(s)) return call ? call(s, 2) : s();
    else { warnInvalidSource(s); return void 0; }   // ← 告警点之一
  });
}
// L1887-L1908  函数（getter / effect）
else if (isFunction(source)) { ... }
// L1909-L1912  兜底：告警
else {
  getter = NOOP;
  warnInvalidSource(source);                          // ← AiRobot 命中这里
}
```

`reactiveGetter`（L1855-L1860）与 `deep` 的关系：

```js
function reactiveGetter(target) {
  const targetIsArray = Array.isArray(target);
  if (!targetIsArray) return deep ? target : traverse(target);
  return isShallow2 || deep === false || deep === 0 ? traverse(target, 1) : traverse(target);
}
```

注意：**`reactive` 数据源默认 `forceTrigger = true`**，且 `deep` 未显式设为 `false` 时会 `traverse` 全深度读取。这就是「监听 reactive 对象等价于深度监听」的实现来源——它不是靠 `deep:true`，而是靠 `forceTrigger + traverse`。

#### 1.3.3 回调触发条件

`watch` 的 job 是否执行，取决于（L1936-L1942）：

```js
const job = () => {
  if (!(effect2.active && effect2.dirty)) return;
  if (cb) {
    const newValue = effect2.run();
    if (immediateFirstRun || deep || forceTrigger || hasChanged(newValue, oldValue)) {
      cb(newValue, oldValue, onCleanup);   // ← 只有这里才回调
      oldValue = newValue;
    }
  } else { ... }
};
```

结论：**当数据源被判定为非法（落到第 5 类）时，`getter = NOOP`，不读取任何响应式属性，`effect` 收集不到依赖，`job` 永远不会被触发**，回调形同虚设。

#### 1.3.4 仅 DEV 构建告警

`Invalid watch source` 字符串只存在于开发构建：

| 构建 | 是否含 `Invalid watch source` | 是否含 `warnInvalidSource` |
| --- | --- | --- |
| `reactivity.cjs.js`（DEV） | 是 | 是 |
| `reactivity.esm-browser.js`（DEV） | 是 | 是 |
| `reactivity.cjs.prod.js`（PROD） | **否** | **否** |
| `reactivity.esm-browser.prod.js`（PROD） | **否** | **否** |

即：**生产构建下该告警不会打印，但监听失效的问题依然存在**。因此不能以「生产环境看不到告警」作为修复依据。

### 1.4 AiRobot 根因定位（已修复）

问题代码位于 [AiRobot.vue](file:///e:/ICT/Medical/ylysh-web/src/components/AiRobot.vue#L994-L1009)（修复前为 L991）：

```js
// ❌ 修复前：route.path 是「取值表达式」
watch(route.path, () => {
  backendSuggestions.value = []
  quickMenuOpen.value = false
  settingsOpen.value = false
  selectedText.value = ''
  refreshPendingAlerts().then(() => showPageHint(pageHint()))
  scheduleWakeStart()
})
```

`route.path` 在 `watch()` 被调用时**先被求值**，得到字符串 `'/home'`，再传入 `watch`。于是数据源判定落到第 5 类：`getter = NOOP` + `warnInvalidSource('/home')`。回调永不触发。

该监听器本应负责**切页时**的「清空后端建议、收起快捷菜单/设置浮层、清掉划词、刷新待处理预警、展示新页面提示、重启唤醒监听」。由于失效，这些动作只在组件首次创建时执行一次（首屏由 `onMounted` 承担，见 [AiRobot.vue L806/L839-L840](file:///e:/ICT/Medical/ylysh-web/src/components/AiRobot.vue#L806-L840)），跨页切换时不再触发，导致：

- 浮层（快捷菜单/设置）切页后仍保持展开；
- 新页面的主动提示缺失；
- `backendSuggestions` 残留上一页面上下文。

对照同文件**正确写法**（[L896](file:///e:/ICT/Medical/ylysh-web/src/components/AiRobot.vue#L896-L932)）：

```js
watch(() => route.path, (newPath, oldPath) => { ... })   // ✅ 传 getter，不是取值
```

AiRobot 现有 6 处 `watch` 首参核对（均已合法）：

| 行号 | 写法 | 判定 |
| --- | --- | --- |
| [L248](file:///e:/ICT/Medical/ylysh-web/src/components/AiRobot.vue#L248-L255) | `watch(sosDialogOpen, cb)` | ✅ ref |
| [L896](file:///e:/ICT/Medical/ylysh-web/src/components/AiRobot.vue#L896-L932) | `watch(() => route.path, cb)` | ✅ getter |
| [L964](file:///e:/ICT/Medical/ylysh-web/src/components/AiRobot.vue#L964-L984) | `watch(open, cb)` | ✅ ref |
| [L986](file:///e:/ICT/Medical/ylysh-web/src/components/AiRobot.vue#L986-L992) | `watch([robotSpeaking, sending], cb)` | ✅ ref 数组 |
| [L994](file:///e:/ICT/Medical/ylysh-web/src/components/AiRobot.vue#L994-L1009) | `watch(() => route.path, cb, { immediate:false, deep:false })` | ✅ getter（修复后） |
| [L1011](file:///e:/ICT/Medical/ylysh-web/src/components/AiRobot.vue#L1011-L1031) | `watch(messages, cb, { deep:true })` | ✅ ref + 显式 deep |

### 1.5 所有触发场景（按出现频率从高到低）

| 频率 | 场景 | 示例 | 判定 |
| --- | --- | --- | --- |
| ★★★ 最高 | **把属性访问当数据源**（取值表达式） | `watch(route.path, cb)`、`watch(props.row.id, cb)` | ❌ 落到第 5 类 |
| ★★★ 最高 | **对 `ref` 多写了 `.value`** | `watch(count.value, cb)` | ❌ 传入基本类型 |
| ★★☆ 高 | **把字符串/数字常量当数据源** | `watch(pageName, cb)`、`watch(1, cb)` | ❌ 第 5 类 |
| ★★☆ 高 | **数组多源里混入非法元素** | `watch([count, 'foo'], cb)` | ⚠️ 逐个 `warnInvalidSource`，该元素 getter 为 `undefined` |
| ★☆☆ 中 | **变量名拼写/作用域错误**导致传入意外值 | 变量写错，实际传入 `undefined`/字符串 | ❌ 第 5 类（告警会打印实际值，可反推） |
| ★☆☆ 中 | **Vue 2 迁移遗留** | Vue 2 允许字符串指向 `this.$data` 路径，Vue 3 组合式 API 不支持 | ❌ 第 5 类 |
| ★☆☆ 中 | **普通对象/数组字面量** | `watch({ a: 1 }, cb)` | ❌ 第 5 类（每次都是新对象） |
| ☆☆☆ 低 | **把 `reactive` 当 getter 用**（误解） | `watch(state, cb)` 本身合法，但若写成 `watch(() => state, cb)` 会退化为浅监听 | ⚠️ 语义错误，不告警 |

**判定口诀**：数据源必须是「响应式引用（ref/reactive）」或「返回值的函数（getter）」或「这些类型的数组」。直接写属性路径（`route.path`）属于**取值**，不是**来源**。

### 1.6 系统化排查流程（复现 → 根因确认）

**第 1 步：读取告警中的实际值，反推表达式**
- 告警 `Invalid watch source: /home` 中的 `/home` 就是被传入的值。
- 验证：在源码中搜索能产生该值的表达式（如 `route.path`）。
- 判据：值 = 某属性路径的当前值 → 高度怀疑「取值当源」。

**第 2 步：最小复现**
```js
import { watch } from 'vue'
const route = useRoute()
watch(route.path, () => {})   // 复现：打印 Invalid watch source: /home
```
- 判据：控制台稳定复现，且回调一次都不执行。

**第 3 步：全局检索同类写法**
```bash
grep -rn "watch(" ylysh-web/src --include=*.vue --include=*.js
```
逐条确认首参是 `() => ...`、`ref`、`reactive` 或数组。
- 判据：首参为裸属性/裸值即命中。

**第 4 步：确认监听是否真的失效**
- 在回调首行加 `console.log('watch fired')`，切换路由/改变目标值。
- 判据：回调不打印 = 依赖未收集 = 数据源非法（或浅监听未覆盖嵌套变更）。

**第 5 步：用 DevTools 交叉验证**
- Vue Devtools「Components → Setup」查看目标是否为 `ref`/`reactive`。
- 判据：若目标是普通值，则确认第 5 类。

**第 6 步：根因确认**
- 对照 1.3.2 的判定树，确认落入第 5 类（`getter = NOOP`）。
- 判据：告警值 = 传入值，且该值非 ref/reactive/function/array。

### 1.7 修复与验证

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

本项目修复（提交 `39796a1`「fix(web): 修复 AiRobot 切页 watch 监听失效（改用 getter 数据源）」）：

```diff
- watch(route.path, () => {
+ watch(() => route.path, (newPath, oldPath) => {
+   if (newPath === oldPath) return
    backendSuggestions.value = []
    quickMenuOpen.value = false
    settingsOpen.value = false
    selectedText.value = ''
    refreshPendingAlerts().then(() => showPageHint(pageHint()))
    scheduleWakeStart()
- })
+ }, { immediate: false, deep: false })
```

同时补了 `newPath === oldPath` 守卫，避免路由同参刷新（如仅 `query` 变化）时重复清理。

**验证方法**：

| 步骤 | 判据 |
| --- | --- |
| 1. 重新加载 `/home` | 控制台不再出现 `Invalid watch source` |
| 2. 手动切页（`/home` → `/plan`） | 浮层收起、页面提示更新为 plan 文案 |
| 3. 检查预警刷新 | 切页后待处理预警数量与页面一致 |
| 4. 回归测试 | `npx vitest run`（470 用例）保持通过 |

> 注意：第 896 行已是 `watch(() => route.path, ...)`，同文件同时存在正确与错误两种写法，修复时**不要误改正确的那处**。

### 1.8 相关但不同的告警

| 告警 / 现象 | 含义 | 处理 |
| --- | --- | --- |
| `Invalid watch source: xxx` | 数据源不可追踪（落到判定树第 5 类） | 改为 getter/ref |
| `Maximum recursive updates exceeded` | 副作用里改写被监听值，循环触发 | 消除循环依赖或加守卫 |
| `Watch source must be declared...`（lint） | ESLint 规则提示 | 同上使用 getter |
| 监听「不触发」但无告警 | 浅监听未覆盖嵌套变更 | 加 `{ deep: true }`（注意性能） |
| `watch(ref)` 提示「在 setup() 中使用 watch(ref) 不会有什么效果」 | 无 cb、无 deep 的 ref 监听 | 补 cb 或 deep |

---

## 第二部分　AiRobot 的 CORS 跨域配置

### 2.1 AiRobot 请求矩阵（谁触发预检）

AiRobot 的请求统一走 `request`（axios，`baseURL: '/backend'`）或原生 `fetch`（SSE）。关键事实：**`request.js` 的请求拦截器会给所有请求注入 `Authorization: Bearer <token>`**（[request.js L85-L102](file:///e:/ICT/Medical/ylysh-web/src/api/request.js#L85-L102)，命中 `/api/agent/**` 时用 `getToken()`）。

| 请求 | 方法 | Content-Type | 自定义头 | 是否预检 |
| --- | --- | --- | --- | --- |
| `/api/agent/chat`、`/voice/command`、`/tts`、`/feedback`、`/llm/test`、`/alerts/scan`、`/pending/{id}/confirm|dismiss`、`/alerts/{id}/confirm|dismiss`、`/proactive/{id}/read|reply|dismiss` | POST | `application/json` | `Authorization` | **是**（JSON 非简单类型 + 自定义头） |
| `/api/agent/image`（[agent.js L90-L96](file:///e:/ICT/Medical/ylysh-web/src/api/agent.js#L90-L96)） | POST | `multipart/form-data` | `Authorization` | **是**（`Authorization` 自定义头） |
| `/api/voice/asr`（[record.js L10-L17](file:///e:/ICT/Medical/ylysh-web/src/api/record.js#L10-L17)） | POST | `multipart/form-data` | `Authorization` | **是** |
| `/api/agent/chat/stream`（[agent.js L118-L160](file:///e:/ICT/Medical/ylysh-web/src/api/agent.js#L118-L160)） | POST | `application/json` + `Accept: text/event-stream` | `Authorization` | **是** |
| `/api/agent/voice/catalog`、`/voice/status`、`/roles`、`/persona`、`/tools`、`/llm/status`、`/alerts`、`/pending`、`/proactive`、`/proactive/recent`、`/trajectory/report`、`/trajectory/recent` | GET | — | `Authorization` | **跨源时是**；同源 GET 无 `Origin`（见 2.3） |

**核心推论**：AiRobot 的**写操作全部带 `Authorization` 自定义头**，因此**必然触发预检**。白名单缺失时，流式问答、图片识别、语音合成、待处理动作确认等会**整体失败**，而不只是某个接口。

### 2.2 CORS 在 AiRobot 架构中的作用与生效范围

#### 2.2.1 三种托管链路

```text
链路 A（开发）  浏览器 http://127.0.0.1:5173 ──/backend/**──▶ Vite 代理 ──▶ localhost:8080
链路 B（生产）  浏览器 http://<站点域名>/   ──/backend/**──▶ nginx      ──▶ api:8080
链路 C（便携）  浏览器 http://localhost:8080 ──/backend/**──▶ 后端 ApiPrefixFilter 剥离前缀 ──▶ 控制器
```

三条链路都通过 `/backend` 前缀把请求转发到 8080，且**都保留浏览器的 `Origin`**：

- Vite：[vite.config.js L24-L37](file:///e:/ICT/Medical/ylysh-web/vite.config.js#L24-L37) `changeOrigin: true` 只改写 `Host` 为 `localhost:8080`，**不改 `Origin`**（已核对 Vite 7.2.9 打包源码：`changeOrigin` 仅作用于 `outgoing.headers.host`）。
- nginx：[nginx.conf L20-L34](file:///e:/ICT/Medical/nginx.conf#L20-L34) `proxy_set_header Host $host;`，`Origin` 原样透传。
- 后端便携模式：[ApiPrefixFilter.java L31-L40](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/config/ApiPrefixFilter.java#L31-L40) 只改 `requestURI`，不动头。

#### 2.2.2 后端判定：`CorsUtils.isCorsRequest`（Spring 6.1.14）

Spring 是否启用 CORS 处理，取决于 `CorsUtils.isCorsRequest`（反编译 `spring-web-6.1.14.jar`）：

```java
public static boolean isCorsRequest(HttpServletRequest request) {
    String origin = request.getHeader("Origin");
    if (origin == null) return false;
    URI originUri = URI.create(origin);
    String scheme = originUri.getScheme();
    String host = originUri.getHost();
    int originPort = originUri.getPort();          // 未显式写端口时为 -1
    int requestPort = request.getServerPort();     // Host 无端口时为 80/443
    return !(scheme.equalsIgnoreCase(request.getScheme())
            && host.equalsIgnoreCase(request.getServerName())
            && originPort == requestPort);
}
```

两个关键推论：

1. **必须带 `Origin` 头**：浏览器只在「非 GET/HEAD 请求」或「跨源 GET/HEAD」时发送 `Origin`（MDN：Fetch 的 GET/HEAD 不设 `Origin`）。因此 AiRobot 的 **POST 写请求一定带 `Origin`**，GET 在同源代理下通常不带。
2. **默认端口陷阱**：`Origin: http://x` 的端口解析为 `-1`，而 `getServerPort()` 返回 `80`/`443`，二者永不相等 → **即使「同源」的默认端口请求也会被判定为 CORS 请求**。这就是本项目在代理链路下仍强制 CORS 的根本原因。

#### 2.2.3 生效范围结论

- **作用**：CORS 配置（[CorsConfig.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/config/CorsConfig.java)）决定「哪些浏览器源可以调用 8080 上的 `/api/**`」，是 AiRobot 所有写请求能否落地的**前置门禁**。
- **生效范围**：`addMapping("/**")` 覆盖全部路径，包括 `/api/agent/**`；预检 `OPTIONS` 由 Spring MVC 的 `PreFlightHandler` 处理，[AuthInterceptor.java L38-L40](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/config/AuthInterceptor.java#L34-L40) 显式对 `OPTIONS` 直接 `return true`，避免预检被 401 拦截。
- **为何代理同链路仍会 403**：Vite `changeOrigin: true` 让后端看到 `Host: localhost:8080`，而 `Origin` 是浏览器源 `127.0.0.1:5173`，`isCorsRequest` 判定为真 → 白名单必须包含浏览器源。端口一漂移（如 5175）即 403。
- **生产**：nginx 传 `Host: $host`，但受「默认端口 -1」陷阱影响，仍按 CORS 处理，故 `APP_CORS_ALLOWED_ORIGINS=http://47.110.73.0` 是必需的。

#### 2.2.4 当前配置（实际代码，非旧文档写法）

[CorsConfig.java](file:///e:/ICT/Medical/src/main/java/com/example/ylysh/config/CorsConfig.java#L22-L38)：

```java
@Configuration
public class CorsConfig implements WebMvcConfigurer {
    private final String[] allowedOrigins;

    public CorsConfig(@Value("${app.cors.allowed-origins:http://localhost:5173,http://127.0.0.1:5173}")
                      String allowedOrigins) {
        this.allowedOrigins = Arrays.stream(allowedOrigins.split(","))
                .map(String::trim).filter(s -> !s.isEmpty()).toArray(String[]::new);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/**")
                .allowedOrigins(allowedOrigins)
                .allowedMethods("GET", "POST", "PUT", "DELETE", "PATCH", "OPTIONS", "HEAD")
                .allowedHeaders("*")
                .exposedHeaders("*")
                .allowCredentials(true)
                .maxAge(3600);
    }
}
```

[application.yml L291-L296](file:///e:/ICT/Medical/src/main/resources/application.yml#L291-L296)：

```yaml
app:
  cors:
    allowed-origins: ${APP_CORS_ALLOWED_ORIGINS:http://localhost:5173,http://127.0.0.1:5173}
```

> 与旧文档的差异：实际是 `allowedHeaders("*").exposedHeaders("*")`，方法含 `PATCH/OPTIONS/HEAD`，并非 `allowedHeaders("Origin","Content-Type","Accept")` + 5 个方法。全项目仅此一处 CORS 配置（已核对无 `@CrossOrigin`/`CorsFilter`）。

### 2.3 常见 CORS 错误类型、文案与影响

| 报错文案（浏览器 Console / 响应） | 触发原因 | 影响 |
| --- | --- | --- |
| `Invalid CORS request`（响应 403，Spring 默认文案） | `Origin` 不在 `allowedOrigins`（常见于端口漂移） | 该源下**所有写请求**失败（AiRobot 全部 POST） |
| `Blocked by CORS policy: No 'Access-Control-Allow-Origin' header is present` | 白名单不匹配 / 配置未生效 / 响应未回显 | 请求被浏览器拦截，Network 显示 CORS error |
| `The value '*' cannot be used for Access-Control-Allow-Origin when credentials flag is true` | `allowedOrigins("*")` + `allowCredentials(true)` | 预检失败，配置无法启动或请求被拒 |
| `Cannot use wildcard in Access-Control-Allow-Origin` | 浏览器侧校验失败（服务端回了 `*`） | 请求被拦截 |
| `Preflight response doesn't pass access control check` / `StatusCode 405` | `OPTIONS` 未被映射/被拦截器拦截 | 预检失败，非简单请求全部不可用 |
| `Request header field xxx is not allowed by Access-Control-Allow-Headers` | `allowedHeaders` 未覆盖自定义头 | 预检失败（当前 `*` 已规避） |
| `Access-Control-Allow-Origin header is missing` | 过滤器顺序/代理剥离响应头 | GET 也可能失败 |
| `Response to preflight request doesn't pass access control check: It does not have HTTP ok status` | 预检返回非 2xx | 同上 |

### 2.4 配置步骤（基础 → 高级）

**第 1 步：枚举所有合法 Origin（含协议、主机、端口）**
- 开发：`http://localhost:5173`、`http://127.0.0.1:5173`（端口漂移时追加实际端口）。
- 生产：`http://47.110.73.0`（或域名，**协议与访问方式严格一致**）。
- 注意：Origin **不带尾部斜杠**，带路径会被判不匹配。

**第 2 步：通过环境变量注入，不写死**
```bash
APP_CORS_ALLOWED_ORIGINS=http://localhost:5173,http://127.0.0.1:5173,http://47.110.73.0
```
- 本地默认值保留在 `application.yml`；部署用环境变量覆盖。
- 生产 `.env` 已设置 `APP_CORS_ALLOWED_ORIGINS=http://47.110.73.0`。

**第 3 步：确认 `allowCredentials` 与白名单匹配**
- 必须使用**具体 Origin 列表**（`allowedOrigins`），**不可用 `*`**；
- `allowCredentials(true)` 与具体 Origin 共存是安全的。
- 说明：AiRobot 用 `Authorization: Bearer` 鉴权，**不依赖 Cookie**，`allowCredentials` 并非必需；保留无害，但不可与 `*` 同用。

**第 4 步：确认预检放行**
- `allowedMethods` 覆盖实际方法（当前含 `PATCH/OPTIONS/HEAD`）；
- `allowedHeaders("*")` 覆盖 `Authorization`/`Content-Type`/`Accept`；
- `OPTIONS` 由 Spring MVC 处理，`AuthInterceptor` 已短路放行。

**第 5 步：SSE 专项（AiRobot 流式问答）**
- `streamChatWithAgent` 使用 `fetch` + `text/event-stream`，必须保证代理**不缓冲**：
  - nginx：`proxy_buffering off; proxy_cache off; proxy_set_header Connection ''; proxy_read_timeout 1h;`（[nginx.conf L20-L34](file:///e:/ICT/Medical/nginx.conf#L20-L34)）
  - Vite 代理默认流式透传，无需额外配置。
- CORS 侧：`Accept: text/event-stream` 已在 `allowedHeaders("*")` 覆盖范围内；预检缓存 `maxAge(3600)` 可减少重复预检。

**第 6 步：多 Origin / 环境隔离**
- 按环境分别注入白名单，禁止把生产 Origin 与本地 Origin 混用同一配置；
- 若未来前后端彻底分离域名，前端 `API_BASE` 需改为绝对地址，此时 CORS 从「隐性」变为「显性」，务必同步更新白名单。

### 2.5 校验标准与常见失效场景

#### 2.5.1 校验标准（可量化）

**① 预检请求（最关键）**

```bash
curl -i -X OPTIONS 'http://127.0.0.1:8080/api/agent/chat' \
  -H 'Origin: http://127.0.0.1:5173' \
  -H 'Access-Control-Request-Method: POST' \
  -H 'Access-Control-Request-Headers: content-type,authorization'
```

期望响应头：

```http
HTTP/1.1 200
Access-Control-Allow-Origin: http://127.0.0.1:5173
Access-Control-Allow-Methods: GET,POST,PUT,DELETE,PATCH,OPTIONS,HEAD
Access-Control-Allow-Headers: *
Access-Control-Allow-Credentials: true
Access-Control-Max-Age: 3600
```

**② 未授权 Origin（应被拒绝）**

```bash
curl -i -X OPTIONS 'http://127.0.0.1:8080/api/agent/chat' \
  -H 'Origin: http://127.0.0.1:5175' \
  -H 'Access-Control-Request-Method: POST'
```

期望：`403` 且响应体含 `Invalid CORS request`（这正是 5175 的表现）。

**③ 浏览器 DevTools 核对清单**

| 检查项 | 判据 |
| --- | --- |
| 请求头 | 写请求是否带 `Origin`（POST 必带） |
| 响应头 | 是否回显 `Access-Control-Allow-Origin`（值 = 请求 Origin） |
| 预检 | `OPTIONS` 是否 200，`ACAM`/`ACAH` 是否含实际方法与头 |
| Console | 无 CORS 红色报错 |
| Network | 失败请求的 Status 与 Response 可区分 403/405/网络错误 |

**④ 端到端冒烟**
在页面上执行一次 AiRobot **写操作**（发送消息、确认待处理预警、上传图片识别、语音合成），确认无 403 且数据落库。

#### 2.5.2 常见配置失效场景

| # | 失效场景 | 表现 | 修正 |
| --- | --- | --- | --- |
| E1 | 端口漂移未加白名单（5173→5175） | `403 Invalid CORS request`，GET 正常、POST 全挂 | 固定端口或把实际 Origin 加入白名单 |
| E2 | `allowedOrigins("*")` + `allowCredentials(true)` | 预检失败 / 启动报错 | 改为具体 Origin 列表 |
| E3 | 白名单含尾部斜杠 `http://x:5173/` | 静默不匹配 | 去掉 `/` |
| E4 | 只配 `allowedOriginPatterns("*")` 未回显 | 响应缺 `ACAO` | 用 `allowedOrigins` 精确回显 |
| E5 | 预检 404/405 | `Preflight response doesn't pass...` | 确认 `/**` 映射、`OPTIONS` 不被拦截器 401 |
| E6 | `allowedHeaders` 未含自定义头 | `header not allowed` | 用 `*` 或补齐清单 |
| E7 | 多处 CORS 配置冲突 | 响应头重复/缺失 | 只保留一处全局配置 |
| E8 | 协议不一致（http vs https） | 跨源判定失败 | 协议严格一致 |
| E9 | 前端 `baseURL` 与代理前缀不一致 | 请求未走代理，直连被拒 | 统一走 `/backend` |
| E10 | 代理改写/剥离 `Origin` 或响应头 | 后端看不到正确源 | 检查 `changeOrigin` 仅影响 `Host`；nginx 不要覆盖 `Origin` |
| E11 | `changeOrigin` 误判 | 以为代理会改写 `Origin` | 它只改 `Host`，`Origin` 始终是浏览器源 |

#### 2.5.3 本项目实测案例（5175）

**现象**：dev server 因 5173/5174 被占用自动漂移到 **5175**；页面渲染与 GET 数据加载全部正常，但 `POST /backend/api/auth/login` 返回 `403 Invalid CORS request`。

**根因链**：
1. 后端白名单仅 `http://localhost:5173,http://127.0.0.1:5173`（[application.yml L296](file:///e:/ICT/Medical/src/main/resources/application.yml#L296)）；
2. Vite `changeOrigin: true` 把 `Host` 改为 `localhost:8080`，但 `Origin` 仍为 `http://127.0.0.1:5175`；
3. `CorsUtils.isCorsRequest` 判定为真（host 不同）→ 白名单不含 5175 → Spring 返回 403。

**修法（二选一）**：

```bash
# 方案 A（推荐）：固定使用配置端口 5173，或在 5173 被占用时释放端口
# 方案 B：把漂移端口纳入白名单（本地临时）
APP_CORS_ALLOWED_ORIGINS=http://localhost:5173,http://127.0.0.1:5173,http://127.0.0.1:5175
```

**长期建议**：在 `.env`/启动脚本中固定 Vite 端口，避免端口漂移导致环境差异。

---

## 第三部分　速查清单

### watch 告警

- [ ] 告警中的值是否等于某属性路径的当前值？
- [ ] `watch` 首参是否为 `() => ...` / `ref` / `reactive` / 数组？
- [ ] 是否存在 `watch(xxx.value, ...)`？
- [ ] 数组多源中是否混入非法元素？
- [ ] 切页/改值后回调是否真的触发？
- [ ] 同文件是否还有正确写法被误改？
- [ ] 生产构建无告警 ≠ 监听有效（告警仅 DEV）。

### CORS

- [ ] 浏览器 `Origin` 是否在白名单内（**含协议、含端口**）？
- [ ] 是否误用 `*` 与 `allowCredentials(true)` 共存？
- [ ] `OPTIONS` 预检是否返回 200 且回显 Origin？
- [ ] `allowedHeaders` 是否覆盖 `Authorization`/`Content-Type`/`Accept`？
- [ ] 是否存在多处 CORS 配置冲突？
- [ ] 生产 Origin 是否已加入白名单并通过环境变量注入？
- [ ] 代理（Vite/nginx）是否只改 `Host`、未动 `Origin`/响应头？
- [ ] SSE 链路是否关闭了代理缓冲？

---

## 变更记录

| 日期 | 变更 | 说明 |
| --- | --- | --- |
| 2026-12-07 | 建立文档 | 基于本地站点验证发现的 `Invalid watch source` 与 5175 CORS 实测案例整理 |
| 2026-12-07 | 重写 | 补入 Vue 3.5.44 `@vue/reactivity` 源码判定树与 `forceTrigger`/`traverse` 机制；校正 CorsConfig 实际为 `allowedHeaders("*").exposedHeaders("*")` + 7 方法；补入 Spring 6.1.14 `CorsUtils.isCorsRequest` 端口判定与三种托管链路；watch 修复已落地（`39796a1`） |
