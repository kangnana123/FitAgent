package com.fitagent.service.fitness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.*;
import com.fitagent.mapper.*;
import com.fitagent.service.llm.LlmProviderException;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.io.*;
import java.util.*;
import static java.nio.charset.StandardCharsets.UTF_8;

@Service
public class FitnessWorkflow {
    private final FitnessAnalysisMapper tasks;
    private final FitnessAlgorithmService api;
    private final FitnessLlmService model;
    private final MinioMapper files;
    private final double interval;
    private final double zoom;

    /** 每次运行独享上下文，图片只传递私有对象引用。 */
    private record Context(long id, ObjectNode source, ArrayNode sets, Map<String,List<String>> sheets) {}

    /** 注入算法、视觉模型、任务存储与抽帧间隔。 */
    public FitnessWorkflow(FitnessAnalysisMapper tasks, FitnessAlgorithmService api, FitnessLlmService model,
            MinioMapper files, @Value("${FITAGENT_FITNESS_FRAME_INTERVAL}") double interval,
            @Value("${FITAGENT_FITNESS_ZOOM_INTERVAL}") double zoom) {
        this.tasks = tasks;
        this.api = api;
        this.model = model;
        this.files = files;
        if (!(interval > 0 && zoom > 0)) throw new IllegalArgumentException("抽帧间隔必须大于零");
        this.interval = interval;
        this.zoom = zoom;
    }

    /** 按全局任务号隔离报告文件。 */
    static String reportKey(long id) {
        return "fitness/reports/" + id + ".md";
    }

    /** 构造独立 JSON 参数。 */
    private static ObjectNode object() {
        return JsonNodeFactory.instance.objectNode();
    }

    static class Failure extends RuntimeException {
        final boolean permanent;
        final boolean automaticRetry;

        /** 仅传递可展示的错误信息。 */
        Failure(String message, boolean permanent) {
            super(message);
            this.permanent = permanent;
            this.automaticRetry = !permanent;
        }

        /** 模型已结束本轮重试，保留检查点等待用户手动恢复。 */
        Failure(LlmProviderException provider) {
            super(provider.getMessage(), provider);
            this.permanent = false;
            this.automaticRetry = false;
        }
    }

    private static final ObjectMapper JSON = new ObjectMapper();

    private enum Node {
        PROBE("读取视频信息", 5), RECOGNIZE("提取全局画面", 15), COUNT("精细抽帧并统计动作次数", 45),
        MOTION_MEASURE("提取人体姿态并计算运动指标", 70), REVIEW("结合动作库评估训练表现", 85),
        REPORT("生成中文报告", 95);

        final String label;
        final int progress;

        /** 定义每个可恢复节点的展示信息。 */
        Node(String label, int progress) {
            this.label = label;
            this.progress = progress;
        }
    }

    private record Snapshot(Node nextNode, JsonNode meta, ArrayNode sets, Map<String,List<String>> sheets) {}

    /** 校验快照结构与帧图归属，损坏时禁止从错误节点继续。 */
    private Snapshot restore(long id) throws Exception {
        Snapshot saved = snapshot(id);
        for (var keys : saved.sheets.values()) {
            for (String key : keys) {
                if (!files.exists(key)) throw new Failure("关键帧已失效，请重新分析", true);
            }
        }
        return saved;
    }

    /** 执行和清理共用已提交快照的解析逻辑，解析失败时不推断文件是否可删。 */
    private Snapshot snapshot(long id) {
        String raw = tasks.checkpoint(id);
        if (raw == null) return new Snapshot(Node.PROBE, null, JSON.createArrayNode(), new HashMap<>());
        try {
            Snapshot saved = JSON.readValue(raw, Snapshot.class);
            Node node = saved.nextNode;
            double duration = saved.meta.path("duration").asDouble();
            if (!saved.meta.path("duration").isNumber() || !(duration > 0) || !Double.isFinite(duration)
                    || node == null || node == Node.PROBE
                    || saved.sheets == null || !validSets(saved.sets, 0, duration)
                    || (node == Node.RECOGNIZE) != saved.sets.isEmpty()) throw new IOException();
            var ids = new HashSet<String>();
            var needed = new HashMap<String,List<String>>();
            for (var group : saved.sets) {
                String groupId = group.path("id").textValue();
                if (groupId == null || groupId.isBlank() || !ids.add(groupId)) throw new IOException();
                if (node == Node.COUNT) continue;
                if (!validReps(group)) throw new IOException();
                if (node == Node.MOTION_MEASURE || node == Node.REVIEW) {
                    var keys = saved.sheets.get(groupId);
                    if (keys == null || keys.isEmpty()) throw new IOException();
                    var selected = reviewSheets(keys);
                    for (String key : selected) {
                        if (!validKey(id, key)) throw new IOException();
                    }
                    needed.put(groupId, selected);
                }
                if ((node == Node.REVIEW || node == Node.REPORT)
                        && !validMeasurement(group, group.path("measurement"))) throw new IOException();
                if (node == Node.REPORT && !validSavedReview(group)) throw new IOException();
            }
            return new Snapshot(node, saved.meta, saved.sets, needed);
        } catch (IOException | RuntimeException invalid) {
            throw new Failure("存档损坏，请重新分析", true);
        }
    }

