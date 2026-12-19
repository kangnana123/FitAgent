package com.fitagent.service.fitness;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fitagent.mapper.FitnessAnalysisMapper;
import com.fitagent.mapper.MinioMapper;
import com.fitagent.service.llm.LlmBusyException;
import com.fitagent.service.llm.LlmProviderException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.Mockito.*;

class FitnessCheckpointTest {
    private final ObjectMapper json = new ObjectMapper();
    private final FitnessAnalysisMapper tasks = mock(FitnessAnalysisMapper.class);
    private final FitnessAlgorithmService api = mock(FitnessAlgorithmService.class);
    private final FitnessLlmService model = mock(FitnessLlmService.class);
    private final MinioMapper files = mock(MinioMapper.class);
    private final FitnessWorkflow workflow = new FitnessWorkflow(tasks, api, model, files, 1, 1);
    private static final String FRAME = "fitness/tmp/7/";
    private static final List<String> SELECTED = List.of(FRAME+"a.jpg", FRAME+"b.jpg", FRAME+"d.jpg", FRAME+"e.jpg");

    /** 从头执行，模拟姿态检测断网、重试成功后暂停，再恢复到报告提交。 */
    @Test
    void resumeFromLastCommittedNode() throws Exception {
        var saved = new AtomicReference<String>();
        when(tasks.checkpoint(7)).thenAnswer(call -> saved.get());
        when(tasks.stage(eq(7L), anyString(), anyString(), anyInt())).thenReturn(true);
        when(tasks.saveCheckpoint(eq(7L), anyString(), anyInt())).thenAnswer(call -> {
            saved.set(call.getArgument(1));
            return !json.readTree(saved.get()).path("nextNode").asText().equals("REVIEW");
        });
        when(api.call(eq("video/probe"), any(), any())).thenReturn(json.readTree("{\"duration\":5}"));
        when(api.call(eq("video/frames"), any(), any())).thenReturn(json.readTree("""
                {"sheets":[{"objectKey":"fitness/tmp/7/abc.jpg"}]}
                """));
        when(model.ask(eq("sets"), any(), any(), any())).thenReturn((ObjectNode) json.readTree("""
                {"sets":[{"start":0,"end":5,"name":"深蹲","view":"side","exercise":"back_squat"}]}
                """));
        when(model.ask(eq("reps"), any(), any(), any())).thenReturn(json.createObjectNode().put("repsSeen", 2));
        when(api.call(eq("fitness/measure"), any(), any())).thenThrow(new IOException())
                .thenReturn(json.readTree("{\"sets\":[{\"id\":\"S1\",\"measured\":false,\"n\":0}]}"));
        when(files.exists("fitness/tmp/7/abc.jpg")).thenReturn(true);
        when(model.review(any(), any())).thenReturn((ObjectNode) json.readTree("{\"summary\":\"评估\",\"moments\":[]}"));
        when(model.ask(eq("report"), any(), any(), any())).thenReturn(json.createObjectNode().put("summary", "报告"));
        when(tasks.finish(eq(7L), anyString(), anyString())).thenAnswer(call -> {
            saved.set(null);
            return true;
        });

        assertThatThrownBy(() -> workflow.run(7, "video")).isInstanceOf(FitnessWorkflow.Failure.class);
        assertThat(saved.get()).contains("MOTION_MEASURE");
        workflow.run(7, "video");
        assertThat(saved.get()).contains("REVIEW");
        verify(api, never()).cleanup(7);
        verify(model, never()).review(any(), any());
        workflow.run(7, "video");
        verify(api).call(eq("video/probe"), any(), any());
        verify(api, times(2)).call(eq("fitness/measure"), any(), any());
        verify(model).ask(eq("reps"), any(), any(), any());
        verify(tasks).finish(eq(7L), contains("repsSeen"), eq(FitnessWorkflow.reportKey(7)));
        verify(api).cleanup(7);
    }

    /** 构造含五张拼图的旧版完整存档。 */
    private ObjectNode snapshot(String node) throws Exception {
        return (ObjectNode) json.readTree("""
                {"nextNode":"%s","meta":{"duration":20},
                 "sheets":{"S1":["fitness/tmp/7/a.jpg","fitness/tmp/7/b.jpg","fitness/tmp/7/c.jpg",
                                 "fitness/tmp/7/d.jpg","fitness/tmp/7/e.jpg"]},
                 "sets":[{"id":"S1","start":0,"end":20,"name":"深蹲","exercise":"squat","view":"side",
                   "repsSeen":null,"measurement":{"id":"S1","measured":false,"n":0},
                   "review":{"summary":"评估","moments":[]}}]}
                """.formatted(node));
    }

