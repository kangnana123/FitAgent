package com.fitagent.service.chat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fitagent.service.llm.LlmService;
import com.fitagent.service.memory.PreferenceKeys;
import com.fitagent.service.memory.MemoryService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.*;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Component
public class MemoryWriter {
    private static final Logger log = LoggerFactory.getLogger(MemoryWriter.class);
    private final ExecutorService executor = Executors.newFixedThreadPool(2);
    private final ObjectMapper json;
    private final LlmService llm;
    private final MemoryService memory;

    /** 注入分类响应解析器和模型服务。 */
    public MemoryWriter(ObjectMapper json, LlmService llm, MemoryService memory) {
        this.json = json;
        this.llm = llm;
        this.memory = memory;
    }

    /** 异步分类完整回答，为有效条目生成向量并保存。 */
    public void writeAfterReply(String answer) {
        executor.execute(() -> {
            try {
                for (Classified c : classify(answer)) {
                    memory.store(c.content, importanceFor(c.category), llm.embed(c.content),
                            c.category, c.tags, slotHintFor(c.category));
                }
            } catch (RuntimeException e) {
                log.warn("长期记忆写入失败");
            }
        });
    }

    /** 应用停止时关闭长期记忆写入线程池。 */
    @PreDestroy
    void close() {
        executor.shutdownNow();
    }

    /** 从助手回复提取分类条目，过滤个人设置及无效内容。 */
    private List<Classified> classify(String answer) {
        String prompt = "从下面这段AI助手的回复中，识别出值得长期记住的信息，并按类别分类。\n" +
                "每条选择一个类别。跳过个人身份、用户偏好、回复语言和风格等个人设置；即使措辞像规则也跳过。\n" +
                "- tool_failure：本次工具调用中遇到的失败/教训（如工具不存在、参数错误、网络超时）\n" +
                "- policy：场地、环境或活动中的持久规则\n" +
                "- general：值得召回的客观事实\n\n" +
                "请输出 JSON：{\"items\":[{\"category\":\"...\",\"content\":\"...\",\"tags\":[\"...\"]}]}\n" +
                "如果没有值得记忆的内容，输出 {\"items\":[]}。只输出 JSON，不要解释。\n\n" +
                "回复：" + answer;

        String raw;
        try {
            raw = llm.chat("", List.of(Map.of("role", "user", "content", prompt)));
        } catch (Exception e) {
            log.warn("长期记忆提取失败");
            return List.of();
        }
        if (raw == null) return List.of();
        raw = raw.trim().replace("```json", "").replace("```", "").trim();

        List<Classified> out = new ArrayList<>();
        try {
            JsonNode root = json.readTree(raw);
            JsonNode arr = root.get("items");
            if (arr == null || !arr.isArray()) return out;
            for (JsonNode n : arr) {
                String cat = n.path("category").asText("").trim().toLowerCase(Locale.ROOT);
                String content = n.path("content").asText("");
                if (!Set.of("general", "policy", "tool_failure").contains(cat) || content.isBlank()
                        || PreferenceKeys.isLegacyField(content, Set.of())) continue;
                List<String> tags = new ArrayList<>();
                JsonNode t = n.get("tags");
                if (t != null && t.isArray()) {
                    for (JsonNode tg : t) {
                        String s = tg.asText("");
                        if (!s.isEmpty()) tags.add(s);
                    }
                }
                out.add(new Classified(cat, content, tags));
            }
        } catch (Exception e) {
            log.warn("长期记忆解析失败");
        }
        return out;
    }

    /** 按类别分配初始重要性。 */
    private static double importanceFor(String category) {
        return switch (category) {
            case "policy" -> 0.8;
            case "tool_failure" -> 0.6;
            default -> 0.5;
        };
    }

    /** 把 category 映射到 SlotKind 名（用于 promptctx 装配器优先填到对应槽位）。 */
    private static String slotHintFor(String category) {
        return switch (category) {
            case "policy" -> "Constraints";
            case "tool_failure" -> "ToolState";
            default -> null;
        };
    }

    private record Classified(String category, String content, List<String> tags) {}
}
