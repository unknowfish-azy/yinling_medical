package com.example.ylysh.service.rag;

import com.example.ylysh.service.CareKnowledgeService;
import com.example.ylysh.service.LlmClientService;
import com.example.ylysh.service.knowledge.KnowledgeChunk;
import com.example.ylysh.service.knowledge.KnowledgeMarkdownChunker;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;

/**
 * 文档入库与格式兼容测试：验证「文档 → 切片」这一段对不同输入形态的行为。
 * <p>
 * 当前入库契约只接受带 {@code ## } 二级标题的 Markdown 文本（知识库源文件即此格式）。
 * PDF / Word 没有原生解析器，必须在上游转换为 Markdown/TXT 再入库；
 * 这里把「未转换直接喂二进制会静默得到 0 条」固化成用例，避免上线后知识库变空却无人发现。
 */
class RagIngestionCompatibilityTest {

    private static CareKnowledgeService knowledgeBase() {
        return new CareKnowledgeService(mock(LlmClientService.class), null, null);
    }

    @Test
    @DisplayName("Markdown：按二级标题切成多条，标题与正文都保留")
    void markdownSplitsBySecondLevelHeading() {
        String markdown = """
                这是说明段，不应成为条目。

                ## 漏服了怎么办
                发现漏服后按医嘱补服，不要自行加量。

                ## 药品储存与有效期
                避光干燥保存，过期药品不得服用。
                """;

        List<KnowledgeMarkdownChunker.Draft> drafts = KnowledgeMarkdownChunker.split(markdown);

        assertEquals(2, drafts.size());
        assertEquals("漏服了怎么办", drafts.get(0).title());
        assertTrue(drafts.get(0).body().contains("不要自行加量"), drafts.get(0).body());
        assertFalse(drafts.toString().contains("这是说明段"), "第一个二级标题之前的说明段不是知识条目");
    }

    @Test
    @DisplayName("Markdown：元数据行保留在正文头部，交给知识库解析")
    void metadataLineIsKeptInBody() {
        String markdown = """
                ## 胰岛素注射要点
                > 分类：用药安全 ｜ 来源：糖尿病护理指南 ｜ 发布机构：省护理学会 ｜ 复核：2026-11-05
                轮换注射部位，避免同一部位反复注射。
                """;

        List<KnowledgeMarkdownChunker.Draft> drafts = KnowledgeMarkdownChunker.split(markdown);

        assertEquals(1, drafts.size());
        assertTrue(drafts.get(0).body().startsWith("> 分类："), drafts.get(0).body());
    }

    @Test
    @DisplayName("兼容性：Windows 换行（CRLF）与纯空格标题都能正确切分")
    void crlfLineEndingsAreSupported() {
        String markdown = "## 漏服了怎么办\r\n按医嘱补服。\r\n\r\n## 药品储存与有效期\r\n避光保存。\r\n";

        List<KnowledgeMarkdownChunker.Draft> drafts = KnowledgeMarkdownChunker.split(markdown);

        assertEquals(2, drafts.size());
        assertEquals("漏服了怎么办", drafts.get(0).title());
        assertTrue(drafts.get(1).body().contains("避光保存"), drafts.get(1).body());
    }

    @Test
    @DisplayName("兼容性：TXT 无二级标题时整篇被当成一条，切片粒度失效——必须先补标题或转 Markdown")
    void plainTextWithoutHeadingsCollapsesIntoOneChunk() {
        String txt = "漏服了怎么办\n发现漏服后按医嘱补服，不要自行加量。\n";

        List<KnowledgeMarkdownChunker.Draft> drafts = KnowledgeMarkdownChunker.split(txt);

        assertEquals(1, drafts.size(), "没有二级标题时整篇只切出一条，说明 TXT 直接入库会丢掉检索粒度");
        assertEquals("漏服了怎么办", drafts.get(0).title(), "首行被当成标题，后续内容全并进正文");
        assertTrue(drafts.get(0).body().contains("不要自行加量"), drafts.get(0).body());
    }

    @Test
    @DisplayName("兼容性：TXT 补上 ## 标题后即可命中同一套切片规则")
    void txtWithMarkdownHeadingIsAccepted() {
        String txt = "## 漏服了怎么办\n发现漏服后按医嘱补服，不要自行加量。\n";

        List<KnowledgeMarkdownChunker.Draft> drafts = KnowledgeMarkdownChunker.split(txt);

        assertEquals(1, drafts.size());
        assertEquals("漏服了怎么办", drafts.get(0).title());
    }

    @Test
    @DisplayName("兼容性：PDF/DOCX 二进制未经抽取直接入库会把乱码收进知识库，必须在入口拦截")
    void binaryDocumentWouldEnterKnowledgeBaseAsGarbage() {
        String pdfBinary = "%PDF-1.7\n%\u00e2\u00e3\u00cf\u00d3\n1 0 obj<<>>endobj\n%%EOF";

        List<KnowledgeMarkdownChunker.Draft> drafts = KnowledgeMarkdownChunker.split(pdfBinary);

        assertEquals(1, drafts.size(), "切片器无法识别文件类型，二进制会被当成一条知识");
        assertTrue(drafts.get(0).title().startsWith("%PDF"), "标题会是文件头，属于必须先拦截的脏数据");
    }

