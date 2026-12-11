package cn.edu.sar.persistence.followup;

import cn.edu.sar.domain.followup.FollowUpModels.*;
import java.sql.*;
import java.time.*;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.stereotype.Repository;

@Repository
public class FollowUpRepository {
    private final JdbcTemplate jdbc;
    public FollowUpRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public JdbcTemplate jdbc() { return jdbc; }
    public static LocalDateTime at(Instant value) { return value == null ? null : LocalDateTime.ofInstant(value, ZoneOffset.UTC); }
    static Instant instant(ResultSet r, String name) throws SQLException {
        LocalDateTime value = r.getObject(name, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    private final RowMapper<Visit> visitMapper = (r, n) -> new Visit(r.getLong("id"), r.getLong("adoption_id"),
        r.getInt("sequence_no"), instant(r, "due_at"), (Long) r.getObject("reviewer_id", Long.class), r.getBoolean("overdue"),
        instant(r, "supplement_at"), r.getString("state"), r.getString("cancel_reason"), r.getLong("version"));

    /** 列表行外加动物/领养人展示字段；领养记录不存在时 subject 为空。 */
    public record VisitRowData(Visit visit, VisitSubject subject) {}
    private static final String SUBJECT_COLUMNS = "SELECT v.*, a.animal_id AS subj_animal_id, an.name AS subj_animal_name,"
        + " a.applicant_id AS subj_adopter_id, acc.account AS subj_adopter_account, acc.nickname AS subj_adopter_nickname"
        + " FROM visit v LEFT JOIN adoption a ON a.id=v.adoption_id LEFT JOIN animal an ON an.id=a.animal_id"
        + " LEFT JOIN account acc ON acc.id=a.applicant_id";
    private final RowMapper<VisitRowData> rowMapper = (r, n) -> {
        VisitSubject subject = null;
        Long animalId = (Long) r.getObject("subj_animal_id", Long.class);
        if (animalId != null) subject = new VisitSubject(animalId, r.getString("subj_animal_name"),
            (Long) r.getObject("subj_adopter_id", Long.class), r.getString("subj_adopter_account"), r.getString("subj_adopter_nickname"));
        return new VisitRowData(visitMapper.mapRow(r, n), subject);
    };

    public Visit visit(long id, boolean lock) {
        return jdbc.query("SELECT * FROM visit WHERE id=?" + (lock ? " FOR UPDATE" : ""), visitMapper, id).stream().findFirst().orElse(null);
    }
    public Visit visitBySequence(long adoptionId, int sequence, boolean lock) {
        return jdbc.query("SELECT * FROM visit WHERE adoption_id=? AND sequence_no=?" + (lock ? " FOR UPDATE" : ""), visitMapper, adoptionId, sequence).stream().findFirst().orElse(null);
    }
    /**
     * 回访列表。“我的回访”按参与关系筛选：被指定的核验人，或该领养关系的当前领养人；
     * 传 adoptionId 时再按单条领养关系过滤。领养编号来自 AdoptionFacts，不在此处关联 adoption 表。
     */
    public List<VisitRowData> visits(Long reviewerId, List<Long> adopterAdoptionIds, Long adoptionId, String state, int offset, int limit) {
        var args = new ArrayList<Object>();
        var where = visitWhere(reviewerId, adopterAdoptionIds, adoptionId, state, args);
        args.add(limit); args.add(offset);
        return jdbc.query(SUBJECT_COLUMNS + where + " ORDER BY v.due_at,v.id LIMIT ? OFFSET ?", rowMapper, args.toArray());
    }
    /** 单条回访的动物与领养人展示字段。 */
    public VisitSubject subject(long adoptionId) {
        return jdbc.query(SUBJECT_COLUMNS + " WHERE v.adoption_id=?", rowMapper, adoptionId).stream()
            .findFirst().map(VisitRowData::subject).orElse(null);
    }
    public long countVisits(Long reviewerId, List<Long> adopterAdoptionIds, Long adoptionId, String state) {
        var args = new ArrayList<Object>();
        return jdbc.queryForObject("SELECT COUNT(*) FROM visit v" + visitWhere(reviewerId, adopterAdoptionIds, adoptionId, state, args),
            Long.class, args.toArray());
    }
    private static String visitWhere(Long reviewerId, List<Long> adopterAdoptionIds, Long adoptionId, String state, List<Object> args) {
        var where = new StringBuilder(" WHERE 1=1");
        boolean byAdoption = adopterAdoptionIds != null && !adopterAdoptionIds.isEmpty();
        if (reviewerId != null && byAdoption) {
            where.append(" AND (v.reviewer_id=? OR v.adoption_id IN (").append(placeholders(adopterAdoptionIds.size())).append("))");
            args.add(reviewerId);
            args.addAll(adopterAdoptionIds);
        } else if (reviewerId != null) {
            where.append(" AND v.reviewer_id=?"); args.add(reviewerId);
        } else if (byAdoption) {
            where.append(" AND v.adoption_id IN (").append(placeholders(adopterAdoptionIds.size())).append(")");
            args.addAll(adopterAdoptionIds);
        }
        if (adoptionId != null) { where.append(" AND v.adoption_id=?"); args.add(adoptionId); }
        if (state != null && !state.isEmpty()) { where.append(" AND v.state=?"); args.add(state); }
        return where.toString();
    }
    private static String placeholders(int count) { return String.join(",", Collections.nCopies(count, "?")); }
    /** 复用已有计划：先登记再读回，重复触发得到同一组编号。 */
    public long ensureVisit(long adoptionId, int sequence, Instant dueAt, Long reviewerId) {
        jdbc.update("INSERT INTO visit(adoption_id,sequence_no,due_at,reviewer_id) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE adoption_id=adoption_id",
            adoptionId, sequence, at(dueAt), reviewerId);
        return jdbc.queryForObject("SELECT id FROM visit WHERE adoption_id=? AND sequence_no=?", Long.class, adoptionId, sequence);
    }
    public void updateVisit(long id, String state, boolean overdue, String cancelReason, Instant supplementAt) {
        jdbc.update("UPDATE visit SET state=?,overdue=?,cancel_reason=?,supplement_at=?,version=version+1 WHERE id=?",
            state, overdue, cancelReason, at(supplementAt), id);
    }
    public void reviewFeedback(long feedbackId, String decision, String opinion) {
        jdbc.update("UPDATE visit_feedback SET decision=?,opinion=? WHERE id=?", decision, opinion, feedbackId);
    }
    public List<Visit> dueVisits(Instant now) {
        return jdbc.query("SELECT * FROM visit WHERE state IN ('PLANNED','NEEDS_SUPPLEMENT') AND due_at<=? ORDER BY due_at,id LIMIT 200",
            visitMapper, at(now));
    }
    public long countOpenVisitsOfReviewer(long reviewerId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM visit WHERE reviewer_id=? AND state IN ('PLANNED','SUBMITTED','NEEDS_SUPPLEMENT')", Long.class, reviewerId);
    }
    /** 我参与且未结的回访数：待我提交反馈的（领养人）与待我核验的（指定志愿者）都算。 */
    public long countOpenVisitsInvolving(long actor, List<Long> adopterAdoptionIds) {
        var args = new ArrayList<Object>();
        String where;
        if (adopterAdoptionIds == null || adopterAdoptionIds.isEmpty()) {
            where = " AND reviewer_id=?";
            args.add(actor);
        } else {
            where = " AND (reviewer_id=? OR adoption_id IN (" + placeholders(adopterAdoptionIds.size()) + "))";
            args.add(actor);
            args.addAll(adopterAdoptionIds);
        }
        return jdbc.queryForObject("SELECT COUNT(*) FROM visit WHERE state IN ('PLANNED','SUBMITTED','NEEDS_SUPPLEMENT')" + where,
            Long.class, args.toArray());
    }
    public List<Visit> openVisitsOfReviewer(long reviewerId) {
        return jdbc.query("SELECT * FROM visit WHERE reviewer_id=? AND state IN ('PLANNED','SUBMITTED','NEEDS_SUPPLEMENT') ORDER BY due_at,id",
            visitMapper, reviewerId);
    }
    public List<Visit> openVisits(long adoptionId) {
        return jdbc.query("SELECT * FROM visit WHERE adoption_id=? AND state IN ('PLANNED','SUBMITTED','NEEDS_SUPPLEMENT') ORDER BY sequence_no",
            visitMapper, adoptionId);
    }

    private final RowMapper<Feedback> feedbackMapper = (r, n) -> new Feedback(r.getLong("id"), r.getLong("visit_id"),
        r.getLong("author_id"), r.getString("detail"), r.getInt("version"), r.getString("decision"), r.getString("opinion"),
        attachments(r.getString("attachment_ids")), (Long) r.getObject("replaces_id", Long.class), instant(r, "submitted_at"));

    public List<Feedback> feedbacks(long visitId) {
        return jdbc.query("SELECT * FROM visit_feedback WHERE visit_id=? ORDER BY id", feedbackMapper, visitId);
    }
    public Feedback latestFeedback(long visitId) {
        return jdbc.query("SELECT * FROM visit_feedback WHERE visit_id=? ORDER BY id DESC LIMIT 1", feedbackMapper, visitId).stream().findFirst().orElse(null);
    }
    public long insertFeedback(long visitId, long authorId, String detail, int version, List<Long> attachments, Long replacesId, Instant now) {
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var s = connection.prepareStatement("INSERT INTO visit_feedback(visit_id,author_id,detail,version,attachment_ids,replaces_id,submitted_at) VALUES(?,?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS);
            s.setLong(1, visitId); s.setLong(2, authorId); s.setString(3, detail); s.setInt(4, version);
            s.setString(5, attachments.stream().map(String::valueOf).collect(java.util.stream.Collectors.joining(",")));
            s.setObject(6, replacesId); s.setObject(7, at(now));
            return s;
        }, key);
        return key.getKey().longValue();
    }

    private final RowMapper<ReturnCase> returnMapper = (r, n) -> new ReturnCase(r.getLong("id"), r.getLong("adoption_id"),
        r.getString("reason"), r.getString("state"), (Long) r.getObject("receiver_id", Long.class), instant(r, "received_at"), r.getLong("version"));

    public ReturnCase returnCase(long id, boolean lock) {
        return jdbc.query("SELECT * FROM return_case WHERE id=?" + (lock ? " FOR UPDATE" : ""), returnMapper, id).stream().findFirst().orElse(null);
    }
    public ReturnCase openReturn(long adoptionId) {
        return jdbc.query("SELECT * FROM return_case WHERE adoption_id=? AND state='PENDING'", returnMapper, adoptionId).stream().findFirst().orElse(null);
    }
    public List<ReturnCase> returns(List<Long> adoptionIds, String state, int offset, int limit) {
        var where = new StringBuilder(" WHERE 1=1");
        var args = new ArrayList<Object>();
        if (adoptionIds != null) {
            if (adoptionIds.isEmpty()) return List.of();
            where.append(" AND adoption_id IN (").append(String.join(",", Collections.nCopies(adoptionIds.size(), "?"))).append(")");
            args.addAll(adoptionIds);
        }
        if (state != null && !state.isEmpty()) { where.append(" AND state=?"); args.add(state); }
        args.add(limit); args.add(offset);
        return jdbc.query("SELECT * FROM return_case" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", returnMapper, args.toArray());
    }
    public long countReturns(List<Long> adoptionIds, String state) {
        var where = new StringBuilder(" WHERE 1=1");
        var args = new ArrayList<Object>();
        if (adoptionIds != null) {
            if (adoptionIds.isEmpty()) return 0;
            where.append(" AND adoption_id IN (").append(String.join(",", Collections.nCopies(adoptionIds.size(), "?"))).append(")");
            args.addAll(adoptionIds);
        }
        if (state != null && !state.isEmpty()) { where.append(" AND state=?"); args.add(state); }
        return jdbc.queryForObject("SELECT COUNT(*) FROM return_case" + where, Long.class, args.toArray());
    }
    public long insertReturn(long adoptionId, String reason) {
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var s = connection.prepareStatement("INSERT INTO return_case(adoption_id,reason) VALUES(?,?)", Statement.RETURN_GENERATED_KEYS);
            s.setLong(1, adoptionId); s.setString(2, reason); return s;
        }, key);
        return key.getKey().longValue();
    }
    public void receiveReturn(long id, long receiverId, Instant now) {
        jdbc.update("UPDATE return_case SET state='RECEIVED',receiver_id=?,received_at=?,version=version+1 WHERE id=?", receiverId, at(now), id);
    }
    /** 撤销只改状态，不删行：领养人撤销过的申请仍留在历史里。 */
    public void cancelReturn(long id) {
        jdbc.update("UPDATE return_case SET state='CANCELLED',version=version+1 WHERE id=?", id);
    }

