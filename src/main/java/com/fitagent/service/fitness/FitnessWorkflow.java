package com.fitagent.service.fitness;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.*;
import com.fitagent.mapper.*;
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

        /** 仅传递可展示的错误信息。 */
        Failure(String message, boolean permanent) {
            super(message);
            this.permanent = permanent;
        }
    }

    /** 按固定顺序执行各阶段，失败后只允许重新开始。 */
    public void run(long id, String key) {
        var ctx = new Context(id, object().put("taskId", id).put("objectKey", key),
                JsonNodeFactory.instance.arrayNode(), new HashMap<>());
        String failure = "无法读取视频，请检查视频或算法服务";
        try {
            tasks.stage(id, "PROBE", "读取视频信息", 5);
            var meta = api.call("video/probe", ctx.source, object());
            double duration = meta.path("duration").asDouble();
            if (!Double.isFinite(duration) || duration <= 0) throw new Failure("视频时长无效", true);
            failure = "抽帧或动作识别失败，请检查算法服务及视觉模型";
            recognize(ctx, duration);
            if (ctx.sets.isEmpty()) {
                throw new Failure("未识别到训练动作，请检查视频内容和拍摄角度", true);
            }
            failure = "精细抽帧或次数识别失败";
            count(ctx);
            failure = "姿态检测失败，请检查算法服务和模型权重";
            tasks.stage(id, "MOTION_MEASURE", "提取人体姿态并计算运动指标", 70);
            for (var item : ctx.sets) {
                var group = (ObjectNode) item;
                var response = api.call("fitness/measure", ctx.source, object().set("sets", JsonNodeFactory.instance.arrayNode().add(group)));
                var metrics = response.at("/sets/0");
                if (!metrics.path("id").equals(group.path("id"))) throw new IOException();
                group.set("measurement", metrics);
            }
            failure = "动作评估失败，请稍后重试";
            tasks.stage(id, "REVIEW", "结合动作库评估训练表现", 85);
            for (var item : ctx.sets) review(ctx, (ObjectNode) item);
            failure = "报告生成或保存失败，请稍后重试";
            tasks.stage(id, "REPORT", "生成中文报告", 95);
            save(ctx, meta);
        } catch (Exception ex) {
            LoggerFactory.getLogger(getClass()).warn("分析任务 {} 失败 {}", id, ex.getClass().getSimpleName());
            if (ex instanceof Failure known) throw known;
            throw new Failure(failure, false);
        } finally {
            try {
                api.cleanup(id);
            } catch (Exception ex) {
                LoggerFactory.getLogger(getClass()).warn("任务 {} 临时资源清理失败", id);
            }
        }
    }

    /** 限定每批拼图数量及读取路径。 */
    private List<String> frames(Context ctx, double start, double end, double step) throws Exception {
        var result = api.call("video/frames", ctx.source, object().put("startSeconds", start)
                .put("endSeconds", end).put("intervalSeconds", step));
        var keys = new ArrayList<String>();
        for (var sheet : result.path("sheets")) {
            String key = sheet.path("objectKey").asText();
            if (!key.matches("fitness/tmp/" + ctx.id + "/[a-f0-9-]+[.]jpg")) throw new IOException();
            keys.add(key);
        }
        if (keys.isEmpty()) throw new IOException();
        return keys;
    }

    /** 先全局抽帧，再按窗口识别并合并跨窗口连续训练组。 */
    private void recognize(Context ctx, double duration) throws Exception {
        tasks.stage(ctx.id, "FRAMES", "提取全局画面", 15);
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
        tasks.stage(ctx.id, "COUNT", "精细抽帧并统计动作次数", 45);
        for (var item : ctx.sets) {
            var group = (ObjectNode) item;
            var all = new ArrayList<String>();
            ctx.sheets.put(group.path("id").asText(), all);
            double end = group.path("end").asDouble();
            int count = 0;
            boolean known = true;
            for (double t = group.path("start").asDouble(); t < end; t += zoom * 64) {
                var images = frames(ctx, t, Math.min(end, t + zoom * 64), zoom);
                all.addAll(images);
                var reps = model.ask("reps", group.toString(), images,
                        n -> n.path("repsSeen").isNull() || n.path("repsSeen").isInt() && n.path("repsSeen").asInt() >= 0);
                known &= !reps.path("repsSeen").isNull();
                count += reps.path("repsSeen").asInt();
            }
            if (known) group.put("repsSeen", count);
            else group.putNull("repsSeen");
        }
    }

    /** 对比首尾动作并将每条证据绑定到所属训练组。 */
    private void review(Context ctx, ObjectNode group) throws Exception {
        var keys = ctx.sheets.get(group.path("id").asText());
        var review = model.review(group, keys.size() <= 4 ? keys :
                List.of(keys.getFirst(), keys.get(1), keys.get(keys.size()-2), keys.getLast()));
        for (var moment : review.path("moments")) {
            ((ObjectNode) moment).set("setId", group.path("id"));
            ((ObjectNode) moment).set("exercise", group.path("exercise"));
        }
        group.set("review", review);
    }

    /** 保存终态前先写文件，数据库提交失败时清理孤立报告。 */
    private void save(Context ctx, JsonNode meta) throws Exception {
        var summaries = new ArrayList<String>();
        ctx.sets.forEach(s -> summaries.add(s.path("name").asText() + s.at("/review/summary").asText()));
        var result = model.ask("report", summaries.toString(), List.of(),
                n -> n.path("summary").isTextual() && n.path("limitations").isTextual());
        result.set("sets", ctx.sets);
        result.set("video", meta);
        byte[] data = FitnessReport.render(result).getBytes(UTF_8);
        String key = reportKey(ctx.id);
        files.put(key, new ByteArrayInputStream(data), data.length);
        try {
            tasks.finish(ctx.id, result.toString(), key);
        } catch (RuntimeException e) {
            files.remove(key);
            throw e;
        }
    }
}