    /** 模型繁忙属于临时失败，可从同一检查点重试且不提前推进进度。 */
    @Test
    void busyModelKeepsReviewCheckpoint() throws Exception {
        when(tasks.checkpoint(7)).thenReturn(snapshot("REVIEW").toString());
        when(tasks.stage(eq(7L), anyString(), anyString(), anyInt())).thenReturn(true);
        when(files.exists(anyString())).thenReturn(true);
        when(model.review(any(), eq(SELECTED))).thenThrow(new LlmBusyException())
                .thenReturn((ObjectNode) snapshot("REPORT").at("/sets/0/review"));
        var failure = catchThrowableOfType(FitnessWorkflow.Failure.class, () -> workflow.run(7, "video"));
        assertThat(failure.permanent).isFalse();
        verify(tasks, never()).saveCheckpoint(anyLong(), anyString(), anyInt());
        workflow.run(7, "video");
        verify(tasks).saveCheckpoint(eq(7L), contains("REPORT"), eq(95));
        verifyNoInteractions(api);
    }

    /** 供应商失败信息传回任务状态，等待手动恢复当前节点。 */
    @Test
    void providerFailurePreservesProgress() throws Exception {
        when(tasks.checkpoint(7)).thenReturn(snapshot("REVIEW").toString());
        when(tasks.stage(eq(7L), anyString(), anyString(), anyInt())).thenReturn(true);
        when(files.exists(anyString())).thenReturn(true);
        var provider = new LlmProviderException(3, new IOException());
        when(model.review(any(), eq(SELECTED))).thenThrow(provider);
        var failure = catchThrowableOfType(FitnessWorkflow.Failure.class, () -> workflow.run(7, "video"));
        assertThat(failure.permanent).isFalse();
        assertThat(failure.automaticRetry).isFalse();
        assertThat(failure).hasMessage(provider.getMessage());
        verify(tasks, never()).saveCheckpoint(anyLong(), anyString(), anyInt());
    }

    /** COUNT 全量计次，存档只留下首尾拼图。 */
    @Test
    void countKeepsOnlyReviewSheets() throws Exception {
        var saved = snapshot("COUNT");
        saved.putObject("sheets");
        when(tasks.checkpoint(7)).thenReturn(saved.toString());
        when(tasks.stage(eq(7L), anyString(), anyString(), anyInt())).thenReturn(true);
        var frames = json.createObjectNode();
        var sheets = frames.putArray("sheets");
        for (String name : List.of("a","b","c","d","e")) sheets.addObject().put("objectKey", FRAME+name+".jpg");
        when(api.call(eq("video/frames"), any(), any())).thenReturn(frames);
        when(model.ask(eq("reps"), any(), any(), any())).thenReturn(json.createObjectNode().put("repsSeen", 3));
        workflow.run(7, "video");
        verify(model).ask(eq("reps"), any(), argThat(keys -> keys.size() == 5), any());
        verify(tasks).saveCheckpoint(eq(7L), argThat(raw -> raw.contains(json.valueToTree(SELECTED).toString())
                && !raw.contains("c.jpg") && raw.contains("\"repsSeen\":3")), eq(70));
    }

    /** 旧存档缺少没用到的中间图时仍能点评，报告阶段不再依赖拼图。 */
    @Test
    void restoreOnlyReviewSheets() throws Exception {
        when(tasks.checkpoint(7)).thenReturn(snapshot("REVIEW").toString());
        when(tasks.stage(eq(7L), anyString(), anyString(), anyInt())).thenReturn(true);
        when(files.exists(anyString())).thenAnswer(call -> SELECTED.contains((String) call.getArgument(0)));
        when(model.review(any(), eq(SELECTED))).thenReturn((ObjectNode) snapshot("REPORT").at("/sets/0/review"));
        workflow.run(7, "video");
        verify(files, never()).exists(FRAME+"c.jpg");
        verify(model).review(any(), eq(SELECTED));
        verify(tasks).saveCheckpoint(eq(7L), contains("\"sheets\":{}"), eq(95));
    }

    /** 区分必需帧不存在和存储服务不可用。 */
    @Test
    void missingOrOffline() throws Exception {
        when(tasks.checkpoint(7)).thenReturn(snapshot("REVIEW").toString());
        when(files.exists(anyString())).thenThrow(new IOException()).thenReturn(false);
        assertThat(catchThrowableOfType(FitnessWorkflow.Failure.class, () -> workflow.run(7,"video")).permanent).isFalse();
        assertThat(catchThrowableOfType(FitnessWorkflow.Failure.class, () -> workflow.run(7,"video")).permanent).isTrue();
        verifyNoInteractions(api, model);
    }

