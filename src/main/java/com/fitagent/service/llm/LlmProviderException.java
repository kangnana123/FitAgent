package com.fitagent.service.llm;

import java.io.IOException;
import java.net.SocketTimeoutException;

/** 本轮模型调用已经终止，外层任务不得再次自动重试。 */
public final class LlmProviderException extends IOException {
    /** 只向用户展示失败类型和实际重试次数，避免暴露上游响应。 */
    public LlmProviderException(int retries, IOException cause) {
        super((cause instanceof SocketTimeoutException ? "模型响应超时" : "模型服务暂时不可用")
                + (retries > 0 ? "，已重试 " + retries + " 次仍失败" : "")
                + "，请稍后再试", cause);
    }
}