    /** 仅显式 null 表示次数未知，缺字段或负数不代表未知。 */
    private static boolean validReps(JsonNode group) {
        var reps = group.path("repsSeen");
        return reps.isNull() || reps.isInt() && reps.asInt() >= 0;
    }

    /** 确认量化结果属于当前组，且计数与测量状态一致。 */
    private static boolean validMeasurement(JsonNode group, JsonNode metrics) {
        var n = metrics.path("n");
        return metrics.path("id").equals(group.path("id")) && metrics.path("measured").isBoolean()
                && n.isInt() && n.asInt() >= 0 && metrics.path("measured").asBoolean() == (n.asInt() > 0);
    }

    /** 已保存的点评还须包含写入时绑定的训练组和动作。 */
    private static boolean validSavedReview(JsonNode group) {
        var review = group.path("review");
        return FitnessLlmService.validReview(group, review)
                && review.path("moments").valueStream().allMatch(m -> group.path("id").equals(m.path("setId"))
                && group.path("exercise").equals(m.path("exercise")));
    }

    /** 限制算法输出和存档引用的图片路径。 */
    private static boolean validKey(long id, String key) {
        return key != null && key.matches("fitness/tmp/" + id + "/[a-f0-9-]+[.]jpg");
    }

    /** 计次使用所有拼图，点评只需要首尾各两张，兼容旧版全量存档。 */
    private static List<String> reviewSheets(List<String> keys) {
        return keys.size() <= 4 ? keys :
                List.of(keys.getFirst(), keys.get(1), keys.get(keys.size()-2), keys.getLast());
    }

    /** 统一执行节点，成功后才推进快照，暂停或临时中断保留帧图。 */
    public void run(long id, String key) {
        String failure = "恢复分析任务失败";
        try {
            Snapshot saved = restore(id);
            var ctx = new Context(id, object().put("taskId", id).put("objectKey", key), saved.sets, saved.sheets);
            JsonNode meta = saved.meta;
            for (Node node : Node.values()) {
                if (node.ordinal() < saved.nextNode.ordinal()) continue;
                String stage = node == Node.RECOGNIZE ? "FRAMES" : node.name();
                if (!tasks.stage(id, stage, node.label, node.progress)) return;
                failure = node.label + "失败";
                switch (node) {
                    case PROBE -> {
                        meta = api.call("video/probe", ctx.source, object());
                        double duration = meta.path("duration").asDouble();
                        if (!Double.isFinite(duration) || duration <= 0) throw new Failure("视频时长无效", true);
                    }
                    case RECOGNIZE -> {
                        recognize(ctx, meta.path("duration").asDouble());
                        if (ctx.sets.isEmpty()) throw new Failure("未识别到训练动作，请检查视频内容和拍摄角度", true);
                    }
                    case COUNT -> count(ctx);
                    case MOTION_MEASURE -> measure(ctx);
                    case REVIEW -> {
                        for (var item : ctx.sets) review(ctx, (ObjectNode) item);
                        ctx.sheets.clear();
                    }
                    case REPORT -> {
                        if (save(ctx, meta)) cleanup(id);
                        return;
                    }
                }
                Node next = Node.values()[node.ordinal() + 1];
                String json = JSON.writeValueAsString(new Snapshot(next, meta, ctx.sets, ctx.sheets));
                if (!tasks.saveCheckpoint(id, json, next.progress)) return;
            }
        } catch (Exception ex) {
            LoggerFactory.getLogger(getClass()).warn("分析任务 {} 失败 {}", id, ex.getClass().getSimpleName());
            if (ex instanceof Failure known) throw known;
            if (ex instanceof LlmProviderException provider) throw new Failure(provider);
            throw new Failure(failure, false);
        }
    }

    /** 持锁清理本地视频和多余拼图，暂停及手动重试依赖的帧必须保留。 */
    void cleanup(long id) {
        try {
            var keep = snapshot(id).sheets.values().stream().flatMap(List::stream).toList();
            if (keep.isEmpty()) api.cleanup(id);
            else api.call("tasks/" + id + "/prune", object(), object().set("keep", JSON.valueToTree(keep)));
            tasks.cleaned(id);
        } catch (Exception ex) {
            LoggerFactory.getLogger(getClass()).warn("任务 {} 临时资源清理失败", id);
        }
    }

    /** 整组姿态检测全部完成后才允许保存。 */
    private void measure(Context ctx) throws Exception {
        for (var item : ctx.sets) {
            var group = (ObjectNode) item;
            var response = api.call("fitness/measure", ctx.source, object().set("sets", JsonNodeFactory.instance.arrayNode().add(group)));
            var metrics = response.at("/sets/0");
            if (!validMeasurement(group, metrics)) throw new IOException();
            group.set("measurement", metrics);
        }
    }

