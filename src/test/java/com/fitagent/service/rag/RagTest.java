package com.fitagent.service.rag;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.config.*;
import com.fitagent.controller.ChatController;
import com.fitagent.mapper.*;
import com.fitagent.model.Rag.*;
import com.fitagent.service.chat.*;
import com.fitagent.service.llm.*;
import com.fitagent.service.memory.ShortTermMemory;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDPageContentStream;
import org.apache.pdfbox.pdmodel.font.PDType1Font;
import org.apache.pdfbox.pdmodel.font.Standard14Fonts;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import java.io.ByteArrayOutputStream;
import java.util.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class RagTest {
    private final RagConfig config = new RagConfig(4, 1, 2, 60, .5, "local", "mock");
    private final DocumentParser parser = new DocumentParser();
    private final RagDocumentMapper docs = mock(RagDocumentMapper.class);
    private final RagEsMapper es = mock(RagEsMapper.class);
    private final RagVectorMapper vectors = mock(RagVectorMapper.class);
    private final LlmService model = mock(LlmService.class);
    private final HybridSearchService search = new HybridSearchService(docs, es, vectors, model, config);

    /** 验证补充平面字符、恰好整窗和跨页切片。 */
    @Test
    void splitsCodePointsPerPage() {
        var parts = new TextSplitter(config).split(List.of(new Page(1, "甲😀乙丙丁戊己"), new Page(2, "一二三四")));
        assertThat(parts).containsExactly(new Part(1, 1, "甲😀乙丙"), new Part(2, 1, "丙丁戊己"),
                new Part(3, 2, "一二三四"));
        assertThatThrownBy(() -> new RagConfig(2, 2, 3, 60, .5, "", "")).isInstanceOf(IllegalArgumentException.class);
    }

    /** 清洗 Markdown 并拒绝无效、空白及不支持的文本。 */
    @Test
    void parsesMarkdownAndText() {
        assertThat(parser.parse("a.md", "# 标题\r\n- **[深蹲](url)**".getBytes(UTF_8)))
                .containsExactly(new Page(null, "标题\n- 深蹲"));
        assertThat(parser.parse("b.TXT", "正文".getBytes(UTF_8))).containsExactly(new Page(null, "正文"));
        assertThatThrownBy(() -> parser.parse("b.txt", " \n ".getBytes(UTF_8))).hasMessageContaining("正文为空");
        assertThatThrownBy(() -> parser.parse("b.doc", new byte[0])).hasMessageContaining("415");
        assertThatThrownBy(() -> parser.parse("a.txt", new byte[]{-1})).hasMessageContaining("UTF-8");
    }

    /** 保留真实 PDF 页码，无文字页不参与检索。 */
    @Test
    void extractsPdf() throws Exception {
        try (var pdf = new PDDocument(); var out = new ByteArrayOutputStream()) {
            pdf.addPage(new PDPage());
            pdf.save(out);
            assertThatThrownBy(() -> parser.parse("blank.pdf", out.toByteArray())).hasMessageContaining("OCR");
            var page = new PDPage();
            pdf.addPage(page);
            try (var content = new PDPageContentStream(pdf, page)) {
                content.beginText();
                content.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                content.newLineAtOffset(50, 500);
                content.showText("squat");
                content.endText();
            }
            out.reset();
            pdf.save(out);
            assertThat(parser.parse("plain.pdf", out.toByteArray())).containsExactly(new Page(2, "squat"));
        }
    }

    /** 双路重叠候选优先，同分按编号排序，只返回前两条命中。 */
    @Test
    void fusesAndDegrades() {
        assertThat(HybridSearchService.fuse(List.of(4L, 3L), List.of(2L, 3L), 60))
                .containsExactly(3L, 2L, 4L);
        when(docs.channels(1)).thenReturn(new RagDocumentMapper.Channels(false, true, true));
        when(es.search(1, "q", 10)).thenReturn(List.of(4L, 3L)).thenThrow(new IllegalStateException());
        var input = List.of(1.0, 0.0);
        when(model.embed("q")).thenReturn(input, input, null);
        when(vectors.search(1, "mock", input, .5, 10)).thenReturn(List.of(2L, 3L));
        var first = new Source(1, "a", 1, null, "正文");
        var second = new Source(1, "a", 2, null, "补充");
        var last = new Source(1, "a", 3, null, "其他");
        when(docs.sources(eq(1L), anyList())).thenReturn(Map.of(3L, first, 2L, second, 4L, last));
        assertThat(search.search(1, "q")).isEqualTo(new Result("hit", "hybrid", List.of(first, second)));
        assertThat(search.search(1, "q").mode()).isEqualTo("vector");
        assertThat(search.search(1, "q").status()).isEqualTo("unavailable");
        when(docs.channels(2)).thenReturn(new RagDocumentMapper.Channels(true, false, false));
        assertThat(search.search(2, "q").status()).isEqualTo("empty");
        verify(es, never()).search(eq(2L), anyString(), anyInt());
    }

    /** 即使未命中也只归档私人问答，不调用任何共享记忆写入器。 */
    @Test
    void streamsPrivateTurn() throws Exception {
        var history = mock(ShortTermMemory.class);
        var prefs = mock(PreferenceWriter.class);
        var writer = mock(MemoryWriter.class);
        var context = mock(ChatContextBuilder.class);
        var memory = mock(MemoryConfig.class);
        when(memory.maxTurns()).thenReturn(5);
        var rag = new RagService(search, docs, memory);
        var chat = new ChatApplicationService(history, prefs, writer, context, rag);
        var json = new ObjectMapper();
        var limits = mock(AiRateLimitService.class);
        var controller = new ChatController(json, model, chat, limits);
        var request = new MockHttpServletRequest();
        request.getSession().setAttribute("userId", 7L);
        when(docs.channels(7)).thenReturn(new RagDocumentMapper.Channels(false, true, false));
        when(docs.recent(7, 5)).thenReturn(List.of(new History("上轮", "私有回答")));
        var stream = mock(ModelStream.class);
        when(stream.next()).thenReturn("答案", (String) null);
        when(model.openStream(anyList())).thenReturn(stream);
        var output = new ByteArrayOutputStream();
        controller.stream(json.readTree("{\"message\":\"问题\",\"use_rag\":true}"), request)
                .getBody().writeTo(output);
        assertThat(output.toString(UTF_8)).containsSubsequence("event: rag_result", "\"miss\"", "event: delta",
                "答案", "event: done");
        verify(model).openStream(argThat(messages -> messages.toString().contains("私有回答")));
        verify(limits).requireQuota(7);
        verify(docs).archive(7, "问题", "答案");
        verifyNoInteractions(history, prefs, writer, context);
    }
}