    public List<Long> openVisitIdsForAnimal(long animalId) {
        return jdbc.queryForList("""
            SELECT v.id FROM visit v JOIN adoption a ON a.id=v.adoption_id
            WHERE a.animal_id=? AND v.state IN ('PLANNED','SUBMITTED','NEEDS_SUPPLEMENT') ORDER BY v.id
            """, Long.class, animalId);
    }

    public List<Long> openReturnIdsForAnimal(long animalId) {
        return jdbc.queryForList("""
            SELECT r.id FROM return_case r JOIN adoption a ON a.id=r.adoption_id
            WHERE a.animal_id=? AND r.state='PENDING' ORDER BY r.id
            """, Long.class, animalId);
    }

    public void cancelOpenFollowUpForDeath(long adoptionId) {
        jdbc.update("""
            UPDATE visit SET state='CANCELLED',cancel_reason='死亡核实',supplement_at=NULL,version=version+1
            WHERE adoption_id=? AND state IN ('PLANNED','SUBMITTED','NEEDS_SUPPLEMENT')
            """, adoptionId);
        jdbc.update("""
            UPDATE return_case SET state='CANCELLED',version=version+1
            WHERE open_adoption_id=?
            """, adoptionId);
    }
    private final RowMapper<CreditEvent> eventMapper = (r, n) -> new CreditEvent(r.getLong("id"), r.getLong("user_id"),
        r.getLong("animal_id"), r.getLong("adoption_id"), r.getString("source_type"), r.getLong("source_id"),
        r.getString("basis"), instant(r, "created_at"));

