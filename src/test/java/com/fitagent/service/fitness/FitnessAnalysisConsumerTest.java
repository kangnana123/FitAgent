package com.fitagent.service.fitness;

import com.fitagent.mapper.FitnessAnalysisMapper;
import com.fitagent.service.llm.LlmProviderException;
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
        when(tasks.claim(1)).thenReturn(job(1));
    }

    /** 构造指定执行序号的领取结果。 */
    private FitnessAnalysisMapper.Job job(int attempt) {
        return new FitnessAnalysisMapper.Job(2, 3, "hash", "key", attempt);
    }

    /** 重复消息不能再次执行已结束的任务。 */
    @Test
    void duplicate() {
        when(tasks.claim(1)).thenReturn(null);
        consumer.onMessage(message);
        verifyNoInteractions(workflow, producer);
        verify(taskLock).unlock();
    }

    /** 重启补投碰到旧进程残留锁时，等锁释放后再次核对任务。 */
    @Test
    void recoverAfterLeaseExpires() {
        consumer.onMessage(message);
        var order = inOrder(taskLock, tasks, workflow);
        order.verify(taskLock).lock();
        order.verify(tasks).claim(1);
        order.verify(workflow).run(1, "key");
        order.verify(taskLock).unlock();
    }

    /** 重试状态写库失败时消息不确认，下一次投递能在锁内重新领取。 */
    @Test
    void retryWriteFailed() {
        doThrow(new FitnessWorkflow.Failure("超时", false)).doNothing().when(workflow).run(1, "key");
        when(tasks.retry(1)).thenThrow(new org.springframework.dao.DataAccessResourceFailureException("离线"));
        assertThatThrownBy(() -> consumer.onMessage(message)).hasMessage("离线");
        consumer.onMessage(message);
        verify(workflow, times(2)).run(1, "key");
        verify(taskLock, times(2)).unlock();
        verify(contentLock, times(2)).unlock();
        verifyNoInteractions(producer);
    }

    /** 定时清理必须避开收尾中的任务，拿锁后还要排除已经恢复的任务。 */
    @Test
    void cleanupChecksLockAndStatus() {
        when(tasks.dueForCleanup()).thenReturn(java.util.List.of(1L));
        when(taskLock.tryLock()).thenReturn(false, true, true);
        when(tasks.beginCleanup(1)).thenReturn(false, true);
        consumer.cleanIdleTasks();
        verify(tasks, never()).beginCleanup(1);
        consumer.cleanIdleTasks();
        verifyNoInteractions(workflow);
        consumer.cleanIdleTasks();
        verify(workflow).cleanup(1);
        verify(taskLock, times(2)).unlock();
    }

    /** 收尾期间的断网不能使暂停任务进入失败或清理分支。 */
    @Test
    void pauseWinsOverNetworkError() {
        doThrow(new FitnessWorkflow.Failure("超时", false)).when(workflow).run(1, "key");
        consumer.onMessage(message);
        verify(tasks).retry(1);
        verifyNoInteractions(producer);
        verify(workflow, never()).cleanup(1);
    }

    /** 永久错误首次就终止。 */
    @Test
    void permanent() {
        when(tasks.fail(1, "无效", true)).thenReturn(true);
        doThrow(new FitnessWorkflow.Failure("无效", true)).when(workflow).run(1, "key");
        consumer.onMessage(message);
        verify(tasks).fail(1, "无效", true);
        verify(tasks, never()).retry(1);
        verify(producer).dead(1);
    }

    /** 模型已用尽重试次数时直接通知用户，保留检查点且不触发 MQ 自动重投。 */
    @Test
    void providerFailureRequiresManualRetry() {
        var provider = new LlmProviderException(3, new java.io.IOException());
        when(tasks.fail(1, provider.getMessage(), false)).thenReturn(true);
        doThrow(new FitnessWorkflow.Failure(provider)).when(workflow).run(1, "key");
        consumer.onMessage(message);
        verify(tasks, never()).retry(1);
        verify(tasks).fail(1, provider.getMessage(), false);
        verify(workflow, never()).cleanup(1);
        verify(producer).dead(1);
    }

    /** 临时错误交给 MQ，第三次失败仅记录一次死信。 */
    @Test
    void exhausted() {
        when(tasks.claim(1)).thenReturn(job(1), job(2), job(3));
        when(tasks.retry(1)).thenReturn(true);
        when(tasks.fail(1, "超时", false)).thenReturn(true);
        doThrow(new FitnessWorkflow.Failure("超时", false)).when(workflow).run(1, "key");
        for (int i = 0; i < 2; i++) {
            assertThatThrownBy(() -> consumer.onMessage(message)).isInstanceOf(FitnessWorkflow.Failure.class);
        }
        consumer.onMessage(message);
        verify(tasks, times(2)).retry(1);
        verify(tasks).fail(1, "超时", false);
        verify(producer).dead(1);
        verify(taskLock, times(3)).unlock();
        verify(contentLock, times(3)).unlock();
    }
}