    @Test
    @DisplayName("脏数据：空标题、只有标题无正文、null 输入都被跳过或降级且不抛异常")
    void malformedBlocksAreSkipped() {
        assertTrue(KnowledgeMarkdownChunker.split(null).isEmpty());
        assertTrue(KnowledgeMarkdownChunker.split("").isEmpty());

        List<KnowledgeMarkdownChunker.Draft> noH2 =
                KnowledgeMarkdownChunker.split("### 三级标题不是条目起点\n正文");
        assertEquals(1, noH2.size(), "没有二级标题时整篇按一条处理");
        assertTrue(noH2.get(0).title().startsWith("###"),
                "三级标题不会被识别为标题，文件会整体退化成一条脏条目");

        List<KnowledgeMarkdownChunker.Draft> drafts = KnowledgeMarkdownChunker.split(
                "\n## 有标题没正文\n## 正常条目\n正文内容");
        assertEquals(1, drafts.size(), "没有正文的标题块应被跳过，只保留有内容的条目");
        assertEquals("正常条目", drafts.get(0).title());
    }

    @Test
    @DisplayName("重复文档：同名标题切成两条（去重由向量库按 chunk_key 决定）")
    void duplicateTitlesAreSplitSeparately() {
        String markdown = "## 漏服了怎么办\n第一种说法。\n\n## 漏服了怎么办\n第二种说法。\n";

        List<KnowledgeMarkdownChunker.Draft> drafts = KnowledgeMarkdownChunker.split(markdown);

        assertEquals(2, drafts.size(), "切片阶段不应擅自去重，否则内容差异会被悄悄丢弃");
        assertFalse(drafts.get(0).body().equals(drafts.get(1).body()));
    }

    @Test
    @DisplayName("碎片化文档：只有一句话的条目也要保留，不能因正文过短被丢")
    void fragmentedShortBodyIsRetained() {
        List<KnowledgeMarkdownChunker.Draft> drafts =
                KnowledgeMarkdownChunker.split("## 噎食急救\n立即海姆立克。\n");

        assertEquals(1, drafts.size());
        assertEquals("立即海姆立克。", drafts.get(0).body());
    }

    @Test
    @DisplayName("超大文档：5000 个条目按线性切分，不丢条不超时")
    void largeDocumentIsSplitLinearly() {
        StringBuilder markdown = new StringBuilder();
        for (int i = 0; i < 5000; i++) {
            markdown.append("## 条目 ").append(i).append("\n第 ").append(i).append(" 条正文。\n\n");
        }

        long start = System.currentTimeMillis();
        List<KnowledgeMarkdownChunker.Draft> drafts = KnowledgeMarkdownChunker.split(markdown.toString());
        long elapsed = System.currentTimeMillis() - start;

        assertEquals(5000, drafts.size());
        assertTrue(elapsed < 3000, "5000 条切片耗时 " + elapsed + " ms，超出 3s 预算");
    }

    @Test
    @DisplayName("兼容性：UTF-8 BOM 不影响首条识别，标题不带不可见字符")
    void utf8BomIsStripped() {
        String markdown = "\uFEFF## 漏服了怎么办\n按医嘱补服。\n";

        List<KnowledgeMarkdownChunker.Draft> drafts = KnowledgeMarkdownChunker.split(markdown);

        assertEquals(1, drafts.size());
        assertEquals("漏服了怎么办", drafts.get(0).title(), "标题里不能残留 BOM，否则永远召不回");
    }

    @Test
    @DisplayName("兼容性：解码后的乱码字符（替换符）不会导致切分异常")
    void replacementCharactersDoNotBreakParsing() {
        String garbled = "## 药品储存\uFFFD\uFFFD\n避光保存\uFFFD。\n";

        List<KnowledgeMarkdownChunker.Draft> drafts = KnowledgeMarkdownChunker.split(garbled);

        assertEquals(1, drafts.size(), "乱码可以保留在正文，但不能让切片崩掉");
        assertTrue(drafts.get(0).body().contains("避光保存"), drafts.get(0).body());
    }

    @Test
    @DisplayName("真实知识库：条目可加载、切片字段完整、切片数与检索条目数一致")
    void realKnowledgeBaseProducesCompleteChunks() {
        CareKnowledgeService knowledge = knowledgeBase();

        List<KnowledgeChunk> chunks = knowledge.library();
        int entries = (Integer) knowledge.stats().get("entries");

        assertTrue(entries >= 100, "知识库条目过少，实际 " + entries);
        assertEquals(entries, chunks.size(), "切片数必须与条目数一致，否则入库会丢条");
        for (KnowledgeChunk chunk : chunks) {
            assertFalse(chunk.title().isBlank(), "标题不能为空");
            assertFalse(chunk.content().isBlank(), "正文不能为空：" + chunk.title());
            assertFalse(chunk.evidenceLevel().isBlank(), "证据等级不能为空：" + chunk.title());
        }
        assertTrue(chunks.stream().anyMatch(chunk -> !chunk.source().isBlank()),
                "至少要有条目带来源，否则溯源标注无从谈起");
    }
}