    public CreditEvent creditEvent(String sourceType, long sourceId) {
        return jdbc.query("SELECT * FROM credit_event WHERE source_type=? AND source_id=?", eventMapper, sourceType, sourceId).stream().findFirst().orElse(null);
    }
    public CreditEvent creditEventById(long id, boolean lock) {
        return jdbc.query("SELECT * FROM credit_event WHERE id=?" + (lock ? " FOR UPDATE" : ""), eventMapper, id).stream().findFirst().orElse(null);
    }
    /** 同一核实事实重放不重复登记，返回既有编号。 */
    public long ensureCreditEvent(long userId, long animalId, long adoptionId, String sourceType, long sourceId, String basis, Instant now) {
        jdbc.update("INSERT INTO credit_event(user_id,animal_id,adoption_id,source_type,source_id,basis,created_at) VALUES(?,?,?,?,?,?,?) ON DUPLICATE KEY UPDATE source_id=source_id",
            userId, animalId, adoptionId, sourceType, sourceId, basis, at(now));
        return jdbc.queryForObject("SELECT id FROM credit_event WHERE source_type=? AND source_id=?", Long.class, sourceType, sourceId);
    }

    private final RowMapper<CreditFact> factMapper = (r, n) -> new CreditFact(r.getLong("source_id"),
        r.getString("source_type"), r.getLong("animal_id"), r.getLong("adoption_id"), r.getString("label"));

