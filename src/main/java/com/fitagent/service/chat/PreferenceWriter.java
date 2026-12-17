package com.fitagent.service.chat;

import com.fitagent.service.llm.LlmService;
import com.fitagent.service.memory.MemoryService;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Component
public class PreferenceWriter {
    private final LlmService llm;
    private final MemoryService memory;
    // 按提交顺序处理，防止较早的抽取结果覆盖新偏好。
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    /** 注入偏好抽取所用的模型服务。 */
    public PreferenceWriter(LlmService llm, MemoryService memory) {
        this.llm = llm;
        this.memory = memory;
    }

    /** 按提交顺序异步提取偏好并持久化。 */
    public void submit(String query) {
        executor.execute(() -> {
            try {
                var keys = memory.profile().getData().keySet();
                memory.savePreferences(llm.extractPreferences(query, keys));
            } catch (RuntimeException e) {
                LoggerFactory.getLogger(PreferenceWriter.class).warn("偏好写入失败");
            }
        });
    }

    /** 应用停止时关闭偏好提取线程。 */
    @PreDestroy
    void close() {
        executor.shutdownNow();
    }
}
