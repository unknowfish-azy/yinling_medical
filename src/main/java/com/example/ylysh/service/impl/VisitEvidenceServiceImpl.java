package com.example.ylysh.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.example.ylysh.entity.CommunityVisitEvidence;
import com.example.ylysh.mapper.CommunityVisitEvidenceMapper;
import com.example.ylysh.service.VisitEvidenceService;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 现场存证实现。
 * <p>
 * 上传目录沿用 {@code voice.upload-dir} 配置，与服药照片落在同一可挂载卷下，
 * 避免运维多配一个目录。照片按天分目录，文件名用 UUID，不保留客户端原始文件名——
 * 原始文件名可能带老人姓名或身份证号，直接落盘等于把个人信息写进路径。
 */
@Slf4j
@Service
public class VisitEvidenceServiceImpl
        extends ServiceImpl<CommunityVisitEvidenceMapper, CommunityVisitEvidence>
        implements VisitEvidenceService {

    private static final List<String> IMAGE_SUFFIXES =
            List.of(".jpg", ".jpeg", ".png", ".webp", ".heic");

    /** 手机直出照片常见 3-5MB，超过 10MB 基本是对面传错了文件 */
    private static final long MAX_PHOTO_BYTES = 10L * 1024 * 1024;

    private static final int MAX_NOTE_LENGTH = 500;

    private static final DateTimeFormatter DAY_DIR = DateTimeFormatter.ofPattern("yyyyMMdd");

    @Value("${voice.upload-dir:}")
    private String uploadDir;

    @Override
    public CommunityVisitEvidence save(Long orderId, Long elderId, String community,
                                       Long staffId, String staffName,
                                       MultipartFile photo, String note,
                                       Double latitude, Double longitude, String address) {
        if (orderId == null) {
            throw new IllegalArgumentException("缺少工单");
        }
        if (staffId == null) {
            throw new IllegalArgumentException("缺少上传人");
        }
        boolean hasPhoto = photo != null && !photo.isEmpty();
        String trimmedNote = trimToNull(note);
        if (!hasPhoto && trimmedNote == null) {
            throw new IllegalArgumentException("请拍照或填写处置说明");
        }

        String storedPath = null;
        if (hasPhoto) {
            storedPath = storePhoto(photo);
        }

        CommunityVisitEvidence evidence = new CommunityVisitEvidence();
        evidence.setOrderId(orderId);
        evidence.setElderId(elderId);
        evidence.setCommunity(community);
        evidence.setStaffId(staffId);
        evidence.setStaffName(staffName);
        evidence.setKind(hasPhoto ? "photo" : "note");
        evidence.setFilePath(storedPath);
        evidence.setNote(truncate(trimmedNote, MAX_NOTE_LENGTH));
        evidence.setLatitude(validLatitude(latitude));
        evidence.setLongitude(validLongitude(longitude));
        evidence.setAddress(truncate(trimToNull(address), 255));
        evidence.setCreatedAt(LocalDateTime.now());
        save(evidence);
        return evidence;
    }

    @Override
    public List<CommunityVisitEvidence> listByOrder(Long orderId) {
        if (orderId == null) {
            return List.of();
        }
        return list(Wrappers.<CommunityVisitEvidence>lambdaQuery()
                .eq(CommunityVisitEvidence::getOrderId, orderId)
                .orderByAsc(CommunityVisitEvidence::getCreatedAt));
    }

    @Override
    public List<CommunityVisitEvidence> listByElder(Long elderId, int limit) {
        if (elderId == null) {
            return List.of();
        }
        int size = limit <= 0 ? 20 : Math.min(limit, 100);
        return list(Wrappers.<CommunityVisitEvidence>lambdaQuery()
                .eq(CommunityVisitEvidence::getElderId, elderId)
                .orderByDesc(CommunityVisitEvidence::getCreatedAt)
                .last("limit " + size));
    }

    @Override
    public Path fileOf(Long evidenceId) {
        CommunityVisitEvidence evidence = evidenceId == null ? null : getById(evidenceId);
        if (evidence == null || !evidence.isHasPhoto()) {
            return null;
        }
        Path path = Paths.get(evidence.getFilePath());
        return Files.exists(path) ? path : null;
    }

    @Override
    public CommunityVisitEvidence latestPhotoOf(Long elderId) {
        if (elderId == null) {
            return null;
        }
        List<CommunityVisitEvidence> list = list(Wrappers.<CommunityVisitEvidence>lambdaQuery()
                .eq(CommunityVisitEvidence::getElderId, elderId)
                .eq(CommunityVisitEvidence::getKind, "photo")
                .orderByDesc(CommunityVisitEvidence::getCreatedAt)
                .last("limit 1"));
        return list.isEmpty() ? null : list.get(0);
    }

    /**
     * 照片落盘。后缀先白名单校验再写文件，避免把任意文件当图片存下来。
     */
    private String storePhoto(MultipartFile photo) {
        if (photo.getSize() > MAX_PHOTO_BYTES) {
            throw new IllegalArgumentException("照片过大，请压缩后再上传（不超过 10MB）");
        }
        String suffix = suffixOf(photo.getOriginalFilename());
        if (!IMAGE_SUFFIXES.contains(suffix)) {
            throw new IllegalArgumentException("只支持 jpg / png / webp / heic 格式的照片");
        }
        try {
            Path dir = uploadRoot().resolve("visit").resolve(LocalDate.now().format(DAY_DIR));
            Files.createDirectories(dir);
            Path target = dir.resolve("visit-" + UUID.randomUUID() + suffix).toAbsolutePath();
            photo.transferTo(target.toFile());
            return target.toString();
        } catch (IOException e) {
            log.warn("现场存证照片保存失败：{}", e.getMessage());
            throw new IllegalArgumentException("照片保存失败，请重试");
        }
    }

    private String suffixOf(String originalName) {
        if (originalName == null) {
            return ".jpg";
        }
        int dot = originalName.lastIndexOf('.');
        if (dot < 0 || dot == originalName.length() - 1) {
            return ".jpg";
        }
        String suffix = originalName.substring(dot).toLowerCase(Locale.ROOT);
        return suffix.matches("\\.[a-z0-9]{1,5}") ? suffix : ".jpg";
    }

    private Path uploadRoot() {
        return (uploadDir == null || uploadDir.isBlank())
                ? Paths.get(System.getProperty("java.io.tmpdir"), "voice")
                : Paths.get(uploadDir);
    }

    /** 定位失败时浏览器会报 0,0 或 null，这种值不写库，免得地图上全是指到海里的点 */
    private java.math.BigDecimal validLatitude(Double latitude) {
        if (latitude == null || latitude.isNaN() || latitude == 0d) {
            return null;
        }
        if (latitude < -90d || latitude > 90d) {
            return null;
        }
        return java.math.BigDecimal.valueOf(latitude).setScale(6, java.math.RoundingMode.HALF_UP);
    }

    private java.math.BigDecimal validLongitude(Double longitude) {
        if (longitude == null || longitude.isNaN() || longitude == 0d) {
            return null;
        }
        if (longitude < -180d || longitude > 180d) {
            return null;
        }
        return java.math.BigDecimal.valueOf(longitude).setScale(6, java.math.RoundingMode.HALF_UP);
    }

    private String trimToNull(String text) {
        if (text == null) {
            return null;
        }
        String trimmed = text.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }

    private String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max);
    }
}
