package com.fitagent.service.media;

import com.fitagent.mapper.MediaMapper;
import com.fitagent.model.MediaFile;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

@Service
public class MediaService {
    private final MediaMapper media;
    private final String ffprobe;

    /** 注入视频访问层和本地探测工具。 */
    public MediaService(MediaMapper media, @Value("${FITAGENT_FFPROBE}") String ffprobe) {
        this.media = media;
        this.ffprobe = ffprobe;
    }

    /** 仅接受支持的视频文件名。 */
    public String normalizeVideoFilename(String name) {
        if (!name.matches("(?i)[^/\\\\\\p{Cntrl}]{1,250}\\.(mp4|mov|mkv|avi|webm|m4v)"))
            throw new IllegalArgumentException("无效的视频文件名或格式");
        return name;
    }

    /** 限时探测本地容器中的真实视频流，禁止网络协议和外部播放列表。 */
    public void probe(Path file) throws Exception {
        Process process = new ProcessBuilder(ffprobe, "-v", "error", "-protocol_whitelist", "file",
                "-format_whitelist", "mov,mp4,m4a,3gp,3g2,mj2,avi,matroska,webm",
                "-select_streams", "V:0", "-show_entries", "stream=width,height",
                "-of", "csv=p=0", file.toString()).redirectError(ProcessBuilder.Redirect.DISCARD).start();
        try {
            if (!process.waitFor(30, TimeUnit.SECONDS) || process.exitValue() != 0
                    || !String.valueOf(process.inputReader().readLine()).matches("[1-9][0-9]*,[1-9][0-9]*.*"))
                throw new IllegalArgumentException("视频无效或无法读取视频流");
        } finally {
            process.destroyForcibly();
        }
    }

    /** 保存已完成的视频。 */
    public MediaFile save(long user, String name, String key, long size, String hash) {
        return media.save(user, name, key, size, hash);
    }

    /** 验证视频归属并返回元数据。 */
    public MediaFile requireOwnedMedia(long id, long user) {
        return media.find(id, user);
    }
}
