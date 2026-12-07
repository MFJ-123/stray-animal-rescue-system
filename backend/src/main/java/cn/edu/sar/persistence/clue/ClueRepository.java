package cn.edu.sar.persistence.clue;

import cn.edu.sar.domain.operations.VisibilityFacts;
import static cn.edu.sar.persistence.RescueJdbcValues.*;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
public class ClueRepository implements VisibilityFacts {
    public enum State { PENDING_REVIEW, NEEDS_INFO, VERIFIED, PROCESSING, CLOSED, MERGED, WITHDRAWN, REJECTED }
    public enum PublicSort { PUBLISHED, UPDATED }

    public record Clue(long id, long reporterId, long typeId, Long masterId, String region, String detailLocation,
                       Instant foundAt, String description, State state, String outcome, String publicSummary,
                       String priority, long version, Instant createdAt, Instant updatedAt, Instant publishedAt,
                       Instant closedAt) {}
    public record Details(long typeId, String region, String detailLocation, Instant foundAt, String description) {}
    public record StateChange(State state, Long masterId, String outcome, String publicSummary, String priority,
                              Instant publishedAt, Instant closedAt) {}
    public record PublicClue(long clueId, long typeId, String typeName, String region, State state, String publicSummary,
                             Instant publishedAt, Instant updatedAt, Set<String> publicFields) {}
    public record PublicFilter(String region, Long typeId, State state, String keyword, PublicSort sort,
                               int page, int pageSize) {}
    public record PublicPage(List<PublicClue> items, long total, int page, int pageSize) {}
    public record Candidate(long clueId, long typeId, String region, Instant foundAt, State state, long version) {}

    private static final String PUBLIC_FROM = """
        FROM clue c JOIN animal_type t ON t.id = c.type_id
        WHERE c.state IN ('VERIFIED', 'PROCESSING', 'CLOSED')
          AND c.report_hidden=FALSE AND c.published_at IS NOT NULL AND c.public_summary IS NOT NULL
          AND JSON_CONTAINS(c.public_fields, JSON_QUOTE('publicSummary'))
        """;

    private static final TypeReference<Set<String>> FIELD_NAMES = new TypeReference<>() {};
    private final JdbcClient jdbc;
    private final ObjectMapper json;

