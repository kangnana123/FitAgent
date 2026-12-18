package com.fitagent.service.media;

import com.fitagent.mapper.*;
import com.fitagent.model.MediaFile;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@EnableScheduling
public class UploadLedgerService {
    private final UploadLedgerMapper ledger;
    private final MediaService media;
    private final RedisUploadMapper redis;
    private final MinioMapper objects;

    /** 注入任务、视频及临时存储访问组件。 */
    public UploadLedgerService(UploadLedgerMapper ledger, MediaService media, RedisUploadMapper redis, MinioMapper objects) {
        this.ledger = ledger;
        this.media = media;
        this.redis = redis;
        this.objects = objects;
    }

    /** 登记上传任务。 */
    public void begin(String id, long user, int count) {
        ledger.begin(id, user, count);
    }

    /** 读取持久化的完成凭据。 */
    public Long completed(String id, long user) {
        return ledger.completed(id, user);
    }

    /** 在同一事务中写入视频并关闭任务。 */
    @Transactional
    public MediaFile finish(String id, long size, String name, String key, long user, String hash) {
        MediaFile result = media.save(user, name, key, size, hash);
        ledger.close(id, user, result.id());
        return result;
    }

    /** 标记已放弃任务。 */
    public void abandon(String id, long user) {
        ledger.close(id, user, null);
    }

    /** 持有独占锁时回收分片，续传中的任务推迟一小时复查。 */
    @Scheduled(fixedDelay = 30000)
    public void cleanExpired() {
        for (String id : ledger.due()) {
            var lock = redis.lock(id).writeLock();
            if (!lock.tryLock()) continue;
            try {
                var task = ledger.task(id);
                if (task == null) continue;
                if (!task.completed() && redis.active("upload:chunked:" + id)) {
                    ledger.defer(id, 60);
                    continue;
                }
                for (int i = 0; i < task.count(); i++) objects.remove("chunk-uploads/" + id + "/part-" + i);
                if (!task.completed()) objects.remove("videos/" + id);
                ledger.cleaned(id, task.completed());
            } catch (Exception ex) {
                ledger.defer(id, 10);
                org.slf4j.LoggerFactory.getLogger(getClass()).warn("上传清理推迟 {}", id, ex);
            } finally {
                lock.unlock();
            }
        }
    }
}
