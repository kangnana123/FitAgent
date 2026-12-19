package com.fitagent.controller;

import com.fitagent.model.Rag.Document;
import com.fitagent.service.rag.RagDocumentService;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/rag/documents")
public class RagDocumentController {
    private final RagDocumentService service;

    /** 注入知识库业务服务。 */
    public RagDocumentController(RagDocumentService service) {
        this.service = service;
    }

    /** 禁用私人数据缓存。 */
    @ModelAttribute
    void noStore(HttpServletResponse response) {
        response.setHeader(HttpHeaders.CACHE_CONTROL, "no-store");
    }

    /** 忽略客户端表单和查询参数中的身份信息。 */
    private long owner(Number userId) {
        if (userId == null) throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "请先登录");
        return userId.longValue();
    }

    /** 接收单个文件，返回已排队的文档编号。 */
    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    @ResponseStatus(HttpStatus.ACCEPTED)
    public Map<String, Long> upload(@SessionAttribute(required = false) Number userId, @RequestParam("file") MultipartFile file)
            throws IOException {
        return Map.of("id", service.upload(owner(userId), file));
    }

    /** 查询文档索引状态。 */
    @GetMapping
    public List<Document> list(@SessionAttribute(required = false) Number userId) {
        return service.list(owner(userId));
    }

    /** 预览解析正文。 */
    @GetMapping("/{id}")
    public Document find(@SessionAttribute(required = false) Number userId, @PathVariable long id) {
        return service.find(owner(userId), id);
    }

    /** 删除当前账号的文档。 */
    @DeleteMapping("/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void delete(@SessionAttribute(required = false) Number userId, @PathVariable long id) {
        service.delete(owner(userId), id);
    }

    /** 重试失败的索引任务。 */
    @PostMapping("/{id}/retry")
    @ResponseStatus(HttpStatus.ACCEPTED)
    public void retry(@SessionAttribute(required = false) Number userId, @PathVariable long id) {
        service.retry(owner(userId), id);
    }

    /** 将文档操作错误转成前端可展示的提示。 */
    @ExceptionHandler(ResponseStatusException.class)
    ResponseEntity<?> error(ResponseStatusException failure) {
        return ResponseEntity.status(failure.getStatusCode()).body(Map.of("message", failure.getReason()));
    }
}
