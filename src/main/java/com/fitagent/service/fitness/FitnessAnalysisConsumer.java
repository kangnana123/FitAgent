package com.fitagent.service.fitness;

import com.fitagent.mapper.FitnessAnalysisMapper;
import com.fitagent.service.fitness.FitnessAnalysisProducer.Message;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.apache.rocketmq.spring.core.RocketMQPushConsumerLifecycleListener;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

@Service
@RocketMQMessageListener(topic = "${FITAGENT_MQ_TOPIC}", consumerGroup = "${FITAGENT_MQ_CONSUMER}")
public class FitnessAnalysisConsumer implements RocketMQListener<Message>, RocketMQPushConsumerLifecycleListener {
    // 只限制已落库的分析失败。数据库或锁暂时不可用时，允许 MQ 按自身策略重投。
    static final int MAX_ATTEMPTS = 3;
    private final FitnessAnalysisMapper tasks;
    private final FitnessWorkflow workflow;
    private final FitnessAnalysisProducer producer;
    private final RedissonClient locks;
    @Value("${FITAGENT_FITNESS_MAX_CONCURRENCY}")
    private int concurrency;
    @Value("${FITAGENT_MQ_CONSUME_TIMEOUT_MIN}")
    private long timeout;

    /** 注入分析工作流与幂等控制依赖。 */
    public FitnessAnalysisConsumer(FitnessAnalysisMapper tasks, FitnessWorkflow workflow,
                                   FitnessAnalysisProducer producer, RedissonClient locks) {
        this.tasks = tasks;
        this.workflow = workflow;
        this.producer = producer;
        this.locks = locks;
    }

    /** 单实例在开始消费之前处理上次中断的任务。 */
    @Override
    public void prepareStart(DefaultMQPushConsumer consumer) {
        for (long id : tasks.recover()) {
            try {
                producer.send(id);
            } catch (RuntimeException ex) {
                tasks.sendFailed(id, false);
            }
        }
        consumer.setConsumeThreadMin(concurrency);
        consumer.setConsumeThreadMax(concurrency);
        consumer.setConsumeTimeout(timeout);
    }

    /** 清理暂停和待重试任务的多余缓存，也补偿终态提交后中断的清理。 */
    @Scheduled(fixedDelay = 60000)
    public void cleanIdleTasks() {
        for (long id : tasks.dueForCleanup()) {
            var task = locks.getLock(FitnessAnalysisKeys.task(id));
            if (!task.tryLock()) continue;
            try {
                if (tasks.beginCleanup(id)) workflow.cleanup(id);
            } finally {
                task.unlock();
            }
        }
    }

    /** 先排除重复投递，再按用户和内容串行执行，使用 Redisson 自动续期。 */
    @Override
    public void onMessage(Message message) {
        long id = message.taskId();
        var task = locks.getLock(FitnessAnalysisKeys.task(id));
        // 宕机后的锁可能仍在租期内，不能确认并丢弃唯一一条恢复消息。
        task.lock();
        try {
            var job = tasks.claim(id);
            if (job == null) return;
            var content = locks.getLock(FitnessAnalysisKeys.content(job));
            content.lock();
            try {
                execute(id, job.key(), job.attempt());
            } finally {
                content.unlock();
            }
        } finally {
            task.unlock();
        }
    }

    /** 临时失败抛回 MQ，最终失败先落库再发送死信副本。 */
    private void execute(long id, String key, int attempt) {
        try {
            workflow.run(id, key);
        } catch (FitnessWorkflow.Failure failure) {
            if (failure.automaticRetry && attempt < MAX_ATTEMPTS && tasks.retry(id)) throw failure;
            if (tasks.fail(id, failure.getMessage(), failure.permanent)) {
                if (failure.permanent) workflow.cleanup(id);
                producer.dead(id);
            }
        }
    }
}
