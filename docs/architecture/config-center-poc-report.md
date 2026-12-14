# 配置中心阶段 0 POC 报告

- 版本：V1.0
- 日期：2026-12-14
- 分支：`poc/config-center`（基于 `fix/face-lip-sync` 的 `401fa9d`）
- 目标：锁定依赖版本、验证降级策略与热刷新机制，为阶段 1/2 铺路
- 结论：**通过**。版本组合与 Boot 3.3.5 兼容；`optional:` 导入在 Nacos 不可达时不阻断启动；`@RefreshScope` 刷新机制可用。真实 Nacos 服务端到端未验证（见 §6）。

---

## 1. 版本锁定结果

### 1.1 依赖坐标（写入 `pom.xml`）

```xml
<dependencyManagement>
    <dependencies>
        <dependency>
            <groupId>com.alibaba.cloud</groupId>
            <artifactId>spring-cloud-alibaba-dependencies</artifactId>
            <version>2023.0.1.0</version>
            <type>pom</type>
            <scope>import</scope>
        </dependency>
    </dependencies>
</dependencyManagement>

<dependency>
    <groupId>com.alibaba.cloud</groupId>
    <artifactId>spring-cloud-starter-alibaba-nacos-config</artifactId>
</dependency>
```

### 1.2 实际解析版本（`mvn dependency:tree`）

| 组件 | 版本 | 说明 |
|---|---|---|
| Spring Boot | 3.3.5 | 项目基线 |
| spring-cloud-alibaba-dependencies | 2023.0.1.0 | BOM 锁定 |
| spring-cloud-starter-alibaba-nacos-config | 2023.0.1.0 | 接入 starter |
| spring-cloud-alibaba-commons | 2023.0.1.0 | 传递依赖 |
| nacos-client | 2.3.2 | BOM 管理 |
| spring-cloud-commons | 4.1.2 | 传递依赖 |
| spring-cloud-context | 4.1.2 | 传递依赖（刷新机制） |

**兼容性结论**：Spring Cloud 4.1.2（2023.0.x 系列）官方支持 Spring Boot 3.3.x；`mvn test-compile` 与全量 `mvn test` 均通过，无 NoSuchMethod / ClassNotFound 等冲突。

### 1.3 为何选 2023.0.1.0

- 对齐 Spring Cloud 2023.0.x / Boot 3.3.x（2023.0.3.x 面向 Boot 3.4.x，不适用）。
- BOM 自带 `nacos.client.version=2.3.2`，无需手工指定。
- 该版本自带 `spring-cloud-context`（`ContextRefresher`/`@RefreshScope`），满足热刷新要求。

---

## 2. 降级策略（已验证）

### 2.1 策略定义

`src/main/resources/application-poc.yml`：

```yaml
spring:
  cloud:
    nacos:
      config:
        server-addr: ${NACOS_SERVER_ADDR:127.0.0.1:8848}
        namespace: ${NACOS_NAMESPACE:public}
        group: ${NACOS_GROUP:DEFAULT_GROUP}
        username: ${NACOS_USERNAME:nacos}
        password: ${NACOS_PASSWORD:nacos}
        timeout: 3000
        import-check:
          enabled: false
  config:
    import:
      - optional:nacos:yinling-medguard.yml
```

三条降级保障：

1. **`optional:` 前缀**：Nacos 不可达/无该 dataId 时，配置数据导入失败被容忍，启动继续。
2. **本地默认值兜底**：`application.yml` 仍是兜底真相源，业务取到的是本地默认值。
3. **`import-check.enabled=false` + 短超时**：不因配置缺失/网络慢阻断启动。

### 2.2 验证方式

`NacosConfigPocTest#nacosImportDegradesWhenServerUnavailable`：
以 `ConfigDataApplicationContextInitializer` 触发真实配置数据解析，指向 `127.0.0.1:8848`（无服务），断言上下文启动无失败、`poc.value` 取到本地默认值 `local-default`。

结果：**通过**（日志中 Nacos 连接失败属预期，被 optional 容忍）。

---

## 3. 热刷新机制（已验证）

`NacosConfigPocTest#refreshScopeBeanPicksUpEnvironmentChange`：
- 构造 `@RefreshScope` Bean 读取 `poc.value`；
- 向 Environment 注入更高的属性源（模拟配置变更）；
- 调用 `RefreshScope.refreshAll()`（`ContextRefresher.refresh()` 的实质动作）；
- 断言 Bean 重建并读到新值 `after`。

结果：**通过**。

> 说明：`ContextRefresher.refresh()` 还会重跑 `EnvironmentPostProcessor`（含 `SystemEnvironmentPropertySourceEnvironmentPostProcessor`，需要真实 `SpringApplication` 运行上下文），因此单元测试直接验证 `RefreshScope` 重建语义；完整 `ContextRefresher` 链路留待阶段 1 用真实 Nacos 联调。

---

## 4. 全量回归

- `mvn -o -s .tmp/maven-https-settings.xml -B test`：**Tests run 1548, Failures 0, Errors 0, Skipped 2，BUILD SUCCESS**。
- 新增 2 例 POC 测试；既有测试不受 starter 引入影响（未配置 `spring.config.import` 时 starter 处于惰性状态）。

---

## 5. 退出条件核对（对照评估报告 §5.2）

| 退出条件 | 结果 |
|---|---|
| 刷新在 dev 环境端到端生效 | **部分达成**：机制层验证通过；真实 Nacos 服务端到端待阶段 1 |
| 断网降级可用 | **达成**（optional 导入 + 本地兜底） |
| 版本兼容、全量回归通过 | **达成** |

---

## 6. 未覆盖项与后续

1. **未启动真实 Nacos 服务**：本 POC 未下载/运行 Nacos Server，因此「Nacos 下发 → 客户端监听 → Bean 刷新」的端到端链路未实测。
2. **未做配置优先级冲突验证**：环境变量 vs Nacos vs 本地默认的实际覆盖顺序未实测（报告 §4 R4）。
3. **未做 Nacos 快照/容灾**：本地快照目录、断网后快照恢复未验证（报告 §4 R1）。
4. **未做容量/性能**：长轮询连接数、启动拉取耗时未测。

**阶段 1 建议补充**：在测试环境部署单节点 Nacos（standalone），创建 dataId `yinling-medguard.yml`，实测下发→刷新→审计→回滚全链路，并验证优先级与快照降级。

---

## 7. 变更清单（分支 `poc/config-center`，未提交）

| 文件 | 变更 |
|---|---|
| `pom.xml` | 新增 Alibaba BOM 与 nacos-config starter |
| `src/main/resources/application-poc.yml` | 新增 POC 配置（optional 导入 + 降级参数） |
| `src/test/java/.../config/NacosConfigPocTest.java` | 新增 2 例 POC 测试 |
| `docs/architecture/config-center-poc-report.md` | 本报告 |
