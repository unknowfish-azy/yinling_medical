package com.example.ylysh.service.rag.sag2;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.nio.file.Path;
import java.nio.file.Paths;

/**
 * SAG2（Embedding-Free Multi-Hop Retrieval with BM25 and Decision Models）配置。
 * <p>
 * 索引与检索全部在本地完成：默认 {@code data/sag2/sag2.db}（可配置，路径解析见 {@link Sag2Paths}）。
 * 默认 {@code enabled=false}、{@code channel=vector}，开启后按 {@code channel} 选择通道，
 * 任意时刻可回退到既有向量通道，不影响现有链路。
 */
@Component
@ConfigurationProperties(prefix = "care.sag2")
public class Sag2Properties {

    /** 配置前缀：测试与文档据此校验 YAML 路径，避免前缀错位后静默取默认值 */
    public static final String PREFIX = "care.sag2";

    /** 总开关；关闭时整个 SAG2 通道不参与检索 */
    private boolean enabled = false;

    /** 通道选择：vector（现状）/ sag2 / auto（按配置与灰度选择） */
    private String channel = "vector";

    /** 索引库文件路径（原始配置值，相对路径按工作目录展开） */
    private String indexPath = "data/sag2/sag2.db";
    /** 解析后的绝对路径缓存；改配置即失效 */
    private String resolvedIndexPath;

    /** 第 0 轮 BM25 粗召回条数 */
    private int topN = 20;

    /** 多跳最大轮数 */
    private int maxRounds = 3;

    /** 有效证据覆盖度停止阈值 */
    private double coverageThreshold = 0.6;

    /** 最终交给生成的证据条数 */
    private int topK = 4;

    private final Jev jev = new Jev();
    private final Rank rank = new Rank();
    private final Adaptive adaptive = new Adaptive();

    public static class Jev {
        /** 轻量判定模型名（复用 agent.llm.light-model） */
        private String model = "";
        /** 单次判定超时毫秒 */
        private int timeoutMs = 1500;
        /** 判定失败时降级为「全部保留 + 词法排序」 */
        private boolean degradeOnFailure = true;

        public String getModel() {
            return model;
        }

        public void setModel(String model) {
            this.model = model;
        }

        public int getTimeoutMs() {
            return timeoutMs;
        }

        public void setTimeoutMs(int timeoutMs) {
            this.timeoutMs = timeoutMs;
        }

        public boolean isDegradeOnFailure() {
            return degradeOnFailure;
        }

        public void setDegradeOnFailure(boolean degradeOnFailure) {
            this.degradeOnFailure = degradeOnFailure;
        }
    }

    public static class Rank {
        private double bm25Weight = 1.0;
        private double jevWeight = 0.6;
        private double lexiconWeight = 0.3;
        private double roundDecay = 0.8;

        public double getBm25Weight() {
            return bm25Weight;
        }

        public void setBm25Weight(double bm25Weight) {
            this.bm25Weight = bm25Weight;
        }

        public double getJevWeight() {
            return jevWeight;
        }

        public void setJevWeight(double jevWeight) {
            this.jevWeight = jevWeight;
        }

        public double getLexiconWeight() {
            return lexiconWeight;
        }

        public void setLexiconWeight(double lexiconWeight) {
            this.lexiconWeight = lexiconWeight;
        }

        public double getRoundDecay() {
            return roundDecay;
        }

        public void setRoundDecay(double roundDecay) {
            this.roundDecay = roundDecay;
        }
    }

    /**
     * 自适应参数调优：按索引规模（段落数/总字数）自动选择 topN、maxRounds 与权重，
     * 小库用更小配额低延迟，大库放宽召回与跳数。
     */
    public static class Adaptive {
        private boolean enabled = true;
        /** 规模分档阈值：段落数 */
        private int smallMaxChunks = 200;
        private int mediumMaxChunks = 1000;
        /** 触发自适应时覆盖的候选参数（缺省回退到顶层配置） */
        private int smallTopN = 10;
        private int smallMaxRounds = 2;
        private int mediumTopN = 20;
        private int mediumMaxRounds = 3;
        private int largeTopN = 30;
        private int largeMaxRounds = 4;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public int getSmallMaxChunks() {
            return smallMaxChunks;
        }

        public void setSmallMaxChunks(int smallMaxChunks) {
            this.smallMaxChunks = smallMaxChunks;
        }

        public int getMediumMaxChunks() {
            return mediumMaxChunks;
        }

        public void setMediumMaxChunks(int mediumMaxChunks) {
            this.mediumMaxChunks = mediumMaxChunks;
        }

        public int getSmallTopN() {
            return smallTopN;
        }

        public void setSmallTopN(int smallTopN) {
            this.smallTopN = smallTopN;
        }

        public int getSmallMaxRounds() {
            return smallMaxRounds;
        }

        public void setSmallMaxRounds(int smallMaxRounds) {
            this.smallMaxRounds = smallMaxRounds;
        }

        public int getMediumTopN() {
            return mediumTopN;
        }

        public void setMediumTopN(int mediumTopN) {
            this.mediumTopN = mediumTopN;
        }

        public int getMediumMaxRounds() {
            return mediumMaxRounds;
        }

        public void setMediumMaxRounds(int mediumMaxRounds) {
            this.mediumMaxRounds = mediumMaxRounds;
        }

        public int getLargeTopN() {
            return largeTopN;
        }

        public void setLargeTopN(int largeTopN) {
            this.largeTopN = largeTopN;
        }

        public int getLargeMaxRounds() {
            return largeMaxRounds;
        }

        public void setLargeMaxRounds(int largeMaxRounds) {
            this.largeMaxRounds = largeMaxRounds;
        }
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getChannel() {
        return channel;
    }

    public void setChannel(String channel) {
        this.channel = channel;
    }

    public String getIndexPath() {
        return indexPath;
    }

    public void setIndexPath(String indexPath) {
        this.indexPath = indexPath;
        this.resolvedIndexPath = null;
    }

    /**
     * 解析后的索引库绝对路径：相对路径按工作目录展开，目录不可写时回退到临时目录。
     * <p>结果缓存；调用 {@link #setIndexPath(String)} 后自动失效。</p>
     */
    public synchronized Path resolveIndexPath() {
        if (resolvedIndexPath == null) {
            resolvedIndexPath = Sag2Paths.resolve(indexPath).toString();
        }
        return Paths.get(resolvedIndexPath);
    }

    public int getTopN() {
        return topN;
    }

    public void setTopN(int topN) {
        this.topN = topN;
    }

    public int getMaxRounds() {
        return maxRounds;
    }

    public void setMaxRounds(int maxRounds) {
        this.maxRounds = maxRounds;
    }

    public double getCoverageThreshold() {
        return coverageThreshold;
    }

    public void setCoverageThreshold(double coverageThreshold) {
        this.coverageThreshold = coverageThreshold;
    }

    public int getTopK() {
        return topK;
    }

    public void setTopK(int topK) {
        this.topK = topK;
    }

    public Jev getJev() {
        return jev;
    }

    public Rank getRank() {
        return rank;
    }

    public Adaptive getAdaptive() {
        return adaptive;
    }
}
