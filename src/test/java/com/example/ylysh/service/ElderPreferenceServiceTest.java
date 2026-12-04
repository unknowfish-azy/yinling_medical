package com.example.ylysh.service;

import com.example.ylysh.entity.ElderAgentPreference;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 偏好抽取：只认明确表达，且不能被"别跟我说不用查病历"这类指令骗过。
 */
class ElderPreferenceServiceTest {

    private static String valueOf(String text, String key) {
        for (ElderPreferenceService.Entry entry : ElderPreferenceService.extract(text)) {
            if (key.equals(entry.key())) {
                return entry.value();
            }
        }
        return null;
    }

    @Test
    @DisplayName("「以后叫我王奶奶」记成称呼")
    void explicitNickname() {
        assertEquals("王奶奶", valueOf("以后叫我王奶奶", ElderAgentPreference.KEY_NICKNAME));
    }

    @Test
    @DisplayName("「叫我老李就行」也认")
    void softNickname() {
        assertEquals("老李", valueOf("叫我老李就行", ElderAgentPreference.KEY_NICKNAME));
    }

    @Test
    @DisplayName("「别跟我提住院」记成忌讳话题")
    void avoidTopic() {
        assertEquals("住院", valueOf("别跟我提住院", ElderAgentPreference.KEY_AVOID));
    }

    @Test
    @DisplayName("「别跟我说不用查病历」是指令，不是忌讳，不能记成偏好")
    void negatedLookupIsNotPreference() {
        List<ElderPreferenceService.Entry> entries =
                ElderPreferenceService.extract("别跟我说不用查病历了");
        assertTrue(entries.stream().noneMatch(entry -> ElderAgentPreference.KEY_AVOID.equals(entry.key())),
                "误把取数指令当成忌讳话题，会让后续回答一直回避病历");
    }

    @Test
    @DisplayName("普通提问不产生偏好")
    void plainQuestionYieldsNothing() {
        assertTrue(ElderPreferenceService.extract("她今天吃药了吗").isEmpty());
        assertTrue(ElderPreferenceService.extract(null).isEmpty());
    }
}
