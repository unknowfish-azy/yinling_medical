package com.example.ylysh.agent;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 角色分工的边界。
 * <p>
 * 这里守两件事：默认角色必须是「零变化」（否则线上表现会被一次重构改掉），
 * 以及角色只能收窄工具，不能把明确意图该查的数据也关掉。
 */
@DisplayName("智能体角色：默认不变、只收窄不放宽、简报固定取数")
class AgentRoleTest {

    @Test
    @DisplayName("未知/空白角色回退默认角色，不抛错打断问答")
    void unknownRoleFallsBackToSafety() {
        assertEquals(AgentRole.SAFETY, AgentRole.of(null).key());
        assertEquals(AgentRole.SAFETY, AgentRole.of("").key());
        assertEquals(AgentRole.SAFETY, AgentRole.of("   ").key());
        assertEquals(AgentRole.SAFETY, AgentRole.of("finance").key());
        // 大小写与空格不影响解析，避免前端传 "Adherence" 就掉回默认
        assertEquals(AgentRole.ADHERENCE, AgentRole.of(" Adherence ").key());
    }

    @Test
    @DisplayName("默认角色不限工具，其余角色只放行白名单")
    void safetyIsUnrestrictedOthersAreNarrowed() {
        AgentRole.Role safety = AgentRole.safety();
        assertTrue(safety.tools().isEmpty(), "默认角色白名单应为空，表示不限");
        assertTrue(AgentRole.allows(safety, "location.track"));
        assertTrue(AgentRole.allows(safety, "workorder.create"));

        AgentRole.Role adherence = AgentRole.of(AgentRole.ADHERENCE);
        assertTrue(AgentRole.allows(adherence, "record.adherence"));
        assertFalse(AgentRole.allows(adherence, "location.track"),
                "依从复盘不该下发位置轨迹，否则模型容易答跑偏");
        assertFalse(AgentRole.allows(adherence, "photo.verify"));
    }

    @Test
    @DisplayName("今日简报固定取数：预警 → 计划 → 依从 → 风险，且不含写操作")
    void briefUsesFixedReadOnlyPlan() {
        AgentRole.Role brief = AgentRole.of(AgentRole.BRIEF);
        assertEquals(List.of("record.alerts", "plan.list", "record.adherence", "risk.score"),
                brief.fallbackTools());
        assertEquals(brief.tools(), brief.fallbackTools(),
                "简报模式下白名单与取数顺序应一致：能看到的工具就是会查的工具");
        assertFalse(brief.fallbackTools().contains("workorder.create"),
                "一键简报不该在执行计划里带写操作");
        assertTrue(brief.completePlan(),
                "简报必须成套取数：缺预警时「有没有异常」这句只能拿依从率硬凑");
    }

    @Test
    @DisplayName("只有简报要求补齐整套，其余角色按意图取数即可")
    void onlyBriefRequiresCompletePlan() {
        for (AgentRole.Role role : AgentRole.all()) {
            assertEquals(AgentRole.BRIEF.equals(role.key()), role.completePlan(),
                    role.label() + " 的 completePlan 设置不对");
        }
    }

    @Test
    @DisplayName("默认角色追加段为空，基础提示词保持原样")
    void safetyPromptIsUnchanged() {
        assertTrue(AgentRole.promptSuffix(AgentRole.safety()).isBlank());

        String before = AgentPrompt.system("用药计划");
        String after = AgentPrompt.system("用药计划", AgentRole.promptSuffix(AgentRole.safety()));
        assertEquals(before, after, "默认角色的系统提示必须与改造前逐字一致");
    }

    @Test
    @DisplayName("非默认角色的追加段保留基础安全规则，并写明不得放宽")
    void roleSuffixKeepsBaseRules() {
        for (AgentRole.Role role : AgentRole.all()) {
            if (AgentRole.SAFETY.equals(role.key())) {
                continue;
            }
            String suffix = AgentRole.promptSuffix(role);
            assertFalse(suffix.isBlank(), role.label() + " 应有角色约束");
            assertTrue(suffix.contains("安全规则"), role.label() + " 的角色段必须声明不放宽安全规则");
            assertTrue(role.quickQuestions().size() >= 3, role.label() + " 应给出至少 3 条快捷问题");

            String prompt = AgentPrompt.system("首页", suffix);
            assertTrue(prompt.contains("必须先调用工具获取真实数据"),
                    role.label() + " 的系统提示丢了「先取数」这条基础规则");
            assertTrue(prompt.contains("二次确认"),
                    role.label() + " 的系统提示丢了「写操作二次确认」这条基础规则");
            assertTrue(prompt.endsWith("当前用户正在浏览「首页」页面，回答优先结合该页面的数据。"),
                    "页面上下文应仍在提示词末尾");
        }
    }

    @Test
    @DisplayName("沟通话术用正面约束，不把禁用句式当例子写进提示词")
    void communicateUsesPositiveConstraints() {
        String suffix = AgentRole.promptSuffix(AgentRole.of(AgentRole.COMMUNICATE));
        assertTrue(suffix.contains("陈述句"), "要用「陈述句」这类正面规则");
        assertTrue(suffix.contains("提议"), "要给出可执行的替代做法，而不是只列禁止项");
        // 反面例子会被模型原样说出口（实测「不要用您记得吗」→ 回答里就出现了「妈，您记得吗」）
        assertFalse(suffix.contains("您记得吗"), "禁用句式不能作为例子出现在提示词里");
    }

    @Test
    @DisplayName("角色清单下发给前端时包含名称、说明与快捷问题")
    void catalogExposesWhatFrontendNeeds() {
        List<Map<String, Object>> rows = AgentRole.catalog();
        assertEquals(4, rows.size());
        assertEquals(AgentRole.SAFETY, rows.get(0).get("key"), "默认角色排第一，前端不必再找");
        for (Map<String, Object> row : rows) {
            assertNotNull(row.get("label"));
            assertNotNull(row.get("desc"));
            assertFalse(((List<?>) row.get("quickQuestions")).isEmpty());
        }
    }
}
