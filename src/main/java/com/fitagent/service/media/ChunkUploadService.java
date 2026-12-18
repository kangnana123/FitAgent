package com.fitagent.service.media;

import com.fitagent.mapper.*;
import com.fitagent.model.MediaFile;
import org.springframework.web.server.ResponseStatusException;
import static org.springframework.http.HttpStatus.*;
import java.io.BufferedOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.redisson.api.RLock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

@Service
public class ChunkUploadService {

  private static final Logger log = LoggerFactory.getLogger(ChunkUploadService.class);
  private static final String UPLOAD_KEY_PREFIX = "upload:chunked:";
  private static final long MAX_CHUNK_BYTES = 5L * 1024 * 1024;
  private static final int MAX_TOTAL_CHUNKS = 410;
  private static final String CHUNK_OBJECT_PREFIX = "chunk-uploads/";

  private final RedisUploadMapper redis;
  private final MinioMapper objects;
  private final MediaService mediaService;
  private final UploadLedgerService ledger;

  /** 注入分片存储和任务服务。 */
  public ChunkUploadService(
      RedisUploadMapper redis,
      MinioMapper objects,
      MediaService mediaService,
      UploadLedgerService ledger) {
    this.ledger = ledger;
    this.redis = redis;
    this.objects = objects;
    this.mediaService = mediaService;
  }

  /** 校验并登记上传任务。 */
  public String initialize(
      String filename, int totalChunks, Long userId, Long size, String fingerprint) {
    String normalizedFilename = mediaService.normalizeVideoFilename(filename);
    if (totalChunks <= 0 || totalChunks > MAX_TOTAL_CHUNKS) {
      throw new IllegalArgumentException("totalChunks must be between 1 and " + MAX_TOTAL_CHUNKS);
    }
    if (userId == null) throw new SecurityException("missing authenticated user");

    String uploadId = UUID.randomUUID().toString();
    Map<String, String> metadata = new HashMap<>();
    if (size == null || size < 1 || size > 2147483648L
        || (size + MAX_CHUNK_BYTES - 1) / MAX_CHUNK_BYTES != totalChunks
        || fingerprint == null || !fingerprint.matches("[a-f0-9]{64}"))
      throw new IllegalArgumentException("上传大小或内容指纹无效");
    metadata.put("size", size.toString());
    metadata.put("fingerprint", fingerprint);
    ledger.begin(uploadId, userId, totalChunks);
    metadata.put("filename", normalizedFilename);
    metadata.put("totalChunks", String.valueOf(totalChunks));
    metadata.put("userId", String.valueOf(userId));
    redis.begin(uploadKey(uploadId), metadata);
    return uploadId;
  }

  /** 返回已上传的分片集合。 */
  public Set<Integer> uploadedChunks(String uploadId, Long userId) {
    requireUpload(uploadId, userId);
    Set<String> members = redis.parts(uploadKey(uploadId));
    Set<Integer> result = new TreeSet<>();
    if (members != null) {
      for (String member : members) result.add(Integer.parseInt(member));
    }
    return result;
  }

