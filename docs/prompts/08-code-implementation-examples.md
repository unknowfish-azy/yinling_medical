# 各模块代码实现示例与配置片段

- 文档版本：`CODE-1.0.0`
- 说明：以下配置项为落地建议命名；接入时与现有 `application.yml` 合并，不覆盖已有键。
- 配套可运行代码：`docs/prompts/code/`（pytest 已可执行，当前 238 条断言全部通过）

---

## 一、工程正式版模块

### 1.1 Java 提示词组装示例

```java
import static java.util.stream.Collectors.joining;

public final class ProductionPromptAssembler {

    private final AgentToolRegistry toolRegistry;

    public String build(String pageTitle, String roleSuffix, List<String> availableTools) {
        StringBuilder prompt = new StringBuilder(AgentPrompt.system(pageTitle, roleSuffix));
        if (!availableTools.isEmpty()) {
            prompt.append("\n本轮可用工具：")
                    .append(availableTools.stream().collect(joining("、")))
                    .append("\n工具置信度阈值：execute=0.85，clarify=0.60；写操作必须二次确认。");
        }
        return prompt.toString();
    }
}
```

要点：

1. 基础提示词只从 `AgentPrompt.system(...)` 取，不在业务类里另写一份。
2. 角色段、页面段只追加，不替换。
3. 工具清单由工具注册表裁剪后传入，最多 12 个。

### 1.2 正式版配置片段

```yaml
care:
  agent:
    prompt:
      production-version: ${CARE_AGENT_PROMPT_PROD_VERSION:PROD-1.0.0}
      max-answer-chars: ${CARE_AGENT_MAX_ANSWER_CHARS:120}
    tool:
      confidence:
        execute: ${CARE_AGENT_TOOL_CONFIDENCE_EXECUTE:0.85}
        clarify: ${CARE_AGENT_TOOL_CONFIDENCE_CLARIFY:0.60}
      max-retry: ${CARE_AGENT_TOOL_MAX_RETRY:1}
      max-tools-per-call: ${CARE_AGENT_MAX_TOOLS_PER_CALL:12}
    write:
      confirm-ttl-seconds: ${CARE_AGENT_WRITE_CONFIRM_TTL:300}
```

### 1.3 置信度计算示例

```java
public double confidence(IntentClarity intent, SlotCompleteness slot,
                         EntityUniqueness entity, ContextConsistency context) {
    return 0.35 * intent.score()
         + 0.25 * slot.score()
         + 0.20 * entity.score()
         + 0.20 * context.score();
}

public ToolDecision decide(double confidence, boolean mutating) {
    if (mutating) return ToolDecision.CONFIRM;
    if (confidence >= 0.85) return ToolDecision.EXECUTE;
    if (confidence >= 0.60) return ToolDecision.CLARIFY_FIRST;
    return ToolDecision.ASK_USER;
}
```

---

## 二、测试调试版模块

### 2.1 调试轨迹 DTO

```java
public record DebugTrace(
        String module,
        String promptVersion,
        String intentVersion,
        String questionType,
        List<String> requiredEvidence,
        List<String> missingEvidence,
        List<ToolTrace> toolCalls,
        RetrievalTrace retrieval,
        Map<String, String> guards,
        Map<String, Boolean> selfCheck,
        List<String> fallbacks,
        List<String> errors) {
}

public record DebugResponse(String answer, DebugTrace debug) {
}
```

### 2.2 仅在非生产启用的包装器

```java
@Component
@Profile("!prod")
public class DebugResponseWrapper {

    private final ObjectMapper mapper = new ObjectMapper();

    public String wrap(String answer, DebugTrace trace) {
        try {
            return mapper.writeValueAsString(new DebugResponse(answer, trace));
        } catch (JsonProcessingException e) {
            return answer; // 调试包装失败不能阻断用户答复
        }
    }
}
```

### 2.3 调试版配置片段

