package cn.edu.sar.persistence.animalcare;

import cn.edu.sar.domain.operations.VisibilityFacts;
import cn.edu.sar.domain.animalcare.AnimalModels.*;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

@Repository
public class AnimalRepository implements VisibilityFacts {
    public static final String BASE = "SELECT a.*,t.code AS type_code,t.name AS type_name,k.nickname AS keeper_name "
        + "FROM animal a JOIN animal_type t ON t.id=a.type_id LEFT JOIN account k ON k.id=a.keeper_id ";
    private final JdbcTemplate jdbc;
    public AnimalRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public JdbcTemplate jdbc() { return jdbc; }

    public static LocalDateTime at(Instant value) { return LocalDateTime.ofInstant(value, ZoneOffset.UTC); }
    public static Instant instant(LocalDateTime value) { return value == null ? null : value.toInstant(ZoneOffset.UTC); }
    public static String code(long id) { return String.format("A%06d", id); }

    private final RowMapper<Animal> animals = (r, n) -> new Animal(
        r.getLong("id"), code(r.getLong("id")), r.getLong("type_id"), r.getString("type_code"), r.getString("type_name"),
        (Long) r.getObject("keeper_id", Long.class), r.getString("keeper_name"), r.getString("name"), r.getString("sex"),
        r.getObject("birth_date") == null ? null : r.getDate("birth_date").toLocalDate().toString(),
        r.getString("age_estimate"), r.getString("traits"), r.getString("source"), r.getString("state"),
        r.getBoolean("death_pending"), r.getBoolean("death_confirmed"), r.getLong("version"),
        instant(r.getObject("created_at", LocalDateTime.class)), instant(r.getObject("updated_at", LocalDateTime.class)),
        instant(r.getObject("archived_at", LocalDateTime.class)), r.getString("archive_reason"), null);

    public List<AnimalType> types() {
        return jdbc.query("SELECT id,code,name FROM animal_type WHERE active=TRUE ORDER BY id",
            (r, n) -> new AnimalType(r.getString("id"), r.getString("code"), r.getString("name")));
    }
    public List<KeeperOption> eligibleKeepers() {
        return jdbc.query("""
            SELECT a.id, a.nickname, a.volunteer_state='ACTIVE' AS volunteer
            FROM account a
            WHERE a.active=TRUE AND (a.volunteer_state='ACTIVE' OR EXISTS (
                SELECT 1 FROM role_grant g WHERE g.user_id=a.id AND g.role='RESCUE_ADMIN'
            ))
            ORDER BY a.id DESC
            """, (r, n) -> new KeeperOption(r.getString("id"), r.getString("nickname"), r.getBoolean("volunteer")));
    }

