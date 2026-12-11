package com.example.ylysh.service;

import com.example.ylysh.service.knowledge.KnowledgeEvidenceGrade;
import com.example.ylysh.service.knowledge.KnowledgeIndex;
import com.example.ylysh.service.knowledge.KnowledgeLexicon;
import com.example.ylysh.service.knowledge.KnowledgeMarkdownChunker;
import com.example.ylysh.service.rag.RagChildChunk;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;
import org.springframework.util.StreamUtils;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 用药护理知识库（轻量 RAG）。
 * <p>
 * 知识条目来自 classpath:knowledge/care-knowledge.md，按二级标题切块；
 * 每条标题下可带一行 {@code > 分类：… ｜ 来源：… ｜ 发布机构：… ｜ 复核：… ｜ 标签：…} 元数据，
 * 检索时用来做二次加权，展示时用来给家属一个"这话是谁说的"。
 * <p>
 * 召回 = 关键词（标题/正文二元组）+ 向量语义（配置了 embedding 时）+ 标签/分类命中加权；
 * 未配置模型或调用失败时自动退化为纯关键词，保证离线可演示。
 * 检索结果为空或分数过低时写一条缺口日志，供运营知道"该补什么知识"。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class CareKnowledgeService {

    /** 父子索引开关：关闭后退化为「一个条目一个切片」，检索与升级前一致 */
    @Value("${care.rag.pdr.enabled:true}")
    private boolean parentChildEnabled = true;

    /** 正文超过该字数才拆句窗；默认 260 覆盖当前最长正文（201 字），即暂不拆正文 */
    @Value("${care.rag.pdr.split-threshold-chars:260}")
    private int pdrSplitThreshold = 260;

    /** 单个正文子块的字数上限，超长正文按句子边界合并到这里 */
    @Value("${care.rag.pdr.max-chars-per-child:180}")
    private int pdrMaxChildChars = 180;

    /** 是否把常见问法切成子块：606 条问法显著提升口语提问召回，代价是索引条目翻倍 */
    @Value("${care.rag.pdr.question-children:true}")
    private boolean pdrQuestionChildren = true;

    private static final String ML_CATEGORY = "机器学习";
    /** 只有明确问到机器学习术语时才召回 ML 条目，避免"风险评估模型"这类照护问法被跨域知识稀释 */
    private static final List<String> ML_TRIGGERS = List.of(
            "机器学习", "深度学习", "神经网络", "Transformer", "注意力机制",
            "监督学习", "无监督学习", "自监督", "强化学习", "梯度下降", "反向传播",
            "过拟合", "欠拟合", "正则化", "交叉验证", "超参数", "数据泄漏",
            "精确率", "召回率", "AUC", "ROC", "NDCG", "MRR",
            "随机森林", "决策树", "支持向量机", "SVM", "聚类", "K-means", "DBSCAN",
            "XGBoost", "LightGBM", "逻辑回归", "线性回归", "模型训练", "梯度提升",
            "损失函数", "优化器", "数据漂移", "概念漂移", "大模型", "RAG",
            "大模型幻觉", "AI幻觉", "F1", "混淆矩阵", "MAE", "RMSE", "MAPE"
    );

    private static final int TITLE_WEIGHT = 8;
    private static final int CONTENT_WEIGHT = 2;
    private static final int FULL_MATCH_BONUS = 10;
    /** 标签整词命中：标签是人工标的"这条例讲什么"，比正文二元组更可信 */
    private static final int TAG_WEIGHT = 14;
    private static final int CATEGORY_WEIGHT = 6;
    /** 口语同义词整词命中：权重低于用户原话，高于普通二元组 */
    private static final int SYNONYM_BONUS = 8;
    /**
     * 标题主题词加权：标题多以实体开头（「阿司匹林与抗血小板药」「噎食与海姆立克急救」），
     * 提问里直接出现标题前 3~4 个字，说明问的就是这个主题，应压过只命中通用症状词的泛化条目。
     * 取 2×TITLE_WEIGHT，保证与标题二元组命中同量级但不至于压倒一切。
     */
    private static final int TOPIC_PREFIX_BONUS = 16;
    private static final int TOPIC_PREFIX_MIN = 3;
    private static final int TOPIC_PREFIX_MAX = 4;
    /**
     * 条目核心关键词（人工核对的标签）命中：这是「问的就是这个主题」最直接的证据，
     * 权重高于普通二元组，但低于实体词表，避免标签多的条目天然占优。
     */
    private static final int CORE_KEYWORD_WEIGHT = 10;
    /** 条目扩展关键词（术语映射归并出的同义/相关词）命中：用于跨说法召回 */
    private static final int EXPANDED_KEYWORD_WEIGHT = 6;
    private static final int CORE_KEYWORD_CAP = 20;
    private static final int EXPANDED_KEYWORD_CAP = 18;
    /**
     * 相关问题整句命中：用户原话与索引里维护的问法逐字一致时，说明问的就是这条，
     * 权重必须足以压过"同药物但不同主题"的条目（例如问华法林出血却命中华法林饮食）。
     */
    private static final int QUESTION_MATCH_BONUS = 72;
    /** 相关问题部分重合的最高加分；门槛太低会让「怎么办」这类通用词互相串味 */
    private static final int QUESTION_OVERLAP_MAX = 12;
    private static final double QUESTION_OVERLAP_MIN = 0.6;

    /**
     * 口语说法 → 知识库书面词。
     * <p>
     * 家属常说「忘吃药了」「不记得吃」，知识条目里写的是「漏服」；没有语义向量时，
     * 只靠二元组召回不到。这里用一张可解释的小词表做查询改写，离线也能命中；
     * 新增说法只需补一行，不影响原有评分口径。
     */
    private static final Map<String, List<String>> SYNONYMS = Map.ofEntries(
            Map.entry("忘记吃", List.of("漏服")),
            Map.entry("忘了吃", List.of("漏服")),
            Map.entry("忘吃", List.of("漏服")),
            Map.entry("漏吃", List.of("漏服")),
            Map.entry("没吃", List.of("漏服")),
            Map.entry("不记得吃", List.of("漏服")),
            Map.entry("副作用", List.of("不良反应")),
            Map.entry("不良反应", List.of("副作用")),
            Map.entry("一起吃", List.of("相互作用", "同服")),
            Map.entry("同服", List.of("相互作用")),
            Map.entry("合用", List.of("相互作用")),
            Map.entry("空腹", List.of("饭前")),
            Map.entry("饭前", List.of("空腹")),
            Map.entry("停药", List.of("撤药")),
            Map.entry("吃多了", List.of("过量")),
            Map.entry("吃了两倍", List.of("双倍剂量")),
            Map.entry("血压高", List.of("高血压")),
            Map.entry("血糖高", List.of("高血糖", "糖尿病")),
            // 急症口语：家属常说"噎住/卡喉/呛到"，知识库标题用的是"噎食/海姆立克"
            Map.entry("噎住", List.of("噎食", "海姆立克")),
            Map.entry("噎着", List.of("噎食", "海姆立克")),
            Map.entry("卡住", List.of("噎食", "海姆立克")),
            Map.entry("卡喉", List.of("噎食", "海姆立克")),
            Map.entry("呛到", List.of("噎食", "海姆立克")),
            // 卒中：口语"中风/脑梗"，科普标题统一用"卒中"
            Map.entry("中风", List.of("卒中")),
            Map.entry("脑卒中", List.of("卒中")),
            Map.entry("脑梗", List.of("卒中")),
            // 相互作用：家属常说"打架/冲突/相冲"，标题用"多种药…一起吃"
            Map.entry("打架", List.of("相互作用", "同服", "多种药")),
            Map.entry("冲突", List.of("相互作用")),
            Map.entry("相冲", List.of("相互作用")),
            Map.entry("两种药", List.of("多种药", "相互作用")));
    private static final int MIN_SCORE = 2;
    /** 关键词分达到该值视为「精准命中」；否则只算相关参考，需要提示用户核对 */
    private static final int EXACT_KEYWORD_SCORE = 20;
    /** 低于此分视为"没真正答上"，记缺口 */
    private static final double USABLE_SCORE = 8;
    /** 语义分在总分中的权重，余弦相似度 0~1 */
    private static final double SEMANTIC_WEIGHT = 40;
    /** 语义召回的最低余弦相似度（可在 care.knowledge.semantic-min 配置） */
    private static final double DEFAULT_SEMANTIC_MIN = 0.35;
    /** 复核日期早于该天数的条目视为过期：降权而不是丢弃，避免旧知识被彻底藏起来 */
    private static final int DEFAULT_STALE_DAYS = 730;
    private static final double STALE_PENALTY = 0.6;

    @org.springframework.beans.factory.annotation.Value("${care.knowledge.stale-days:730}")
    private int staleDays = DEFAULT_STALE_DAYS;

    private final LlmClientService llmClient;
    private final com.example.ylysh.config.CareThresholds thresholds;
    private final KnowledgeGapService gapService;

    private static final String DEFAULT_LEXICON_LOCATION = "classpath:knowledge/knowledge-lexicon.json";
    private static final String DEFAULT_INDEX_LOCATION = "classpath:knowledge/knowledge-index.json";

    /** 可维护词表位置，运营可按环境替换；文件缺失时自动回退内置词表 */
    @org.springframework.beans.factory.annotation.Value("${care.knowledge.lexicon:" + DEFAULT_LEXICON_LOCATION + "}")
    private String lexiconLocation = DEFAULT_LEXICON_LOCATION;

    /** 条目索引位置：相关问题与扩展关键词；缺失时退回标题 + 标签 */
    @org.springframework.beans.factory.annotation.Value("${care.knowledge.index:" + DEFAULT_INDEX_LOCATION + "}")
    private String indexLocation = DEFAULT_INDEX_LOCATION;

    private volatile KnowledgeLexicon lexicon;
    private volatile KnowledgeIndex knowledgeIndex;
    private volatile Map<String, List<String>> synonymTable;
    /** 条目扩展关键词缓存：标签 → 术语映射归并结果，避免每次检索重复计算 */
    private final Map<String, List<String>> expandedKeywordCache =
            Collections.synchronizedMap(new LinkedHashMap<>(64, 0.75f, true));
    /** 相关问题预处理缓存：标题 → 归一化问法与二元组，避免每次检索重复切词 */
    private final Map<String, List<QuestionProfile>> questionProfileCache =
            Collections.synchronizedMap(new LinkedHashMap<>(256, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, List<QuestionProfile>> eldest) {
                    return size() > 512;
                }
            });

    private double semanticMin() {
        return thresholds == null || thresholds.getKnowledgeSemanticMin() <= 0
                ? DEFAULT_SEMANTIC_MIN : thresholds.getKnowledgeSemanticMin();
    }

    private KnowledgeLexicon lexicon() {
        KnowledgeLexicon current = lexicon;
        if (current == null) {
            synchronized (this) {
                current = lexicon;
                if (current == null) {
                    current = KnowledgeLexicon.load(lexiconLocation);
                    warnUnknownEntities(current);
                    lexicon = current;
                }
            }
        }
        return current;
    }

    /**
     * 词表快照：知识图谱抽取、实体链接与查询规划共用同一份词表，
     * 避免各模块各自加载导致版本漂移（图谱重建依赖词表版本做增量判断）。
     */
    public KnowledgeLexicon lexiconSnapshot() {
        return lexicon();
    }

    private KnowledgeIndex index() {
        KnowledgeIndex current = knowledgeIndex;
        if (current == null) {
            synchronized (this) {
                current = knowledgeIndex;
                if (current == null) {
                    current = KnowledgeIndex.load(indexLocation);
                    knowledgeIndex = current;
                }
            }
        }
        return current;
    }

    /** 条目核心关键词：元数据显式声明优先，否则用人工核对的标签 */
    private List<String> coreKeywords(Entry entry) {
        return entry.coreKeywords().isEmpty() ? entry.tags() : entry.coreKeywords();
    }

    /** 条目扩展关键词：元数据显式声明优先，否则按标签经术语映射归并 */
    private List<String> expandedKeywords(Entry entry) {
        if (!entry.expandedKeywords().isEmpty()) {
            return entry.expandedKeywords();
        }
        List<String> tags = entry.tags();
        if (tags.isEmpty() || lexicon().concepts().isEmpty()) {
            return List.of();
        }
        String cacheKey = String.join("|", tags);
        List<String> cached = expandedKeywordCache.get(cacheKey);
        if (cached != null) {
            return cached;
        }
        List<String> expanded = lexicon().expandedKeywords(tags);
        expandedKeywordCache.put(cacheKey, expanded);
        return expanded;
    }

    /** 条目相关问题：索引显式维护优先，缺失时返回空 */
    private List<String> relatedQuestionsOf(Entry entry) {
        if (!entry.relatedQuestions().isEmpty()) {
            return entry.relatedQuestions();
        }
        KnowledgeIndex.Entry indexed = index().find(entry.title());
        return indexed == null ? List.of() : indexed.questions();
    }

    /** 查询扩展：内置同义词 + 外部词表同义词 + 术语标准化映射 */
    private List<String> queryExpansions(String normalized) {
        LinkedHashSet<String> extra = new LinkedHashSet<>(expansionsFor(normalized));
        for (String term : lexicon().queryExpansions(normalized)) {
            if (!normalized.contains(term)) {
                extra.add(term);
            }
        }
        return new ArrayList<>(extra);
    }

    private record QuestionProfile(String text, List<String> grams) {
    }

    /** 相关问题切词结果按条目标题缓存；索引是静态配置，归一化与二元组只需算一次 */
    private List<QuestionProfile> questionProfiles(Entry entry) {
        List<QuestionProfile> cached = questionProfileCache.get(entry.title());
        if (cached != null) {
            return cached;
        }
        List<QuestionProfile> profiles = new ArrayList<>();
        for (String question : relatedQuestionsOf(entry)) {
            String clean = normalize(question);
            if (clean.length() >= 3) {
                profiles.add(new QuestionProfile(clean, bigrams(clean)));
            }
        }
        List<QuestionProfile> value = List.copyOf(profiles);
        questionProfileCache.put(entry.title(), value);
        return value;
    }

    /**
     * 相关问题相似度：整句包含给满额加分；否则按二元组重合度给部分分。
     * 阈值设得较高，避免所有带「怎么办」的问法互相加分。
     */
    private int questionBonus(String normalized, List<QuestionProfile> questions) {
        if (normalized.length() < 3 || questions.isEmpty()) {
            return 0;
        }
        List<String> queryGrams = bigrams(normalized);
        if (queryGrams.isEmpty()) {
            return 0;
        }
        int best = 0;
        for (QuestionProfile question : questions) {
            if (question.text().contains(normalized) || normalized.contains(question.text())) {
                return QUESTION_MATCH_BONUS;
            }
            List<String> questionGrams = question.grams();
            if (questionGrams.isEmpty()) {
                continue;
            }
            int overlap = 0;
            for (String gram : queryGrams) {
                if (questionGrams.contains(gram)) {
                    overlap++;
                }
            }
            double ratio = overlap / (double) Math.min(queryGrams.size(), questionGrams.size());
            if (ratio >= QUESTION_OVERLAP_MIN) {
                best = Math.max(best, (int) Math.round(ratio * QUESTION_OVERLAP_MAX));
            }
        }
        return best;
    }

    /**
     * 词表巡检：实体配了但知识库里根本没有，说明这条权重永远不会生效，
     * 启动日志里点出来，避免运营改了词表却以为已生效。
     */
    private void warnUnknownEntities(KnowledgeLexicon current) {
        if (current.entities().isEmpty()) {
            return;
        }
        StringBuilder corpus = new StringBuilder();
        for (Entry entry : entries) {
            corpus.append(entry.title()).append('\n').append(entry.content()).append('\n');
        }
        List<String> missing = current.entitiesAbsentFrom(corpus.toString());
        if (!missing.isEmpty()) {
            log.warn("以下实体未出现在知识库中，权重不会生效：{}", missing);
        }
    }

    /** 内置词表 + 外部词表合并；同键时做并集，外部词表只增不减，保证升级可回退 */
    private Map<String, List<String>> synonymTable() {
        Map<String, List<String>> current = synonymTable;
        if (current == null) {
            synchronized (this) {
                current = synonymTable;
                if (current == null) {
                    Map<String, List<String>> merged = new LinkedHashMap<>(SYNONYMS);
                    lexicon().synonyms().forEach((key, values) ->
                            merged.merge(key, values, (builtin, external) -> {
                                List<String> union = new ArrayList<>(builtin);
                                for (String value : external) {
                                    if (!union.contains(value)) {
                                        union.add(value);
                                    }
                                }
                                return List.copyOf(union);
                            }));
                    current = Collections.unmodifiableMap(merged);
                    synonymTable = current;
                }
            }
        }
        return current;
    }

    private final List<Entry> entries = loadEntries();
    private volatile List<double[]> entryVectors = List.of();
    private final Map<String, double[]> queryVectors =
            Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, double[]> eldest) {
                    return size() > 64;
                }
            });

    /** 智能体内部调用：缺口只记到 agent 场景，不关联具体账号 */
    public List<Map<String, Object>> search(String query, int limit) {
        return search(query, limit, "agent", null, null);
    }

    /**
     * 检索最相关的知识条目：关键词分 + 标签/分类加权 + 语义相似度。
     *
     * @param scene   缺口日志的来源场景
     * @param elderId 提问时关注的老人（可空）
     * @param userId  提问账号（可空）
     */
    public List<Map<String, Object>> search(String query, int limit, String scene, Long elderId, Long userId) {
        return search(query, limit, scene, elderId, userId, null, true);
    }

    /**
     * 检索重载：允许调用方注入已经算好的查询向量，并决定本次是否记缺口。
     * <p>
     * 供 RAG 编排层复用同一份向量：关键词打分的语义项吃的是归一化文本，向量库召回吃的是原话，
     * 过去两处各调一次嵌入接口；由调用方一次性取好两条向量再传进来，同一问题只付一次网络往返。
     * 多路改写句只做关键词召回时传空向量并关闭缺口记录，避免每一路改写都消耗 embedding、写脏缺口表。
     *
     * @param query       原始检索词
     * @param limit       返回条数上限（内部仍按历史口径收敛到 5）
     * @param scene       缺口日志来源场景
     * @param elderId     提问时关注的老人（可空）
     * @param userId      提问账号（可空）
     * @param queryVector 预先算好的<b>归一化文本</b>向量；{@code null} 表示按原逻辑自行向量化，
     *                    空数组表示本次不做语义打分（只走关键词）
     * @param recordGap   未命中时是否写缺口表；多路改写传 {@code false}
     */
    public List<Map<String, Object>> search(String query, int limit, String scene, Long elderId, Long userId,
                                            double[] queryVector, boolean recordGap) {
        String normalized = normalize(query);
        if (normalized.length() < 2) {
            return List.of();
        }
        // 查询改写：原话 + 口语同义词，一起参与关键词召回；语义向量仍用原话，避免改写引入偏差
        List<String> terms = new ArrayList<>();
        terms.add(normalized);
        terms.addAll(queryExpansions(normalized));
        LinkedHashSet<String> gramSet = new LinkedHashSet<>();
        for (String term : terms) {
            gramSet.addAll(bigrams(term));
        }
        List<String> grams = new ArrayList<>(gramSet);
        double[] semanticVector = resolveQueryVector(normalized, queryVector);
        boolean machineLearningQuery = isMachineLearningQuery(normalized);
        List<ScoredEntry> scored = new ArrayList<>();
        for (int index = 0; index < entries.size(); index++) {
            Entry entry = entries.get(index);
            if (!machineLearningQuery && ML_CATEGORY.equals(entry.category())) {
                continue;
            }
            int keyword = 0;
            boolean titleHit = false;
            for (String term : terms) {
                int bonus = term.equals(normalized) ? FULL_MATCH_BONUS : SYNONYM_BONUS;
                if (entry.title().contains(term)) {
                    keyword += bonus;
                    titleHit = true;
                }
                if (entry.content().contains(term)) {
                    keyword += bonus;
                }
            }
            for (String gram : grams) {
                if (entry.title().contains(gram)) {
                    keyword += TITLE_WEIGHT;
                    titleHit = true;
                }
                if (entry.content().contains(gram)) {
                    keyword += CONTENT_WEIGHT;
                }
            }
            int tagHits = tagHitCount(entry, terms);
            keyword += metadataBoost(entry, terms);
            int entityBonus = lexicon().bestBonus(normalized, entry.title());
            // 实体词表优先；未登记实体再退回标题前缀启发式，保证老规则兼容
            keyword += entityBonus > 0 ? entityBonus : topicPrefixBonus(entry.title(), normalized);
            // 属性加权：同一实体内按"固定/冲管/堵管/更换"等细节词细分排序
            int attributeBonus = lexicon().attributeBonus(normalized, entry.title());
            keyword += attributeBonus;
            // 条目级核心词与扩展词：标签是人工核对的主题词，术语映射负责跨说法归并
            List<String> coreKeywords = coreKeywords(entry);
            List<String> expandedKeywords = expandedKeywords(entry);
            int coreHits = 0;
            for (String word : coreKeywords) {
                if (word.length() >= 2 && normalized.contains(word)) {
                    coreHits++;
                }
            }
            int expandedHits = 0;
            for (String word : expandedKeywords) {
                if (word.length() >= 2 && normalized.contains(word)) {
                    expandedHits++;
                }
            }
            keyword += Math.min(coreHits * CORE_KEYWORD_WEIGHT, CORE_KEYWORD_CAP);
            keyword += Math.min(expandedHits * EXPANDED_KEYWORD_WEIGHT, EXPANDED_KEYWORD_CAP);
            // 相关问题匹配：用户问法与条目维护的常见问法越接近，越说明问的是这条
            int questionScore = questionBonus(normalized, questionProfiles(entry));
            keyword += questionScore;
            // 主题冲突：问的是急性期前兆/表现，却命中康复条目时降权。
            // 新增卒中康复知识后，「中风有什么前兆」曾把康复条目排到急性识别之前。
            keyword += topicConflictPenalty(entry.title(), normalized);
            double semantic = semanticVector == null || index >= entryVectors.size()
                    ? 0 : cosine(semanticVector, entryVectors.get(index));
            boolean stale = isStale(entry);
            double score = (keyword + semantic * SEMANTIC_WEIGHT) * (stale ? STALE_PENALTY : 1.0);
            // 证据门槛：分数够高还不够，必须能在标题、实体、器械属性、语义或两个以上标签上找到落点。
            // 否则「夜里呼救」会仅凭一个"呼救"标签命中「意识状态怎么快速判断」这类泛化条目。
            boolean supported = titleHit || entityBonus > 0 || attributeBonus > 0
                    || semantic >= semanticMin() || tagHits >= 2
                    || coreHits > 0 || questionScore > 0;
            // 低于可用分或无证据落点的条目直接丢弃：宁可回答"知识库没有相关内容"，也不拿不相干条目凑数
            if ((keyword >= MIN_SCORE || semantic >= semanticMin()) && score >= USABLE_SCORE && supported) {
                int priority = lexicon().isTubeIntent(normalized, entry.title()) ? 1 : 0;
                scored.add(new ScoredEntry(entry, keyword, score, semantic, stale, priority));
            }
        }
        // 同分时优先"复核日期更新"的条目，避免两条近似知识里挑到更旧的那条
        Comparator<ScoredEntry> byScore = Comparator.comparingDouble(ScoredEntry::score).reversed();
        // 器械意图优先：点名了尿管/气切等器械时，器械条目排在只命中症状词的通用条目之前
        scored.sort(Comparator.comparingInt(ScoredEntry::priority).reversed()
                .thenComparing(byScore)
                .thenComparing(ScoredEntry::stale)
                .thenComparing(item -> item.entry().reviewed() == null ? "" : item.entry().reviewed(),
                        Comparator.<String>reverseOrder())
                .thenComparing(item -> item.entry().title()));
        int size = Math.min(Math.max(limit, 1), 5);
        List<Map<String, Object>> result = new ArrayList<>();
        for (ScoredEntry item : scored.stream().limit(size).toList()) {
            Map<String, Object> hit = new LinkedHashMap<>();
            Entry entry = item.entry();
            hit.put("title", entry.title());
            hit.put("content", entry.content());
            hit.put("score", Math.round(item.score() * 10) / 10.0);
            hit.put("semantic", Math.round(item.semantic() * 100) / 100.0);
            hit.put("category", entry.category());
            hit.put("source", entry.source());
            hit.put("issuer", entry.issuer());
            hit.put("reviewedAt", entry.reviewed());
            String evidenceLevel = KnowledgeEvidenceGrade.of(
                    entry.source(), entry.issuer(), entry.reviewed(), item.stale());
            hit.put("evidenceLevel", evidenceLevel);
            hit.put("tags", entry.tags());
            hit.put("coreKeywords", coreKeywords(entry));
            hit.put("expandedKeywords", expandedKeywords(entry));
            hit.put("relatedQuestions", relatedQuestionsOf(entry));
            hit.put("stale", item.stale());
            hit.put("exact", item.keyword() >= EXACT_KEYWORD_SCORE);
            Map<String, Object> citation = new LinkedHashMap<>();
            citation.put("title", entry.title());
            citation.put("source", entry.source());
            citation.put("issuer", entry.issuer());
            citation.put("reviewedAt", entry.reviewed());
            citation.put("stale", item.stale());
            citation.put("evidenceLevel", evidenceLevel);
            hit.put("citation", citation);
            result.add(hit);
        }
        double best = scored.isEmpty() ? 0 : scored.get(0).score();
        if (recordGap && best < USABLE_SCORE && gapService != null) {
            gapService.record(query, normalized, scene, elderId, userId, Math.max(best, 0), scored.size());
        }
        return result;
    }

    /**
     * 三级响应的层级：
     * <ul>
     *   <li>{@code precise}：命中了关键词足够的条目，可以直接引用；</li>
     *   <li>{@code related}：只召回语义相近/弱关键词条目，需要提示"不完全匹配"；</li>
     *   <li>{@code unknown}：没有可用条目，缺口已记录，引导用户换说法或咨询医生。</li>
     * </ul>
     */
    public String tierOf(List<Map<String, Object>> hits) {
        if (hits == null || hits.isEmpty()) {
            return "unknown";
        }
        return Boolean.TRUE.equals(hits.get(0).get("exact")) ? "precise" : "related";
    }

    /**
     * 模糊提问/未知问题时的关联问题：优先同分类、同标签的条目标题，
     * 完全没命中时再用查询词与标题/标签的重叠挑话题，最多返回 {@code limit} 条。
     * <p>
     * 只返回标题、不返回正文，前端可直接渲染成"猜你想问"气泡，避免把无关内容塞进答案。
     */
    public List<String> relatedQuestions(String query, List<Map<String, Object>> hits, int limit) {
        int max = Math.max(1, limit);
        LinkedHashSet<String> seen = new LinkedHashSet<>();
        if (hits != null) {
            for (Map<String, Object> hit : hits) {
                String title = text(hit.get("title"));
                if (!title.isBlank()) {
                    seen.add(title);
                }
            }
        }
        LinkedHashSet<String> categories = new LinkedHashSet<>();
        LinkedHashSet<String> tags = new LinkedHashSet<>();
        if (hits != null) {
            for (Map<String, Object> hit : hits) {
                String category = normalize(text(hit.get("category")));
                if (!category.isBlank()) {
                    categories.add(category);
                }
                if (hit.get("tags") instanceof List<?> rawTags) {
                    for (Object tag : rawTags) {
                        String clean = normalize(text(tag));
                        if (clean.length() >= 2) {
                            tags.add(clean);
                        }
                    }
                }
            }
        }
        List<String> result = new ArrayList<>();
        // 优先使用命中条目索引里维护的相关问题：它们是同一主题下的真实用户问法，
        // 比"同分类标题"更贴近"猜你想问"
        if (hits != null) {
            for (Map<String, Object> hit : hits) {
                String title = text(hit.get("title"));
                Entry matched = entries.stream()
                        .filter(entry -> entry.title().equals(title))
                        .findFirst().orElse(null);
                if (matched == null) {
                    continue;
                }
                for (String question : relatedQuestionsOf(matched)) {
                    if (question.length() >= 2 && seen.add(question)) {
                        result.add(question);
                        if (result.size() >= max) {
                            return result;
                        }
                    }
                }
            }
        }
        for (Entry entry : entries) {
            if (seen.contains(entry.title())) {
                continue;
            }
            boolean sameCategory = !categories.isEmpty()
                    && categories.contains(normalize(entry.category()));
            boolean sharedTag = entry.tags().stream()
                    .map(this::normalize)
                    .anyMatch(tags::contains);
            if ((sameCategory || sharedTag) && seen.add(entry.title())) {
                result.add(entry.title());
                if (result.size() >= max) {
                    return result;
                }
            }
        }
        if (hits == null || hits.isEmpty()) {
            // 完全没命中：用查询词和标题/标签的重叠挑话题，仍然没有就老实返回空
            LinkedHashSet<String> grams = new LinkedHashSet<>(bigrams(normalize(query)));
            for (Entry entry : entries) {
                if (seen.contains(entry.title())) {
                    continue;
                }
                String corpus = normalize(entry.title()) + " "
                        + normalize(String.join(" ", entry.tags()));
                boolean matched = grams.stream()
                        .anyMatch(gram -> !gram.isBlank() && corpus.contains(gram));
                if (matched && seen.add(entry.title())) {
                    result.add(entry.title());
                    if (result.size() >= max) {
                        break;
                    }
                }
            }
        }
        return result;
    }

    private static String text(Object value) {
        return value == null ? "" : String.valueOf(value);
    }

    /** 急性期问法命中康复条目的降权分：足以让急性识别条目回到首位，但不会把康复条目彻底藏起来 */
    private static final int TOPIC_CONFLICT_PENALTY = 24;
    private static final List<String> ACUTE_HINTS =
            List.of("前兆", "表现", "症状", "信号", "征兆", "突发", "急救", "识别");
    private static final List<String> REHAB_HINTS = List.of("康复", "训练");
    /** 出血类急症问法：问到这些词时，"饮食/吃什么"的条目不应压过处置条目 */
    private static final List<String> BLEEDING_HINTS =
            List.of("出血", "黑便", "柏油便", "呕血", "血便", "瘀斑");

    /**
     * 主题冲突降权：用户问「中风有什么前兆/表现」时，重点是急性识别；
     * 康复条目即使共享「卒中」实体，也不应压过「卒中要认准这几个信号」。
     * 提问里只要明确提到康复/训练，就不降权。
     */
    private int topicConflictPenalty(String title, String normalized) {
        if (title == null || normalized == null || normalized.isBlank()) {
            return 0;
        }
        if (REHAB_HINTS.stream().anyMatch(normalized::contains)) {
            return 0;
        }
        // 出血急症 vs 饮食条目：「华法林出血怎么处理」要先给处置，不能先给绿叶菜怎么吃
        if (title.contains("饮食") && BLEEDING_HINTS.stream().anyMatch(normalized::contains)) {
            return -TOPIC_CONFLICT_PENALTY;
        }
        boolean acute = ACUTE_HINTS.stream().anyMatch(normalized::contains);
        boolean rehabTitle = REHAB_HINTS.stream().anyMatch(title::contains);
        return acute && rehabTitle ? -TOPIC_CONFLICT_PENALTY : 0;
    }

    /** 命中标签数：单个标签命中不足以证明相关性，两个以上才作为「有落点」的独立证据 */
    private int tagHitCount(Entry entry, List<String> terms) {
        int hit = 0;
        for (String tag : entry.tags()) {
            String clean = normalize(tag);
            if (clean.length() >= 2 && terms.stream().anyMatch(term -> term.contains(clean))) {
                hit++;
            }
        }
        return hit;
    }

    /** 标签与分类命中加权：按"命中标签占全部标签的比例"给分，标签多的条目不至于天然占优 */
    private int metadataBoost(Entry entry, List<String> terms) {
        int boost = 0;
        List<String> tags = entry.tags();
        if (!tags.isEmpty()) {
            int hit = 0;
            for (String tag : tags) {
                String clean = normalize(tag);
                if (clean.length() >= 2 && terms.stream().anyMatch(term -> term.contains(clean))) {
                    hit++;
                }
            }
            if (hit > 0) {
                boost += TAG_WEIGHT * hit / Math.max(1, (int) Math.ceil(tags.size() / 2.0));
            }
        }
        if (entry.category() != null && !entry.category().isBlank()) {
            String category = normalize(entry.category());
            if (!category.isBlank() && terms.stream().anyMatch(term -> term.contains(category))) {
                boost += CATEGORY_WEIGHT;
            }
        }
        return boost;
    }

    /**
     * 主题词加权：标题开头 3~4 字出现在用户原话里时加分，用于区分"问的就是这个实体"
     * 与"只提了个通用症状"。只看原话，不看同义扩展，避免改写词把泛化条目抬上来。
     */
    private int topicPrefixBonus(String title, String normalized) {
        if (title == null || normalized == null || title.length() < TOPIC_PREFIX_MIN) {
            return 0;
        }
        int max = Math.min(TOPIC_PREFIX_MAX, title.length());
        for (int len = max; len >= TOPIC_PREFIX_MIN; len--) {
            if (normalized.contains(title.substring(0, len))) {
                return TOPIC_PREFIX_BONUS;
            }
        }
        return 0;
    }

    /**
     * 口语同义扩展：返回命中的书面词。
     * 已出现在原话里的词不重复加入，避免同一词被计两次分。
     */
    static List<String> expansions(String normalized) {
        if (normalized == null || normalized.isBlank()) {
            return List.of();
        }
        LinkedHashSet<String> extra = new LinkedHashSet<>();
        for (Map.Entry<String, List<String>> entry : SYNONYMS.entrySet()) {
            if (!normalized.contains(entry.getKey())) {
                continue;
            }
            for (String synonym : entry.getValue()) {
                if (!normalized.contains(synonym)) {
                    extra.add(synonym);
                }
            }
        }
        return new ArrayList<>(extra);
    }

    /** 内置 + 外部词表的口语扩展；外部词表缺失时与旧行为完全一致 */
    private List<String> expansionsFor(String normalized) {
        if (normalized == null || normalized.isBlank()) {
            return List.of();
        }
        LinkedHashSet<String> extra = new LinkedHashSet<>(expansions(normalized));
        for (Map.Entry<String, List<String>> entry : synonymTable().entrySet()) {
            if (!normalized.contains(entry.getKey())) {
                continue;
            }
            for (String synonym : entry.getValue()) {
                if (!normalized.contains(synonym)) {
                    extra.add(synonym);
                }
            }
        }
        return new ArrayList<>(extra);
    }

    /**
     * 导出结构化切片：RAG 向量库的输入。
     * <p>
     * 切片与检索共用同一份 {@link Entry} 数据，避免「入库的内容」和「检索命中的内容」不一致；
     * 溯源字段（来源/发布机构/复核日期/证据等级）随切片一起带走，保证召回后即可标注。
     */
    public List<com.example.ylysh.service.knowledge.KnowledgeChunk> library() {
        List<com.example.ylysh.service.knowledge.KnowledgeChunk> chunks = new ArrayList<>();
        for (Entry entry : entries) {
            boolean stale = isStale(entry);
            String evidenceLevel = KnowledgeEvidenceGrade.of(
                    entry.source(), entry.issuer(), entry.reviewed(), stale);
            chunks.add(new com.example.ylysh.service.knowledge.KnowledgeChunk(
                    entry.title(), entry.title(), entry.content(), entry.category(),
                    entry.source(), entry.issuer(), entry.reviewed(), entry.tags(), evidenceLevel));
        }
        return List.copyOf(chunks);
    }

    /**
     * 父子索引的子块视图：标题 + 正文句窗 + 常见问法，一个条目拆成多条进向量库。
     * <p>
     * 只影响向量建库粒度，不改变关键词检索的打分口径；{@code care.rag.pdr.enabled=false} 时退化为
     * 「一个条目一个切片」，键与正文都不变，存量向量可直接复用。
     */
    public List<RagChildChunk> childChunks() {
        return childChunks(library());
    }

    public List<RagChildChunk> childChunks(List<com.example.ylysh.service.knowledge.KnowledgeChunk> parents) {
        if (!parentChildEnabled) {
            return RagChildChunk.oneToOne(parents);
        }
        Map<String, List<String>> questions = questionIndex();
        List<RagChildChunk> children = new ArrayList<>();
        for (com.example.ylysh.service.knowledge.KnowledgeChunk parent : parents) {
            children.add(childOf(parent, RagChildChunk.FIELD_TITLE, 0, blank(parent.title())));
            int bodyOrdinal = 0;
            for (String window : sentenceWindows(parent.content())) {
                children.add(childOf(parent, RagChildChunk.FIELD_BODY, bodyOrdinal++, window));
            }
            if (pdrQuestionChildren) {
                int questionOrdinal = 0;
                for (String question : questions.getOrDefault(parent.key(), List.of())) {
                    String trimmed = blank(question).trim();
                    if (!trimmed.isEmpty()) {
                        children.add(childOf(parent, RagChildChunk.FIELD_QUESTION, questionOrdinal++, trimmed));
                    }
                }
            }
        }
        return List.copyOf(children);
    }

    /** 标题 → 常见问法，来自 knowledge-index.json；与正文切块同源，保证问法子块一定能回填到父条目 */
    private Map<String, List<String>> questionIndex() {
        Map<String, List<String>> map = new LinkedHashMap<>();
        for (KnowledgeIndex.Entry entry : index().entries().values()) {
            if (entry.title() == null || entry.questions() == null || entry.questions().isEmpty()) {
                continue;
            }
            map.putIfAbsent(entry.title(), entry.questions());
        }
        return map;
    }

    private RagChildChunk childOf(com.example.ylysh.service.knowledge.KnowledgeChunk parent,
                                  String field, int ordinal, String content) {
        com.example.ylysh.service.knowledge.KnowledgeChunk child =
                new com.example.ylysh.service.knowledge.KnowledgeChunk(
                        RagChildChunk.childKey(parent.key(), field, ordinal), parent.title(), content,
                        parent.category(), parent.source(), parent.issuer(), parent.reviewedAt(),
                        parent.tagsOrEmpty(), parent.evidenceLevel());
        return new RagChildChunk(child, parent.key(), field, ordinal);
    }

    /**
     * 正文切句窗：未超过阈值时整段一个子块（当前知识库最长正文 201 字，默认阈值 260，等价于不拆）；
     * 超过阈值时按句末标点合并到 {@code max-chars-per-child} 以内，避免一句话被硬切断。
     */
    private List<String> sentenceWindows(String content) {
        String text = blank(content).trim();
        if (text.isEmpty()) {
            return List.of();
        }
        if (text.length() <= pdrSplitThreshold) {
            return List.of(text);
        }
        int maxChars = Math.max(pdrMaxChildChars, 40);
        List<String> windows = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (String sentence : text.split("(?<=[。；！？!?;])")) {
            if (current.length() > 0 && current.length() + sentence.length() > maxChars) {
                windows.add(current.toString());
                current.setLength(0);
            }
            current.append(sentence);
        }
        if (current.length() > 0) {
            windows.add(current.toString());
        }
        return windows;
    }

    private static String blank(String text) {
        return text == null ? "" : text;
    }

    /** 知识库自检信息：条目数、分类分布、最近复核时间，供管理端与文档引用 */
    public Map<String, Object> stats() {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("entries", entries.size());
        Map<String, Integer> byCategory = new LinkedHashMap<>();
        String oldest = null;
        String newest = null;
        for (Entry entry : entries) {
            String category = entry.category() == null || entry.category().isBlank() ? "未分类" : entry.category();
            byCategory.merge(category, 1, Integer::sum);
            String reviewed = entry.reviewed();
            if (reviewed != null && !reviewed.isBlank()) {
                if (oldest == null || reviewed.compareTo(oldest) < 0) {
                    oldest = reviewed;
                }
                if (newest == null || reviewed.compareTo(newest) > 0) {
                    newest = reviewed;
                }
            }
        }
        data.put("byCategory", byCategory);
        data.put("oldestReviewedAt", oldest);
        data.put("newestReviewedAt", newest);
        KnowledgeLexicon current = lexicon();
        Map<String, Object> lexiconInfo = new LinkedHashMap<>();
        lexiconInfo.put("version", current.version());
        lexiconInfo.put("synonyms", current.synonyms().size());
        lexiconInfo.put("concepts", current.concepts().size());
        lexiconInfo.put("entities", current.entities().size());
        lexiconInfo.put("attributeRules", current.attributeWeights().size());
        lexiconInfo.put("warnings", current.warnings());
        data.put("lexicon", lexiconInfo);
        Map<String, Object> indexInfo = new LinkedHashMap<>();
        indexInfo.put("version", index().version());
        indexInfo.put("entries", index().size());
        indexInfo.put("questions", index().questionCount());
        indexInfo.put("warnings", index().warnings());
        data.put("index", indexInfo);
        return data;
    }

    /** 查询向量：命中缓存直接复用，避免重复消耗 embedding 额度 */
    private double[] semanticQuery(String normalized) {
        if (!llmClient.embeddingAvailable()) {
            return null;
        }
        double[] cached = queryVectors.get(normalized);
        if (cached != null) {
            return cached;
        }
        ensureEntryVectors();
        if (entryVectors.isEmpty() || entryVectors.size() != entries.size()) {
            return null;
        }
        List<List<Double>> vectors = llmClient.embed(List.of(normalized));
        if (vectors.isEmpty()) {
            return null;
        }
        double[] vector = toArray(vectors.get(0));
        queryVectors.put(normalized, vector);
        return vector;
    }

    /** 空数组是「本次不做语义打分」的显式约定：改写句只走关键词，不消耗 embedding 额度 */
    private static final double[] NO_SEMANTIC = new double[0];

    /**
     * 解析本次检索用的语义向量。
     * <p>
     * 调用方给了就直接用，但条目向量必须仍然就绪：{@code semanticQuery} 在条目向量没备齐时会返回 null、
     * 让语义项整体按 0 参与打分，这里保持同一口径，避免「半套向量」算出偏低的分数。
     */
    private double[] resolveQueryVector(String normalized, double[] provided) {
        if (provided == null) {
            return semanticQuery(normalized);
        }
        if (provided.length == 0) {
            return null;
        }
        ensureEntryVectors();
        if (!entryVectors.isEmpty() && entryVectors.get(0).length != provided.length) {
            // 维度对不上（换过嵌入模型）时余弦恒为 0，退回自行向量化
            return semanticQuery(normalized);
        }
        return provided;
    }

    /**
     * 批量版查询向量化：多条检索词共用一次嵌入往返，是 Multi-Query 的成本控制关键。
     * <p>
     * 每条仍按「原话给向量库、归一化文本给关键词语义项」取两条向量；完全相同的文本只嵌入一次。
     * 返回列表与入参一一对应，元素可能为 {@code null}（该条归一化后为空或嵌入失败），调用方按空处理。
     */
    public List<QueryVectors> embedQueries(List<String> queries) {
        if (queries == null || queries.isEmpty()) {
            return List.of();
        }
        if (!llmClient.embeddingAvailable()) {
            return Collections.nCopies(queries.size(), null);
        }
        List<String> flats = new ArrayList<>();
        List<String> normalizeds = new ArrayList<>();
        Set<String> unique = new LinkedHashSet<>();
        for (String query : queries) {
            String flat = query == null ? "" : query.trim();
            String normalized = normalize(query);
            flats.add(flat);
            normalizeds.add(normalized);
            if (normalized.isEmpty()) {
                continue;
            }
            unique.add(flat);
            if (!flat.equals(normalized)) {
                unique.add(normalized);
            }
        }
        if (unique.isEmpty()) {
            return Collections.nCopies(queries.size(), null);
        }
        try {
            List<String> texts = List.copyOf(unique);
            List<List<Double>> vectors = llmClient.embed(texts);
            Map<String, double[]> byText = new LinkedHashMap<>();
            for (int i = 0; i < texts.size(); i++) {
                if (i < vectors.size() && vectors.get(i) != null && !vectors.get(i).isEmpty()) {
                    byText.put(texts.get(i), toArray(vectors.get(i)));
                }
            }
            ensureEntryVectors();
            boolean entriesReady = !entryVectors.isEmpty() && entryVectors.size() == entries.size();
            List<QueryVectors> result = new ArrayList<>(queries.size());
            for (int i = 0; i < queries.size(); i++) {
                String flat = flats.get(i);
                String normalized = normalizeds.get(i);
                double[] raw = normalized.isEmpty() ? null : byText.get(flat);
                if (raw == null) {
                    result.add(null);
                    continue;
                }
                double[] forKeywords = flat.equals(normalized) ? raw : byText.getOrDefault(normalized, raw);
                if (!entriesReady) {
                    // 条目向量没备齐时语义项必须按 0 处理，与 semanticQuery 的降级口径一致
                    result.add(new QueryVectors(raw, NO_SEMANTIC));
                    continue;
                }
                queryVectors.put(normalized, forKeywords);
                result.add(new QueryVectors(raw, forKeywords));
            }
            return result;
        } catch (Exception e) {
            log.debug("批量查询向量化失败，本次走关键词召回：{}", e.getMessage());
            return Collections.nCopies(queries.size(), null);
        }
    }

    /**
     * 一次向量化拿到「原始问题」与「归一化问题」两条向量。
     * <p>
     * 关键词打分的语义项吃归一化文本，向量库召回吃原话；文本相同就只发一条，省一半 token。
     *
     * @return {@code null} 表示嵌入不可用或调用失败，调用方按原逻辑降级为纯关键词检索
     */
    public QueryVectors embedQuery(String query) {
        if (!llmClient.embeddingAvailable()) {
            return null;
        }
        String flat = query == null ? "" : query.trim();
        String normalized = normalize(query);
        if (normalized.isEmpty()) {
            return null;
        }
        try {
            boolean same = flat.equals(normalized);
            List<List<Double>> vectors = llmClient.embed(same ? List.of(flat) : List.of(flat, normalized));
            if (vectors.isEmpty() || vectors.get(0) == null || vectors.get(0).isEmpty()) {
                return null;
            }
            double[] raw = toArray(vectors.get(0));
            double[] forKeywords = same || vectors.size() < 2 || vectors.get(1) == null
                    || vectors.get(1).isEmpty() ? raw : toArray(vectors.get(1));
            ensureEntryVectors();
            if (entryVectors.isEmpty() || entryVectors.size() != entries.size()) {
                // 条目向量没备齐时语义项必须按 0 处理，与 semanticQuery 的降级口径一致
                return new QueryVectors(raw, NO_SEMANTIC);
            }
            queryVectors.put(normalized, forKeywords);
            return new QueryVectors(raw, forKeywords);
        } catch (Exception e) {
            log.debug("查询向量化失败，本次走关键词召回：{}", e.getMessage());
            return null;
        }
    }

    /** 原始问题与归一化问题各一条向量：前者给向量库，后者给关键词打分的语义项 */
    public record QueryVectors(double[] raw, double[] normalized) {
    }

    /** 条目向量懒加载：首次语义检索时计算并缓存 */
    private void ensureEntryVectors() {
        if (!entryVectors.isEmpty() || entries.isEmpty() || !llmClient.embeddingAvailable()) {
            return;
        }
        synchronized (this) {
            if (!entryVectors.isEmpty()) {
                return;
            }
            List<String> texts = entries.stream()
                    .map(entry -> entry.title() + "。" + entry.content())
                    .toList();
            List<List<Double>> vectors = llmClient.embed(texts);
            if (vectors.size() == entries.size()) {
                entryVectors = vectors.stream().map(this::toArray).toList();
            }
        }
    }

    private double[] toArray(List<Double> vector) {
        return vector.stream().mapToDouble(Double::doubleValue).toArray();
    }

    private double cosine(double[] left, double[] right) {
        if (left.length != right.length || left.length == 0) {
            return 0;
        }
        double dot = 0;
        double leftNorm = 0;
        double rightNorm = 0;
        for (int i = 0; i < left.length; i++) {
            dot += left[i] * right[i];
            leftNorm += left[i] * left[i];
            rightNorm += right[i] * right[i];
        }
        if (leftNorm == 0 || rightNorm == 0) {
            return 0;
        }
        return dot / (Math.sqrt(leftNorm) * Math.sqrt(rightNorm));
    }

    private List<Entry> loadEntries() {
        ClassPathResource resource = new ClassPathResource("knowledge/care-knowledge.md");
        if (!resource.exists()) {
            log.warn("护理知识库文件不存在：knowledge/care-knowledge.md");
            return List.of();
        }
        try (InputStream input = resource.getInputStream()) {
            String text = StreamUtils.copyToString(input, StandardCharsets.UTF_8);
            List<Entry> loaded = new ArrayList<>();
            for (KnowledgeMarkdownChunker.Draft draft : KnowledgeMarkdownChunker.split(text)) {
                // 元数据行固定在最前面，允许连续多行
                Metadata meta = new Metadata();
                StringBuilder content = new StringBuilder();
                for (String line : draft.body().split("\n")) {
                    String lineTrimmed = line.trim();
                    if (content.isEmpty() && lineTrimmed.startsWith(">")) {
                        meta.parse(lineTrimmed.substring(1));
                    } else if (!lineTrimmed.isEmpty() || !content.isEmpty()) {
                        content.append(line).append('\n');
                    }
                }
                String bodyText = content.toString().trim();
                if (!bodyText.isEmpty()) {
                    loaded.add(new Entry(draft.title(), bodyText, meta.category, meta.source, meta.issuer,
                            meta.reviewed, meta.tagList(), meta.coreList(),
                            meta.expandedList(), meta.relatedList()));
                }
            }
            log.info("护理知识库加载完成，共 {} 条", loaded.size());
            return List.copyOf(loaded);
        } catch (IOException e) {
            log.warn("护理知识库加载失败：{}", e.getMessage());
            return List.of();
        }
    }

    static boolean isMachineLearningQuery(String query) {
        if (query == null || query.isBlank()) {
            return false;
        }
        String lower = query.toLowerCase(java.util.Locale.ROOT);
        for (String trigger : ML_TRIGGERS) {
            if (lower.contains(trigger.toLowerCase(java.util.Locale.ROOT))) {
                return true;
            }
        }
        return false;
    }

    private String normalize(String query) {
        if (query == null) {
            return "";
        }
        return query.replaceAll("[\\s\\p{Punct}，。？！、；：“”‘’（）《》]", "");
    }

    private List<String> bigrams(String text) {
        Set<String> grams = new LinkedHashSet<>();
        for (int i = 0; i + 2 <= text.length(); i++) {
            grams.add(text.substring(i, i + 2));
        }
        return new ArrayList<>(grams);
    }

    /** 一行元数据：分类/来源/发布机构/复核日期/标签 */
    private static final class Metadata {
        private String category;
        private String source;
        private String issuer;
        private String reviewed;
        private final List<String> tags = new ArrayList<>();
        private final List<String> coreKeywords = new ArrayList<>();
        private final List<String> expandedKeywords = new ArrayList<>();
        private final List<String> relatedQuestions = new ArrayList<>();

        void parse(String line) {
            for (String part : line.split("[｜|]")) {
                String item = part.trim();
                int colon = indexOfColon(item);
                if (colon <= 0) {
                    continue;
                }
                String key = item.substring(0, colon).trim();
                String value = item.substring(colon + 1).trim();
                switch (key) {
                    case "分类" -> category = value;
                    case "来源" -> source = value;
                    case "发布机构", "机构" -> issuer = value;
                    case "复核", "复核日期", "更新" -> reviewed = value;
                    case "标签" -> addTerms(tags, value);
                    case "核心词", "核心关键词" -> addTerms(coreKeywords, value);
                    case "扩展词", "扩展关键词" -> addTerms(expandedKeywords, value);
                    case "相关问题", "关联问题" -> addTerms(relatedQuestions, value);
                    default -> {
                        // 未知键忽略，保证后续新增字段不会让解析失败
                    }
                }
            }
        }

        private int indexOfColon(String text) {
            int cn = text.indexOf('：');
            int en = text.indexOf(':');
            if (cn < 0) {
                return en;
            }
            if (en < 0) {
                return cn;
            }
            return Math.min(cn, en);
        }

        List<String> tagList() {
            return List.copyOf(tags);
        }

        List<String> coreList() {
            return List.copyOf(coreKeywords);
        }

        List<String> expandedList() {
            return List.copyOf(expandedKeywords);
        }

        List<String> relatedList() {
            return List.copyOf(relatedQuestions);
        }

        private static void addTerms(List<String> target, String value) {
            if (value == null) {
                return;
            }
            for (String item : value.split("[,，、;；]")) {
                String clean = item.trim();
                if (!clean.isEmpty() && !target.contains(clean)) {
                    target.add(clean);
                }
            }
        }
    }

    private record Entry(String title, String content, String category, String source,
                         String issuer, String reviewed, List<String> tags,
                         List<String> coreKeywords, List<String> expandedKeywords,
                         List<String> relatedQuestions) {
    }

    private record ScoredEntry(Entry entry, int keyword, double score, double semantic,
                               boolean stale, int priority) {
    }

    /** 复核日期是否已过期：日期解析失败时按「未过期」处理，避免误伤格式不同的条目 */
    private boolean isStale(Entry entry) {
        String reviewed = entry.reviewed();
        if (reviewed == null || reviewed.isBlank()) {
            return false;
        }
        try {
            String text = reviewed.trim();
            LocalDate date = LocalDate.parse(text.length() > 10 ? text.substring(0, 10) : text);
            int days = staleDays > 0 ? staleDays : DEFAULT_STALE_DAYS;
            return date.isBefore(LocalDate.now().minusDays(days));
        } catch (Exception e) {
            return false;
        }
    }
}
