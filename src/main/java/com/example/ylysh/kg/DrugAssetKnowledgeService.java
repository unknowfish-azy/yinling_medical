package com.example.ylysh.kg;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 药物素材清单知识读取：把 {@code drug-assets/manifest.json}（西药）与
 * {@code drug-assets/tcm_manifest.json}（中药）里的详解字段读出来，供药品详情使用。
 * <p>
 * 边界与既有素材库规范一致：
 * <ul>
 *   <li>只读——溯源字段（image/license/author 等）原样保留，知识字段按通用名匹配；</li>
 *   <li>文件缺失或格式错误时返回空，不影响药品主数据与既有详情页；</li>
 *   <li>不在此处做剂量计算，剂量一律以医嘱与说明书为准。</li>
 * </ul>
 */
@Slf4j
@Service
public class DrugAssetKnowledgeService {

    private static final String WESTERN_MANIFEST = "static/drug-assets/manifest.json";
    private static final String TCM_MANIFEST = "static/drug-assets/tcm_manifest.json";

    /** 允许进入详情页的知识字段白名单，避免把授权/图片路径等素材溯源字段直接外泄 */
    private static final List<String> KNOWLEDGE_FIELDS = List.of(
            "summary", "indications", "usage", "risks",
            "evidenceLevel", "reviewedBy", "updatedAt",
            "properties", "tcmCategory");

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private volatile Map<String, Map<String, Object>> western = Map.of();
    private volatile Map<String, Map<String, Object>> tcm = Map.of();

    /**
     * 按通用名查药物知识：先查西药清单，再查中药清单。
     *
     * @return 命中的条目（含 name/latinName/tcm 归一化字段）；未命中返回空
     */
    public Optional<Map<String, Object>> find(String name) {
        if (name == null || name.isBlank()) {
            return Optional.empty();
        }
        Map<String, Object> hit = westernByName().get(name.trim());
        if (hit != null) {
            return Optional.of(hit);
        }
        return Optional.ofNullable(tcmByName().get(name.trim()));
    }

    /** 取该药可被详情页展示的知识字段；未命中或没有知识字段时返回空 Map。 */
    public Map<String, Object> knowledgeFor(String name) {
        return find(name).map(this::whitelist).orElseGet(Map::of);
    }

    /** 全部中药条目名，供列表/检索兜底使用。 */
    public List<String> tcmNames() {
        return List.copyOf(tcmByName().keySet());
    }

    private Map<String, Object> whitelist(Map<String, Object> item) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("name", item.get("name"));
        out.put("latinName", item.get("latinName"));
        out.put("tcm", Boolean.TRUE.equals(item.get("tcm")));
        for (String field : KNOWLEDGE_FIELDS) {
            Object value = item.get(field);
            if (value != null && !(value instanceof String s && s.isBlank())) {
                out.put(field, value);
            }
        }
        return out;
    }

    private Map<String, Map<String, Object>> westernByName() {
        if (western.isEmpty()) {
            synchronized (this) {
                if (western.isEmpty()) {
                    western = load(WESTERN_MANIFEST, false);
                }
            }
        }
        return western;
    }

    private Map<String, Map<String, Object>> tcmByName() {
        if (tcm.isEmpty()) {
            synchronized (this) {
                if (tcm.isEmpty()) {
                    tcm = load(TCM_MANIFEST, true);
                }
            }
        }
        return tcm;
    }

    private Map<String, Map<String, Object>> load(String path, boolean tcm) {
        ClassPathResource resource = new ClassPathResource(path);
        if (!resource.exists()) {
            log.warn("药物素材清单不存在，跳过知识字段注入：{}", path);
            return Map.of();
        }
        try (InputStream in = resource.getInputStream()) {
            JsonNode root = MAPPER.readTree(in);
            JsonNode items = root.path("items");
            Map<String, Map<String, Object>> map = new LinkedHashMap<>();
            for (JsonNode node : items) {
                Map<String, Object> raw = MAPPER.convertValue(node, new TypeReference<>() {
                });
                String name = text(raw.get(tcm ? "ingredient_zh" : "ingredient"));
                if (name.isEmpty()) {
                    continue;
                }
                String latin = text(raw.get("latin_name"));
                raw.remove("ingredient");
                raw.remove("ingredient_zh");
                raw.remove("latin_name");
                raw.put("name", name);
                raw.put("latinName", latin);
                raw.put("tcm", tcm);
                map.put(name, raw);
            }
            log.info("已加载药物知识清单 {}：{} 条", path, map.size());
            return map;
        } catch (Exception e) {
            log.warn("解析药物素材清单失败，知识字段将为空：{}", path, e);
            return Map.of();
        }
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value).trim();
    }
}
