package cn.edu.sar.persistence.clue;

import static cn.edu.sar.persistence.RescueJdbcValues.instant;
import static cn.edu.sar.persistence.RescueJdbcValues.utc;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ClueFollowRepository {
    public record Key(long clueId, long userId) {}
    public record Follow(Key key, Instant createdAt) {}

    private final JdbcClient jdbc;

    public ClueFollowRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Optional<Follow> find(Key key) {
        return jdbc.sql("SELECT * FROM clue_follow WHERE clue_id = ? AND user_id = ?")
            .params(key.clueId(), key.userId()).query(ClueFollowRepository::map).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Follow> lock(Key key) {
        return jdbc.sql("SELECT * FROM clue_follow WHERE clue_id = ? AND user_id = ? FOR UPDATE")
            .params(key.clueId(), key.userId()).query(ClueFollowRepository::map).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Follow> lockInOrder(Collection<Key> keys) {
        return keys.stream().distinct()
            .sorted(Comparator.comparingLong(Key::clueId).thenComparingLong(Key::userId))
            .map(this::lock).flatMap(Optional::stream).toList();
    }

    public List<Long> findFollowersAsOf(long clueId, Instant occurredAt) {
        return jdbc.sql("SELECT user_id FROM clue_follow WHERE clue_id = ? AND created_at <= ? ORDER BY user_id")
            .params(clueId, utc(occurredAt)).query(Long.class).list();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(Key key, Instant now) {
        jdbc.sql("INSERT INTO clue_follow (clue_id, user_id, created_at) VALUES (?, ?, ?)")
            .params(key.clueId(), key.userId(), utc(now)).update();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public boolean delete(Key key) {
        return jdbc.sql("DELETE FROM clue_follow WHERE clue_id = ? AND user_id = ?")
            .params(key.clueId(), key.userId()).update() == 1;
    }

    private static Follow map(ResultSet row, int i) throws SQLException {
        return new Follow(new Key(row.getLong("clue_id"), row.getLong("user_id")), instant(row, "created_at"));
    }
}
