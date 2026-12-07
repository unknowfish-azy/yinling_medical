package com.example.ylysh.controller;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.common.Result;
import com.example.ylysh.common.UserContext;
import com.example.ylysh.dto.request.MedicalCaseAdminReviewRequest;
import com.example.ylysh.dto.request.MedicalCaseCommunityCareNoteRequest;
import com.example.ylysh.dto.request.MedicalCaseCommunityReviewRequest;
import com.example.ylysh.entity.CommunityUser;
import com.example.ylysh.entity.Elder;
import com.example.ylysh.entity.ElderMedicalCase;
import com.example.ylysh.service.AuditLogService;
import com.example.ylysh.service.CommunityUserService;
import com.example.ylysh.service.ElderService;
import com.example.ylysh.service.FamilyElderService;
import com.example.ylysh.service.FamilyUserService;
import com.example.ylysh.service.MedicalCaseService;
import com.example.ylysh.service.MedicalCaseService.CaseQuery;
import com.example.ylysh.service.MedicalCaseService.Operator;
import com.example.ylysh.service.MedicalCaseService.UploadCommand;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

/**
 * 病例档案接口，三端共用一套数据、三套权限：
 * <ul>
 *   <li>家属端 {@code /api/family/cases}：只看、只传自己绑定老人的档案，写操作要求非只读成员；</li>
 *   <li>社区端 {@code /api/community/cases}：只看本社区，网格员看清单、社区医生与管理员才能看原件与识别全文；</li>
 *   <li>管理端 {@code /api/admin/cases}：全量治理、核验、下架。</li>
 * </ul>
 * 所有查看原件与全文的动作都写审计，家属端可通过「隐私与访问记录」追溯谁看过。
 */