    public ClueRepository(JdbcClient jdbc, ObjectMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public boolean isPublic(String type, long id) {
        return "CLUE".equals(type) && findPublic(id).isPresent();
    }

    @Override
    public boolean hide(String type, long id, long reportId, String reason) {
        if (!"CLUE".equals(type)) return false;
        return jdbc.sql("UPDATE clue SET report_hidden=TRUE WHERE id=?").param(id).update() > 0
            || find(id).isPresent();
    }

    public Optional<Clue> find(long id) {
        return jdbc.sql("SELECT * FROM clue WHERE id = ?").param(id).query(ClueRepository::mapClue).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Clue> lock(long id) {
        return jdbc.sql("SELECT * FROM clue WHERE id = ? FOR UPDATE")
            .param(id).query(ClueRepository::mapClue).optional();
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Clue> lockInOrder(Collection<Long> ids) {
        return ids.stream().distinct().sorted().map(this::lock).flatMap(Optional::stream).toList();
    }

    public List<Long> findChildIds(long masterId) {
        return jdbc.sql("SELECT id FROM clue WHERE master_id = ? ORDER BY id").param(masterId).query(Long.class).list();
    }

    public List<Long> findIdsByRegion(String region) {
        return jdbc.sql("SELECT id FROM clue WHERE region = ? ORDER BY id").param(region).query(Long.class).list();
    }

    public record CluePage(List<Clue> items, long total) {}

    public CluePage list(Long reporterId, State state, int page, int size) {
        var where = new StringBuilder(" FROM clue WHERE 1=1");
        var args = new ArrayList<Object>();
        if (reporterId != null) { where.append(" AND reporter_id = ?"); args.add(reporterId); }
        if (state != null) { where.append(" AND state = ?"); args.add(state.name()); }
        long total = jdbc.sql("SELECT COUNT(*)" + where).params(args).query(Long.class).single();
        args.add(size);
        args.add((long) (page - 1) * size);
        return new CluePage(jdbc.sql("SELECT *" + where + " ORDER BY updated_at DESC, id DESC LIMIT ? OFFSET ?")
            .params(args).query(ClueRepository::mapClue).list(), total);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long insert(long reporterId, Details details, Instant now) {
        var key = new GeneratedKeyHolder();
        jdbc.sql("""
            INSERT INTO clue (reporter_id, type_id, region, detail_location, found_at, description,
                              state, created_at, updated_at)
            VALUES (?, ?, ?, ?, ?, ?, 'PENDING_REVIEW', ?, ?)
            """).params(reporterId, details.typeId(), details.region(), details.detailLocation(),
                utc(details.foundAt()), details.description(), utc(now), utc(now)).update(key, "id");
        return generatedId(key);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long updateDetails(long id, long expectedVersion, State expectedState, Details details, Instant now) {
        requireExpectedVersion(expectedVersion);
        int changed = jdbc.sql("""
            UPDATE clue
            SET type_id = ?, region = ?, detail_location = ?, found_at = ?, description = ?,
                updated_at = ?, version = version + 1
            WHERE id = ? AND version = ? AND state = ?
            """).params(details.typeId(), details.region(), details.detailLocation(), utc(details.foundAt()),
                details.description(), utc(now), id, expectedVersion, expectedState.name()).update();
        requireUpdated(changed, expectedVersion, () -> lock(id).map(row -> new Current(row.version(), row.state().name())));
        return expectedVersion + 1;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long updateState(long id, long expectedVersion, State expectedState, StateChange change, Instant now) {
        return updateState(id, expectedVersion, expectedState, change, null, now);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long updateState(long id, long expectedVersion, State expectedState, StateChange change,
                            Set<String> approvedFields, Instant now) {
        requireExpectedVersion(expectedVersion);
        int changed = jdbc.sql("""
            UPDATE clue
            SET state = ?, master_id = ?, outcome = ?, public_summary = ?, priority = ?, published_at = ?,
                closed_at = ?, updated_at = ?, public_fields = COALESCE(CAST(? AS JSON), public_fields),
                version = version + 1
            WHERE id = ? AND version = ? AND state = ?
            """).params(change.state().name(), change.masterId(), change.outcome(), change.publicSummary(),
                change.priority(), utc(change.publishedAt()), utc(change.closedAt()), utc(now), encode(approvedFields),
                id, expectedVersion, expectedState.name()).update();
        requireUpdated(changed, expectedVersion, () -> lock(id).map(row -> new Current(row.version(), row.state().name())));
        return expectedVersion + 1;
    }

    public Optional<PublicClue> findPublic(long id) {
        return jdbc.sql(publicSelect() + PUBLIC_FROM + " AND c.id = ?")
            .param(id).query(this::mapPublic).optional();
    }

    public PublicPage findPublic(PublicFilter filter) {
        if (filter.page() < 1 || filter.pageSize() < 1 || filter.pageSize() > 50) {
            throw new IllegalArgumentException("Invalid public clue pagination");
        }
        var where = new StringBuilder(PUBLIC_FROM);
        var params = new ArrayList<Object>();
        if (filter.region() != null) {
            where.append(" AND JSON_CONTAINS(c.public_fields, JSON_QUOTE('region')) AND c.region = ?");
            params.add(filter.region());
        }
        if (filter.typeId() != null) {
            where.append(" AND JSON_CONTAINS(c.public_fields, JSON_QUOTE('typeId')) AND c.type_id = ?");
            params.add(filter.typeId());
        }
        if (filter.state() != null) {
            where.append(" AND JSON_CONTAINS(c.public_fields, JSON_QUOTE('state')) AND c.state = ?");
            params.add(filter.state().name());
        }
        if (filter.keyword() != null && !filter.keyword().isBlank()) {
            where.append(" AND LOCATE(?, c.public_summary) > 0");
            params.add(filter.keyword());
        }
        long total = jdbc.sql("SELECT COUNT(*) " + where).params(params).query(Long.class).single();
        String sortField = filter.sort() == PublicSort.UPDATED ? "updatedAt" : "publishedAt";
        String sortColumn = filter.sort() == PublicSort.UPDATED ? "c.updated_at" : "c.published_at";
        String order = "CASE WHEN JSON_CONTAINS(c.public_fields, JSON_QUOTE('" + sortField
            + "')) THEN " + sortColumn + " END";
        params.add(filter.pageSize());
        params.add((long) (filter.page() - 1) * filter.pageSize());
        var items = jdbc.sql(publicSelect() + where + " ORDER BY " + order + " DESC, c.id DESC LIMIT ? OFFSET ?")
            .params(params).query(this::mapPublic).list();
        return new PublicPage(items, total, filter.page(), filter.pageSize());
    }

    public List<Candidate> findCandidates(Clue source, int limit) {
        if (limit < 1 || limit > 50) throw new IllegalArgumentException("Invalid candidate limit");
        return jdbc.sql("""
            SELECT id, type_id, region, found_at, state, version
            FROM clue
            WHERE region = ? AND found_at BETWEEN ? AND ? AND id <> ?
              AND master_id IS NULL AND state IN ('VERIFIED', 'PROCESSING')
            ORDER BY found_at, id LIMIT ?
            """).params(source.region(), utc(source.foundAt().minus(Duration.ofHours(24))),
                utc(source.foundAt().plus(Duration.ofHours(24))), source.id(), limit)
            .query((row, i) -> new Candidate(row.getLong("id"), row.getLong("type_id"), row.getString("region"),
                instant(row, "found_at"), State.valueOf(row.getString("state")), row.getLong("version"))).list();
    }

    private static String publicSelect() {
        return """
            SELECT c.id, c.type_id, t.name AS type_name, c.region, c.state, c.public_summary,
                   c.published_at, c.updated_at, c.public_fields
            """;
    }

    private PublicClue mapPublic(ResultSet row, int i) throws SQLException {
        try {
            return new PublicClue(row.getLong("id"), row.getLong("type_id"), row.getString("type_name"),
                row.getString("region"), State.valueOf(row.getString("state")), row.getString("public_summary"),
                instant(row, "published_at"), instant(row, "updated_at"),
                json.readValue(row.getString("public_fields"), FIELD_NAMES));
        } catch (JsonProcessingException invalid) {
            throw new SQLException("Invalid clue publication fields", invalid);
        }
    }

    private String encode(Set<String> fields) {
        if (fields == null) return null;
        try {
            return json.writeValueAsString(fields.stream().sorted().toList());
        } catch (JsonProcessingException invalid) {
            throw new IllegalArgumentException("Invalid clue publication fields", invalid);
        }
    }

    private static Clue mapClue(ResultSet row, int i) throws SQLException {
        return new Clue(row.getLong("id"), row.getLong("reporter_id"), row.getLong("type_id"),
            row.getObject("master_id", Long.class), row.getString("region"), row.getString("detail_location"),
            instant(row, "found_at"), row.getString("description"), State.valueOf(row.getString("state")),
            row.getString("outcome"), row.getString("public_summary"), row.getString("priority"),
            row.getLong("version"), instant(row, "created_at"), instant(row, "updated_at"),
            instant(row, "published_at"), instant(row, "closed_at"));
    }
}
