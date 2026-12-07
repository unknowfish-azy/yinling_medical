package com.example.ylysh.controller;

import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.FamilyCareMessageSendRequest;
import com.example.ylysh.entity.CareMessage;
import com.example.ylysh.entity.CommunityVisitEvidence;
import com.example.ylysh.entity.FamilyUser;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CareMessageService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.VisitEvidenceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 家属端「与社区沟通」与「上门留痕查看」。
 * <p>
 * 权限只有一个判据：该老人是否在 {@code family_elder} 里绑定了当前家属账号。
 * 会话与照片都属于老人隐私，不能因为拿到了 ID 就能看。
 */
@RestController
@RequestMapping("/api/family/care")
@RequiredArgsConstructor
public class FamilyCareMessageController {

    private final CareMessageService careMessageService;
    private final VisitEvidenceService visitEvidenceService;
    private final FamilyElderService familyElderService;
    private final FamilyUserService familyUserService;
    private final AuditLogService auditLogService;

    /** 与社区的会话记录，同时返回家属侧未读数 */
    @GetMapping("/elders/{id}/messages")
    public Result<Map<String, Object>> messages(@PathVariable Long id,
                                                @RequestParam(value = "limit", defaultValue = "100") int limit) {
        if (!bound(id)) {
            return Result.fail("无权查看该老人的沟通记录");
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("messages", careMessageService.thread(id, limit));
        data.put("unreadFamily", careMessageService.unreadForFamily(id));
        data.put("unreadCommunity", careMessageService.unreadForCommunity(id));
        return Result.ok(data);
    }

    /** 家属回复社区 */
    @PostMapping("/elders/{id}/messages")
    public Result<CareMessage> send(@PathVariable Long id,
                                    @RequestBody(required = false) @Valid FamilyCareMessageSendRequest body) {
        if (!bound(id)) {
            return Result.fail("无权为该老人发送消息");
        }
        String content = body == null || body.content() == null
                ? null : String.valueOf(body.content());
        Long orderId = body == null ? null : body.orderId();
        FamilyUser me = familyUserService.getById(UserContext.getUserId());
        if (me == null) {
            return Result.fail("登录状态已失效，请重新登录");
        }
        CareMessage message;
        try {
            message = careMessageService.append(id, orderId, null,
                    "family", UserContext.getUserId(), displayName(me), content);
        } catch (IllegalArgumentException e) {
            return Result.fail(e.getMessage());
        }
        auditLogService.record("family.message.send", "elder", id,
                "家属给社区留言：" + (content == null ? "" : abbreviate(content, 60)), id);
        return Result.ok(message);
    }

    /** 家属读完了，清家属侧未读 */
    @PostMapping("/elders/{id}/messages/read")
    public Result<Map<String, Object>> read(@PathVariable Long id) {
        if (!bound(id)) {
            return Result.fail("无权操作该老人的沟通记录");
        }
        return Result.ok(Map.of("updated", careMessageService.markReadByFamily(id)));
    }

    /** 社区上门留痕列表：家属能看到处理人、时间、说明与照片 */
    @GetMapping("/elders/{id}/evidence")
    public Result<List<CommunityVisitEvidence>> evidence(@PathVariable Long id,
                                                         @RequestParam(value = "limit", defaultValue = "20") int limit) {
        if (!bound(id)) {
            return Result.fail("无权查看该老人的上门记录");
        }
        List<CommunityVisitEvidence> all = visitEvidenceService.listByElder(id, limit);
        return Result.ok(all);
    }

    /** 上门照片：家属侧同样走鉴权，不开放静态路径 */
    @GetMapping("/evidence/{evidenceId}/file")
    public ResponseEntity<Resource> evidenceFile(@PathVariable Long evidenceId) {
        CommunityVisitEvidence evidence = visitEvidenceService.getById(evidenceId);
        if (evidence == null || !bound(evidence.getElderId())) {
            return ResponseEntity.status(403).build();
        }
        Path path = visitEvidenceService.fileOf(evidenceId);
        if (path == null) {
            return ResponseEntity.notFound().build();
        }
        return ResponseEntity.ok()
                .contentType(mediaTypeOf(path))
                .cacheControl(CacheControl.maxAge(10, TimeUnit.MINUTES).cachePrivate())
                .body(new FileSystemResource(path));
    }

    private boolean bound(Long elderId) {
        return elderId != null && familyElderService.elderIdsOf(UserContext.getUserId()).contains(elderId);
    }

    private String displayName(FamilyUser user) {
        if (user.getNickname() != null && !user.getNickname().isBlank()) {
            return user.getNickname();
        }
        return user.getUsername();
    }

    private MediaType mediaTypeOf(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        if (name.endsWith(".png")) {
            return MediaType.IMAGE_PNG;
        }
        if (name.endsWith(".webp")) {
            return MediaType.parseMediaType("image/webp");
        }
        if (name.endsWith(".heic")) {
            return MediaType.parseMediaType("image/heic");
        }
        return MediaType.IMAGE_JPEG;
    }

    private String abbreviate(String text, int max) {
        String trimmed = text.trim();
        return trimmed.length() <= max ? trimmed : trimmed.substring(0, max) + "…";
    }
}
