package com.example.ylysh.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 数字人陪练：评分驱动态度、出戏重写、兜底不重复。
 */
@ExtendWith(MockitoExtension.class)
class RehearsalCoachServiceTest {

    private static final String GOOD_NIGHT_LINE =
            "妈，我知道您夜里熟，我是担心您迷糊那一下。要不咱床边装个小夜灯，走过去就亮，您看行吗？";

    @Mock
    private LlmClientService llmClientService;

    private RehearsalCoachService service;

    @BeforeEach
    void setUp() {
        service = new RehearsalCoachService(llmClientService);
    }

    @Test
    @DisplayName("大模型不可用时用场景兜底台词，评分仍然返回")
    @SuppressWarnings("unchecked")
    void fallsBackToSceneLineWithoutLlm() {
        when(llmClientService.isAvailable()).thenReturn(false);

        Map<String, Object> result = service.chat("night-fall", GOOD_NIGHT_LINE, List.of());

        assertThat(result.get("fallback")).isEqualTo(true);
        assertThat((String) result.get("reply")).isNotBlank();
        Map<String, Object> coach = (Map<String, Object>) result.get("coach");
        assertThat(coach.get("score")).isEqualTo(100);
    }

    @Test
    @DisplayName("数字人出戏时自动重写，不把「人工智能」端给家属")
    void retriesWhenReplyBreaksCharacter() {
        when(llmClientService.isAvailable()).thenReturn(true);
        when(llmClientService.streamChat(anyList(), anyDouble(), any()))
                .thenReturn("我是人工智能助手，可以帮你演练这段对话。", "行，你装一个，别太亮。");

        Map<String, Object> result = service.chat("night-fall", GOOD_NIGHT_LINE, List.of());

        assertThat(result.get("fallback")).isEqualTo(false);
        assertThat((String) result.get("reply")).doesNotContain("人工智能");
        verify(llmClientService, times(2)).streamChat(anyList(), anyDouble(), any());
    }

    @Test
    @DisplayName("两次都重复上一句时改用兜底台词，对话不会原地打转")
    void fallsBackWhenRepliesRepeat() {
        when(llmClientService.isAvailable()).thenReturn(true);
        when(llmClientService.streamChat(anyList(), anyDouble(), any()))
                .thenReturn("行，你装一个，别太亮。", "行，你装一个，别太亮。");
        List<Map<String, Object>> history = List.of(
                Map.of("role", "user", "content", "妈，装个小夜灯吧。"),
                Map.of("role", "assistant", "content", "行，你装一个，别太亮。"));

        Map<String, Object> result = service.chat("night-fall", GOOD_NIGHT_LINE, history);

        assertThat(result.get("fallback")).isEqualTo(true);
        assertThat((String) result.get("reply")).isNotEqualTo("行，你装一个，别太亮。");
    }

    @Test
    @DisplayName("不同话术质量对应不同兜底态度：说得差更抵触，说得好会松动")
    void fallbackToneFollowsScore() {
        when(llmClientService.isAvailable()).thenReturn(false);

        Map<String, Object> poor = service.chat("night-fall",
                "妈，你怎么又不听劝，必须装夜灯。", List.of());
        Map<String, Object> good = service.chat("night-fall", GOOD_NIGHT_LINE, List.of());

        assertThat(poor.get("reply")).isNotEqualTo(good.get("reply"));
        assertThat((Integer) poor.get("resistance")).isGreaterThan((Integer) good.get("resistance"));
        assertThat(poor.get("stage")).isEqualTo("抵触");
        assertThat(good.get("stage")).isEqualTo("动摇");
    }

