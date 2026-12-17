package com.fitagent.service.chat;

import com.fitagent.service.llm.LlmService;
import com.fitagent.service.memory.UserMemoryManager;
import jakarta.annotation.PreDestroy;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

@Component
public class PreferenceWriter {
    private final LlmService llm;
    // 按提交顺序处理，防止较早的抽取结果覆盖新偏好。
    private final ExecutorService executor = Executors.newSingleThreadExecutor();

    /** 注入偏好抽取所用的模型服务。 */
    public PreferenceWriter(LlmService llm) {
        this.llm = llm;
    }

    /** 按提交顺序异步提取偏好并写回所属账号。 */
    public void submit(UserMemoryManager.State state, String query) {
        executor.execute(() -> {
            try {
                var keys = state.profile().getData().keySet();
                state.savePreferences(llm.extractPreferences(query, keys));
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
