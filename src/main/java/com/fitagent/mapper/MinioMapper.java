package com.fitagent.mapper;

import io.minio.*;
import java.io.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Repository;

@Repository
public class MinioMapper {
    private final MinioClient client;
    private final String bucket;
    private boolean ready;

    /** 读取本地对象存储配置。 */
    public MinioMapper(@Value("${FITAGENT_MINIO_ENDPOINT}") String endpoint,
                       @Value("${FITAGENT_MINIO_USER}") String user,
                       @Value("${FITAGENT_MINIO_SECRET}") String secret,
                       @Value("${FITAGENT_MINIO_BUCKET}") String bucket) {
        client = MinioClient.builder().endpoint(endpoint).credentials(user, secret).build();
        this.bucket = bucket;
    }

    /** 首次写入时创建默认私有桶。 */
    private synchronized void ensureBucket() throws Exception {
        if (ready) return;
        if (!client.bucketExists(BucketExistsArgs.builder().bucket(bucket).build())) {
            client.makeBucket(MakeBucketArgs.builder().bucket(bucket).build());
        }
        ready = true;
    }

    /** 流式写入分片或完整视频。 */
    public void put(String key, InputStream stream, long size) throws Exception {
        ensureBucket();
        client.putObject(PutObjectArgs.builder().bucket(bucket).object(key).stream(stream, size, -1).build());
    }

    /** 将分片复制到调用方提供的摘要流。 */
    public void copyObjectTo(String key, OutputStream target) throws Exception {
        try (var source = client.getObject(GetObjectArgs.builder().bucket(bucket).object(key).build())) {
            source.transferTo(target);
        }
    }

    /** 仅在对象确实不存在时判定存档失效，网络异常交给重试。 */
    public boolean exists(String key) throws Exception {
        try {
            client.statObject(StatObjectArgs.builder().bucket(bucket).object(key).build());
            return true;
        } catch (io.minio.errors.ErrorResponseException ex) {
            if ("NoSuchKey".equals(ex.errorResponse().code())) return false;
            throw ex;
        }
    }

    /** 幂等删除临时对象。 */
    public void remove(String key) throws Exception {
        client.removeObject(RemoveObjectArgs.builder().bucket(bucket).object(key).build());
    }
}