    /** 限定每批拼图数量及读取路径。 */
    private List<String> frames(Context ctx, double start, double end, double step) throws Exception {
        var result = api.call("video/frames", ctx.source, object().put("startSeconds", start)
                .put("endSeconds", end).put("intervalSeconds", step));
        var keys = new ArrayList<String>();
        for (var sheet : result.path("sheets")) {
            String key = sheet.path("objectKey").asText();
            if (!validKey(ctx.id, key)) throw new IOException();
            keys.add(key);
        }
        if (keys.isEmpty()) throw new IOException();
        return keys;
    }

    /** 先全局抽帧，再按窗口识别并合并跨窗口连续训练组。 */
    private void recognize(Context ctx, double duration) throws Exception {
        Map<Double,List<String>> batches = new LinkedHashMap<>();
        double span = interval * 64;
        for (double t = 0; t < duration; t += span) {
            batches.put(t, frames(ctx, t, Math.min(duration, t + span), interval));
        }
        tasks.stage(ctx.id, "SETS", "识别动作及训练组", 30);
        for (var batch : batches.entrySet()) {
            double start = batch.getKey(), end = Math.min(duration, start + span);
            var response = model.ask("sets", start + " 至 " + end + " 秒", batch.getValue(),
                    n -> validSets(n.path("sets"), start, end));
            for (var item : response.path("sets")) {
                ObjectNode group = (ObjectNode) item;
                model.normalize(group);
                JsonNode prev = ctx.sets.path(ctx.sets.size() - 1);
                if (prev.isObject() && prev.path("name").equals(group.path("name"))
                        && prev.path("side").equals(group.path("side")) && prev.path("view").equals(group.path("view"))
                        && prev.path("end").asDouble() == start && group.path("start").asDouble() == start) {
                    ((ObjectNode) prev).set("end", group.path("end"));
                } else {
                    group.put("id", "S" + (ctx.sets.size() + 1));
                    ctx.sets.add(group);
                }
            }
        }
    }

    /** 拒绝越界、乱序和缺少识别信息的组。 */
    static boolean validSets(JsonNode sets, double start, double end) {
        if (!sets.isArray()) return false;
        for (var group : sets) {
            double from = group.path("start").asDouble(-1), to = group.path("end").asDouble(-1);
            if (!group.path("start").isNumber() || !group.path("end").isNumber()
                    || from < start || to <= from || to > end || !group.path("exercise").isTextual()
                    || !group.path("name").isTextual() || !group.path("view").isTextual()) return false;
            start = from;
        }
        return true;
    }

    /** 每组使用精细图计次，任一批次无法确认则整组计数标为未知。 */
    private void count(Context ctx) throws Exception {
        for (var item : ctx.sets) {
            var group = (ObjectNode) item;
            var all = new ArrayList<String>();
            double end = group.path("end").asDouble();
            int count = 0;
            boolean known = true;
            for (double t = group.path("start").asDouble(); t < end; t += zoom * 64) {
                var images = frames(ctx, t, Math.min(end, t + zoom * 64), zoom);
                all.addAll(images);
                var reps = model.ask("reps", group.toString(), images, FitnessWorkflow::validReps);
                known &= !reps.path("repsSeen").isNull();
                count = Math.addExact(count, reps.path("repsSeen").asInt());
            }
            ctx.sheets.put(group.path("id").asText(), reviewSheets(all));
            if (known) group.put("repsSeen", count);
            else group.putNull("repsSeen");
        }
    }

    /** 对比首尾动作并将每条证据绑定到所属训练组。 */
    private void review(Context ctx, ObjectNode group) throws Exception {
        var keys = ctx.sheets.get(group.path("id").asText());
        var review = model.review(group, keys);
        for (var moment : review.path("moments")) {
            ((ObjectNode) moment).set("setId", group.path("id"));
            ((ObjectNode) moment).set("exercise", group.path("exercise"));
        }
        group.set("review", review);
    }

    /** 固定对象键允许重试覆盖。提交结果不确定时保留报告，仅确认写入成功才清理临时文件。 */
    private boolean save(Context ctx, JsonNode meta) throws Exception {
        var summaries = new ArrayList<String>();
        ctx.sets.forEach(s -> summaries.add(s.path("name").asText() + s.at("/review/summary").asText()));
        var result = model.ask("report", summaries.toString(), List.of(),
                n -> n.path("summary").isTextual() && n.path("limitations").isTextual());
        result.set("sets", ctx.sets);
        result.set("video", meta);
        byte[] data = FitnessReport.render(result).getBytes(UTF_8);
        String key = reportKey(ctx.id);
        files.put(key, new ByteArrayInputStream(data), data.length);
        return tasks.finish(ctx.id, result.toString(), key);
    }
}
