package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.ElderNurseChatRequest;
import com.example.ylysh.dto.request.ElderNurseFeedbackRequest;
import com.example.ylysh.dto.request.ElderNurseFollowUpRequest;
import com.example.ylysh.dto.request.ElderNurseSkipRequest;
import com.example.ylysh.dto.request.ElderNurseSnoozeRequest;
import com.example.ylysh.entity.OperationIdempotency;
import com.example.ylysh.service.ElderNurseService;
import com.example.ylysh.service.IdempotencyService;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * 老人端数字护士接口。
 * <p>
 * 仅老人端令牌可访问（AuthInterceptor 按 /api/elder/ 前缀隔离），
 * 所有查询都以当前登录老人为范围，不接受前端传入 elderId。
 */
@Slf4j
@RestController
@RequestMapping("/api/elder/nurse")
@RequiredArgsConstructor
public class ElderNurseController {

    private static final String IDEMPOTENCY_SCOPE = "ELDER";
    private static final String OP_SKIP = "NURSE_SKIP";

    private final ElderNurseService elderNurseService;
    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;

    /** 首屏情境：问候、今日进度、下一顿、连续天数、未读留言 */
    @GetMapping("/context")
    public Result<Map<String, Object>> context() {
        return Result.ok(elderNurseService.context());
    }

    /** 一次对话：body: { message, sessionId? } */
    @PostMapping("/chat")
    public Result<Map<String, Object>> chat(@RequestBody(required = false) @Valid ElderNurseChatRequest body) {
        if (body == null || body.message() == null) {
            return Result.fail("请说一句话，我再帮您");
        }
        String message = String.valueOf(body.message());
        String sessionId = body.sessionId() == null ? null : String.valueOf(body.sessionId());
        return Result.ok(elderNurseService.chat(message, sessionId));
    }

    /** 延后提醒：body: { recordId, minutes? } */
    @PostMapping("/snooze")
    public Result<Map<String, Object>> snooze(@Valid @RequestBody ElderNurseSnoozeRequest body) {
        try {
            return Result.ok(elderNurseService.snooze(body.recordId(), body.minutes()));
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 主动跳过：body: { recordId, reason?, idempotencyKey? } */
    @PostMapping("/skip")
    public Result<Map<String, Object>> skip(@Valid @RequestBody ElderNurseSkipRequest body) {
        Long recordId = body.recordId();
        Long elderId = UserContext.getUserId();
        String idempotencyKey = body.idempotencyKey();
        Map<String, Object> cached = cachedSkipResult(elderId, recordId, idempotencyKey);
        if (cached != null) {
            return Result.ok(withIdempotent(cached));
        }
        Long claimId = IdempotencyService.normalizeKey(idempotencyKey) == null ? null
                : idempotencyService.claim(IDEMPOTENCY_SCOPE, elderId, OP_SKIP, recordId, idempotencyKey);
        if (IdempotencyService.normalizeKey(idempotencyKey) != null && claimId == null) {
            Map<String, Object> replay = cachedSkipResult(elderId, recordId, idempotencyKey);
            return replay != null ? Result.ok(withIdempotent(replay))
                    : Result.fail("这次操作正在处理，请稍后再看结果");
        }
        try {
            String reason = body.reason();
            Map<String, Object> data = elderNurseService.skip(recordId, reason);
            completeSkip(claimId, data);
            return Result.ok(data);
        } catch (IllegalStateException e) {
            releaseSkip(claimId);
            return Result.fail(e.getMessage());
        }
    }

    /** 用药后随访：body: { recordId?, uncomfortable, feeling? } */
    @PostMapping("/follow-up")
    public Result<Map<String, Object>> followUp(@Valid @RequestBody ElderNurseFollowUpRequest body) {
        boolean uncomfortable = Boolean.TRUE.equals(body.uncomfortable());
        String feeling = body.feeling();
        return Result.ok(elderNurseService.followUp(body.recordId(), uncomfortable, feeling));
    }

    /** 满意度：body: { interactionId, rating 1~3 } */
    @PostMapping("/feedback")
    public Result<Void> feedback(@Valid @RequestBody ElderNurseFeedbackRequest body) {
        try {
            elderNurseService.feedback(body.interactionId(), body.rating());
            return Result.ok();
        } catch (IllegalStateException e) {
            return Result.fail(e.getMessage());
        }
    }

    /** 亲情留言：返回最近 5 条并标记已读 */
    @GetMapping("/messages")
    public Result<Map<String, Object>> messages() {
        return Result.ok(elderNurseService.messages());
    }

    private Map<String, Object> cachedSkipResult(Long elderId, Long recordId, String idempotencyKey) {
        if (IdempotencyService.normalizeKey(idempotencyKey) == null || recordId == null) {
            return null;
        }
        return idempotencyService.find(IDEMPOTENCY_SCOPE, elderId, OP_SKIP, recordId, idempotencyKey)
                .filter(item -> OperationIdempotency.STATUS_SUCCESS.equals(item.getStatus()))
                .map(item -> readResult(item.getResultJson()))
                .orElse(null);
    }

    private void completeSkip(Long claimId, Map<String, Object> data) {
        if (claimId == null) {
            return;
        }
        try {
            idempotencyService.complete(claimId, objectMapper.writeValueAsString(data));
        } catch (JsonProcessingException e) {
            log.warn("跳过结果序列化失败，释放占位允许重试：{}", e.getMessage());
            idempotencyService.release(claimId);
        }
    }

    private void releaseSkip(Long claimId) {
        if (claimId != null) {
            idempotencyService.release(claimId);
        }
    }

    private Map<String, Object> withIdempotent(Map<String, Object> data) {
        data.put("idempotent", true);
        return data;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readResult(String json) {
        if (json == null || json.isBlank()) {
            return null;
        }
        try {
            return objectMapper.readValue(json, Map.class);
        } catch (JsonProcessingException e) {
            log.warn("跳过结果反序列化失败：{}", e.getMessage());
            return null;
        }
    }

    private Long toLong(Object value) {
        if (value instanceof Number number) {
            return number.longValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Long.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }

    private Integer toInt(Object value) {
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value instanceof String text && !text.isBlank()) {
            try {
                return Integer.valueOf(text.trim());
            } catch (NumberFormatException ignored) {
                return null;
            }
        }
        return null;
    }
}
