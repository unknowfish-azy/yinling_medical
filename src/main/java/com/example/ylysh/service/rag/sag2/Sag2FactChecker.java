package com.example.ylysh.service.rag.sag2;

import com.example.ylysh.agent.AgentReasoningVerifier;
import com.example.ylysh.agent.GroundingGuard;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * SAG2 事实一致性校验（P1-5）。
 * <p>
 * 生成答案在走既有 {@link AgentReasoningVerifier} 复核之后，再用 SAG2 证据做一次对齐核对：
 * </p>
 * <ul>
 *   <li>复用 {@link GroundingGuard} 的数字一致性检查（新增/丢失/数值不符/自相矛盾/归属错位）；</li>
 *   <li>复用已产出的 {@link AgentReasoningVerifier.Verdict}，不重复调用大模型；</li>
 *   <li>任一不通过即判定不 grounded，由编排层回退模板答案或拒答，避免幻觉外泄。</li>
 * </ul>
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class Sag2FactChecker {

    private final AgentReasoningVerifier verifier;

    /**
     * 对 SAG2 生成答案做事实一致性核对。
     *
     * @param question 用户原问题
     * @param evidences SAG2 检索证据
     * @param draft    生成答案
     * @param verdict  既有 AgentReasoningVerifier 的复核结论（可为 null）
     */
    public FactReport report(String question, List<Sag2Retrieval.Sag2Evidence> evidences,
                             String draft, AgentReasoningVerifier.Verdict verdict) {
        List<Map<String, Object>> evidenceMaps = toEvidenceMaps(evidences);
        GroundingGuard.Check check = GroundingGuard.check(draft, evidenceMaps);
        boolean verifierPassed = verdict == null || verdict.passed()
                || (verdict.revised() != null && !verdict.revised().isBlank());
        boolean grounded = verifierPassed && check.grounded();

        List<String> issues = new ArrayList<>();
        if (verdict != null) {
            issues.addAll(verdict.issues());
        }
        issues.addAll(check.ungrounded());
        issues.addAll(check.misattributed());

        String revised = verdict == null ? null : verdict.revised();
        return new FactReport(grounded, check.grounded(), check.groundedRate(), check.checked(),
                revised, issues, evidenceMaps.size());
    }

    private List<Map<String, Object>> toEvidenceMaps(List<Sag2Retrieval.Sag2Evidence> evidences) {
        List<Map<String, Object>> maps = new ArrayList<>();
        if (evidences == null) {
            return maps;
        }
        for (Sag2Retrieval.Sag2Evidence evidence : evidences) {
            Sag2IndexStore.Sag2Hit hit = evidence.hit();
            Map<String, Object> map = new LinkedHashMap<>();
            map.put("chunkKey", hit.chunkId());
            map.put("title", hit.title());
            map.put("content", hit.content());
            map.put("score", evidence.score());
            maps.add(map);
        }
        return maps;
    }

    /**
     * 事实一致性核对结果。
     *
     * @param grounded      是否通过全部核对（verifier 结论 + 数字一致性）
     * @param numberGrounded 数字是否全部有出处
     * @param groundedRate  有出处数字占比
     * @param checkedNumbers 参与核对的数字个数
     * @param revised       verifier 给出的修订答案（可为 null）
     * @param issues        问题清单
     * @param evidenceCount 参与核对的证据条数
     */
    public record FactReport(boolean grounded, boolean numberGrounded, double groundedRate,
                             int checkedNumbers, String revised, List<String> issues,
                             int evidenceCount) {
    }
}
