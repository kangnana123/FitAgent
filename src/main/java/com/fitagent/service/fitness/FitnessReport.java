package com.fitagent.service.fitness;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.Locale;

final class FitnessReport {
    /** 将原视频秒数转换成文字时间戳。 */
    private static String time(JsonNode seconds) {
        int value = seconds.asInt();
        return String.format(Locale.ROOT, "%02d:%02d", value / 60, value % 60);
    }

    /** 将模型文本作为普通文字写入，避免嵌入外部图片和 HTML。 */
    private static String text(JsonNode value) {
        return value.asText().replaceAll("[\\r\\n|<>\\[\\]]", " ").strip();
    }

    /** 从原始结构化事实生成训练表和点评，缺测与零次分开表示。 */
    static String render(JsonNode result) {
        var sets = result.path("sets");
        var table = new StringBuilder("| 组别 | 动作 | 时间 | 视觉次数 | 姿态次数 |\n|---|---|---|---|---|\n");
        var metrics = new StringBuilder();
        var moments = new StringBuilder();
        int total = 0, counted = 0;
        for (var group : sets) {
            String id = group.path("id").asText();
            var m = group.path("measurement");
            var seen = group.path("repsSeen");
            boolean measured = m.path("measured").asBoolean();
            if (seen.isNumber() || measured) {
                total += seen.isNumber() ? seen.asInt() : m.path("n").asInt();
                counted++;
            }
            table.append("| %s | %s | %s–%s | %s | %s |\n".formatted(id, text(group.path("name")),
                    time(group.path("start")), time(group.path("end")), seen.isNumber() ? seen : "未知",
                    measured ? m.path("n") : "未测量"));
            metrics.append("\n### ").append(id).append("\n\n").append(text(group.at("/review/summary"))).append("\n\n");
            if (m.hasNonNull("note")) metrics.append(text(m.path("note"))).append("\n\n");
            if (measured && seen.isNumber() && seen.asInt() != m.path("n").asInt()) {
                metrics.append("两种计数不同，汇总采用视觉计数，指标仅覆盖姿态识别到的次数。\n\n");
            }
            metric(metrics, m, "knee_min_deg_mean", "平均最小膝角", "°");
            metric(metrics, m, "trunk_lean_deg_mean", "平均躯干前倾角", "°");
            metric(metrics, m, "hip_below_knee_mean", "平均髋低于膝的距离（腿长比）", "");
            metric(metrics, m, "con_s_mean", "平均向心耗时", " 秒");
            metric(metrics, m, "ecc_s_mean", "平均离心耗时", " 秒");
            metric(metrics, m, "slowing_pct", "向心耗时变化（非杠速）", "%");
            for (var moment : group.at("/review/moments")) {
                moments.append("- %s · %s　%s。依据：%s。建议：%s\n".formatted(time(moment.path("timestamp")),
                        id, text(moment.path("observation")), text(moment.path("evidence")), text(moment.path("suggestion"))));
            }
        }
        return """
                # 健身训练分析报告

                ## 训练概览

                视频时长 %s，共 %d 组。可计数组共 %d 组，合计 %s 次。

                ## 训练组数据

                %s
                ## 动作量化分析
                %s
                ## 关键时间点点评

                %s
                ## 训练总结

                %s

                ## 分析局限性

                %s
                """.formatted(time(result.at("/video/duration")), sets.size(), counted, counted == 0 ? "未知" : total,
                table, metrics, moments.isEmpty() ? "暂无可靠时间点。" : moments,
                text(result.path("summary")), text(result.path("limitations")));
    }

    /** 只渲染存在的量化指标。 */
    private static void metric(StringBuilder out, JsonNode m, String key, String label, String unit) {
        if (m.path(key).isNumber()) out.append("- ").append(label).append("：").append(m.path(key)).append(unit).append('\n');
    }
}
