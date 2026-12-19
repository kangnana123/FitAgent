package com.fitagent.service.rag;

import com.fitagent.model.Rag.Page;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

import static java.nio.charset.StandardCharsets.UTF_8;

@Component
public class DocumentParser {
    /** 用扩展名选择解析器，拒绝损坏文件、空正文及无效编码。 */
    public List<Page> parse(String name, byte[] bytes) {
        String lower = name.toLowerCase(Locale.ROOT);
        try {
            if (lower.endsWith(".pdf")) return pdf(bytes);
            if (!lower.endsWith(".md") && !lower.endsWith(".txt")) {
                throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE, "仅支持 MD、TXT 和文字型 PDF");
            }
            String text = normalize(UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString());
            if (lower.endsWith(".md")) text = markdown(text);
            if (text.isBlank()) throw invalid("文档正文为空");
            return List.of(new Page(null, text));
        } catch (IOException | IllegalArgumentException ex) {
            throw invalid("文件解析失败，请检查 PDF 是否加密、损坏或文本是否为 UTF-8");
        }
    }

    /** 分页提取可复制文字，限制 PDF 解压后参与切片的内容量。 */
    private List<Page> pdf(byte[] data) throws IOException {
        var pages = new ArrayList<Page>();
        try (var pdf = Loader.loadPDF(data)) {
            if (pdf.isEncrypted() || !pdf.getCurrentAccessPermission().canExtractContent()) {
                throw invalid("请上传可复制文字的未加密 PDF");
            }
            var buffer = new StringWriter();
            var extractor = new PDFTextStripper() {
                private long length;

                /** 一次遍历文档，每页写完立即记录真实页码并复用缓冲区。 */
                @Override
                protected void endPage(PDPage page) throws IOException {
                    super.endPage(page);
                    String text = normalize(buffer.toString());
                    buffer.getBuffer().setLength(0);
                    length += text.length();
                    if (length > 5 * 1024 * 1024) throw invalid("PDF 提取正文过长，请拆分上传");
                    if (!text.isBlank()) pages.add(new Page(getCurrentPageNo(), text));
                }
            };
            extractor.writeText(pdf, buffer);
        }
        if (pages.isEmpty()) throw invalid("未提取到文字，请先对扫描件进行 OCR");
        return pages;
    }

    /** 统一换行并清除 BOM，拒绝含二进制空字符的正文。 */
    private String normalize(String text) {
        if (text.indexOf(0) >= 0) throw invalid("文档含无效字符");
        return text.replace("\uFEFF", "").replace("\r\n", "\n").replace('\r', '\n').strip();
    }

    /** 去除标题、代码围栏和链接标记，保留可读正文与列表结构。 */
    private String markdown(String text) {
        return text.replaceAll("(?m)^ {0,3}#{1,6}[ \\t]+", "")
                .replaceAll("(?m)^ {0,3}(?:`{3,}|~{3,}).*$", "")
                .replaceAll("!?\\[([^\\[\\]\\n]*+)\\]\\([^\\)\\n]*+\\)", "$1")
                .replace("**", "").replace("__", "").replace("`", "").strip();
    }

    /** 生成可以直接展示给上传者的解析错误。 */
    private ResponseStatusException invalid(String message) {
        return new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY, message);
    }
}
