package com.fitagent.service.media;

import com.fitagent.mapper.*;
import com.fitagent.model.MediaFile;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.redisson.api.*;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class ChunkUploadServiceTest {
    private final String id = UUID.randomUUID().toString();
    private final String key = "upload:chunked:" + id;
    private final RedisUploadMapper redis = mock(RedisUploadMapper.class);
    private final MinioMapper objects = mock(MinioMapper.class);
    private final MediaService media = mock(MediaService.class);
    private final UploadLedgerService ledger = mock(UploadLedgerService.class);
    private final ChunkUploadService service = new ChunkUploadService(redis, objects, media, ledger);
    private final RReadWriteLock locks = mock(RReadWriteLock.class);
    private final RLock lock = mock(RLock.class);

    /** 上传持有读锁时，合并必须返回冲突且不能读取分片。 */
    @Test
    void mergeBlockedByInFlightChunk() {
        when(redis.lock(id)).thenReturn(locks);
        when(locks.writeLock()).thenReturn(lock);
        var error = assertThrows(ResponseStatusException.class, () -> service.complete(id, 1L));
        assertEquals(409, error.getStatusCode().value());
        verifyNoInteractions(objects);
    }

    /** 等待读锁期间任务已完成，不能重建分片。 */
    @Test
    void completionWhileWaitingForChunkLock() throws Exception {
        when(redis.metadata(key)).thenReturn(Map.of("userId", "1", "totalChunks", "1"));
        when(redis.lock(id)).thenReturn(locks);
        when(locks.readLock()).thenReturn(lock);
        when(lock.tryLock(30, TimeUnit.SECONDS)).thenReturn(true);
        when(ledger.completed(id, 1)).thenReturn(null, 9L);
        when(media.requireOwnedMedia(9, 1)).thenReturn(new MediaFile(9, "a.mp4", 1, "md5"));
        service.uploadChunk(id, 0, 1, new MockMultipartFile("file", new byte[]{1}), 1L);
        verifyNoInteractions(objects);
    }

    /** Redis 回执丢失后，数据库记录仍支持幂等重试。 */
    @Test
    void committedUploadSurvivesLostReceipt() throws Exception {
        when(redis.lock(id)).thenReturn(locks);
        when(locks.writeLock()).thenReturn(lock);
        when(lock.tryLock()).thenReturn(true);
        when(ledger.completed(id, 1)).thenReturn(9L);
        var saved = new MediaFile(9, "a.mp4", 1, "md5");
        when(media.requireOwnedMedia(9, 1)).thenReturn(saved);
        assertSame(saved, service.complete(id, 1L));
        verifyNoInteractions(objects);
    }

    /** 活跃任务延期，失效任务清理分片，完成任务保留最终视频。 */
    @Test
    void cleanOnlyExpiredParts() throws Exception {
        var db = mock(UploadLedgerMapper.class);
        var cleanup = new UploadLedgerService(db, media, redis, objects);
        when(db.due()).thenReturn(List.of(id));
        when(redis.lock(id)).thenReturn(locks);
        when(locks.writeLock()).thenReturn(lock);
        when(lock.tryLock()).thenReturn(true);
        when(db.task(id)).thenReturn(new UploadLedgerMapper.Task(false, 1),
                new UploadLedgerMapper.Task(false, 1), new UploadLedgerMapper.Task(true, 1));
        when(redis.active(key)).thenReturn(true, false);
        cleanup.cleanExpired();
        verify(db).defer(id, 60);
        verifyNoInteractions(objects);
        cleanup.cleanExpired();
        cleanup.cleanExpired();
        verify(objects, times(2)).remove("chunk-uploads/" + id + "/part-0");
        verify(objects).remove("videos/" + id);
        verify(db).cleaned(id, false);
        verify(db).cleaned(id, true);
    }
}
