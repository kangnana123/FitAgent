package com.fitagent.service.fitness;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import static org.assertj.core.api.Assertions.assertThat;

class FitnessWorkflowTest {
    private final ObjectMapper json = new ObjectMapper();

    /** 不允许模型把训练组放在抽帧窗口之外。 */
    @Test
    void bounds() throws Exception {
        var sets = json.readTree("""
                [{"start":1,"end":5,"name":"深蹲","view":"side","exercise":"back_squat"}]
                """);
        assertThat(FitnessWorkflow.validSets(sets, 0, 5)).isTrue();
        assertThat(FitnessWorkflow.validSets(sets, 0, 4)).isFalse();
        assertThat(FitnessWorkflow.validSets(sets, 2, 6)).isFalse();
    }

    /** 缺测不能展示为零次，计数冲突保留两者。 */
    @Test
    void evidence() throws Exception {
        String result = FitnessReport.render(json.readTree("""
            {"video":{"duration":100},"sets":[
              {"id":"S1","name":"深蹲","start":60,"end":71,"repsSeen":4,
               "measurement":{"measured":true,"n":3,"knee_min_deg_mean":90},
               "review":{"moments":[{"timestamp":65,"observation":"动作变慢"}]}},
              {"id":"S2","name":"其他","measurement":{"measured":false,"n":0}}]}
            """));
        assertThat(result).contains("01:05","4 | 3","合计 4 次","90°","未知 | 未测量").doesNotContain("前倾角");
    }
}
