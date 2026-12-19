package com.fitagent.service.fitness;

import com.fitagent.mapper.FitnessAnalysisMapper;
import com.fitagent.mapper.FitnessAnalysisMapper.Task;
import com.fitagent.mapper.MinioMapper;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import static org.springframework.http.HttpStatus.*;

@Service
public class FitnessAnalysisService {
    private final FitnessAnalysisMapper tasks;
    private final MinioMapper files;
    private final FitnessAnalysisProducer producer;

    /** 保存分析任务后交由 RocketMQ 调度。 */
    public FitnessAnalysisService(FitnessAnalysisMapper tasks, MinioMapper files, FitnessAnalysisProducer producer) {
        this.tasks = tasks;
        this.files = files;
        this.producer = producer;
    }

    /** 只在用户明确点击后入队，重复点击返回活动任务或已有报告。 */
    public Task start(long user, long media) {
        var submission = tasks.submit(user, media);
        if (submission.created()) {
            try {
                producer.send(submission.id());
            } catch (RuntimeException ex) {
                tasks.unsent(submission.id());
            }
        }
        return get(user, submission.id());
    }

    /** 找回本用户最近一次分析。 */
    public Task latest(long user, long media) {
        return tasks.find(user, null, media);
    }

    /** 拒绝越权查询。 */
    public Task get(long user, long id) {
        Task task = tasks.find(user, id, null);
        if (task == null) throw new ResponseStatusException(NOT_FOUND);
        return task;
    }

    /** 只允许下载已提交的报告。 */
    public byte[] report(long user, long id) throws Exception {
        if (!get(user, id).downloadable()) throw new ResponseStatusException(CONFLICT);
        var output = new ByteArrayOutputStream();
        files.copyObjectTo(FitnessWorkflow.reportKey(id), output);
        return output.toByteArray();
    }
}