    @Test
    @DisplayName("态度随多轮累积：一句满分只到动摇，连着说三句才会松动")
    void resistanceAccumulatesAcrossTurns() {
        when(llmClientService.isAvailable()).thenReturn(false);

        Map<String, Object> first = service.chat("night-fall", GOOD_NIGHT_LINE, List.of());
        assertThat(first.get("stage")).isEqualTo("动摇");
        assertThat((Integer) first.get("resistance")).isGreaterThanOrEqualTo(38).isLessThanOrEqualTo(59);

        List<Map<String, Object>> history = List.of(
                Map.of("role", "user", "content", GOOD_NIGHT_LINE),
                Map.of("role", "assistant", "content", "开灯太亮，晃得我睡不着。"),
                Map.of("role", "user", "content", GOOD_NIGHT_LINE),
                Map.of("role", "assistant", "content", "开灯太亮，晃得我睡不着。"));

        Map<String, Object> later = service.chat("night-fall", GOOD_NIGHT_LINE, history);

        assertThat(later.get("stage")).isEqualTo("松动");
        assertThat((Integer) later.get("resistance")).isLessThan(20);
    }

    @Test
    @DisplayName("记住家属答应过的事，并交给数字人追问细节")
    @SuppressWarnings("unchecked")
    void remembersCommitments() {
        when(llmClientService.isAvailable()).thenReturn(true);
        when(llmClientService.streamChat(anyList(), anyDouble(), any()))
                .thenReturn("那你周三几点能到？");
        List<Map<String, Object>> history = List.of(
                Map.of("role", "user", "content", "妈，我周三回来陪您吃饭，我提前把菜买好。"),
                Map.of("role", "assistant", "content", "你们忙你们的，我一个人挺好。"));

        Map<String, Object> result = service.chat("lonely", "妈，我周三真回来陪您吃饭。", history);

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(llmClientService).streamChat(captor.capture(), anyDouble(), any());
        String prompt = String.valueOf(captor.getValue().get(0).get("content"));
        assertThat(prompt).contains("他答应过你的事", "周三");
        assertThat((List<String>) result.get("commitments"))
                .anyMatch(item -> item.contains("周三"));
    }

    @Test
    @DisplayName("数字人复述家属原话时判为不合格，改用兜底而不是回声")
    void rejectsEchoingUser() {
        when(llmClientService.isAvailable()).thenReturn(true);
        when(llmClientService.streamChat(anyList(), anyDouble(), any()))
                .thenReturn(GOOD_NIGHT_LINE, GOOD_NIGHT_LINE);

        Map<String, Object> result = service.chat("night-fall", GOOD_NIGHT_LINE, List.of());

        assertThat(result.get("fallback")).isEqualTo(true);
        assertThat((String) result.get("reply")).doesNotContain("小夜灯，走过去就亮");
    }

    @Test
    @DisplayName("追问不重复：家属答过的、老人问过的顾虑不再出现")
    @SuppressWarnings("unchecked")
    void probesDoNotRepeatAnsweredTopics() {
        when(llmClientService.isAvailable()).thenReturn(false);
        List<Map<String, Object>> history = List.of(
                Map.of("role", "user", "content", GOOD_NIGHT_LINE),
                Map.of("role", "assistant", "content", "装哪儿？别绊着我。"),
                Map.of("role", "user", "content", "妈，我装床边，不绊脚，您放心。"));

        Map<String, Object> result = service.chat("night-fall", GOOD_NIGHT_LINE, history);
        List<String> probes = (List<String>) result.get("probes");

        assertThat(probes).doesNotContain("安装位置");
        assertThat(probes).contains("电费");
    }

    @Test
    @DisplayName("抵触阶段不会一句话就答应，模型写了答应的话也会被拦下")
    void rejectsConcessionWhileResistant() {
        when(llmClientService.isAvailable()).thenReturn(true);
        when(llmClientService.streamChat(anyList(), anyDouble(), any()))
                .thenReturn("那也行，你装吧。", "那也行，你装吧。");

        Map<String, Object> result = service.chat("night-fall",
                "妈，你怎么又不听劝，必须装夜灯。", List.of());

        assertThat(result.get("stage")).isEqualTo("抵触");
        assertThat(result.get("fallback")).isEqualTo(true);
        assertThat((String) result.get("reply")).doesNotContain("也行");
    }