    /** 某个用户的真实事实清单：退养单与逾期/待反馈回访，供登记时下拉选择。 */
    public List<CreditFact> creditFacts(long userId) {
        List<CreditFact> facts = new ArrayList<>();
        facts.addAll(jdbc.query("""
            SELECT rc.id AS source_id, 'RETURN_CASE' AS source_type, a.animal_id AS animal_id, rc.adoption_id AS adoption_id,
                   CONCAT('退养单 #', rc.id, ' · ', an.name, ' · ', CASE rc.state WHEN 'PENDING' THEN '待接回' WHEN 'RECEIVED' THEN '已接回' ELSE rc.state END) AS label
            FROM return_case rc JOIN adoption a ON a.id=rc.adoption_id JOIN animal an ON an.id=a.animal_id
            WHERE a.applicant_id=? ORDER BY rc.id DESC LIMIT 20
            """, factMapper, userId));
        facts.addAll(jdbc.query("""
            SELECT v.id AS source_id, 'VISIT' AS source_type, a.animal_id AS animal_id, v.adoption_id AS adoption_id,
                   CONCAT('回访 #', v.id, ' · ', an.name, ' · 第', v.sequence_no, '次 · ',
                          CASE WHEN v.overdue=TRUE THEN '已逾期' ELSE '待反馈' END) AS label
            FROM visit v JOIN adoption a ON a.id=v.adoption_id JOIN animal an ON an.id=a.animal_id
            WHERE a.applicant_id=? AND (v.overdue=TRUE OR v.state IN ('PLANNED','SUBMITTED'))
            ORDER BY v.id DESC LIMIT 20
            """, factMapper, userId));
        return facts;
    }