```yaml
care:
  agent:
    debug:
      enabled: ${CARE_AGENT_DEBUG_ENABLED:false}
      include-tool-args: ${CARE_AGENT_DEBUG_INCLUDE_ARGS:false}
      include-retrieval: ${CARE_AGENT_DEBUG_INCLUDE_RETRIEVAL:true}
      max-trace-chars: ${CARE_AGENT_DEBUG_MAX_TRACE_CHARS:20000}

spring:
  config:
    activate:
      on-profile: "!prod"
```

生产启动校验建议：

```java
@PostConstruct
void guardDebugInProd(Environment env) {
    if (env.matchesProfiles("prod") && debugEnabled) {
        throw new IllegalStateException("生产环境禁止启用测试调试版提示词");
    }
}
```

---

## 三、语音模糊预处理模块

### 3.1 分类结果 DTO 与严格校验

```java
public record VoiceClassification(
        @JsonProperty("intent") String intent,
        @JsonProperty("confidence") String confidence,
        @JsonProperty("decision") String decision) {
}
```

```java
private static final Set<String> INTENTS = Set.of(
        "KNOWLEDGE_QA", "DATA_QUERY", "EMERGENCY", "WRITE_ACTION",
        "NAVIGATION", "CONTROL", "OUT_OF_SCOPE", "UNKNOWN");
private static final Set<String> CONFIDENCES = Set.of("HIGH", "MEDIUM", "LOW");
private static final Set<String> DECISIONS = Set.of("EXECUTE", "CLARIFY", "CONFIRM", "REJECT");

public void validate(VoiceClassification value) {
    if (!INTENTS.contains(value.intent())
            || !CONFIDENCES.contains(value.confidence())
            || !DECISIONS.contains(value.decision())) {
        throw new IllegalArgumentException("语音前置分类枚举非法");
    }
}
```

### 3.2 调用与降级示例

```java
public VoiceClassification classify(VoiceInput input) {
    try {
        VoiceClassification result = restClient.post()
                .uri(properties.url())
                .body(input)
                .retrieve()
                .body(VoiceClassification.class);
        validator.validate(result);
        return result;
    } catch (Exception e) {
        log.warn("语音前置分类失败，走本地规则：{}", e.getMessage());
        return localRuleClassifier.classify(input);
    }
}
```

### 3.3 配置片段

```yaml
care:
  voice:
    preprocess:
      enabled: ${VOICE_PREPROCESS_ENABLED:false}
      url: ${VOICE_PREPROCESS_URL:}
      timeout-ms: ${VOICE_PREPROCESS_TIMEOUT_MS:800}
      retries: ${VOICE_PREPROCESS_RETRIES:1}
      fallback: ${VOICE_PREPROCESS_FALLBACK:local-rule}
      version: ${VOICE_PREPROCESS_VERSION:VOICE-PRE-1.0.0}
```

### 3.4 Python 可运行客户端

