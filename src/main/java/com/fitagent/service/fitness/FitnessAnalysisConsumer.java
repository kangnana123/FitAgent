package com.fitagent.service.fitness;

import com.fitagent.mapper.FitnessAnalysisMapper;
import com.fitagent.service.fitness.FitnessAnalysisProducer.Message;
import org.apache.rocketmq.client.consumer.DefaultMQPushConsumer;
import org.apache.rocketmq.spring.annotation.RocketMQMessageListener;
import org.apache.rocketmq.spring.core.RocketMQListener;
import org.apache.rocketmq.spring.core.RocketMQPushConsumerLifecycleListener;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
@RocketMQMessageListener(topic = "${FITAGENT_MQ_TOPIC}", consumerGroup = "${FITAGENT_MQ_CONSUMER}",
        maxReconsumeTimes = FitnessAnalysisConsumer.MAX_ATTEMPTS - 1)
public class FitnessAnalysisConsumer implements RocketMQListener<Message>, RocketMQPushConsumerLifecycleListener {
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
        tasks.interruptPending();
        consumer.setConsumeThreadMin(concurrency);
        consumer.setConsumeThreadMax(concurrency);
        consumer.setConsumeTimeout(timeout);
    }

    /** 先排除重复投递，再按用户和内容串行执行，使用 Redisson 自动续期。 */
    @Override
    public void onMessage(Message message) {
        long id = message.taskId();
        var task = locks.getLock(FitnessAnalysisKeys.task(id));
        if (!task.tryLock()) return;
        try {
            var job = tasks.pending(id);
            if (job == null) return;
            var content = locks.getLock(FitnessAnalysisKeys.content(job));
            content.lock();
            try {
                Integer attempt = tasks.claim(id);
                if (attempt != null) execute(id, job.key(), attempt);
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
            if (!failure.permanent && attempt < MAX_ATTEMPTS && tasks.retry(id)) throw failure;
            tasks.fail(id, failure.getMessage());
            producer.dead(id);
        }
    }
}
