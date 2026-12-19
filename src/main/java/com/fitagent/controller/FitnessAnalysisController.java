package com.fitagent.controller;

import com.fitagent.mapper.FitnessAnalysisMapper.Task;
import com.fitagent.service.fitness.FitnessAnalysisService;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/fitness/analysis")
public class FitnessAnalysisController {
    private final FitnessAnalysisService service;

    /** 注入分析业务。 */
    public FitnessAnalysisController(FitnessAnalysisService service) {
        this.service = service;
    }

    public record Request(long mediaId) {}

    /** 身份只从会话读取。 */
    private long user(Number id) {
        if (id == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED);
        return id.longValue();
    }

    /** 提交异步分析。 */
    @PostMapping
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Task start(@SessionAttribute(required=false) Number userId, @RequestBody Request request) {
        return service.start(user(userId), request.mediaId());
    }

    /** 暂停当前分析。 */
    @PostMapping("/{id}/pause")
    public Task pause(@SessionAttribute(required=false) Number userId, @PathVariable long id) {
        return service.pause(user(userId), id);
    }

    /** 继续已暂停的分析。 */
    @PostMapping("/{id}/resume")
    public Task resume(@SessionAttribute(required=false) Number userId, @PathVariable long id) {
        return service.resume(user(userId), id, false);
    }

    /** 手动重试临时故障耗尽的任务。 */
    @PostMapping("/{id}/retry")
    public Task retry(@SessionAttribute(required=false) Number userId, @PathVariable long id) {
        return service.resume(user(userId), id, true);
    }

    /** 查询指定视频的最近任务。 */
    @GetMapping("/latest")
    public ResponseEntity<Task> latest(@SessionAttribute(required=false) Number userId, @RequestParam long mediaId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.latest(user(userId), mediaId));
    }

    /** 查询当前分析阶段。 */
    @GetMapping("/{id}")
    public ResponseEntity<Task> get(@SessionAttribute(required=false) Number userId, @PathVariable long id) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(service.get(user(userId), id));
    }

    /** 下载 UTF-8 Markdown 附件。 */
    @GetMapping("/{id}/report")
    public ResponseEntity<byte[]> report(@SessionAttribute(required=false) Number userId, @PathVariable long id) throws Exception {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore())
                .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=fitness-report-" + id + ".md")
                .contentType(MediaType.parseMediaType("text/markdown;charset=UTF-8")).body(service.report(user(userId), id));
    }
}
