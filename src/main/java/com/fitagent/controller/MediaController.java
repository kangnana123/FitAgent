package com.fitagent.controller;

import com.fitagent.model.MediaFile;
import com.fitagent.service.media.ChunkUploadService;
import java.util.Set;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/media")
public class MediaController {
    private final ChunkUploadService uploads;

    /** 注入上传服务。 */
    public MediaController(ChunkUploadService uploads) {
        this.uploads = uploads;
    }

    /** 仅接受登录时写入会话的用户标识。 */
    private long user(Number id) {
        if (id == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        return id.longValue();
    }

    /** 创建分片上传会话。 */
    @PostMapping("/init-upload")
    public String init(@SessionAttribute(required = false) Number userId, @RequestParam String filename,
                       @RequestParam long size, @RequestParam String fingerprint, @RequestParam int totalChunks)
            throws Exception {
        return uploads.initialize(filename, totalChunks, user(userId), size, fingerprint);
    }

    /** 验证指纹并获取上传进度。 */
    @GetMapping("/upload-status")
    public ResponseEntity<Set<Integer>> status(@SessionAttribute(required = false) Number userId,
            @RequestParam String uploadId, @RequestParam String fingerprint) {
        uploads.verifyFile(uploadId, user(userId), fingerprint);
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(uploads.uploadedChunks(uploadId, user(userId)));
    }

    /** 接收单个分片。 */
    @PostMapping("/upload-chunk")
    public void chunk(@SessionAttribute(required = false) Number userId, @RequestParam String uploadId,
            @RequestParam int chunkIndex, @RequestParam int totalChunks, @RequestParam MultipartFile file)
            throws Exception {
        uploads.uploadChunk(uploadId, chunkIndex, totalChunks, file, user(userId));
    }

    /** 合并视频，重复请求返回已有记录。 */
    @PostMapping("/complete-upload")
    public MediaFile complete(@SessionAttribute(required = false) Number userId, @RequestParam String uploadId)
            throws Exception {
        return uploads.complete(uploadId, user(userId));
    }

    /** 放弃未完成的上传。 */
    @DeleteMapping("/upload-session")
    public void abandon(@SessionAttribute(required = false) Number userId, @RequestParam String uploadId) {
        uploads.abandon(uploadId, user(userId));
    }

    /** 返回可供前端判断的状态码和错误提示。 */
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<String> statusError(ResponseStatusException error) {
        return ResponseEntity.status(error.getStatusCode()).body(error.getReason());
    }

    /** 区分非法参数和越权访问。 */
    @ExceptionHandler({IllegalArgumentException.class, SecurityException.class})
    ResponseEntity<String> invalid(RuntimeException error) {
        return ResponseEntity.status(error instanceof SecurityException ? 403 : 400).body(error.getMessage());
    }
}
