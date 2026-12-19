package com.fitagent.service.fitness;

import org.apache.rocketmq.client.producer.SendStatus;
import org.apache.rocketmq.spring.core.RocketMQTemplate;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class FitnessAnalysisProducer {
    public record Message(long taskId) {}

    private final RocketMQTemplate mq;
    private final String topic;
    private final String deadTopic;

    /** 绑定任务和失败消息主题。 */
    public FitnessAnalysisProducer(RocketMQTemplate mq, @Value("${FITAGENT_MQ_TOPIC}") String topic,
                                   @Value("${FITAGENT_MQ_DEAD_TOPIC}") String deadTopic) {
        this.mq = mq;
        this.topic = topic;
        this.deadTopic = deadTopic;
    }

    /** 只等待 Broker 确认，不等待视频分析。 */
    public void send(long id) {
        if (mq.syncSend(topic, new Message(id)).getSendStatus() != SendStatus.SEND_OK) {
            throw new IllegalStateException("未确认消息投递");
        }
    }

    /** 失败状态已持久化，死信副本发送失败不重新执行工作流。 */
    public void dead(long id) {
        try {
            mq.syncSend(deadTopic, new Message(id));
        } catch (RuntimeException ex) {
            org.slf4j.LoggerFactory.getLogger(getClass()).warn("任务 {} 死信发送失败", id);
        }
    }
}
