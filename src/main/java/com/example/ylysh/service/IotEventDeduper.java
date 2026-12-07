package com.example.ylysh.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.example.ylysh.entity.IotDevice;
import com.example.ylysh.entity.IotEvent;
import com.example.ylysh.mapper.IotEventMapper;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * IoT 跨源事件去重与可信度仲裁。
 * <p>
 * 同一老人的药盒、手环、模拟器可能对同一件事重复上报（开盒、心率、跌倒、SOS）。
 * 这里用“老人 + 事件类型 + 数值分桶 + 时间窗”生成事件指纹，命中则归并到先到的主事件，
 * 并在说明里写入两台设备的可信度，避免家属同时收到多条重复告警。
 * <p>
 * 可信度不是黑盒打分：设备类型给基础分，再按近 7 天离线次数、电量、最近上报新鲜度做扣减，
 * 每一项都能在诊断页解释清楚。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class IotEventDeduper {

    private static final Set<String> SAFETY_TYPES = Set.of("sos", "fall");
    private static final double NEAR_DUPLICATE_THRESHOLD = 0.7;
    /** 设备可信度缓存：一次事件去重最多比 8 条候选，缓存 60 秒可避免重复统计离线次数。 */
    private static final long TRUST_TTL_MILLIS = 60_000L;

    private final IotEventMapper eventMapper;
    private final IotDeviceService deviceService;

    private final Map<String, CachedTrust> trustCache = new ConcurrentHashMap<>();

    private record CachedTrust(double trust, long cachedAt) {
    }

    /** 去重结论：fingerprint 始终返回，重复时带上主事件与说明。 */
    public record Result(String fingerprint, boolean duplicate, Long canonicalId, String note, double trust) {
    }

    public Result inspect(IotDevice device, String type, IotEvent input, LocalDateTime now) {
        double trust = trustOf(device);
        String fingerprint = fingerprint(device, type, input, now);
        // 演示/模拟来源只留流水：既不做去重主事件，也不与真实事件互相归并，避免污染真实事件链。
        if (input != null && IotEvent.isDemoSource(input.getSourceType())) {
            return new Result(fingerprint, false, null, null, trust);
        }
        if (device == null || device.getElderId() == null || "location".equals(type)) {
            return new Result(fingerprint, false, null, null, trust);
        }
        int windowSeconds = windowSeconds(type);
        // 已被屏蔽规则拦下的事件不作为去重主事件：否则后续真实告警会被并进“已屏蔽”的记录，导致不再触发联动。
        // 带 [demo] 来源标记的演示事件同样排除，防止真实事件被归并到演示流水。
        List<IotEvent> recent = eventMapper.selectList(Wrappers.<IotEvent>lambdaQuery()
                .eq(IotEvent::getElderId, device.getElderId())
                .eq(IotEvent::getEventType, type)
                .ge(IotEvent::getCreateTime, now.minusSeconds(windowSeconds))
                .and(wrapper -> wrapper.isNull(IotEvent::getValueText)
                        .or().notLike(IotEvent::getValueText, "%命中屏蔽规则%"))
                .and(wrapper -> wrapper.isNull(IotEvent::getDedupeNote)
                        .or().notLike(IotEvent::getDedupeNote, IotEvent.DEMO_NOTE_PREFIX + "%"))
                .orderByDesc(IotEvent::getId)
                .last("LIMIT 8"));
        for (IotEvent candidate : recent) {
            if (candidate.getId() == null || candidate.getDeviceSn() == null) {
                continue;
            }
            boolean sameFingerprint = fingerprint.equals(candidate.getFingerprint());
            boolean sameText = input.getValueInt() == null && candidate.getValueInt() == null
                    && nearDuplicate(candidate.getValueText(), input.getValueText());
            if (!sameFingerprint && !sameText) {
                continue;
            }
            double candidateTrust = trustOf(candidate.getDeviceSn());
            // 归并到根事件，避免出现 15→14、16→15 的链式重复
            Long canonicalId = candidate.getCanonicalId() != null ? candidate.getCanonicalId() : candidate.getId();
            String note = String.format(Locale.ROOT,
                    "与事件#%d 合并：主设备 %s（可信度 %.2f），本次设备 %s（可信度 %.2f）",
                    canonicalId, candidate.getDeviceSn(), candidateTrust,
                    device.getDeviceSn(), trust);
            return new Result(fingerprint, true, canonicalId, note, trust);
        }
        return new Result(fingerprint, false, null, null, trust);
    }

    /** 事件指纹：老人 + 类型 + 数值分桶 + 时间窗。 */
    public String fingerprint(IotDevice device, String type, IotEvent input, LocalDateTime now) {
        String owner = device != null && device.getElderId() != null
                ? "elder:" + device.getElderId()
                : "device:" + (device == null ? "unknown" : device.getDeviceSn());
        long bucket = now.atZone(ZoneId.systemDefault()).toEpochSecond() / Math.max(1, windowSeconds(type));
        String value = "";
        Integer raw = input == null ? null : input.getValueInt();
        if (raw != null) {
            if ("heart_rate".equals(type)) {
                value = "|v" + (raw / 10);
            } else if ("temp".equals(type)) {
                value = "|v" + (raw / 5);
            } else {
                value = "|v" + raw;
            }
        }
        return owner + "|" + type + value + "|t" + bucket;
    }

    /** 设备可信度：类型基础分 + 离线/电量/新鲜度扣减，结果落在 0.10 ~ 0.99。 */
    public double trustOf(IotDevice device) {
        if (device == null) {
            return 0.5;
        }
        double base;
        String type = device.getDeviceType() == null ? "" : device.getDeviceType().toLowerCase(Locale.ROOT);
        base = switch (type) {
            case "box" -> 0.92;
            case "band" -> 0.82;
            default -> 0.7;
        };
        long offline7d = countOffline(device.getDeviceSn());
        base -= Math.min(0.2, offline7d * 0.03);
        if (device.getBattery() != null && device.getBattery() < 20) {
            base -= 0.05;
        }
        if (device.getLastSeen() != null && device.getLastSeen().isBefore(LocalDateTime.now().minusHours(24))) {
            base -= 0.05;
        }
        return Math.max(0.1, Math.min(0.99, base));
    }

    public double trustOf(String deviceSn) {
        if (!StringUtils.hasText(deviceSn)) {
            return 0.5;
        }
        long now = System.currentTimeMillis();
        CachedTrust cached = trustCache.get(deviceSn);
        if (cached != null && now - cached.cachedAt() < TRUST_TTL_MILLIS) {
            return cached.trust();
        }
        double trust = trustOf(deviceService.findBySn(deviceSn));
        trustCache.put(deviceSn, new CachedTrust(trust, now));
        return trust;
    }

    /** 事件类型对应的时间窗：呼救更短，低频事件更长。 */
    public int windowSeconds(String type) {
        if (SAFETY_TYPES.contains(type)) {
            return 30;
        }
        return switch (type) {
            case "box_open" -> 180;
            case "heart_rate", "temp" -> 300;
            case "offline" -> 600;
            default -> 120;
        };
    }

    private long countOffline(String deviceSn) {
        if (!StringUtils.hasText(deviceSn)) {
            return 0;
        }
        try {
            Long count = eventMapper.selectCount(Wrappers.<IotEvent>lambdaQuery()
                    .eq(IotEvent::getDeviceSn, deviceSn)
                    .eq(IotEvent::getEventType, "offline")
                    .ge(IotEvent::getCreateTime, LocalDateTime.now().minusDays(7)));
            return count == null ? 0 : count;
        } catch (Exception e) {
            return 0;
        }
    }

    /** 文本事件近重复：ASCII 词 + 中文二元组，Jaccard 相似度达到阈值即视为同一事件。 */
    private boolean nearDuplicate(String left, String right) {
        if (!StringUtils.hasText(left) || !StringUtils.hasText(right)) {
            return false;
        }
        if (left.length() < 6 || right.length() < 6) {
            return false;
        }
        Set<String> a = tokens(left);
        Set<String> b = tokens(right);
        if (a.size() < 3 || b.size() < 3) {
            return false;
        }
        Set<String> small = a.size() <= b.size() ? a : b;
        Set<String> large = a.size() <= b.size() ? b : a;
        int hit = 0;
        for (String token : small) {
            if (large.contains(token)) {
                hit++;
            }
        }
        if (hit == 0) {
            return false;
        }
        double jaccard = (double) hit / (a.size() + b.size() - hit);
        return jaccard >= NEAR_DUPLICATE_THRESHOLD;
    }

    private Set<String> tokens(String text) {
        String normalized = text.toLowerCase(Locale.ROOT)
                .replaceAll("[^a-z0-9\\u4e00-\\u9fff]+", " ")
                .trim();
        Set<String> tokens = new HashSet<>();
        for (String word : normalized.split("\\s+")) {
            if (word.matches("[a-z0-9]+") && word.length() >= 2) {
                tokens.add(word);
                continue;
            }
            String cjk = word.replaceAll("[a-z0-9]+", "");
            for (int i = 0; i + 1 < cjk.length(); i++) {
                tokens.add(cjk.substring(i, i + 2));
            }
        }
        return tokens;
    }
}
