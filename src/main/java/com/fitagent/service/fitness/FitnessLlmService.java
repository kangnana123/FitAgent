package com.fitagent.service.fitness;

import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fitagent.mapper.MinioMapper;
import com.fitagent.service.llm.LlmService;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Service;

import java.io.*;
import java.util.*;
import java.util.function.Predicate;
import static java.nio.charset.StandardCharsets.UTF_8;

@Service
public class FitnessLlmService {
    private final LlmService model;
    private final ObjectMapper json;
    private final MinioMapper files;
    private final Map<String, JsonNode> cards = new LinkedHashMap<>();
    private final Map<String, String> names = new LinkedHashMap<>();
    private final Map<String, String> prompts = new HashMap<>();

    /** 读取与 Python 同源的动作卡片、技术资料和提示词。 */
    public FitnessLlmService(LlmService model, ObjectMapper json, MinioMapper files) throws IOException {
        this.model = model;
        this.json = json;
        this.files = files;
        for (var card : json.readTree(resource("library/exercises.json")).path("exercises")) {
            String id = card.path("id").asText();
            cards.put(id, card);
            names.put(id, card.path("zh").asText());
        }
        for (String key : List.of("sets", "reps", "review", "report")) {
            prompts.put(key, resource("prompts/" + key + ".md"));
        }
        prompts.merge("sets", names.toString(), String::concat);
        prompts.merge("review", resource("technique.md"), String::concat);
        prompts.merge("report", resource("programming.md"), String::concat);
    }

    /** 以 UTF-8 读取类路径资源。 */
    private String resource(String path) throws IOException {
        return new ClassPathResource("fitness/" + path).getContentAsString(UTF_8);
    }

    /** 规范化识别结果，未知动作保留文字描述。 */
    public void normalize(ObjectNode group) {
        String id = group.path("exercise").asText();
        if (names.containsKey(id)) group.put("name", names.get(id));
        else group.put("exercise", "other");
    }

    /** 根据训练组附加动作卡片并生成结构化点评。 */
    public ObjectNode review(ObjectNode group, List<String> images) throws Exception {
        var card = cards.get(group.path("exercise").asText());
        return ask("review", group + "\n动作卡片：" + card, images,
                r -> validReview(group, r));
    }

    /** 模型返回和恢复存档时使用相同的点评结构与时间范围。 */
    static boolean validReview(JsonNode group, JsonNode review) {
        return review.path("summary").isTextual() && !review.path("summary").asText().isBlank()
                && review.path("moments").isArray()
                && review.path("moments").valueStream().allMatch(m -> m.path("timestamp").isNumber()
                && m.path("timestamp").asDouble() >= group.path("start").asDouble()
                && m.path("timestamp").asDouble() <= group.path("end").asDouble()
                && m.path("observation").isTextual() && m.path("suggestion").isTextual()
                && m.path("evidence").isTextual());
    }

    /** 限制拼图来源，结构不合法时重试一次。 */
    public ObjectNode ask(String type, String data, List<String> keys, Predicate<JsonNode> valid) throws Exception {
        List<String> images = new ArrayList<>();
        for (String key : keys) {
            var out = new ByteArrayOutputStream();
            files.copyObjectTo(key, out);
            images.add(Base64.getEncoder().encodeToString(out.toByteArray()));
        }
        for (int attempt = 0; attempt < 2; attempt++) {
            String answer = model.vision(prompts.get(type) + "\n输入数据：" + data, images);
            try {
                JsonNode node = json.readTree(answer.strip().replaceFirst("^```(json)?", "").replaceFirst("```$", ""));
                if (node instanceof ObjectNode result && valid.test(node)) return result;
            } catch (com.fasterxml.jackson.core.JsonProcessingException ignored) {
                // 不记录包含图片相关信息的模型原文。
            }
        }
        throw new IOException("invalid model response");
    }
}
