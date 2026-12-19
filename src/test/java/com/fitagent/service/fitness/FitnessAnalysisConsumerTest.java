package com.fitagent.service.fitness;

import com.fitagent.mapper.FitnessAnalysisMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;

import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.*;

class FitnessAnalysisConsumerTest {
    private final FitnessAnalysisMapper tasks = mock(FitnessAnalysisMapper.class);
    private final FitnessWorkflow workflow = mock(FitnessWorkflow.class);
    private final FitnessAnalysisProducer producer = mock(FitnessAnalysisProducer.class);
    private final RedissonClient locks = mock(RedissonClient.class);
    private final RLock taskLock = mock(RLock.class);
    private final RLock contentLock = mock(RLock.class);
    private final FitnessAnalysisConsumer consumer = new FitnessAnalysisConsumer(tasks, workflow, producer, locks);
    private final FitnessAnalysisProducer.Message message = new FitnessAnalysisProducer.Message(1);

    /** 构造同一用户的待执行任务。 */
    @BeforeEach
    void setup() {
        when(locks.getLock("lock:fitness:task:1")).thenReturn(taskLock);
        when(locks.getLock("lock:fitness:content:2:hash")).thenReturn(contentLock);
        when(taskLock.tryLock()).thenReturn(true);
        when(tasks.pending(1)).thenReturn(new FitnessAnalysisMapper.Job(2, 3, "hash", "key"));
        when(tasks.claim(1)).thenReturn(1);
    }

    /** 重复消息不能再次执行已结束的任务。 */
    @Test
    void duplicate() {
        when(tasks.pending(1)).thenReturn(null);
        consumer.onMessage(message);
        verifyNoInteractions(workflow, producer);
        verify(taskLock).unlock();
    }

    /** 永久错误首次就终止。 */
    @Test
    void permanent() {
        doThrow(new FitnessWorkflow.Failure("无效", true)).when(workflow).run(1, "key");
        consumer.onMessage(message);
        verify(tasks).fail(1, "无效");
        verify(tasks, never()).retry(1);
        verify(producer).dead(1);
    }

    /** 临时错误交给 MQ，第三次失败仅记录一次死信。 */
    @Test
    void exhausted() {
        when(tasks.claim(1)).thenReturn(1, 2, 3);
        when(tasks.retry(1)).thenReturn(true);
        doThrow(new FitnessWorkflow.Failure("超时", false)).when(workflow).run(1, "key");
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> consumer.onMessage(message)).isInstanceOf(FitnessWorkflow.Failure.class);
        }
        consumer.onMessage(message);
        verify(tasks, times(2)).retry(1);
        verify(tasks).fail(1, "超时");
        verify(producer).dead(1);
        verify(taskLock, times(3)).unlock();
        verify(contentLock, times(3)).unlock();
    }
}
