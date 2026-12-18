package com.fitagent.mapper;

import java.util.*;
import java.util.concurrent.TimeUnit;
import org.redisson.Redisson;
import org.redisson.api.*;
import org.redisson.config.Config;
import org.springframework.boot.autoconfigure.data.redis.RedisProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class RedisUploadMapper {
    private final StringRedisTemplate redis;
    private final RedissonClient locks;

    /** 在同一个 Redis 实例中管理上传状态和锁。 */
    public RedisUploadMapper(StringRedisTemplate redis, RedissonClient locks) {
        this.redis = redis;
        this.locks = locks;
    }

    /** 复用 Spring Redis 配置，按需连接锁服务。 */
    @Bean(destroyMethod = "shutdown")
    static RedissonClient uploadLocks(RedisProperties props) {
        Config config = new Config();
        config.setLazyInitialization(true);
        config.useSingleServer().setAddress("redis://" + props.getHost() + ":" + props.getPort())
                .setUsername(props.getUsername()).setPassword(props.getPassword()).setDatabase(props.getDatabase())
                .setConnectionMinimumIdleSize(1);
        return Redisson.create(config);
    }

    /** 获取任务共享读写锁。 */
    public RReadWriteLock lock(String id) {
        return locks.getReadWriteLock("lock:upload:state:" + id);
    }

    /** 写入初始元数据并设置有效期。 */
    public void begin(String key, Map<String, String> metadata) {
        redis.opsForHash().putAll(key, metadata);
        redis.expire(key, 1, TimeUnit.DAYS);
    }

    /** 读取任务元数据。 */
    public Map<Object, Object> metadata(String key) {
        return redis.opsForHash().entries(key);
    }

    /** 查询是否仍有有效的上传会话。 */
    public boolean active(String key) {
        return Boolean.TRUE.equals(redis.hasKey(key));
    }

    /** 返回已落盘的分片编号。 */
    public Set<String> parts(String key) {
        return redis.opsForSet().members(key + ":parts");
    }

    /** 原子占用分片摘要，拒绝同编号的不同内容。 */
    public boolean reserve(String key, String field, String digest) {
        return Boolean.TRUE.equals(redis.opsForHash().putIfAbsent(key, field, digest))
                || digest.equals(redis.opsForHash().get(key, field));
    }

    /** 对象写入后登记分片并续期。 */
    public void uploaded(String key, int index) {
        redis.opsForSet().add(key + ":parts", String.valueOf(index));
        redis.expire(key, 1, TimeUnit.DAYS);
        redis.expire(key + ":parts", 1, TimeUnit.DAYS);
    }

    /** 缓存完成凭据，供丢失响应后重试。 */
    public void finish(String key, long id) {
        redis.opsForValue().set(key + ":completed", String.valueOf(id), 25, TimeUnit.HOURS);
        redis.expire(key, 1, TimeUnit.DAYS);
        redis.expire(key + ":parts", 1, TimeUnit.DAYS);
    }

    /** 获取完成凭据。 */
    public String receipt(String key) {
        return redis.opsForValue().get(key + ":completed");
    }

    /** 放弃会话时移除进度。 */
    public void abandon(String key) {
        redis.delete(List.of(key, key + ":parts"));
    }
}
