package com.fitagent.service.llm;

public final class LlmBusyException extends RuntimeException {
    /** 表示在配置的等待时间内没有获得模型调用许可证。 */
    public LlmBusyException() {
        super("模型繁忙，请稍后重试");
    }
}
