package com.fitagent.service.rag;

import com.fitagent.config.RagConfig;
import com.fitagent.mapper.RagDocumentMapper;
import com.fitagent.model.Rag.Document;
import com.fitagent.model.Rag.Page;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.stream.Collectors;

import static java.nio.charset.StandardCharsets.UTF_8;

@Service
public class RagDocumentService {
    private final DocumentParser parser;
    private final TextSplitter splitter;
    private final RagDocumentMapper documents;
    private final RagConfig config;

    /** 注入解析、切片和持久化组件。 */
    public RagDocumentService(DocumentParser parser, TextSplitter splitter, RagDocumentMapper documents, RagConfig config) {
        this.parser = parser;
        this.splitter = splitter;
        this.documents = documents;
        this.config = config;
    }

    /** 按解析后的正文去重，事务提交后由后台任务建立索引。 */
    public long upload(long user, MultipartFile file) throws IOException {
        if (file.getSize() > 5L * 1024 * 1024) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE, "文件超过 5 MB，请拆分后上传");
        }
        if (file.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "不能上传空文件");
        String name = file.getOriginalFilename();
        if (name == null) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "缺少文件名");
        name = name.substring(Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\')) + 1).strip();
        var pages = parser.parse(name, file.getBytes());
        String text = pages.stream().map(Page::text).collect(Collectors.joining("\n\n"));
        Long id = documents.insert(user, name, hash(text), text, splitter.split(pages), config.activeModel());
        if (id == null) throw new ResponseStatusException(HttpStatus.CONFLICT, "相同内容的文档已经上传");
        return id;
    }

    /** 计算归一化正文的内容指纹。 */
    private String hash(String text) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(text.getBytes(UTF_8)));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** 返回当前账号的文档摘要。 */
    public List<Document> list(long user) {
        return documents.list(user);
    }

    /** 读取当前账号的文档正文。 */
    public Document find(long user, long id) {
        return documents.find(user, id).orElseThrow(this::missing);
    }

    /** 删除文档并安排 ES 清理。 */
    public void delete(long user, long id) {
        if (!documents.delete(user, id)) throw missing();
    }

    /** 重新排队该账号的失败任务。 */
    public void retry(long user, long id) {
        if (!documents.retry(user, id)) throw missing();
    }

    /** 对不存在和无访问权限的文档统一返回 404。 */
    private ResponseStatusException missing() {
        return new ResponseStatusException(HttpStatus.NOT_FOUND, "文档不存在");
    }
}