    public AnimalType type(long id) {
        return jdbc.query("SELECT id,code,name FROM animal_type WHERE id=? AND active=TRUE",
            (r, n) -> new AnimalType(r.getString("id"), r.getString("code"), r.getString("name")), id)
            .stream().findFirst().orElse(null);
    }
    public Animal find(long id, boolean lock) {
        return jdbc.query(BASE + "WHERE a.id=?" + (lock ? " FOR UPDATE OF a" : ""), animals, id).stream().findFirst().orElse(null);
    }
    public Publication publication(long animalId) {
        return jdbc.query("SELECT * FROM terms_version WHERE animal_id=? ORDER BY revision DESC LIMIT 1",
            (r, n) -> new Publication(r.getLong("id"), r.getLong("revision"), r.getString("content"), r.getString("traits"),
                r.getString("care_notes"), split(r.getString("public_photos")), instant(r.getObject("published_at", LocalDateTime.class))),
            animalId).stream().findFirst().orElse(null);
    }
    public Publication publicationByRevision(long animalId, long revision) {
        return jdbc.query("SELECT * FROM terms_version WHERE animal_id=? AND revision=?",
            (r, n) -> new Publication(r.getLong("id"), r.getLong("revision"), r.getString("content"), r.getString("traits"),
                r.getString("care_notes"), split(r.getString("public_photos")), instant(r.getObject("published_at", LocalDateTime.class))),
            animalId, revision).stream().findFirst().orElse(null);
    }
    private static List<String> split(String value) {
        if (value == null || value.isBlank()) return List.of();
        var result = new ArrayList<String>();
        for (String item : value.split(",")) if (!item.isBlank()) result.add(item.trim());
        return List.copyOf(result);
    }
    public long insertAnimal(long typeId, Long keeperId, String name, String sex, java.time.LocalDate birthDate,
                             String ageEstimate, String traits, String source, Instant now) {
        jdbc.update("INSERT INTO animal(type_id,keeper_id,name,sex,birth_date,age_estimate,traits,source,state,created_at,updated_at) "
                + "VALUES(?,?,?,?,?,?,?,?,'CARE',?,?)",
            typeId, keeperId, name, sex, birthDate == null ? null : java.sql.Date.valueOf(birthDate), ageEstimate, traits,
            source, at(now), at(now));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
    public void touch(long id, Instant now) {
        jdbc.update("UPDATE animal SET updated_at=? WHERE id=?", at(now), id);
    }
    public void updateKeeper(long id, long keeperId, Instant now) {
        jdbc.update("UPDATE animal SET keeper_id=?,version=version+1,updated_at=? WHERE id=?", keeperId, at(now), id);
    }
    public void updateState(long id, String state, Instant now) {
        jdbc.update("UPDATE animal SET state=?,version=version+1,updated_at=? WHERE id=?", state, at(now), id);
    }
    public void markDeathPending(long id, boolean pending, Instant now) {
        jdbc.update("UPDATE animal SET death_pending=?,updated_at=? WHERE id=?", pending, at(now), id);
    }
    public void confirmDeath(long id, Instant now) {
        jdbc.update("UPDATE animal SET death_confirmed=TRUE,death_pending=FALSE,version=version+1,updated_at=? WHERE id=?", at(now), id);
    }
    public void archive(long id, String reason, Instant now) {
        jdbc.update("UPDATE animal SET state='ARCHIVED',archived_at=?,archive_reason=?,version=version+1,updated_at=? WHERE id=?",
            at(now), reason, at(now), id);
    }
    public void insertPublication(long animalId, long revision, String terms, String traits, String careNotes,
                                  List<String> photos, long publisher, Instant now) {
        jdbc.update("INSERT INTO terms_version(animal_id,revision,content,traits,care_notes,public_photos,publisher_id,published_at) VALUES(?,?,?,?,?,?,?,?)",
            animalId, revision, terms, traits, careNotes, String.join(",", photos), publisher, at(now));
    }
    public long nextRevision(long animalId) {
        Long value = jdbc.queryForObject("SELECT COALESCE(MAX(revision),0)+1 FROM terms_version WHERE animal_id=?", Long.class, animalId);
        return value == null ? 1 : value;
    }

    public List<Animal> list(String state, Long typeId, String keyword, Long keeperId, int offset, int limit, boolean includeArchived) {
        var args = new ArrayList<Object>();
        String where = where(state, typeId, keyword, keeperId, includeArchived, args);
        args.add(limit); args.add(offset);
        return jdbc.query(BASE + where + " ORDER BY a.id DESC LIMIT ? OFFSET ?", animals, args.toArray());
    }
    public long count(String state, Long typeId, String keyword, Long keeperId, boolean includeArchived) {
        var args = new ArrayList<Object>();
        String where = where(state, typeId, keyword, keeperId, includeArchived, args);
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM animal a " + where, Long.class, args.toArray());
        return value == null ? 0 : value;
    }
    /** 公开列表与公开详情使用同一可见条件：可申请且未确认死亡。 */
    public void setPublicRegion(long id, String region) {
        jdbc.update("UPDATE animal SET public_region=? WHERE id=?", region, id);
    }

    public List<Animal> publicList(Long typeId, String keyword, int offset, int limit) {
        return publicList(typeId, keyword, null, null, "PUBLISHED", offset, limit);
    }

    public List<Animal> publicList(Long typeId, String keyword, String region, String state, String sort, int offset, int limit) {
        var args = new ArrayList<Object>();
        String where = publicWhere(typeId, keyword, region, state, args);
        String order = "UPDATED".equals(sort) ? "a.updated_at" :
            "(SELECT MAX(v.published_at) FROM terms_version v WHERE v.animal_id=a.id)";
        args.add(limit); args.add(offset);
        return jdbc.query(BASE + where + " ORDER BY " + order + " DESC, a.id DESC LIMIT ? OFFSET ?", animals, args.toArray());
    }
    public long publicCount(Long typeId, String keyword) {
        return publicCount(typeId, keyword, null, null);
    }
    public long publicCount(Long typeId, String keyword, String region, String state) {
        var args = new ArrayList<Object>();
        String where = publicWhere(typeId, keyword, region, state, args);
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM animal a " + where, Long.class, args.toArray());
        return value == null ? 0 : value;
    }
    public boolean reportHidden(long id) {
        return Boolean.TRUE.equals(jdbc.queryForObject(
            "SELECT EXISTS(SELECT 1 FROM animal WHERE id=? AND report_hidden=TRUE)", Boolean.class, id));
    }

    @Override
    public boolean isPublic(String type, long id) {
        if (!"ANIMAL".equals(type)) return false;
        String where = publicWhere(null, null, null, null, List.of());
        return Boolean.TRUE.equals(jdbc.queryForObject("SELECT EXISTS(SELECT 1 FROM animal a "
            + where + " AND a.id=?)", Boolean.class, id));
    }

    @Override
    public boolean hide(String type, long id, long reportId, String reason) {
        if (!"ANIMAL".equals(type)) return false;
        return jdbc.update("UPDATE animal SET report_hidden=TRUE WHERE id=?", id) > 0 || reportHidden(id);
    }

    private String publicWhere(Long typeId, String keyword, String region, String state, List<Object> args) {
        var sql = new StringBuilder("WHERE a.state='AVAILABLE' AND a.death_confirmed=FALSE AND a.report_hidden=FALSE ");
        if (state != null && !state.isBlank()) { sql.append("AND a.state=? "); args.add(state); }
        if (typeId != null) { sql.append("AND a.type_id=? "); args.add(typeId); }
        if (region != null && !region.isBlank()) {
            sql.append("""
                AND (a.public_region=? OR (a.public_region IS NULL AND EXISTS (
                    SELECT 1 FROM task_animal ta JOIN rescue_task t ON t.id=ta.task_id
                    JOIN clue c ON c.id=t.clue_id
                    WHERE ta.animal_id=a.id AND c.region=?
                    AND c.published_at IS NOT NULL AND c.report_hidden=FALSE
                    AND JSON_CONTAINS(c.public_fields, JSON_QUOTE('region'))
                )))
                """);
            args.add(region); args.add(region);
        }
        if (keyword != null && !keyword.isBlank()) {
            sql.append("AND (a.name LIKE ? OR a.traits LIKE ?) ");
            args.add("%" + keyword + "%"); args.add("%" + keyword + "%");
        }
        return sql.toString();
    }
    private String where(String state, Long typeId, String keyword, Long keeperId, boolean includeArchived, List<Object> args) {
        var sql = new StringBuilder("WHERE 1=1 ");
        if (!includeArchived) sql.append("AND a.state<>'ARCHIVED' ");
        if (state != null && !state.isBlank()) { sql.append("AND a.state=? "); args.add(state); }
        if (typeId != null) { sql.append("AND a.type_id=? "); args.add(typeId); }
        if (keeperId != null) { sql.append("AND a.keeper_id=? "); args.add(keeperId); }
        if (keyword != null && !keyword.isBlank()) { sql.append("AND (a.name LIKE ? OR a.traits LIKE ?) "); args.add("%" + keyword + "%"); args.add("%" + keyword + "%"); }
        return sql.toString();
    }

    public long insertCareLog(long animalId, long author, String date, String kind, String detail, String source,
                              Long replacesId, Instant now) {
        jdbc.update("INSERT INTO care_log(animal_id,author_id,occurred_on,kind,detail,source,replaces_id,created_at) VALUES(?,?,?,?,?,?,?,?)",
            animalId, author, java.sql.Date.valueOf(date), kind, detail, source, replacesId, at(now));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
    public CareLog careLog(long id, boolean lock) {
        return jdbc.query("SELECT c.*,a.nickname FROM care_log c JOIN account a ON a.id=c.author_id WHERE c.id=?" + (lock ? " FOR UPDATE" : ""),
            (r, n) -> new CareLog(r.getString("id"), r.getString("animal_id"), r.getString("author_id"), r.getString("nickname"),
                r.getDate("occurred_on").toLocalDate().toString(), r.getString("kind"), r.getString("detail"), r.getString("source"),
                r.getString("replaces_id"), instant(r.getObject("created_at", LocalDateTime.class))), id)
            .stream().findFirst().orElse(null);
    }
    public List<CareLog> careLogs(long animalId) {
        return jdbc.query("""
            SELECT c.*,a.nickname,
                (SELECT GROUP_CONCAT(f.id ORDER BY f.id) FROM attachment f
                 WHERE f.object_type='CARE_LOG' AND f.object_id=c.id) AS attachment_ids
            FROM care_log c JOIN account a ON a.id=c.author_id
            WHERE c.animal_id=? ORDER BY c.occurred_on,c.id
            """,
            (r, n) -> new CareLog(r.getString("id"), r.getString("animal_id"), r.getString("author_id"), r.getString("nickname"),
                r.getDate("occurred_on").toLocalDate().toString(), r.getString("kind"), r.getString("detail"), r.getString("source"),
                r.getString("replaces_id"), instant(r.getObject("created_at", LocalDateTime.class)),
                split(r.getString("attachment_ids"))), animalId);
    }

    public long insertTransfer(long animalId, long from, long to, Instant now) {
        jdbc.update("INSERT INTO care_transfer(animal_id,from_id,to_id,state,version,created_at) VALUES(?,?,?,'PENDING',0,?)",
            animalId, from, to, at(now));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
    public CareTransfer transfer(long id, boolean lock) {
        return jdbc.query("SELECT t.*,f.nickname AS from_name,o.nickname AS to_name FROM care_transfer t "
                + "JOIN account f ON f.id=t.from_id JOIN account o ON o.id=t.to_id WHERE t.id=?" + (lock ? " FOR UPDATE" : ""),
            transferMapper, id).stream().findFirst().orElse(null);
    }
    public List<CareTransfer> transfers(long animalId) {
        return jdbc.query("SELECT t.*,f.nickname AS from_name,o.nickname AS to_name FROM care_transfer t "
            + "JOIN account f ON f.id=t.from_id JOIN account o ON o.id=t.to_id WHERE t.animal_id=? ORDER BY t.id DESC", transferMapper, animalId);
    }
    public List<CareTransfer> pendingTransfersFor(long actor) {
        return jdbc.query("SELECT t.*,f.nickname AS from_name,o.nickname AS to_name FROM care_transfer t "
                + "JOIN account f ON f.id=t.from_id JOIN account o ON o.id=t.to_id "
                + "WHERE t.state='PENDING' AND (t.from_id=? OR t.to_id=?) ORDER BY t.id DESC",
            transferMapper, actor, actor);
    }

    public boolean hasLockedPendingTransfer(long animalId) {
        return !jdbc.queryForList("SELECT id FROM care_transfer WHERE open_animal_id=? FOR UPDATE",
            Long.class, animalId).isEmpty();
    }
    public Optional<CareTransfer> openTransfer(long animalId) {
        return jdbc.query("SELECT t.*,f.nickname AS from_name,o.nickname AS to_name FROM care_transfer t "
            + "JOIN account f ON f.id=t.from_id JOIN account o ON o.id=t.to_id WHERE t.animal_id=? AND t.state='PENDING' FOR UPDATE",
            transferMapper, animalId).stream().findFirst();
    }
    private final RowMapper<CareTransfer> transferMapper = (r, n) -> new CareTransfer(
        r.getString("id"), r.getString("animal_id"), r.getString("from_id"), r.getString("from_name"),
        r.getString("to_id"), r.getString("to_name"), r.getString("state"),
        instant(r.getObject("from_at", LocalDateTime.class)), instant(r.getObject("to_at", LocalDateTime.class)),
        r.getString("reason"), r.getLong("version"), instant(r.getObject("created_at", LocalDateTime.class)), false);
    public void confirmFrom(long id, Instant now) {
        jdbc.update("UPDATE care_transfer SET from_at=?,version=version+1 WHERE id=?", at(now), id);
    }
    public void confirmTo(long id, Instant now) {
        jdbc.update("UPDATE care_transfer SET to_at=?,version=version+1 WHERE id=?", at(now), id);
    }
    public void finishTransfer(long id, Instant now) {
        jdbc.update("UPDATE care_transfer SET state='CONFIRMED',version=version+1 WHERE id=?", id);
    }
    public void cancelTransfer(long id, String reason, Instant now) {
        jdbc.update("UPDATE care_transfer SET state='CANCELLED',reason=?,version=version+1 WHERE id=?", reason, id);
    }
    public int remindTransfer(long id, Instant now) {
        return jdbc.update("UPDATE care_transfer SET reminded_at=? WHERE id=? AND reminded_at IS NULL", at(now), id);
    }
    public List<CareTransfer> overdueTransfers(Instant cutoff) {
        return jdbc.query("SELECT t.*,f.nickname AS from_name,o.nickname AS to_name FROM care_transfer t "
            + "JOIN account f ON f.id=t.from_id JOIN account o ON o.id=t.to_id WHERE t.state='PENDING' AND t.reminded_at IS NULL AND t.created_at<? ORDER BY t.id",
            transferMapper, at(cutoff));
    }

    public long insertDeathReport(long animalId, long reporter, Instant occurredAt, String fact, Instant now) {
        jdbc.update("INSERT INTO death_report(animal_id,reporter_id,occurred_at,fact,created_at) VALUES(?,?,?,?,?)",
            animalId, reporter, at(occurredAt), fact, at(now));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }
    public DeathReport deathReport(long id, boolean lock) {
        return jdbc.query("SELECT d.*,r.nickname AS reporter_name,v.nickname AS reviewer_name FROM death_report d "
                + "JOIN account r ON r.id=d.reporter_id LEFT JOIN account v ON v.id=d.reviewer_id WHERE d.id=?" + (lock ? " FOR UPDATE" : ""),
            deathMapper, id).stream().findFirst().orElse(null);
    }
    public List<DeathReport> deathReports(long animalId) {
        return jdbc.query("SELECT d.*,r.nickname AS reporter_name,v.nickname AS reviewer_name FROM death_report d "
            + "JOIN account r ON r.id=d.reporter_id LEFT JOIN account v ON v.id=d.reviewer_id WHERE d.animal_id=? ORDER BY d.id DESC",
            deathMapper, animalId);
    }
    private final RowMapper<DeathReport> deathMapper = (r, n) -> new DeathReport(r.getString("id"), r.getString("animal_id"),
        r.getString("reporter_id"), r.getString("reporter_name"), instant(r.getObject("occurred_at", LocalDateTime.class)),
        r.getString("fact"), r.getString("conclusion"), r.getString("basis"), r.getString("reviewer_id"),
        r.getString("reviewer_name"), instant(r.getObject("reviewed_at", LocalDateTime.class)));
    public void reviewDeath(long id, String conclusion, String basis, long reviewer, Instant now) {
        jdbc.update("UPDATE death_report SET conclusion=?,basis=?,reviewer_id=?,reviewed_at=? WHERE id=?",
            conclusion, basis, reviewer, at(now), id);
    }
    public long openDeathReports(long animalId) {
        Long value = jdbc.queryForObject("SELECT COUNT(*) FROM death_report WHERE animal_id=? AND conclusion='PENDING'", Long.class, animalId);
        return value == null ? 0 : value;
    }

    public List<Long> animalsKeptBy(long keeper) {
        return jdbc.queryForList("SELECT id FROM animal WHERE keeper_id=? AND death_confirmed=FALSE "
            + "AND state IN ('CARE','AVAILABLE','PAUSED','RESERVED') ORDER BY id", Long.class, keeper);
    }
    public List<Long> availableAnimalIds() {
        return jdbc.queryForList("SELECT id FROM animal WHERE state='AVAILABLE' AND death_confirmed=FALSE AND report_hidden=FALSE ORDER BY id", Long.class);
    }
}
