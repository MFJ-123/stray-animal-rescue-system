package cn.edu.sar.persistence.clue;

import static cn.edu.sar.persistence.RescueJdbcValues.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ClueReviewRepository {
    public record Review(long id, long clueId, long actorId, String action, String reason, Instant createdAt,
                         Long replacesId, Long relatedTaskId) {}

    private final JdbcClient jdbc;

    public ClueReviewRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Optional<Review> find(long id) {
        return jdbc.sql("SELECT * FROM clue_review WHERE id = ?")
            .param(id).query(ClueReviewRepository::map).optional();
    }

    public List<Review> findByClue(long clueId) {
        return jdbc.sql("SELECT * FROM clue_review WHERE clue_id = ? ORDER BY created_at, id")
            .param(clueId).query(ClueReviewRepository::map).list();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Review> lock(long id) {
        return jdbc.sql("SELECT * FROM clue_review WHERE id = ? FOR UPDATE")
            .param(id).query(ClueReviewRepository::map).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long append(long clueId, long actorId, String action, String reason, Instant now,
                       Long replacesId, Long relatedTaskId) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
            INSERT INTO clue_review (clue_id, actor_id, action, reason, created_at, replaces_id, related_task_id)
            VALUES (?, ?, ?, ?, ?, ?, ?)
            """).params(clueId, actorId, action, reason, utc(now), replacesId, relatedTaskId).update(key, "id");
        return generatedId(key);
    }

    private static Review map(ResultSet row, int i) throws SQLException {
        return new Review(row.getLong("id"), row.getLong("clue_id"), row.getLong("actor_id"),
            row.getString("action"), row.getString("reason"), instant(row, "created_at"),
            row.getObject("replaces_id", Long.class), row.getObject("related_task_id", Long.class));
    }
}
