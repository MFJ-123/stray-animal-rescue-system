package cn.edu.sar.persistence.rescue;

import static cn.edu.sar.persistence.RescueJdbcValues.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ParticipantRepository {
    public enum State { PENDING, ACTIVE, WITHDRAWN, EXITED, CLOSED, ENDED }

    public record Participant(long id, long taskId, long userId, State state, long version,
                              Instant createdAt, Instant endedAt, String reason, Long activeUserId) {}

    private final JdbcClient jdbc;

    public ParticipantRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Optional<Participant> find(long id) {
        return jdbc.sql("SELECT * FROM participant WHERE id = ?")
            .param(id).query(ParticipantRepository::map).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Participant> lock(long id) {
        return jdbc.sql("SELECT * FROM participant WHERE id = ? FOR UPDATE")
            .param(id).query(ParticipantRepository::map).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Participant> lockInOrder(Collection<Long> ids) {
        return ids.stream().distinct().sorted().map(this::lock).flatMap(Optional::stream).toList();
    }

    public Optional<Participant> findActiveRegistration(long taskId, long userId) {
        return jdbc.sql("SELECT * FROM participant WHERE task_id = ? AND active_user_id = ?")
            .params(taskId, userId).query(ParticipantRepository::map).optional();
    }

    public List<Participant> findActiveRegistrations(long taskId) {
        return jdbc.sql("""
            SELECT * FROM participant WHERE task_id = ? AND state IN ('PENDING', 'ACTIVE') ORDER BY id
            """).param(taskId).query(ParticipantRepository::map).list();
    }

    public List<Participant> findHistory(long taskId) {
        return jdbc.sql("SELECT * FROM participant WHERE task_id = ? ORDER BY id")
            .param(taskId).query(ParticipantRepository::map).list();
    }

    /** Call under the task lock when enforcing its collaborator limit. */
    public long countConfirmed(long taskId) {
        return jdbc.sql("SELECT COUNT(*) FROM participant WHERE task_id = ? AND state = 'ACTIVE'")
            .param(taskId).query(Long.class).single();
    }

    public List<Long> findCollaborationResponsibilities(long userId) {
        return jdbc.sql("""
            SELECT p.task_id FROM participant p JOIN rescue_task t ON t.id = p.task_id
            WHERE p.user_id = ? AND p.state = 'ACTIVE' AND t.open_clue_id IS NOT NULL ORDER BY p.task_id
            """).param(userId).query(Long.class).list();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long insert(long taskId, long userId, Instant now) {
        var key = new GeneratedKeyHolder();
        try {
            jdbc.sql("INSERT INTO participant (task_id, user_id, state, created_at) VALUES (?, ?, 'PENDING', ?)")
                .params(taskId, userId, utc(now)).update(key, "id");
        } catch (DuplicateKeyException failure) {
            throw registrationConflict(failure);
        }
        return generatedId(key);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long updateState(long id, long expectedVersion, State expectedState, State state, String reason, Instant now) {
        requireExpectedVersion(expectedVersion);
        Instant endedAt = state == State.ACTIVE || state == State.PENDING ? null : now;
        int changed;
        try {
            changed = jdbc.sql("""
                UPDATE participant SET state = ?, reason = ?, ended_at = ?, version = version + 1
                WHERE id = ? AND version = ? AND state = ?
                """).params(state.name(), reason, utc(endedAt), id, expectedVersion, expectedState.name()).update();
        } catch (DuplicateKeyException failure) {
            throw registrationConflict(failure);
        }
        requireUpdated(changed, expectedVersion, () -> lock(id).map(row -> new Current(row.version(), row.state().name())));
        return expectedVersion + 1;
    }

    private static RuntimeException registrationConflict(DuplicateKeyException failure) {
        return uniqueConflict(failure, "uq_participant_active_user", "ACTIVE_PARTICIPATION_EXISTS", "该志愿者已有有效报名");
    }

    private static Participant map(ResultSet row, int i) throws SQLException {
        return new Participant(row.getLong("id"), row.getLong("task_id"), row.getLong("user_id"),
            State.valueOf(row.getString("state")), row.getLong("version"), instant(row, "created_at"),
            instant(row, "ended_at"), row.getString("reason"), row.getObject("active_user_id", Long.class));
    }
}