    @Test
    @DisplayName("书面语会被重写，老人不会说「首先、建议您」")
    void rejectsStiffReply() {
        when(llmClientService.isAvailable()).thenReturn(true);
        when(llmClientService.streamChat(anyList(), anyDouble(), any()))
                .thenReturn("首先，建议您先安抚老人的情绪。", "行，你装一个，别太亮。");

        Map<String, Object> result = service.chat("night-fall", GOOD_NIGHT_LINE, List.of());

        assertThat(result.get("fallback")).isEqualTo(false);
        assertThat((String) result.get("reply")).doesNotContain("首先");
        verify(llmClientService, times(2)).streamChat(anyList(), anyDouble(), any());
    }

    @Test
    @DisplayName("角色反串：老人反过来关心家属身体时判为不合格，改用她自己的台词")
    void rejectsCaregiverToneFromElder() {
        when(llmClientService.isAvailable()).thenReturn(true);
        // 线上真实出现过的一句：老人用照护者口气问家属身体
        when(llmClientService.streamChat(anyList(), anyDouble(), any()))
                .thenReturn("哦，那您现在感觉怎么样？有没有哪里不舒服？",
                        "我不是不想吃，是怕吃错了……你们又都不在家。");

        Map<String, Object> result = service.chat("medication", "收到", List.of());

        assertThat(result.get("fallback")).isEqualTo(false);
        assertThat((String) result.get("reply")).doesNotContain("您现在", "哪里不舒服");
        assertThat((String) result.get("reply")).contains("怕吃错");
    }

    @Test
    @DisplayName("角色反串：叮嘱晚辈、用敬称都会被拦下")
    void rejectsElderAdvisingTheFamily() {
        when(llmClientService.isAvailable()).thenReturn(true);
        when(llmClientService.streamChat(anyList(), anyDouble(), any()))
                .thenReturn("你也别太累，记得按时吃药。", "你就别管我了，我自己心里有数。");

        Map<String, Object> result = service.chat("medication", "收到", List.of());

        assertThat(result.get("fallback")).isEqualTo(false);
        assertThat((String) result.get("reply")).doesNotContain("按时吃药");
    }

    @Test
    @DisplayName("老人自己的话不会被反串规则误杀")
    void keepsGenuineElderLine() {
        when(llmClientService.isAvailable()).thenReturn(true);
        when(llmClientService.streamChat(anyList(), anyDouble(), any()))
                .thenReturn("那你今晚在家吗？你不在家我一个人不敢吃。");

        Map<String, Object> result = service.chat("medication", "妈，药得吃。", List.of());

        assertThat(result.get("fallback")).isEqualTo(false);
        assertThat((String) result.get("reply")).contains("今晚在家");
        verify(llmClientService, times(1)).streamChat(anyList(), anyDouble(), any());
    }

    @Test
    @DisplayName("提示词只留一个「你」：人格描述不再混进家属口吻")
    void promptKeepsSingleSecondPerson() {
        when(llmClientService.isAvailable()).thenReturn(true);
        when(llmClientService.streamChat(anyList(), anyDouble(), any()))
                .thenReturn("那你今晚在家吗？");

        service.chat("medication", "妈，药得吃。", List.of());

        ArgumentCaptor<List<Map<String, Object>>> captor = ArgumentCaptor.forClass(List.class);
        verify(llmClientService).streamChat(captor.capture(), anyDouble(), any());
        String prompt = String.valueOf(captor.getValue().get(0).get("content"));

        assertThat(prompt).contains("称呼他一律用「你」", "对方要做什么你才可能松口");
        // 家属口吻的诱饵（原文会让模型照着念成「您现在感觉怎么样」）必须消失
        assertThat(prompt).doesNotContain("先问她身体感受", "袖带你来绑", "你观察到的细节");
        assertThat(prompt).contains("对方先把今晚这份药分好");
    }
}
