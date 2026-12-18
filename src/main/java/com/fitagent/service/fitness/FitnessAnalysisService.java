package com.fitagent.service.fitness;

import com.fitagent.mapper.FitnessAnalysisMapper;
import com.fitagent.mapper.FitnessAnalysisMapper.Task;
import com.fitagent.mapper.MinioMapper;
import jakarta.annotation.PreDestroy;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import java.util.concurrent.RejectedExecutionException;
import static org.springframework.http.HttpStatus.*;

@Service
public class FitnessAnalysisService {
    private final ThreadPoolTaskExecutor workers = new ThreadPoolTaskExecutor();
    private final FitnessAnalysisMapper tasks;
    private final MinioMapper files;
    private final FitnessWorkflow workflow;

    /** 隔离分析线程和聊天请求线程，限制并发和排队资源。 */
    public FitnessAnalysisService(FitnessAnalysisMapper tasks, MinioMapper files, FitnessWorkflow workflow,
            @Value("${FITAGENT_FITNESS_MAX_CONCURRENCY}") int concurrency) {
        this.tasks = tasks;
        this.files = files;
        this.workflow = workflow;
        workers.setCorePoolSize(concurrency);
        workers.setMaxPoolSize(concurrency);
        workers.setQueueCapacity(concurrency * 8);
        workers.setThreadNamePrefix("fitness-");
        workers.initialize();
    }

    /** 标记上次进程未完成的任务。 */
    @EventListener(ApplicationReadyEvent.class)
    public void onReady() {
        tasks.interruptPending();
    }

    /** 关闭专属线程池。 */
    @PreDestroy
    public void stop() {
        workers.shutdown();
    }

    /** 只在用户明确点击后入队，重复点击返回活动任务。 */
    public Task start(long user, long media) {
        String key = tasks.source(user, media);
        Long id = tasks.create(user, media);
        if (id == null) return latest(user, media);
        try {
            workers.execute(() -> workflow.run(id, key));
        } catch (RejectedExecutionException e) {
            tasks.fail(id, "分析队列已满，请稍后重试");
        }
        return get(user, id);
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
