package cn.edu.sar.persistence.animalcare;

import cn.edu.sar.domain.animalcare.AnimalModels.Attachment;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class AttachmentRepository {
    private final JdbcTemplate jdbc;
    public AttachmentRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public JdbcTemplate jdbc() { return jdbc; }

    private final RowMapper<Attachment> mapper = (r, n) -> new Attachment(r.getString("id"), r.getString("owner_id"),
        r.getString("object_type"), r.getString("object_id"), r.getString("media_type"), r.getLong("size_bytes"),
        r.getString("public_key") != null, AnimalRepository.instant(r.getObject("created_at", LocalDateTime.class)));

    public long insert(long owner, String storageKey, long size, String mediaType, Instant now) {
        jdbc.update("INSERT INTO attachment(owner_id,storage_key,size_bytes,media_type,created_at) VALUES(?,?,?,?,?)",
            owner, storageKey, size, mediaType, AnimalRepository.at(now));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
    public Attachment find(long id, boolean lock) {
        return jdbc.query("SELECT * FROM attachment WHERE id=?" + (lock ? " FOR UPDATE" : ""), mapper, id)
            .stream().findFirst().orElse(null);
    }
    public String storageKey(long id) {
        return jdbc.query("SELECT storage_key FROM attachment WHERE id=?", (rs, n) -> rs.getString(1), id).stream().findFirst().orElse(null);
    }
    public String publicKey(long id) {
        return jdbc.query("SELECT public_key FROM attachment WHERE id=?", (rs, n) -> rs.getString(1), id).stream().findFirst().orElse(null);
    }
    public void bind(long id, String objectType, long objectId, Instant now) {
        jdbc.update("UPDATE attachment SET object_type=?,object_id=?,bound_at=? WHERE id=?", objectType, objectId, AnimalRepository.at(now), id);
    }
    public int bindMany(List<Long> ids, long owner, String objectType, long objectId, Instant now) {
        if (ids.isEmpty()) return 0;
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.size(), "?"));
        var args = new java.util.ArrayList<Object>();
        args.add(objectType); args.add(objectId); args.add(AnimalRepository.at(now));
        args.addAll(ids); args.add(owner);
        return jdbc.update("UPDATE attachment SET object_type=?,object_id=?,bound_at=? WHERE id IN (" + placeholders
            + ") AND owner_id=? AND object_type IS NULL", args.toArray());
    }
    public void setPublicKey(long id, String key) {
        jdbc.update("UPDATE attachment SET public_key=? WHERE id=?", key, id);
    }
    public List<Attachment> byObject(String objectType, long objectId) {
        return jdbc.query("SELECT * FROM attachment WHERE object_type=? AND object_id=? ORDER BY id", mapper, objectType, objectId);
    }
    public List<long[]> unboundBefore(Instant cutoff) {
        return jdbc.query("SELECT id FROM attachment WHERE object_type IS NULL AND created_at<?",
            (rs, n) -> new long[]{rs.getLong(1)}, AnimalRepository.at(cutoff));
    }
    public void delete(long id) {
        jdbc.update("DELETE FROM attachment WHERE id=?", id);
    }
}
