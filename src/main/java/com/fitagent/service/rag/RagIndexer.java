package com.fitagent.service.rag;

import com.fitagent.config.RagConfig;
import com.fitagent.mapper.*;
import com.fitagent.model.Rag.Task;
import com.fitagent.service.llm.LlmService;
import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.concurrent.*;

@Service
public class RagIndexer {
    private static final Logger log = LoggerFactory.getLogger(RagIndexer.class);
    private final ScheduledExecutorService jobs = Executors.newScheduledThreadPool(2);
    private final RagIndexMapper tasks;
    private final RagEsMapper es;
    private final RagVectorMapper vectors;
    private final LlmService llm;
    private final String model;
    private long nextCheck;

    /** 注入持久化任务和独立的检索通道。 */
    public RagIndexer(RagIndexMapper tasks, RagEsMapper es, RagVectorMapper vectors, LlmService llm, RagConfig config) {
        this.tasks = tasks;
        this.es = es;
        this.vectors = vectors;
        this.llm = llm;
        this.model = config.activeModel();
    }

    /** 两个通道分别串行处理，慢向量请求不阻塞 ES 或原有定时任务。 */
    @PostConstruct
    void start() {
        tasks.reconcile(model);
        jobs.scheduleWithFixedDelay(() -> run(this::keywords), 0, 2, TimeUnit.SECONDS);
        if (model != null) jobs.scheduleWithFixedDelay(() -> run(this::embed), 0, 1, TimeUnit.SECONDS);
    }

    /** 避免临时数据库故障终止整个轮询器。 */
    private void run(Runnable job) {
        try {
            job.run();
        } catch (RuntimeException ex) {
            log.warn("知识库任务暂不可用，稍后重试：{}", ex.getClass().getSimpleName());
        }
    }

    /** 检查索引是否丢失，清理删除任务，再推进关键词索引。 */
    void keywords() {
        var pending = tasks.next("es");
        var cleanup = tasks.next("cleanup");
        if (pending.isEmpty() && cleanup.isEmpty() && System.currentTimeMillis() < nextCheck) return;
        nextCheck = System.currentTimeMillis() + 60000;
        try {
            if (es.ensureIndex()) tasks.rebuildKeywords();
        } catch (RuntimeException e) {
            pending.ifPresent(task -> tasks.finish(task.id(), false, false));
            cleanup.ifPresent(task -> tasks.cleaned(task.id(), false));
            throw e;
        }
        cleanup.ifPresent(this::remove);
        pending.ifPresent(task -> {
            try {
                es.index(task, tasks.chunks(task.id()));
                tasks.finish(task.id(), false, true);
            } catch (RuntimeException failure) {
                tasks.finish(task.id(), false, false);
                log.warn("知识库文档 {} 关键词索引失败", task.id());
            }
        });
    }

    /** ES 清理失败时保留标记等待下次重试。 */
    private void remove(Task task) {
        try {
            es.delete(task);
            tasks.cleaned(task.id(), true);
        } catch (RuntimeException failure) {
            tasks.cleaned(task.id(), false);
        }
    }

    /** 逐块持久化向量，每次仅处理一批，崩溃后从缺失的切片继续。 */
    void embed() {
        tasks.next("vector").ifPresent(task -> {
            try {
                var batch = vectors.missing(task.id(), model);
                for (var chunk : batch) {
                    if (Thread.currentThread().isInterrupted()) return;
                    var vector = llm.embed(chunk.content());
                    if (vector == null || vector.isEmpty() || vector.stream().allMatch(n -> n == 0)) {
                        throw new IllegalStateException("无有效向量");
                    }
                    if (!vectors.save(chunk.id(), model, vector)) return;
                }
                if (batch.isEmpty()) tasks.finish(task.id(), true, true);
            } catch (RuntimeException failure) {
                if (!Thread.currentThread().isInterrupted()) tasks.finish(task.id(), true, false);
                log.warn("知识库文档 {} 向量索引失败", task.id());
            }
        });
    }

    /** 服务退出时中断后台任务。 */
    @PreDestroy
    void stop() {
        jobs.shutdownNow();
    }
}