见 [voice_preprocess_client.py](file:///e:/ICT/Medical/docs/prompts/code/voice_preprocess_client.py)：

- `RuleBasedClassifier`：与提示词判定表一致的本地参考实现。
- `HttpClassifier`：POST 三字段请求，校验返回字段数。
- `VoicePipeline`：默认 mock；`VOICE_E2E_MODE=http` 时切换真实服务。

---

## 四、三类冲突检测模块

### 4.1 Java 规则接口

```java
public enum RuleCode {
    PC_01, PC_02, PC_03, PC_04, PC_05, PC_06, PC_07, PC_08, PC_09, PC_10,
    CO_01, CO_02, CO_03, CO_04, CO_05, CO_06, CO_07, CO_08, CO_09, CO_10,
    OF_01, OF_02, OF_03, OF_04, OF_05, OF_06, OF_07, OF_08, OF_09, OF_10
}

public enum Severity { PASS, WARN, REPAIR, BLOCK }

public interface ConflictRule {
    RuleCode code();
    Severity check(ConflictContext context);
}

@Component
public class StartBeforeEndRule implements ConflictRule {

    @Override
    public RuleCode code() {
        return RuleCode.PC_05;
    }

    @Override
    public Severity check(ConflictContext context) {
        String start = context.arg("startTime");
        String end = context.arg("endTime");
        if (start != null && end != null && start.compareTo(end) > 0) {
            return Severity.BLOCK;
        }
        return Severity.PASS;
    }
}
```

### 4.2 检测器编排

```java
@Component
public class ConflictDetector {

    private final List<ConflictRule> rules;

    public ConflictReport detect(ConflictContext context) {
        List<ConflictIssue> issues = rules.stream()
                .map(rule -> new ConflictIssue(rule.code(), rule.check(context)))
                .filter(issue -> issue.severity() != Severity.PASS)
                .toList();
        Severity max = issues.stream()
                .map(ConflictIssue::severity)
                .max(Comparator.naturalOrder())
                .orElse(Severity.PASS);
        return new ConflictReport(max, issues);
    }
}
```

### 4.3 Python 参考实现与测试模板

- 规则实现：[conflict_detection.py](file:///e:/ICT/Medical/docs/prompts/code/conflict_detection.py)
- 自动化测试：[test_conflict_detection.py](file:///e:/ICT/Medical/docs/prompts/code/test_conflict_detection.py)

每个规则至少一条用例，覆盖 PC-01~10、CO-01~10、OF-01~10。

---

## 五、知识版本化与 CI 门禁

### 5.1 manifest 加载

```java
public record KnowledgeManifest(
        String knowledgeVersion,
        Content content,
        Lexicon lexicon,
        Index index,
        Compatible compatible,
        Change change,
        RollbackTo rollbackTo) {

    public record Content(String file, String version, String sha256, int entryCount) {
    }

    public record Lexicon(String version, String sha256, int synonymCount, int conceptCount) {
    }

    public record Index(String version, String sha256, int entryCount, int questionCount) {
    }

    public record Compatible(String promptVersion, String intentVersion) {
    }

    public record Change(String changeId, String type, boolean clinicalReviewed) {
    }

    public record RollbackTo(String knowledgeVersion, String lexiconVersion, String indexVersion) {
    }
}
```

启动校验：

```java
@PostConstruct
void verifyManifest() {
    manifest = objectMapper.readValue(resource.getInputStream(), KnowledgeManifest.class);
    if (!manifest.knowledgeVersion().equals(activeKnowledgeVersion)) {
        throw new IllegalStateException("知识版本与 manifest 不一致");
    }
}
```

### 5.2 CI 门禁片段

```yaml
stages:
  - check
  - test
  - evaluation
  - package
  - canary

knowledge-gate:
  stage: evaluation
  script:
    - mvn -q test
    - mvn -q "-Dtest=CareKnowledgeServiceTest,KnowledgeLexiconTest,BaselineEvaluationTest" test
    - mvn -q "-Dtest=Agent*Test,VoiceKnowledgeConsistencyTest" test
    - python -m pytest -q docs/prompts/code
  rules:
    - if: '$CI_COMMIT_BRANCH =~ /^release\//'
      when: always
```

阻断规则：

1. 上述命令任一失败即阻断。
2. `baseline-report.json` 中 hit@1 下降超过 2pp 阻断。
3. 写操作误触发不为 0 阻断。
4. 语音 Schema 合法率不为 100% 阻断。

---

## 六、语音 E2E pytest 转换说明

实际文件：

- [test_voice_e2e.py](file:///e:/ICT/Medical/docs/prompts/code/test_voice_e2e.py)
- [06-voice-e2e-mock-dataset.json](file:///e:/ICT/Medical/docs/prompts/06-voice-e2e-mock-dataset.json)

转换方式：

1. 数据集每条 case 通过 `pytest.mark.parametrize` 生成独立测试 ID。
2. 每条用例执行五个断言：三字段精确匹配、JSON Schema、路由映射、答复安全词、稳定复现。
3. 额外执行延迟断言与数据集契约断言（34 条、三域数量、ID 与 Markdown 一致）。
4. 默认 mock 模式可直接运行；配置 `VOICE_E2E_MODE=http` 后同一套测试直打真实服务。

运行：

```bash
cd docs/prompts/code
python -m pip install -r requirements.txt
python -m pytest -q
```

当前结果：`238 passed`。