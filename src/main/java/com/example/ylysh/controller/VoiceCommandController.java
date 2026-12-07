package com.example.ylysh.controller;

import com.example.ylysh.agent.VoiceCommandService;
import com.example.ylysh.common.RateLimitService;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.VoiceCommandRequest;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 语音交互入口。
 * <p>
 * 三条链路对应三种终端能力：
 * <ul>
 *   <li>{@code POST /command}：浏览器/小程序已经识别出文本，只要服务端理解并执行；</li>
 *   <li>{@code POST /audio}：设备端只有麦克风，上传音频由服务端 ASR；</li>
 *   <li>{@code GET /catalog}：告诉用户「能说什么」，同时作为功能覆盖的自检清单。</li>
 * </ul>
 * 识别与执行都在服务端完成后再返回，前端不需要自己拼工具调用。
 */
@Slf4j
@RestController
@RequestMapping("/api/agent/voice")
@RequiredArgsConstructor
public class VoiceCommandController {

    private final VoiceCommandService voiceCommandService;
    private final RateLimitService rateLimitService;

    @PostMapping("/command")
    public Result<Map<String, Object>> command(@RequestBody(required = false) @Valid VoiceCommandRequest body) {
        if (!allow("agent:voice:" + UserContext.getUserId(), 40)) {
            return Result.fail("语音指令过于频繁，请稍后再试");
        }
        Map<String, Object> payload = new LinkedHashMap<>();
        if (body != null) {
            payload.put("text", body.text());
            payload.put("elderId", body.elderId());
            payload.put("confirm", body.confirm());
            payload.put("sessionId", body.sessionId());
            payload.put("page", body.page());
            payload.put("pageTitle", body.pageTitle());
            payload.put("role", body.role());
            payload.put("pageContext", body.pageContext());
        }
        return Result.ok(voiceCommandService.handle(payload));
    }

    @PostMapping(value = "/audio", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<Map<String, Object>> audio(
            @RequestParam("file") MultipartFile file,
            @RequestParam(required = false) Long elderId,
            @RequestParam(required = false) String sessionId,
            @RequestParam(required = false) String page,
            @RequestParam(required = false) String pageTitle,
            @RequestParam(required = false) String role,
            @RequestParam(required = false) Boolean confirm) {
        if (!allow("agent:voice:audio:" + UserContext.getUserId(), 20)) {
            return Result.fail("语音识别过于频繁，请稍后再试");
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("elderId", elderId);
        body.put("sessionId", sessionId);
        body.put("page", page);
        body.put("pageTitle", pageTitle);
        body.put("role", role);
        body.put("confirm", Boolean.TRUE.equals(confirm));
        return Result.ok(voiceCommandService.handleAudio(file, body));
    }

    @GetMapping("/catalog")
    public Result<Map<String, Object>> catalog() {
        return Result.ok(voiceCommandService.catalog());
    }

    @GetMapping("/status")
    public Result<Map<String, Object>> status() {
        return Result.ok(voiceCommandService.status());
    }

    private boolean allow(String key, int limitPerMinute) {
        return rateLimitService.tryAcquire(key, limitPerMinute, 60_000L);
    }
}