    private final RowMapper<CreditDecision> decisionMapper = (r, n) -> new CreditDecision(r.getLong("id"), r.getLong("event_id"),
        r.getLong("user_id"), r.getLong("actor_id"), (Long) r.getObject("parent_id", Long.class), r.getString("state"),
        r.getString("reason"), instant(r, "created_at"), false);

    public CreditDecision decision(long id, boolean lock) {
        return jdbc.query("SELECT * FROM decision WHERE id=?" + (lock ? " FOR UPDATE" : ""), decisionMapper, id).stream().findFirst().orElse(null);
    }
    public List<CreditDecision> decisions(long eventId) {
        return jdbc.query("SELECT * FROM decision WHERE event_id=? ORDER BY id", decisionMapper, eventId);
    }
    public List<CreditDecision> decisionsOfUser(long userId, int limit) {
        return jdbc.query("SELECT * FROM decision WHERE user_id=? ORDER BY id DESC LIMIT ?", decisionMapper, userId, limit);
    }
    public long insertDecision(long eventId, long userId, long actorId, Long parentId, String state, String reason, Instant now) {
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var s = connection.prepareStatement("INSERT INTO decision(event_id,user_id,actor_id,parent_id,state,reason,created_at) VALUES(?,?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS);
            s.setLong(1, eventId); s.setLong(2, userId); s.setLong(3, actorId); s.setObject(4, parentId);
            s.setString(5, state); s.setString(6, reason); s.setObject(7, at(now));
            return s;
        }, key);
        return key.getKey().longValue();
    }
    public long countLimited(long userId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM decision WHERE user_id=? AND state='LIMITED' AND parent_id IS NULL", Long.class, userId);
    }
    /**
     * 是否存在仍在生效的限制：同一来源事实（event_id）的决定是一条链，根 LIMITED 之后若出现更晚的
     * LIMITED（复核维持）或 CLEARED（复核解除），这条根决定就不再代表当前状态。
     * 仍在复核中（链上只有 REVIEW）时限制不解除，因此复核期间仍然受限。
     */
    public boolean hasUnresolvedLimit(long userId) {
        Long count = jdbc.queryForObject("SELECT COUNT(*) FROM decision d WHERE d.user_id=? AND d.state='LIMITED'"
            + " AND NOT EXISTS(SELECT 1 FROM decision later WHERE later.event_id=d.event_id AND later.id>d.id"
            + " AND later.state IN ('LIMITED','CLEARED'))", Long.class, userId);
        return count != null && count > 0;
    }

    public long countVisitsByState(String state, Instant from, Instant to) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM visit WHERE state=? AND due_at>=? AND due_at<?", Long.class, state, at(from), at(to));
    }

    public boolean hasUnresolvedLimitForUpdate(long userId) {
        var seen = new HashSet<Long>();
        return jdbc.query("""
            SELECT event_id,state FROM decision WHERE user_id=? AND state IN ('LIMITED','CLEARED')
            ORDER BY id DESC FOR UPDATE
            """, (r, n) -> Map.entry(r.getLong("event_id"), r.getString("state")), userId).stream()
            .anyMatch(entry -> seen.add(entry.getKey()) && "LIMITED".equals(entry.getValue()));
    }
    public long countOverdueVisits(Instant from, Instant to) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM visit WHERE overdue=TRUE AND due_at>=? AND due_at<?", Long.class, at(from), at(to));
    }
    public long countReturnsReceived(Instant from, Instant to) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM return_case WHERE state='RECEIVED' AND received_at>=? AND received_at<?", Long.class, at(from), at(to));
    }
    public long countLimitedDecisions(Instant from, Instant to) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM decision WHERE state='LIMITED' AND created_at>=? AND created_at<?", Long.class, at(from), at(to));
    }

    // ---- C7 ----
    public void deliverMessage(String eventKey, long recipientId, String summary, Instant now) {
        jdbc.update("INSERT INTO message(event_key,recipient_id,summary,created_at) VALUES(?,?,?,?) ON DUPLICATE KEY UPDATE id=id",
            eventKey, recipientId, summary, at(now));
    }
    public record Message(long id, String eventKey, long recipientId, String summary, Instant readAt, Instant createdAt) {}
    private final RowMapper<Message> messageMapper = (r, n) -> new Message(r.getLong("id"), r.getString("event_key"),
        r.getLong("recipient_id"), r.getString("summary"), instant(r, "read_at"), instant(r, "created_at"));
    public List<Message> messages(long recipientId, Boolean read, int offset, int limit) {
        String where = read == null ? "" : read ? " AND read_at IS NOT NULL" : " AND read_at IS NULL";
        return jdbc.query("SELECT * FROM message WHERE recipient_id=?" + where + " ORDER BY id DESC LIMIT ? OFFSET ?",
            messageMapper, recipientId, limit, offset);
    }
    public long countMessages(long recipientId, Boolean read) {
        String where = read == null ? "" : read ? " AND read_at IS NOT NULL" : " AND read_at IS NULL";
        return jdbc.queryForObject("SELECT COUNT(*) FROM message WHERE recipient_id=?" + where, Long.class, recipientId);
    }
    public long unreadMessages(long recipientId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM message WHERE recipient_id=? AND read_at IS NULL", Long.class, recipientId);
    }
    public int readMessage(long id, long recipientId, Instant now) {
        return jdbc.update("UPDATE message SET read_at=COALESCE(read_at,?) WHERE id=? AND recipient_id=?", at(now), id, recipientId);
    }
    public int readAll(long recipientId, Instant now) {
        return jdbc.update("UPDATE message SET read_at=? WHERE recipient_id=? AND read_at IS NULL", at(now), recipientId);
    }

    public record Report(long id, long reporterId, String objectType, long objectId, String kind, String detail,
                         Long handlerId, String resolution, String reason, String state, long version, Instant createdAt, Instant resolvedAt) {}
    private final RowMapper<Report> reportMapper = (r, n) -> new Report(r.getLong("id"), r.getLong("reporter_id"),
        r.getString("object_type"), r.getLong("object_id"), r.getString("kind"), r.getString("detail"),
        (Long) r.getObject("handler_id", Long.class), r.getString("resolution"), r.getString("reason"),
        r.getString("state"), r.getLong("version"), instant(r, "created_at"), instant(r, "resolved_at"));
    public long insertReport(long reporterId, String objectType, long objectId, String kind, String detail, Instant now) {
        var key = new GeneratedKeyHolder();
        jdbc.update(connection -> {
            var s = connection.prepareStatement("INSERT INTO report(reporter_id,object_type,object_id,kind,detail,created_at) VALUES(?,?,?,?,?,?)", Statement.RETURN_GENERATED_KEYS);
            s.setLong(1, reporterId); s.setString(2, objectType); s.setLong(3, objectId); s.setString(4, kind);
            s.setString(5, detail); s.setObject(6, at(now)); return s;
        }, key);
        return key.getKey().longValue();
    }
    public Report report(long id, boolean lock) {
        return jdbc.query("SELECT * FROM report WHERE id=?" + (lock ? " FOR UPDATE" : ""), reportMapper, id).stream().findFirst().orElse(null);
    }
    public List<Report> reports(String state, int offset, int limit) {
        String where = state == null || state.isEmpty() ? "" : " WHERE state=?";
        return state == null || state.isEmpty()
            ? jdbc.query("SELECT * FROM report ORDER BY id DESC LIMIT ? OFFSET ?", reportMapper, limit, offset)
            : jdbc.query("SELECT * FROM report" + where + " ORDER BY id DESC LIMIT ? OFFSET ?", reportMapper, state, limit, offset);
    }
    public long countReports(String state) {
        return state == null || state.isEmpty()
            ? jdbc.queryForObject("SELECT COUNT(*) FROM report", Long.class)
            : jdbc.queryForObject("SELECT COUNT(*) FROM report WHERE state=?", Long.class, state);
    }
    public long countReportsBy(long reporterId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM report WHERE reporter_id=?", Long.class, reporterId);
    }
    public List<Report> reportsBy(long reporterId, int offset, int limit) {
        return jdbc.query("SELECT * FROM report WHERE reporter_id=? ORDER BY id DESC LIMIT ? OFFSET ?", reportMapper, reporterId, limit, offset);
    }
    public void resolveReport(long id, long handlerId, String resolution, String reason, Instant now) {
        jdbc.update("UPDATE report SET state='RESOLVED',handler_id=?,resolution=?,reason=?,resolved_at=?,version=version+1 WHERE id=?",
            handlerId, resolution, reason, at(now), id);
    }

    private static List<Long> attachments(String value) {
        if (value == null || value.isBlank()) return List.of();
        return Arrays.stream(value.split(",")).map(String::trim).filter(s -> !s.isEmpty()).map(Long::parseLong).toList();
    }
}
