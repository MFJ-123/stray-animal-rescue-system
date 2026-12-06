package cn.edu.sar.persistence.rescue;

import static cn.edu.sar.persistence.RescueJdbcValues.*;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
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
public class RescueTaskRepository {
    public enum State { OPEN, CLAIMED, IN_PROGRESS, PENDING_ACCEPTANCE, COMPLETED, CANCELLED }

    public record Task(long id, long clueId, Long ownerId, State state, int collaboratorLimit, String actionArea,
                       String actionDetail, String priority, String resultKind, long version, Instant createdAt,
                       Instant updatedAt, Instant openSince, Instant remindedAt, Instant completedAt, Long openClueId) {}
    public record NewTask(long clueId, Long ownerId, int collaboratorLimit, String actionArea, String actionDetail,
                          String priority) {}
    public record StateChange(State state, Long ownerId, String resultKind, Instant openSince, Instant completedAt) {}
    public record OpenTask(long taskId, long clueId, Long ownerId, State state, long version) {}
    public record ReminderCandidate(long taskId, long clueId) {}
    public record TaskPage(List<Task> items, long total) {}

    private final JdbcClient jdbc;

    public RescueTaskRepository(JdbcClient jdbc) { this.jdbc = jdbc; }

    public Optional<Task> find(long id) {
        return jdbc.sql("SELECT * FROM rescue_task WHERE id = ?").param(id).query(RescueTaskRepository::map).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Task> lock(long id) {
        return jdbc.sql("SELECT * FROM rescue_task WHERE id = ? FOR UPDATE")
            .param(id).query(RescueTaskRepository::map).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Task> lockInOrder(Collection<Long> ids) {
        return ids.stream().distinct().sorted().map(this::lock).flatMap(Optional::stream).toList();
    }

    public Optional<OpenTask> findOpenByClue(long clueId) {
        return jdbc.sql("""
            SELECT id, clue_id, owner_id, state, version FROM rescue_task WHERE open_clue_id = ?
            """).param(clueId).query(RescueTaskRepository::mapOpen).optional();
    }

    public List<OpenTask> findOpenByAnimal(long animalId) {
        return jdbc.sql("""
            SELECT t.id, t.clue_id, t.owner_id, t.state, t.version
            FROM task_animal a JOIN rescue_task t ON t.id = a.task_id
            WHERE a.animal_id = ? AND t.open_clue_id IS NOT NULL
            ORDER BY t.id
            """).param(animalId).query(RescueTaskRepository::mapOpen).list();
    }

    /** Call after acquiring the current or proposed owner's account lock when enforcing the quota. */
    public long countOpenOwnedBy(long ownerId) {
        return jdbc.sql("""
            SELECT COUNT(*) FROM rescue_task
            WHERE owner_id = ? AND state IN ('OPEN', 'CLAIMED', 'IN_PROGRESS', 'PENDING_ACCEPTANCE')
            """).param(ownerId).query(Long.class).single();
    }

    public List<Long> findOwnedResponsibilities(long ownerId) {
        return jdbc.sql("""
            SELECT id FROM rescue_task WHERE owner_id = ? AND open_clue_id IS NOT NULL ORDER BY id
            """).param(ownerId).query(Long.class).list();
    }

    public TaskPage list(String scope, long actorId, State state, String priority,
                         List<Long> clueIds, boolean latest, int page, int size) {
        StringBuilder where = new StringBuilder(" FROM rescue_task t WHERE 1=1");
        var args = new java.util.ArrayList<Object>();
        switch (scope) {
            case "available" -> where.append("""
                 AND (t.state = 'OPEN' OR (t.state IN ('CLAIMED','IN_PROGRESS') AND t.collaborator_limit > 0))
                """);
            case "mine" -> {
                where.append(" AND (t.owner_id = ? OR EXISTS (SELECT 1 FROM participant p WHERE p.task_id=t.id AND p.user_id=?))");
                args.add(actorId);
                args.add(actorId);
            }
            case "admin" -> { }
            default -> throw new IllegalArgumentException("Unknown task scope");
        }
        if (state != null) { where.append(" AND t.state = ?"); args.add(state.name()); }
        if (priority != null) { where.append(" AND t.priority = ?"); args.add(priority); }
        if (clueIds != null) {
            if (clueIds.isEmpty()) return new TaskPage(List.of(), 0);
            where.append(" AND t.clue_id IN (").append(String.join(",", java.util.Collections.nCopies(clueIds.size(), "?"))).append(")");
            args.addAll(clueIds);
        }
        long total = jdbc.sql("SELECT COUNT(*)" + where).params(args).query(Long.class).single();
        args.add(size);
        args.add((long) (page - 1) * size);
        String order = latest ? "t.updated_at DESC, t.id DESC" : "t.priority ASC, t.created_at DESC, t.id DESC";
        return new TaskPage(jdbc.sql("SELECT t.*" + where + " ORDER BY " + order + " LIMIT ? OFFSET ?")
            .params(args).query(RescueTaskRepository::map).list(), total);
    }

    public List<ReminderCandidate> findReminderCandidates(Instant now, int limit) {
        if (limit < 1) throw new IllegalArgumentException("Reminder batch size must be positive");
        return jdbc.sql("""
            SELECT id, clue_id FROM rescue_task
            WHERE state = 'OPEN' AND reminded_at IS NULL AND open_since <= ?
            ORDER BY open_since, id LIMIT ?
            """).params(utc(now.minus(Duration.ofHours(24))), limit)
            .query((row, i) -> new ReminderCandidate(row.getLong("id"), row.getLong("clue_id"))).list();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long insert(NewTask task, Instant now) {
        var key = new GeneratedKeyHolder();
        State state = task.ownerId() == null ? State.OPEN : State.CLAIMED;
        try {
            jdbc.sql("""
                INSERT INTO rescue_task (clue_id, owner_id, state, collaborator_limit, action_area, action_detail,
                                         priority, created_at, updated_at, open_since)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                """).params(task.clueId(), task.ownerId(), state.name(), task.collaboratorLimit(), task.actionArea(),
                    task.actionDetail(), task.priority(), utc(now), utc(now), state == State.OPEN ? utc(now) : null)
                .update(key, "id");
        } catch (DuplicateKeyException failure) {
            throw openClueConflict(failure);
        }
        return generatedId(key);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long updateState(long id, long expectedVersion, State expectedState, StateChange change, Instant now) {
        requireExpectedVersion(expectedVersion);
        int changed;
        try {
            changed = jdbc.sql("""
                UPDATE rescue_task
                SET state = ?, owner_id = ?, result_kind = ?, open_since = ?, completed_at = ?,
                    updated_at = ?, version = version + 1
                WHERE id = ? AND version = ? AND state = ?
                """).params(change.state().name(), change.ownerId(), change.resultKind(), utc(change.openSince()),
                    utc(change.completedAt()), utc(now), id, expectedVersion, expectedState.name()).update();
        } catch (DuplicateKeyException failure) {
            throw openClueConflict(failure);
        }
        return requireChange(id, expectedVersion, changed);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long updatePriority(long id, long expectedVersion, State expectedState, String priority, Instant now) {
        requireExpectedVersion(expectedVersion);
        int changed = jdbc.sql("""
            UPDATE rescue_task SET priority = ?, updated_at = ?, version = version + 1
            WHERE id = ? AND version = ? AND state = ?
            """).params(priority, utc(now), id, expectedVersion, expectedState.name()).update();
        return requireChange(id, expectedVersion, changed);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long advanceVersion(long id, long expectedVersion, State expectedState, Instant now) {
        requireExpectedVersion(expectedVersion);
        int changed = jdbc.sql("""
            UPDATE rescue_task SET updated_at = ?, version = version + 1
            WHERE id = ? AND version = ? AND state = ?
            """).params(utc(now), id, expectedVersion, expectedState.name()).update();
        return requireChange(id, expectedVersion, changed);
    }

    /** Conditional reminder bookkeeping under the task lock, without a front-end version change. */
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean markRemindedIfDue(long id, Instant now) {
        return jdbc.sql("""
            UPDATE rescue_task SET reminded_at = ?
            WHERE id = ? AND state = 'OPEN' AND reminded_at IS NULL AND open_since <= ?
            """).params(utc(now), id, utc(now.minus(Duration.ofHours(24)))).update() == 1;
    }

    private long requireChange(long id, long expectedVersion, int changed) {
        requireUpdated(changed, expectedVersion, () -> lock(id).map(row -> new Current(row.version(), row.state().name())));
        return expectedVersion + 1;
    }

    private static RuntimeException openClueConflict(DuplicateKeyException failure) {
        return uniqueConflict(failure, "uq_rescue_task_open_clue", "CLUE_HAS_OPEN_TASK", "该主线索已有未结救助任务");
    }

    private static OpenTask mapOpen(ResultSet row, int i) throws SQLException {
        return new OpenTask(row.getLong("id"), row.getLong("clue_id"), row.getObject("owner_id", Long.class),
            State.valueOf(row.getString("state")), row.getLong("version"));
    }

    private static Task map(ResultSet row, int i) throws SQLException {
        return new Task(row.getLong("id"), row.getLong("clue_id"), row.getObject("owner_id", Long.class),
            State.valueOf(row.getString("state")), row.getInt("collaborator_limit"), row.getString("action_area"),
            row.getString("action_detail"), row.getString("priority"), row.getString("result_kind"),
            row.getLong("version"), instant(row, "created_at"), instant(row, "updated_at"),
            instant(row, "open_since"), instant(row, "reminded_at"), instant(row, "completed_at"),
            row.getObject("open_clue_id", Long.class));
    }
}
