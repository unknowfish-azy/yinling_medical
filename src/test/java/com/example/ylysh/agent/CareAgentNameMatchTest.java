package com.example.ylysh.agent;

import com.example.ylysh.entity.Elder;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 姓名点名匹配：「问张三答李四」是照护问答里最不能容忍的错误之一。
 * <p>
 * 这几条覆盖三种容易判错的情况：名字互为子串、只叫名不叫姓、两位老人同给定名。
 */
class CareAgentNameMatchTest {

    private static Elder elder(long id, String name) {
        Elder elder = new Elder();
        elder.setId(id);
        elder.setName(name);
        return elder;
    }

    @Test
    @DisplayName("名字互为子串时按最长姓名定人，不再反问一次")
    void substringNamesResolveToLongest() {
        List<Elder> elders = List.of(elder(1L, "李建"), elder(2L, "李建国"));
        CareAgentService.NameMatch match = CareAgentService.matchByName("李建国今天吃药了吗", elders);
        assertEquals(2L, match.matchedId());
        assertFalse(match.ambiguous());
    }

    @Test
    @DisplayName("同给定名（王秀兰 / 李秀兰）问「秀兰」时才要求澄清")
    void sameGivenNameIsAmbiguous() {
        List<Elder> elders = List.of(elder(1L, "王秀兰"), elder(2L, "李秀兰"));
        CareAgentService.NameMatch match = CareAgentService.matchByName("秀兰今天吃药了吗", elders);
        assertNull(match.matchedId());
        assertTrue(match.ambiguous());
        assertEquals(List.of("王秀兰", "李秀兰"), match.candidates());
    }

    @Test
    @DisplayName("只叫名不叫姓也能定位，且不受另一位老人的姓干扰")
    void givenNameMatches() {
        List<Elder> elders = List.of(elder(1L, "王秀兰"), elder(2L, "李建国"));
        assertEquals(1L, CareAgentService.matchByName("秀兰血压怎么样", elders).matchedId());
    }

    @Test
    @DisplayName("没点名、或只绑定一位老人时不做姓名匹配")
    void noNameMeansNoMatch() {
        assertEquals(null, CareAgentService.matchByName("今天吃药了吗",
                List.of(elder(1L, "王秀兰"), elder(2L, "李建国"))).matchedId());
        assertEquals(null, CareAgentService.matchByName("王秀兰怎么样",
                List.of(elder(1L, "王秀兰"))).matchedId());
    }

    @Test
    @DisplayName("名字只有单字时不参与匹配，避免「王」字命中所有人")
    void shortNameIgnored() {
        List<Elder> elders = List.of(elder(1L, "王"), elder(2L, "李"));
        CareAgentService.NameMatch match = CareAgentService.matchByName("王今天吃药了吗", elders);
        assertNull(match.matchedId());
        assertFalse(match.ambiguous());
    }
}