@Slf4j
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class MedicalCaseController {

    private final MedicalCaseService medicalCaseService;
    private final FamilyElderService familyElderService;
    private final FamilyUserService familyUserService;
    private final CommunityUserService communityUserService;
    private final ElderService elderService;
    private final AuditLogService auditLogService;

    /* ------------------------------ 家属端 ------------------------------ */

    /** 家属端列表：只返回已绑定老人的档案；传 elderId 时再收窄到这一位老人 */
    @GetMapping("/family/cases")
    public Result<Map<String, Object>> familyList(@RequestParam(required = false) Long elderId,
                                                  @RequestParam(required = false) Integer status,
                                                  @RequestParam(required = false) String docType,
                                                  @RequestParam(required = false) String keyword,
                                                  @RequestParam(required = false) String from,
                                                  @RequestParam(required = false) String to,
                                                  @RequestParam(defaultValue = "1") int page,
                                                  @RequestParam(defaultValue = "10") int size) {
        List<Long> bound = familyElderService.elderIdsOf(UserContext.getUserId());
        if (elderId != null) {
            if (!bound.contains(elderId)) {
                return Result.fail("只能查看已绑定老人的病例档案");
            }
            bound = List.of(elderId);
        }
        return Result.ok(medicalCaseService.pageFor(bound,
                query(elderId, status, docType, keyword, from, to, page, size, false)));
    }

    /** 家属查看单条详情：列表里已有摘要，这里再校验一次绑定关系，避免直连 id */
    @GetMapping("/family/cases/{id}")
    public Result<Map<String, Object>> familyDetail(@PathVariable Long id) {
        ElderMedicalCase entity = medicalCaseService.getById(id);
        if (entity == null) {
            return Result.fail("病例档案不存在或已删除");
        }
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(entity.getElderId())) {
            return Result.fail("只能查看已绑定老人的病例档案");
        }
        return Result.ok(medicalCaseService.detail(id, false));
    }

    /** 家属上传病例；只读成员不可上传 */
    @PostMapping("/family/cases")
    public Result<Map<String, Object>> familyUpload(@RequestParam Long elderId,
                                                    @RequestParam(required = false) String title,
                                                    @RequestParam(required = false) String docType,
                                                    @RequestParam(required = false) String visitDate,
                                                    @RequestParam(required = false) String hospital,
                                                    @RequestParam(required = false) String department,
                                                    @RequestParam(required = false) String summary,
                                                    @RequestParam(required = false) String note,
                                                    @RequestParam(value = "file", required = false) MultipartFile file) {
        Long userId = UserContext.getUserId();
        if (!familyElderService.elderIdsOf(userId).contains(elderId)) {
            auditLogService.record("medical_case.upload.denied", "elder", elderId,
                    "越权为未绑定老人上传病例", elderId);
            return Result.fail("只能为自己绑定的老人上传病例");
        }
        if (!familyElderService.canWrite(userId, elderId)) {
            return Result.fail("只读成员不能上传病例，请联系主联系人操作");
        }
        String invalid = MedicalCaseService.validate(file);
        if (invalid != null) {
            return Result.fail(invalid);
        }
        try {
            ElderMedicalCase entity = medicalCaseService.upload(
                    new UploadCommand(elderId, title, docType, visitDate, hospital, department, summary, note),
                    file, operator());
            auditLogService.record("medical_case.upload", "elder_medical_case", entity.getId(),
                    "家属上传病例：" + entity.getTitle(), elderId);
            return Result.ok(medicalCaseService.detail(entity.getId(), false));
        } catch (IOException e) {
            log.error("病例文件保存失败", e);
            return Result.fail("文件保存失败，请重试");
        }
    }

    /**
     * 删除病例：主联系人可删家庭组内任一条，其他成员只能删自己上传的；
     * 删除只做逻辑删除，原件与审计记录保留，避免有人删掉就诊记录逃避追溯。
     */
    @DeleteMapping("/family/cases/{id}")
    public Result<Map<String, Object>> familyDelete(@PathVariable Long id) {
        ElderMedicalCase entity = medicalCaseService.getById(id);
        if (entity == null) {
            return Result.fail("病例档案不存在或已删除");
        }
        Long userId = UserContext.getUserId();
        if (!familyElderService.elderIdsOf(userId).contains(entity.getElderId())) {
            return Result.fail("只能删除已绑定老人的病例档案");
        }
        boolean primary = familyElderService.isPrimary(userId, entity.getElderId());
        if (!primary && !Objects.equals(entity.getUploadedBy(), userId)) {
            return Result.fail("只能删除自己上传的病例，或联系主联系人处理");
        }
        medicalCaseService.archive(id);
        auditLogService.record("medical_case.delete", "elder_medical_case", id,
                "家属删除病例：" + entity.getTitle(), entity.getElderId());
        return Result.ok(Map.of("id", id, "deleted", true));
    }

    /** 家属查看原件：绑定关系即可读，只读成员也能看 */
    @GetMapping("/family/cases/{id}/file")
    public ResponseEntity<Resource> familyFile(@PathVariable Long id) {
        ElderMedicalCase entity = medicalCaseService.getById(id);
        if (entity == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        if (!familyElderService.elderIdsOf(UserContext.getUserId()).contains(entity.getElderId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        return fileResponse(entity);
    }

    /* ------------------------------ 社区端 ------------------------------ */

    /** 社区端列表：按登录人所属社区隔离 */
    @GetMapping("/community/cases")
    public Result<Map<String, Object>> communityList(@RequestParam(required = false) Long elderId,
                                                     @RequestParam(required = false) Integer status,
                                                     @RequestParam(required = false) String docType,
                                                     @RequestParam(required = false) String keyword,
                                                     @RequestParam(required = false) String from,
                                                     @RequestParam(required = false) String to,
                                                     @RequestParam(defaultValue = "1") int page,
                                                     @RequestParam(defaultValue = "10") int size) {
        CommunityUser staff = currentStaff();
        if (staff == null) {
            return Result.fail("社区账号状态异常，请重新登录");
        }
        List<Long> elderIds = communityElderIds(staff);
        if (elderId != null) {
            if (!elderIds.contains(elderId)) {
                return Result.fail("该老人不在您所属社区的服务范围内");
            }
            elderIds = List.of(elderId);
        }
        return Result.ok(medicalCaseService.pageFor(elderIds,
                query(elderId, status, docType, keyword, from, to, page, size, medicalVisible(staff))));
    }

    /** 社区端统计：待核验数量是日常工作量的直接来源 */
    @GetMapping("/community/cases/overview")
    public Result<Map<String, Object>> communityOverview() {
        CommunityUser staff = currentStaff();
        if (staff == null) {
            return Result.fail("社区账号状态异常，请重新登录");
        }
        Map<String, Object> data = medicalCaseService.stats(communityElderIds(staff));
        data.put("medicalVisible", medicalVisible(staff));
        data.put("community", staff.getCommunity());
        return Result.ok(data);
    }

    /** 社区端详情：网格员拿不到识别全文 */
    @GetMapping("/community/cases/{id}")
    public Result<Map<String, Object>> communityDetail(@PathVariable Long id) {
        CommunityUser staff = currentStaff();
        ElderMedicalCase entity = medicalCaseService.getById(id);
        if (staff == null || entity == null) {
            return Result.fail("病例档案不存在或已删除");
        }
        if (!communityElderIds(staff).contains(entity.getElderId())) {
            auditLogService.record("medical_case.view.denied", "elder_medical_case", id,
                    "越权查看非本社区老人病例", entity.getElderId());
            return Result.fail("该病例不属于您所属社区，无法查看");
        }
        boolean fullText = medicalVisible(staff);
        auditLogService.record("medical_case.view", "elder_medical_case", id,
                (fullText ? "查看病例原件与识别全文：" : "查看病例清单信息：") + entity.getTitle(),
                entity.getElderId());
        return Result.ok(medicalCaseService.detail(id, fullText));
    }

    /** 社区端查看原件：仅社区医生与社区管理员 */
    @GetMapping("/community/cases/{id}/file")
    public ResponseEntity<Resource> communityFile(@PathVariable Long id) {
        CommunityUser staff = currentStaff();
        ElderMedicalCase entity = medicalCaseService.getById(id);
        if (staff == null || entity == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        if (!communityElderIds(staff).contains(entity.getElderId())) {
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        if (!medicalVisible(staff)) {
            auditLogService.record("medical_case.file.denied", "elder_medical_case", id,
                    "网格员尝试打开病例原件被拒绝", entity.getElderId());
            return ResponseEntity.status(HttpStatus.FORBIDDEN).build();
        }
        auditLogService.record("medical_case.file.view", "elder_medical_case", id,
                "打开病例原件：" + entity.getTitle(), entity.getElderId());
        return fileResponse(entity);
    }

    /** 社区核验：确认扫描件清晰可用，或退回让家属重传 */
    @PostMapping("/community/cases/{id}/review")
    public Result<Map<String, Object>> communityReview(@PathVariable Long id,
                                                       @Valid @RequestBody MedicalCaseCommunityReviewRequest body) {
        CommunityUser staff = currentStaff();
        ElderMedicalCase entity = medicalCaseService.getById(id);
        if (staff == null || entity == null) {
            return Result.fail("病例档案不存在或已删除");
        }
        if (!communityElderIds(staff).contains(entity.getElderId())) {
            return Result.fail("该病例不属于您所属社区，无法核验");
        }
        if (!medicalVisible(staff)) {
            return Result.fail("仅社区医生或社区管理员可核验病例");
        }
        String decision = body.decision();
        if (!"verified".equals(decision) && !"returned".equals(decision)) {
            return Result.fail("核验结论只能是 verified 或 returned");
        }
        String note = body.note();
        if ("returned".equals(decision) && (note == null || note.isBlank())) {
            return Result.fail("退回应写明原因，方便家属补正");
        }
        if (!medicalCaseService.review(id, decision, note, operator())) {
            return Result.fail("该病例已被处理，请刷新后查看最新状态");
        }
        auditLogService.record("medical_case.review", "elder_medical_case", id,
                ("verified".equals(decision) ? "核验通过：" : "退回：") + entity.getTitle(),
                entity.getElderId());
        return Result.ok(medicalCaseService.detail(id, true));
    }

    /** 社区护理参考意见：可反复修改，措辞不构成医嘱 */
    @PostMapping("/community/cases/{id}/care-note")
    public Result<Map<String, Object>> communityCareNote(@PathVariable Long id,
                                                         @Valid @RequestBody MedicalCaseCommunityCareNoteRequest body) {
        CommunityUser staff = currentStaff();
        ElderMedicalCase entity = medicalCaseService.getById(id);
        if (staff == null || entity == null) {
            return Result.fail("病例档案不存在或已删除");
        }
        if (!communityElderIds(staff).contains(entity.getElderId())) {
            return Result.fail("该病例不属于您所属社区，无法登记意见");
        }
        if (!medicalVisible(staff)) {
            return Result.fail("仅社区医生或社区管理员可登记护理参考意见");
        }
        String note = body.note();
        if (note == null || note.isBlank()) {
            return Result.fail("请填写护理参考意见");
        }
        medicalCaseService.writeCareNote(id, note, operator());
        auditLogService.record("medical_case.care_note", "elder_medical_case", id,
                "登记护理参考意见：" + entity.getTitle(), entity.getElderId());
        return Result.ok(medicalCaseService.detail(id, medicalVisible(staff)));
    }

    /* ------------------------------ 管理端 ------------------------------ */

    /**
     * 管理端全量列表。
     * 按社区筛选时先取该社区老人，再过滤；社区下无老人直接返回空页，不退化成全量。
     */
    @GetMapping("/admin/cases")
    public Result<Map<String, Object>> adminList(@RequestParam(required = false) String community,
                                                 @RequestParam(required = false) Long elderId,
                                                 @RequestParam(required = false) Integer status,
                                                 @RequestParam(required = false) String docType,
                                                 @RequestParam(required = false) String keyword,
                                                 @RequestParam(required = false) String from,
                                                 @RequestParam(required = false) String to,
                                                 @RequestParam(defaultValue = "1") int page,
                                                 @RequestParam(defaultValue = "10") int size) {
        List<Long> scope = null;
        if (community != null && !community.isBlank()) {
            scope = elderService.list(Wrappers.<Elder>lambdaQuery()
                            .eq(Elder::getCommunity, community.trim()))
                    .stream().map(Elder::getId).collect(Collectors.toList());
            if (scope.isEmpty()) {
                Map<String, Object> empty = medicalCaseService.pageFor(List.of(),
                        query(elderId, status, docType, keyword, from, to, page, size, true));
                return Result.ok(empty);
            }
        }
        if (elderId != null) {
            if (scope != null && !scope.contains(elderId)) {
                return Result.ok(medicalCaseService.pageFor(List.of(),
                        query(elderId, status, docType, keyword, from, to, page, size, true)));
            }
            scope = List.of(elderId);
        }
        return Result.ok(medicalCaseService.pageFor(scope,
                query(elderId, status, docType, keyword, from, to, page, size, true)));
    }

    /** 管理端统计：全量或指定社区 */
    @GetMapping("/admin/cases/overview")
    public Result<Map<String, Object>> adminOverview(@RequestParam(required = false) String community) {
        List<Long> scope = null;
        if (community != null && !community.isBlank()) {
            scope = elderService.list(Wrappers.<Elder>lambdaQuery()
                            .eq(Elder::getCommunity, community.trim()))
                    .stream().map(Elder::getId).collect(Collectors.toList());
        }
        return Result.ok(medicalCaseService.stats(scope));
    }

    /** 管理端详情：可看识别全文，并记审计 */
    @GetMapping("/admin/cases/{id}")
    public Result<Map<String, Object>> adminDetail(@PathVariable Long id) {
        ElderMedicalCase entity = medicalCaseService.getById(id);
        if (entity == null) {
            return Result.fail("病例档案不存在或已删除");
        }
        auditLogService.record("medical_case.view", "elder_medical_case", id,
                "管理员查看病例：" + entity.getTitle(), entity.getElderId());
        return Result.ok(medicalCaseService.detail(id, true));
    }

    /** 管理端查看原件 */
    @GetMapping("/admin/cases/{id}/file")
    public ResponseEntity<Resource> adminFile(@PathVariable Long id) {
        ElderMedicalCase entity = medicalCaseService.getById(id);
        if (entity == null) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        auditLogService.record("medical_case.file.view", "elder_medical_case", id,
                "管理员打开病例原件：" + entity.getTitle(), entity.getElderId());
        return fileResponse(entity);
    }

    /** 管理端复核：处理社区未覆盖的待核验档案，规则与社区端一致 */
    @PostMapping("/admin/cases/{id}/review")
    public Result<Map<String, Object>> adminReview(@PathVariable Long id,
                                                   @Valid @RequestBody MedicalCaseAdminReviewRequest body) {
        ElderMedicalCase entity = medicalCaseService.getById(id);
        if (entity == null) {
            return Result.fail("病例档案不存在或已删除");
        }
        String decision = body.decision();
        if (!"verified".equals(decision) && !"returned".equals(decision)) {
            return Result.fail("核验结论只能是 verified 或 returned");
        }
        String note = body.note();
        if ("returned".equals(decision) && (note == null || note.isBlank())) {
            return Result.fail("退回应写明原因，方便家属补正");
        }
        if (!medicalCaseService.review(id, decision, note, operator())) {
            return Result.fail("该病例已被处理，请刷新后查看最新状态");
        }
        auditLogService.record("medical_case.review", "elder_medical_case", id,
                ("verified".equals(decision) ? "管理员核验通过：" : "管理员退回：") + entity.getTitle(),
                entity.getElderId());
        return Result.ok(medicalCaseService.detail(id, true));
    }

    /** 管理端下架：逻辑删除，原件与记录保留 */
    @DeleteMapping("/admin/cases/{id}")
    public Result<Map<String, Object>> adminDelete(@PathVariable Long id) {
        ElderMedicalCase entity = medicalCaseService.getById(id);
        if (entity == null) {
            return Result.fail("病例档案不存在或已删除");
        }
        medicalCaseService.archive(id);
        auditLogService.record("medical_case.delete", "elder_medical_case", id,
                "管理员下架病例：" + entity.getTitle(), entity.getElderId());
        return Result.ok(Map.of("id", id, "deleted", true));
    }

    /* ------------------------------ 内部方法 ------------------------------ */

    private CaseQuery query(Long elderId, Integer status, String docType, String keyword,
                            String from, String to, int page, int size, boolean includeOcr) {
        int safePage = Math.max(1, page);
        int safeSize = Math.min(Math.max(1, size), 100);
        return new CaseQuery(elderId,
                status != null && status >= 0 && status <= 2 ? status : null,
                docType == null || docType.isBlank() ? null : docType.trim(),
                keyword, parseDate(from), parseDate(to),
                safePage, safeSize, includeOcr);
    }

    private static LocalDate parseDate(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return LocalDate.parse(raw.trim());
        } catch (Exception e) {
            return null;
        }
    }

    private CommunityUser currentStaff() {
        return communityUserService.getById(UserContext.getUserId());
    }

    /** 本社区老人ID；社区为空时返回空列表，绝不退化成全量 */
    private List<Long> communityElderIds(CommunityUser staff) {
        if (staff == null || staff.getCommunity() == null || staff.getCommunity().isBlank()) {
            return List.of();
        }
        return elderService.list(Wrappers.<Elder>lambdaQuery()
                        .eq(Elder::getCommunity, staff.getCommunity()))
                .stream().map(Elder::getId).collect(Collectors.toList());
    }

    /** 病历内容（原件与识别全文）仅社区医生与社区管理员可见，网格员只看清单 */
    private boolean medicalVisible(CommunityUser staff) {
        return staff != null && ("doctor".equals(staff.getRole()) || "admin".equals(staff.getRole()));
    }

    private Operator operator() {
        String role = UserContext.getRole();
        String name;
        if (UserContext.ROLE_ADMIN.equals(role)) {
            name = "管理员";
        } else if (UserContext.ROLE_COMMUNITY.equals(role)) {
            CommunityUser staff = currentStaff();
            name = staff == null ? "社区人员" : staff.getRealName();
        } else {
            var familyUser = familyUserService.getById(UserContext.getUserId());
            name = familyUser == null || familyUser.getNickname() == null
                    || familyUser.getNickname().isBlank() ? "家属" : familyUser.getNickname();
        }
        return new Operator(UserContext.getUserId(), role, name);
    }

    /**
     * 输出原件。图片与 PDF 用 inline 便于预览，其余按附件下载；
     * 中文文件名同时给 filename 与 filename*，避免旧浏览器乱码。
     */
    private ResponseEntity<Resource> fileResponse(ElderMedicalCase entity) {
        Path path = medicalCaseService.pathOf(entity);
        if (path == null || !Files.isReadable(path)) {
            log.warn("病例 {} 的原件不可读：{}", entity.getId(), path);
            return ResponseEntity.status(HttpStatus.NOT_FOUND).build();
        }
        String name = entity.getFileName() == null || entity.getFileName().isBlank()
                ? "病例原件" : entity.getFileName();
        String encoded = URLEncoder.encode(name, StandardCharsets.UTF_8).replace("+", "%20");
        MediaType type = MediaType.APPLICATION_OCTET_STREAM;
        try {
            if (entity.getMimeType() != null && !entity.getMimeType().isBlank()) {
                type = MediaType.parseMediaType(entity.getMimeType());
            }
        } catch (Exception ignored) {
            // 客户端上报的 MIME 不可信时按二进制流返回，浏览器仍能按扩展名保存
        }
        boolean inline = type.getType().equals("image") || MediaType.APPLICATION_PDF.includes(type);
        try {
            return ResponseEntity.ok()
                    .header(HttpHeaders.CONTENT_DISPOSITION,
                            (inline ? "inline" : "attachment") + "; filename=\"" + encoded + "\"")
                    .contentType(type)
                    .contentLength(Files.size(path))
                    .body(new FileSystemResource(path));
        } catch (IOException e) {
            log.error("读取病例原件失败", e);
            return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).build();
        }
    }
}