  /** 在读锁内校验并写入单个分片。 */
  public void uploadChunk(
      String uploadId, int chunkIndex, int totalChunks, MultipartFile chunk, Long userId)
      throws Exception {
    if (chunk == null || chunk.isEmpty()) throw new IllegalArgumentException("chunk is empty");
    if (chunk.getSize() > MAX_CHUNK_BYTES) {
      throw new IllegalArgumentException("chunk size cannot exceed 5MB");
    }

    Map<Object, Object> metadata = requireUpload(uploadId, userId);
    int expectedChunks = Integer.parseInt(String.valueOf(metadata.get("totalChunks")));
    if (totalChunks != expectedChunks || chunkIndex < 0 || chunkIndex >= expectedChunks) {
      throw new IllegalArgumentException("invalid chunk index or totalChunks");
    }
    // A response can be lost after merging. Late chunk retries must not recreate
    // temporary objects for an upload that already has its final media record.
    if (completedUpload(uploadId, userId) != null) return;

    RLock uploadLock = redis.lock(uploadId).readLock();
    boolean acquired = false;
    try {
      acquired = uploadLock.tryLock(30, TimeUnit.SECONDS);
      if (!acquired) throw new ResponseStatusException(CONFLICT, "该上传任务正在合并中，请稍后重试");
      // Completion may have won while this request waited for the shared state lock.
      if (completedUpload(uploadId, userId) != null) return;
      metadata = requireUpload(uploadId, userId);
      long expected = Math.min(MAX_CHUNK_BYTES,
          Long.parseLong(metadata.get("size").toString()) - MAX_CHUNK_BYTES * chunkIndex);
      if (chunk.getSize() != expected) throw new IllegalArgumentException("分片长度不符");
      String digest =
          HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(chunk.getBytes()));
      String field = "sha:" + chunkIndex;
      if (!redis.reserve(uploadKey(uploadId), field, digest))
        throw new ResponseStatusException(CONFLICT, "分片内容冲突，请重建上传");
      try (InputStream inputStream = chunk.getInputStream()) {
        objects.put(chunkObjectName(uploadId, chunkIndex), inputStream, chunk.getSize());
      }
      redis.uploaded(uploadKey(uploadId), chunkIndex);
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw e;
    } finally {
      if (acquired && uploadLock.isHeldByCurrentThread()) uploadLock.unlock();
    }
  }

  /** 独占合并分片，校验摘要后保存视频。 */
  public MediaFile complete(String uploadId, Long userId) throws Exception {
    validateUploadId(uploadId);
    RLock mergeLock = redis.lock(uploadId).writeLock();
    // 这两种情况是客户端可重试的“状态冲突”，不是服务端故障：用 HTTP 409 标识，
    // 避免和本类中真正的内部错误（如 md5Digest 的 IllegalStateException）混在一起被兜底成 500。
    if (!mergeLock.tryLock()) {
      throw new ResponseStatusException(CONFLICT, "该上传任务正在合并中，请稍后重试");
    }

    try {
      MediaFile completed = completedUpload(uploadId, userId);
      if (completed != null) return completed;

      Map<Object, Object> metadata = requireUpload(uploadId, userId);
      String filename = String.valueOf(metadata.get("filename"));
      int totalChunks = Integer.parseInt(String.valueOf(metadata.get("totalChunks")));
      Set<Integer> uploadedChunks = uploadedChunks(uploadId, userId);
      if (uploadedChunks.size() != totalChunks) {
        throw new ResponseStatusException(
            CONFLICT, "分片尚未全部上传完成（已传 " + uploadedChunks.size() + "/" + totalChunks + "）");
      }

      Path mergedFile = Files.createTempFile("fitagent-merged-", fileSuffix(filename));
      MessageDigest digest = md5Digest();
      MessageDigest manifest = MessageDigest.getInstance("SHA-256");
      try {
        try (OutputStream fileOutput = Files.newOutputStream(mergedFile);
            DigestOutputStream digestOutput = new DigestOutputStream(fileOutput, digest);
            BufferedOutputStream output = new BufferedOutputStream(digestOutput)) {
          for (int i = 0; i < totalChunks; i++) {
            var part = MessageDigest.getInstance("SHA-256");
            objects.copyObjectTo(
                chunkObjectName(uploadId, i), new DigestOutputStream(output, part));
            manifest.update(part.digest());
          }
        }

        if (Files.size(mergedFile) != Long.parseLong(metadata.get("size").toString())
            || !HexFormat.of().formatHex(manifest.digest()).equals(metadata.get("fingerprint")))
          throw new ResponseStatusException(CONFLICT, "文件校验不一致，请重新上传");
        mediaService.probe(mergedFile);
        String objectKey = "videos/" + uploadId;
        try (var input = Files.newInputStream(mergedFile)) {
          objects.put(objectKey, input, Files.size(mergedFile));
        }
        MediaFile mediaFile =
            ledger.finish(
                uploadId,
                Files.size(mergedFile),
                filename,
                objectKey,
                userId,
                HexFormat.of().formatHex(digest.digest()));
        try {
          redis.finish(uploadKey(uploadId), mediaFile.id());
        } catch (RuntimeException error) {
          log.warn("upload_receipt_cache_unavailable id={}", uploadId, error);
        }
        return mediaFile;
      } finally {
        Files.deleteIfExists(mergedFile);
      }
    } finally {
      if (mergeLock.isHeldByCurrentThread()) mergeLock.unlock();
    }
  }

  /** 查询完成凭据并核对视频归属。 */
  private MediaFile completedUpload(String uploadId, Long userId) {
    Long id = ledger.completed(uploadId, userId);
    if (id == null) {
      String cached = redis.receipt(uploadKey(uploadId));
      if (cached == null) return null;
      try {
        id = Long.valueOf(cached);
      } catch (NumberFormatException e) {
        return null;
      }
    }
    try {
      return mediaService.requireOwnedMedia(id, userId);
    } catch (java.util.NoSuchElementException e) {
      throw new ResponseStatusException(GONE, "原文件已删除，请重新选择");
    }
  }

  /** 放弃未完成的任务。 */
  public void abandon(String uploadId, Long user) {
    validateUploadId(uploadId);
    var lock = redis.lock(uploadId).writeLock();
    if (!lock.tryLock()) throw new ResponseStatusException(CONFLICT, "上传正在进行");
    try {
      requireUpload(uploadId, user);
      if (ledger.completed(uploadId, user) != null)
        throw new ResponseStatusException(CONFLICT, "上传已完成");
      redis.abandon(uploadKey(uploadId));
      ledger.abandon(uploadId, user);
    } finally {
      lock.unlock();
    }
  }

  /** 校验续传文件指纹。 */
  public void verifyFile(String id, Long user, String fingerprint) {
    if (!fingerprint.equals(requireUpload(id, user).get("fingerprint")))
      throw new ResponseStatusException(GONE, "无法确认文件一致，请重新上传");
    completedUpload(id, user);
  }

  /** 校验会话有效性和归属。 */
  private Map<Object, Object> requireUpload(String uploadId, Long userId) {
    validateUploadId(uploadId);
    Map<Object, Object> metadata = redis.metadata(uploadKey(uploadId));
    if (metadata.isEmpty()) {
      throw new ResponseStatusException(GONE, "上传已过期");
    }
    if (!Objects.equals(String.valueOf(userId), String.valueOf(metadata.get("userId")))) {
      throw new SecurityException("无权访问该上传任务");
    }
    return metadata;
  }

  /** 校验上传标识格式。 */
  private void validateUploadId(String uploadId) {
    try {
      UUID.fromString(uploadId);
    } catch (Exception e) {
      throw new IllegalArgumentException("invalid uploadId");
    }
  }

  /** 创建文件摘要计算器。 */
  private MessageDigest md5Digest() {
    try {
      return MessageDigest.getInstance("MD5");
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("MD5 is not available", e);
    }
  }

  /** 生成会话键。 */
  private String uploadKey(String uploadId) {
    return UPLOAD_KEY_PREFIX + uploadId;
  }

  /** 生成临时对象路径。 */
  private String chunkObjectName(String uploadId, int chunkIndex) {
    validateUploadId(uploadId);
    return CHUNK_OBJECT_PREFIX + uploadId + "/part-" + chunkIndex;
  }

  /** 提取视频后缀。 */
  private String fileSuffix(String filename) {
    int dot = filename.lastIndexOf('.');
    return dot >= 0 ? filename.substring(dot) : "";
  }
}
