package com.fitagent.service.fitness;

import com.fitagent.mapper.FitnessAnalysisMapper;
import com.fitagent.mapper.FitnessAnalysisMapper.Task;
import com.fitagent.mapper.MinioMapper;
import com.fitagent.service.llm.AiRateLimitService;
import org.springframework.stereotype.Service;
import org.redisson.api.RedissonClient;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.io.ByteArrayOutputStream;
import static org.springframework.http.HttpStatus.*;

@Service
public class FitnessAnalysisService {
    private final FitnessAnalysisMapper tasks;
    private final MinioMapper files;
    private final FitnessAnalysisProducer producer;
    private final RedissonClient locks;
    private final TransactionTemplate transactions;
    private final AiRateLimitService limits;

    /** 保存分析任务后交由 RocketMQ 调度。 */
    public FitnessAnalysisService(FitnessAnalysisMapper tasks, MinioMapper files, FitnessAnalysisProducer producer,
                                  RedissonClient locks, TransactionTemplate transactions, AiRateLimitService limits) {
        this.transactions = transactions;
        this.limits = limits;
        this.locks = locks;
        this.tasks = tasks;
        this.files = files;
        this.producer = producer;
    }

    /** 只在用户明确点击后入队，重复点击返回活动任务或已有报告。 */
    public Task start(long user, long media) {
        // 去重和扣减在同一个数据库事务内完成，拒绝时回滚建单，提交后才发消息。
        var submission = transactions.execute(status -> {
            var result = tasks.submit(user, media);
            if (result.created()) limits.requireQuota(user);
            return result;
        });
        if (submission.created()) {
            try {
                producer.send(submission.id());
            } catch (RuntimeException ex) {
                tasks.sendFailed(submission.id(), true);
            }
        }
        return get(user, submission.id());
    }

    /** 不等待正在运行的消费者，当前节点仍可收尾。 */
    public Task pause(long user, long id) {
        if (!tasks.pause(user, id)) {
            Task task = get(user, id);
            if (!"PAUSED".equals(task.status())) throw new ResponseStatusException(CONFLICT);
            return task;
        }
        return get(user, id);
    }

    /** 在同一任务锁内恢复原任务，释放锁后才投递，避免消费者跳过消息。 */
    public Task resume(long user, long id, boolean retry) {
        Task task = get(user, id);
        if (retry ? !task.canRetry() : !"PAUSED".equals(task.status())) {
            throw new ResponseStatusException(CONFLICT);
        }
        var lock = locks.getLock(FitnessAnalysisKeys.task(id));
        if (!lock.tryLock()) throw new ResponseStatusException(CONFLICT);
        try {
            transactions.executeWithoutResult(status -> {
                if (!tasks.enqueue(user, id, retry)) throw new ResponseStatusException(CONFLICT);
                if (retry) limits.requireQuota(user);
            });
        } catch (org.springframework.dao.DuplicateKeyException alreadyActive) {
            throw new ResponseStatusException(CONFLICT);
        } finally {
            lock.unlock();
        }
        try {
            producer.send(id);
        } catch (RuntimeException ex) {
            tasks.sendFailed(id, false);
            throw new ResponseStatusException(SERVICE_UNAVAILABLE);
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
