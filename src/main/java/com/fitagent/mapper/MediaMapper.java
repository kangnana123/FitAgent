package com.fitagent.mapper;

import com.fitagent.model.MediaFile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

@Repository
public class MediaMapper {
    private final JdbcTemplate db;

    /** 注入 PostgreSQL 访问模板。 */
    public MediaMapper(JdbcTemplate db) {
        this.db = db;
    }

    /** 保存私有视频，仅返回展示所需的元数据。 */
    public MediaFile save(long user, String name, String key, long size, String hash) {
        long id = db.queryForObject("""
                INSERT INTO media_files(user_id, filename, object_key, size_bytes, md5)
                VALUES (?, ?, ?, ?, ?) RETURNING id
                """, Long.class, user, name, key, size, hash);
        return new MediaFile(id, name, size, hash);
    }

    /** 按用户隔离查询已完成视频。 */
    public MediaFile find(long id, long user) {
        return db.query("SELECT filename, size_bytes, md5 FROM media_files WHERE id=? AND user_id=?",
                (rs, i) -> new MediaFile(id, rs.getString(1), rs.getLong(2), rs.getString(3)),
                id, user).stream().findFirst().orElseThrow();
    }
}