    /** 缺失或错配的业务数据不能流入最终报告。 */
    @ParameterizedTest
    @ValueSource(strings = {"duplicate","negative","text","missing","measurement","count","empty","moments","foreign"})
    void rejectInvalidData(String error) throws Exception {
        var saved = snapshot("REPORT");
        var group = (ObjectNode) saved.at("/sets/0");
        switch (error) {
            case "duplicate" -> saved.withArray("sets").add(group.deepCopy());
            case "negative" -> group.put("repsSeen", -1);
            case "text" -> group.put("repsSeen", "3");
            case "missing" -> group.remove("repsSeen");
            case "measurement" -> group.withObject("/measurement").put("id", "S2");
            case "count" -> group.withObject("/measurement").put("measured", true);
            case "empty" -> group.putObject("review");
            case "moments" -> group.withObject("/review").remove("moments");
            case "foreign" -> group.withArray("/review/moments").addObject().put("timestamp", 2)
                    .put("observation", "观察").put("suggestion", "建议").put("evidence", "依据")
                    .put("exercise", "squat").put("setId", "S2");
        }
        when(tasks.checkpoint(7)).thenReturn(saved.toString());
        assertThatThrownBy(() -> workflow.run(7, "video")).hasMessageContaining("存档损坏");
        verifyNoInteractions(api, model, files);
    }

    /** 未更新任何行或提交回执丢失时，不能删除报告或直接清理依赖。 */
    @Test
    void uncertainReportCommit() throws Exception {
        var saved = snapshot("REPORT");
        saved.putObject("sheets");
        when(tasks.checkpoint(7)).thenReturn(saved.toString());
        when(tasks.stage(eq(7L), anyString(), anyString(), anyInt())).thenReturn(true);
        when(model.ask(eq("report"), any(), any(), any())).thenReturn(json.createObjectNode().put("summary", "报告"));
        when(tasks.finish(eq(7L), anyString(), anyString())).thenReturn(false)
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("提交确认丢失"));
        workflow.run(7, "video");
        assertThatThrownBy(() -> workflow.run(7, "video")).isInstanceOf(FitnessWorkflow.Failure.class);
        verify(files, times(2)).put(eq(FitnessWorkflow.reportKey(7)), any(), anyLong());
        verify(files, never()).remove(anyString());
        verifyNoInteractions(api);
        verify(tasks, never()).cleaned(7);
    }

    /** 清理只保留已提交快照依赖的图片，失败时保留下次清理机会。 */
    @Test
    void pruneOnlyUnreferencedFiles() throws Exception {
        when(tasks.checkpoint(7)).thenReturn(snapshot("MOTION_MEASURE").toString());
        when(api.call(eq("tasks/7/prune"), any(), any())).thenThrow(new IOException()).thenReturn(json.createObjectNode());
        workflow.cleanup(7);
        verify(tasks, never()).cleaned(7);
        workflow.cleanup(7);
        verify(api, times(2)).call(eq("tasks/7/prune"), any(), argThat(p -> p.get("keep").equals(json.valueToTree(SELECTED))));
        verify(api, never()).cleanup(7);
        verify(tasks).cleaned(7);
    }

    /** 不能确定依赖清单时保留文件，避免把读取失败当成空快照。 */
    @Test
    void unreadableSnapshotPreventsCleanup() {
        when(tasks.checkpoint(7)).thenReturn("{\"nextNode\":\"REVIEW\"}")
                .thenThrow(new org.springframework.dao.DataAccessResourceFailureException("离线"));
        workflow.cleanup(7);
        workflow.cleanup(7);
        verifyNoInteractions(api, files);
        verify(tasks, never()).cleaned(7);
    }

    /** 不允许恢复其他任务的帧图，避免跨任务读文件。 */
    @Test
    void rejectForeignFrames() {
        when(tasks.checkpoint(7)).thenReturn("""
                {"nextNode":"MOTION_MEASURE","meta":{"duration":5},"sheets":{"S1":["fitness/tmp/8/abc.jpg"]},
                 "sets":[{"id":"S1","start":0,"end":5,"name":"深蹲","exercise":"squat","view":"side","repsSeen":1}]}
                """);
        assertThatThrownBy(() -> workflow.run(7, "video")).isInstanceOf(FitnessWorkflow.Failure.class)
                .hasMessageContaining("存档损坏");
        verifyNoInteractions(files, api, model);
    }
}
