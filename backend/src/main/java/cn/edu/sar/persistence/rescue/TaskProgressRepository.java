package cn.edu.sar.persistence.rescue;

import static cn.edu.sar.persistence.RescueJdbcValues.*;

import cn.edu.sar.common.api.BusinessException;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class TaskProgressRepository {
    public record Entry(long taskId, long actorId, String kind, String detail, boolean confirmed, String publicNote,
                        String resultKind, String missingReason, List<Long> animalIds, List<Long> recipientIds,
                        Long replacesId, Long resultEntryId, Long previousOwnerId, Long nextOwnerId,
                        Long taskVersionBefore, Instant createdAt) {}
    public record Progress(long id, Entry entry) {}

    private static final TypeReference<List<String>> IDS = new TypeReference<>() {};
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public TaskProgressRepository(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Optional<Progress> find(long id) {
        return jdbc.sql("SELECT * FROM task_progress WHERE id = ?").param(id).query(this::map).optional();
    }

    public List<Progress> findHistory(long taskId) {
        return jdbc.sql("SELECT * FROM task_progress WHERE task_id = ? ORDER BY created_at, id")
            .param(taskId).query(this::map).list();
    }

    public Optional<Progress> findLatestResult(long taskId) {
        return jdbc.sql("""
            SELECT * FROM task_progress WHERE task_id = ? AND kind = 'RESULT_SUBMITTED'
            ORDER BY id DESC LIMIT 1
            """).param(taskId).query(this::map).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Progress> lock(long id) {
        return jdbc.sql("SELECT * FROM task_progress WHERE id = ? FOR UPDATE").param(id).query(this::map).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Progress> lockInOrder(Collection<Long> ids) {
        return ids.stream().distinct().sorted().map(this::lock).flatMap(Optional::stream).toList();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long append(Entry entry) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
            INSERT INTO task_progress (task_id, actor_id, kind, detail, confirmed, public_note, result_kind,
                missing_reason, animal_ids_snapshot, recipient_ids_snapshot, replaces_id, result_entry_id,
                previous_owner_id, next_owner_id, task_version_before, created_at)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """).params(entry.taskId(), entry.actorId(), entry.kind(), entry.detail(), entry.confirmed(), entry.publicNote(),
                entry.resultKind(), entry.missingReason(), encodeIds(entry.animalIds()), encodeIds(entry.recipientIds()),
                entry.replacesId(), entry.resultEntryId(), entry.previousOwnerId(), entry.nextOwnerId(),
                entry.taskVersionBefore(), utc(entry.createdAt())).update(key, "id");
        return generatedId(key);
    }

    /** The caller protects this child update with the parent task lock and version check. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void confirmObservation(long taskId, long progressId, String publicNote) {
        int changed = jdbc.sql("""
            UPDATE task_progress SET confirmed = TRUE, public_note = ?
            WHERE id = ? AND task_id = ? AND kind = 'OBSERVATION' AND confirmed = FALSE
            """).params(publicNote, progressId, taskId).update();
        if (changed != 1) throw new BusinessException(HttpStatus.CONFLICT, "STATE_CONFLICT", "进度已确认或不再可确认");
    }

    private String encodeIds(List<Long> ids) {
        if (ids == null) return null;
        try {
            return json.writeValueAsString(ids.stream().distinct().sorted().map(String::valueOf).toList());
        } catch (JsonProcessingException failure) {
            throw new IllegalArgumentException("Could not encode task snapshot IDs", failure);
        }
    }

    private List<Long> decodeIds(String value) throws SQLException {
        if (value == null) return null;
        try {
            return json.readValue(value, IDS).stream().map(Long::valueOf).toList();
        } catch (JsonProcessingException | NumberFormatException failure) {
            throw new SQLException("Invalid task snapshot IDs", failure);
        }
    }

    private Progress map(ResultSet row, int i) throws SQLException {
        return new Progress(row.getLong("id"), new Entry(row.getLong("task_id"), row.getLong("actor_id"),
            row.getString("kind"), row.getString("detail"), row.getBoolean("confirmed"), row.getString("public_note"),
            row.getString("result_kind"), row.getString("missing_reason"), decodeIds(row.getString("animal_ids_snapshot")),
            decodeIds(row.getString("recipient_ids_snapshot")), row.getObject("replaces_id", Long.class),
            row.getObject("result_entry_id", Long.class), row.getObject("previous_owner_id", Long.class),
            row.getObject("next_owner_id", Long.class), row.getObject("task_version_before", Long.class),
            instant(row, "created_at")));
    }
}
