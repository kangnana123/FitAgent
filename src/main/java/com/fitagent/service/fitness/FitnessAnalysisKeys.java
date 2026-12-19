package com.fitagent.service.fitness;

import com.fitagent.mapper.FitnessAnalysisMapper.Job;

final class FitnessAnalysisKeys {
    /** 工具类无需实例化。 */
    private FitnessAnalysisKeys() {}

    /** 隔离同一任务的并发投递。 */
    static String task(long id) {
        return "lock:fitness:task:" + id;
    }

    /** 无有效指纹的旧视频仅在同一媒体记录内去重。 */
    static String content(Job job) {
        String hash = job.hash() == null ? "media-" + job.media() : job.hash();
        return "lock:fitness:content:" + job.user() + ":" + hash;
    }
}
