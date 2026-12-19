package com.fitagent.service.rag;

import com.fitagent.config.RagConfig;
import com.fitagent.model.Rag.Page;
import com.fitagent.model.Rag.Part;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

@Component
public class TextSplitter {
    private final RagConfig config;

    /** 注入滑动窗口参数。 */
    public TextSplitter(RagConfig config) {
        this.config = config;
    }

    /** 按 Unicode 码点切片，PDF 不跨页重叠，序号从 1 开始。 */
    public List<Part> split(List<Page> pages) {
        List<Part> parts = new ArrayList<>();
        for (Page page : pages) {
            int[] points = page.text().codePoints().toArray();
            for (int start = 0; start < points.length; start += config.size() - config.overlap()) {
                int length = Math.min(config.size(), points.length - start);
                String content = new String(points, start, length);
                if (!content.isBlank()) parts.add(new Part(parts.size() + 1, page.number(), content));
                if (start + length == points.length) break;
            }
        }
        return parts;
    }
}
