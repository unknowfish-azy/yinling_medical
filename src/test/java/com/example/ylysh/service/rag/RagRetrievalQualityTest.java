package com.example.ylysh.service.rag;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 召回效果测试：用人工标注的「问题 → 应命中条目」集合，验证 Recall@K / Precision@K / NDCG@K。
 * <p>
 * 打分口径（也是验收口径）：
 * <ul>
 *   <li>Recall@K = 命中标注条目的问题数 / 总问题数（单标注场景下等价于 HitRate@K）；</li>
 *   <li>Precision@K = 前 K 条中命中标注条目的比例；</li>
 *   <li>NDCG@K = DCG@K / IDCG@K，按二元相关性（命中 1、未命中 0）计算，排序越靠前得分越高。</li>
 * </ul>
 * 阈值取「明显高于随机、给知识库内容调整留余量」的水平；新增条目后如指标下降，会直接失败并打印明细。
 */
class RagRetrievalQualityTest {

    private static final int TOP_K = 3;

    /** 问题 → 该问题必须命中的知识条目标题（取自 care-knowledge.md，人工核对） */
    private static final Map<String, String> GOLD = new java.util.LinkedHashMap<>();

    static {
        GOLD.put("缓释片能不能掰开吃", "缓释片与控释片为什么不能掰");
        GOLD.put("漏服了一次药怎么办", "漏服了怎么办");
        GOLD.put("胰岛素打在哪个部位", "胰岛素注射要点");
        GOLD.put("眼药水和眼膏先用哪个", "眼药水与眼膏的正确顺序");
        GOLD.put("吸入剂怎么正确使用", "吸入剂用不对等于没吸");
        GOLD.put("华法林牙龈出血怎么办", "抗凝药出血时怎么办");
        GOLD.put("二甲双胍拉肚子", "二甲双胍与胃肠道反应");
        GOLD.put("降压药站起来头晕", "降压药为什么会引起起身头晕");
        GOLD.put("药品过期了还能吃吗", "药品储存与有效期");
        GOLD.put("家庭药箱要准备什么", "家庭药箱该备什么");
        GOLD.put("抗生素吃几天可以停", "抗生素要按疗程吃完");
        GOLD.put("忘记吃药了怎么办", "漏服了怎么办");
    }

    private static CareKnowledgeService knowledge;

    @BeforeAll
    static void setUp() {
        knowledge = new CareKnowledgeService(mock(LlmClientService.class), null, null);
        assertTrue((Integer) knowledge.stats().get("entries") >= 100, "知识库未加载");
    }

    private static List<String> retrieve(String question) {
        List<String> titles = new ArrayList<>();
        for (Map<String, Object> hit : knowledge.search(question, TOP_K, "test", null, null)) {
            titles.add(String.valueOf(hit.get("title")));
        }
        return titles;
    }

    @Test
    @DisplayName("召回指标：Recall@3 ≥ 0.83、平均 NDCG@3 ≥ 0.75、Precision@3 ≥ 0.3")
    void retrievalMetricsMeetBaseline() {
        int hit = 0;
        double ndcgSum = 0;
        double precisionSum = 0;
        List<String> misses = new ArrayList<>();

        for (Map.Entry<String, String> entry : GOLD.entrySet()) {
            List<String> titles = retrieve(entry.getKey());
            if (titles.contains(entry.getValue())) {
                hit++;
            } else {
                misses.add(entry.getKey() + " → 期望《" + entry.getValue() + "》，实际 " + titles);
            }
            ndcgSum += ndcg(titles, Set.of(entry.getValue()), TOP_K);
            precisionSum += precision(titles, Set.of(entry.getValue()));
        }

        int total = GOLD.size();
        double recall = hit / (double) total;
        double ndcg = ndcgSum / total;
        double precision = precisionSum / total;
        System.out.printf("[RAG-RETRIEVAL] total=%d recall@3=%.3f precision@3=%.3f ndcg@3=%.3f%n",
                total, recall, precision, ndcg);

        assertTrue(misses.isEmpty() || recall >= 0.83,
                "Recall@3=" + recall + " 低于 0.83，未召回明细：" + misses);
        assertTrue(ndcg >= 0.75, "平均 NDCG@3=" + ndcg + " 低于 0.75");
        assertTrue(precision >= 0.3, "平均 Precision@3=" + precision + " 低于 0.3");
    }

    @Test
    @DisplayName("查询类型：口语改写（忘记吃→漏服）与书面问法都能召回同一条目")
    void colloquialAndFormalQueriesBothHit() {
        List<String> colloquial = retrieve("忘记吃药了怎么办");
        List<String> formal = retrieve("漏服处理方式");

        assertTrue(colloquial.contains("漏服了怎么办"), "口语问法未召回：" + colloquial);
        assertTrue(formal.contains("漏服了怎么办"), "书面问法未召回：" + formal);
    }

    @Test
    @DisplayName("查询类型：2 字短查询与整句长查询都要能返回结果")
    void shortAndLongQueriesReturnResults() {
        assertTrue(!retrieve("噎食").isEmpty(), "2 字查询不应为空");
        assertTrue(!retrieve("家里老人吃东西噎住了喘不上气应该马上怎么做").isEmpty(),
                "口语长句查询不应为空");
    }

    @Test
    @DisplayName("文档长度：余弦相似度对向量模长不敏感，长文档不会因字数多而天然占优")
    void longDocumentDoesNotOutrankByLength() {
        KnowledgeVectorStore store = new KnowledgeVectorStore(null, null,
                new com.fasterxml.jackson.databind.ObjectMapper(), null);
        KnowledgeChunk shortChunk = new KnowledgeChunk("短条目", "短条目", "短正文", "", "来源", "机构",
                "", List.of(), "A");
        KnowledgeChunk longChunk = new KnowledgeChunk("长条目", "长条目", "长正文".repeat(200), "", "来源",
                "机构", "", List.of(), "A");
        // 同一方向、不同模长：归一化后相似度必须相同，否则长文档会靠字数刷分
        store.seed(List.of(shortChunk, longChunk), List.of(new double[]{1, 0}, new double[]{100, 0}));

        List<KnowledgeVectorStore.ScoredChunk> hits = store.search(new double[]{1, 0}, 2);

        assertEquals(2, hits.size());
        assertEquals(hits.get(0).score(), hits.get(1).score(), 1e-9);
    }

    private static double precision(List<String> titles, Set<String> gold) {
        if (titles.isEmpty()) {
            return 0;
        }
        long relevant = titles.stream().filter(gold::contains).count();
        return relevant / (double) titles.size();
    }

    private static double ndcg(List<String> titles, Set<String> gold, int k) {
        double dcg = 0;
        for (int i = 0; i < Math.min(k, titles.size()); i++) {
            if (gold.contains(titles.get(i))) {
                dcg += 1.0 / (Math.log(i + 2) / Math.log(2));
            }
        }
        double idcg = 0;
        for (int i = 0; i < Math.min(k, gold.size()); i++) {
            idcg += 1.0 / (Math.log(i + 2) / Math.log(2));
        }
        return idcg == 0 ? 0 : dcg / idcg;
    }
}