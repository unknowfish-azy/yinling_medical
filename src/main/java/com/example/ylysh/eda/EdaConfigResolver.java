package com.example.ylysh.eda;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.EdaCandidate;
import com.example.ylysh.entity.EdaPromotion;
import com.example.ylysh.mapper.EdaCandidateMapper;
import com.example.ylysh.mapper.EdaPromotionMapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 解析任务实际生效的进化配置。
 * <p>
 * 灰度规则：用任务号做稳定哈希（同一任务每次重跑命中同一分支），
 * 百分比不足 100 时只有一部分任务用候选版本，未命中的走基线。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class EdaConfigResolver {

    private final EdaPromotionMapper promotionMapper;
    private final EdaCandidateMapper candidateMapper;
    private final ObjectMapper objectMapper;

    public EdaRunConfig resolve(String taskNo) {
        Map<String, EdaCandidate> active = activeCandidates(taskNo);
        if (active.isEmpty()) {
            return EdaRunConfig.baseline();
        }
        String plannerMode = "rule";
        String appendix = "";
        Map<String, String> rewrites = new LinkedHashMap<>();
        StringBuilder version = new StringBuilder();
        for (Map.Entry<String, EdaCandidate> entry : active.entrySet()) {
            JsonNode payload = read(entry.getValue().getPayloadJson());
            switch (entry.getKey()) {
                case "ROUTER" -> {
                    String mode = payload.path("mode").asText("rule");
                    if ("llm".equalsIgnoreCase(mode)) {
                        plannerMode = "llm";
                    }
                }
                case "PROMPT" -> {
                    appendix = payload.path("appendix").asText("");
                    JsonNode rules = payload.path("rewrites");
                    if (rules.isObject()) {
                        rules.fields().forEachRemaining(field ->
                                rewrites.put(field.getKey(), field.getValue().asText("")));
                    }
                }
                default -> {
                    // RETRY / THRESHOLD 由各自调用点读取，不参与规划
                }
            }
            if (!version.isEmpty()) {
                version.append('+');
            }
            version.append(entry.getValue().getCandidateKey());
        }
        return new EdaRunConfig(version.isEmpty() ? "baseline" : version.toString(),
                plannerMode, appendix, rewrites);
    }

    /** 读取某类当前生效候选的 payload，供重试策略等调用点使用 */
    public Map<String, Object> activePayload(String kind, String taskNo) {
        EdaCandidate candidate = activeCandidates(taskNo).get(kind);
        if (candidate == null) {
            return Map.of();
        }
        JsonNode payload = read(candidate.getPayloadJson());
        return objectMapper.convertValue(payload, objectMapper.getTypeFactory()
                .constructMapType(LinkedHashMap.class, String.class, Object.class));
    }

    private Map<String, EdaCandidate> activeCandidates(String taskNo) {
        List<EdaPromotion> promotions = promotionMapper.selectList(Wrappers.<EdaPromotion>lambdaQuery()
                .eq(EdaPromotion::getStatus, "ACTIVE"));
        Map<String, EdaCandidate> result = new LinkedHashMap<>();
        for (EdaPromotion promotion : promotions) {
            if (!hit(promotion.getGrayPercent(), taskNo + ":" + promotion.getKind())) {
                continue;
            }
            EdaCandidate candidate = candidateMapper.selectById(promotion.getCandidateId());
            if (candidate != null && "ACTIVE".equals(candidate.getStatus())) {
                result.put(promotion.getKind(), candidate);
            }
        }
        return result;
    }

    /** 稳定分桶：同一 taskNo 永远落在同一侧，避免同一次运行反复切换版本 */
    static boolean hit(Integer grayPercent, String seed) {
        int percent = grayPercent == null ? 0 : Math.max(0, Math.min(100, grayPercent));
        if (percent <= 0) {
            return false;
        }
        if (percent >= 100) {
            return true;
        }
        return Math.floorMod(seed.hashCode(), 100) < percent;
    }

    private JsonNode read(String json) {
        if (json == null || json.isBlank()) {
            return objectMapper.createObjectNode();
        }
        try {
            return objectMapper.readTree(json);
        } catch (Exception e) {
            log.warn("进化候选 payload 不是合法 JSON，按空处理");
            return objectMapper.createObjectNode();
        }
    }
}
