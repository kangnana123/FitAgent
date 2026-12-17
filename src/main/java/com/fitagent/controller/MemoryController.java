package com.fitagent.controller;

import com.fitagent.service.memory.MemoryService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

@RestController
public class MemoryController {
    private final MemoryService memory;

    /** 注入记忆查询服务。 */
    public MemoryController(MemoryService memory) {
        this.memory = memory;
    }

    /** GET /api/memory，登录后查询共享的三层记忆，禁止响应缓存。 */
    @GetMapping("/api/memory")
    public ResponseEntity<?> memory(HttpServletRequest request) {
        var session = request.getSession(false);
        if (session == null || !(session.getAttribute("userId") instanceof Number)) {
            return ResponseEntity.status(401).body(Map.of("code", "UNAUTHORIZED", "message", "请先登录"));
        }
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(memory.snapshot());
    }
}
