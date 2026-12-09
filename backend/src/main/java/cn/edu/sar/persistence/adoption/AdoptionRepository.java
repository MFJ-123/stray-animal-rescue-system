package cn.edu.sar.persistence.adoption;

import static cn.edu.sar.persistence.access.AccessRepository.at;

import cn.edu.sar.domain.adoption.AdoptionModels.*;
import java.time.Instant;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.stereotype.Repository;

/** C5 的数据读写。所有写入都由 AdoptionService 在同一个事务内调用。 */
@Repository
public class AdoptionRepository {
    private final JdbcTemplate jdbc;
    public AdoptionRepository(JdbcTemplate jdbc) { this.jdbc = jdbc; }
    public JdbcTemplate jdbc() { return jdbc; }

    private static final RowMapper<ApplicationRow> APP = (r, n) -> new ApplicationRow(
        r.getLong("id"), r.getLong("animal_id"), r.getLong("applicant_id"), r.getString("material"),
        r.getString("state"), (Long) r.getObject("reviewer_id"), r.getString("decision_note"),
        r.getLong("condition_version"), r.getLong("version"),
        r.getTimestamp("created_at").toInstant(), r.getTimestamp("updated_at").toInstant());

    private static final RowMapper<ReservationRow> RES = (r, n) -> new ReservationRow(
        r.getLong("id"), r.getLong("application_id"), r.getLong("animal_id"),
        r.getTimestamp("reserved_at").toInstant(), r.getTimestamp("expires_at").toInstant(),
        r.getTimestamp("released_at") == null ? null : r.getTimestamp("released_at").toInstant(),
        r.getString("release_reason"), "ACTIVE".equals(r.getString("active_key")), r.getLong("version"));

    private static final RowMapper<HandoverRow> HAND = (r, n) -> new HandoverRow(
        r.getLong("id"), r.getLong("reservation_id"), r.getLong("application_id"), r.getLong("animal_id"), r.getLong("applicant_id"),
        r.getTimestamp("adopter_confirmed_at") == null ? null : r.getTimestamp("adopter_confirmed_at").toInstant(),
        r.getTimestamp("staff_confirmed_at") == null ? null : r.getTimestamp("staff_confirmed_at").toInstant(),
        (Long) r.getObject("staff_id"), r.getString("state"), r.getLong("version"),
        r.getTimestamp("created_at").toInstant());

    // ---------- 申请 ----------
    public long insertApplication(long animalId, long applicantId, String material, long conditionVersion, Instant now) {
        jdbc.update("INSERT INTO adoption_application(animal_id,applicant_id,material,state,condition_version,created_at,updated_at) VALUES(?,?,?,'SUBMITTED',?,?,?)",
            animalId, applicantId, material, conditionVersion, at(now), at(now));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    public ApplicationRow application(long id, boolean lock) {
        return jdbc.query("SELECT * FROM adoption_application WHERE id=?" + (lock ? " FOR UPDATE" : ""), APP, id)
            .stream().findFirst().orElse(null);
    }

    public List<ApplicationRow> applications(Long applicantId, String state, int offset, int limit) {
        StringBuilder sql = new StringBuilder("SELECT * FROM adoption_application WHERE 1=1");
        var args = new java.util.ArrayList<Object>();
        if (applicantId != null) { sql.append(" AND applicant_id=?"); args.add(applicantId); }
        if (state != null && !state.isBlank()) { sql.append(" AND state=?"); args.add(state); }
        sql.append(" ORDER BY id DESC LIMIT ? OFFSET ?");
        args.add(limit); args.add(offset);
        return jdbc.query(sql.toString(), APP, args.toArray());
    }

    public long applicationCount(Long applicantId, String state) {
        StringBuilder sql = new StringBuilder("SELECT COUNT(*) FROM adoption_application WHERE 1=1");
        var args = new java.util.ArrayList<Object>();
        if (applicantId != null) { sql.append(" AND applicant_id=?"); args.add(applicantId); }
        if (state != null && !state.isBlank()) { sql.append(" AND state=?"); args.add(state); }
        return jdbc.queryForObject(sql.toString(), Long.class, args.toArray());
    }

    public void updateApplication(long id, String state, Long reviewerId, String note, String material,
                                  long conditionVersion, long expectedVersion, Instant now) {
        jdbc.update("UPDATE adoption_application SET state=?,reviewer_id=COALESCE(?,reviewer_id),decision_note=?,"
                + "material=COALESCE(?,material),condition_version=?,version=version+1,updated_at=? WHERE id=? AND version=?",
            state, reviewerId, note, material, conditionVersion, at(now), id, expectedVersion);
    }

    public void terminatePendingApplications(long animalId, long exceptApplicationId, long reviewerId, Instant now) {
        jdbc.update("UPDATE adoption_application SET state='TERMINATED',reviewer_id=?,decision_note='OTHER_ADOPTED',"
                + "version=version+1,updated_at=? WHERE animal_id=? AND id<>? AND state IN ('SUBMITTED','UNDER_REVIEW','RESERVED')",
            reviewerId, at(now), animalId, exceptApplicationId);
    }

    public void insertReview(long applicationId, long reviewerId, String action, String note, Instant now) {
        jdbc.update("INSERT INTO adoption_application_review(application_id,reviewer_id,action,note,created_at) VALUES(?,?,?,?,?)",
            applicationId, reviewerId, action, note, at(now));
    }

    // ---------- 预留 ----------
    public long insertReservation(long applicationId, long animalId, Instant reservedAt, Instant expiresAt) {
        jdbc.update("INSERT INTO adoption_reservation(application_id,animal_id,reserved_at,expires_at,active_key) VALUES(?,?,?,?,'ACTIVE')",
            applicationId, animalId, at(reservedAt), at(expiresAt));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    public ReservationRow reservationByApplication(long applicationId, boolean lock) {
        return jdbc.query("SELECT * FROM adoption_reservation WHERE application_id=?" + (lock ? " FOR UPDATE" : ""), RES, applicationId)
            .stream().findFirst().orElse(null);
    }

    public List<ReservationRow> dueReservations(Instant now, int limit) {
        return jdbc.query("SELECT * FROM adoption_reservation WHERE active_key='ACTIVE' AND expires_at<=? ORDER BY expires_at LIMIT ? FOR UPDATE",
            RES, at(now), limit);
    }

    public void releaseReservation(long id, String reason, Instant now) {
        jdbc.update("UPDATE adoption_reservation SET active_key=NULL,released_at=?,release_reason=?,version=version+1 "
            + "WHERE id=? AND active_key='ACTIVE'", at(now), reason, id);
    }

    public List<ApplicationRow> lockOpenApplications(long applicantId) {
        return jdbc.query("""
            SELECT * FROM adoption_application
            WHERE applicant_id=? AND state IN ('SUBMITTED','UNDER_REVIEW','RESERVED')
            ORDER BY animal_id,id FOR UPDATE
            """, APP, applicantId);
    }

    // ---------- 交接 ----------
    public ReservationRow activeReservation(long animalId) {
        return jdbc.query("SELECT * FROM adoption_reservation WHERE animal_id=? AND active_key='ACTIVE'", RES, animalId)
            .stream().findFirst().orElse(null);
    }

    public List<ReservationRow> dueReservationsNoLock(Instant now, int limit) {
        return jdbc.query("SELECT * FROM adoption_reservation WHERE active_key='ACTIVE' AND expires_at<=? ORDER BY expires_at LIMIT ?",
            RES, at(now), limit);
    }

    public long insertHandover(long reservationId, long applicationId, long animalId, long applicantId, Instant now) {
        jdbc.update("INSERT INTO adoption_handover(reservation_id,application_id,animal_id,applicant_id,created_at) VALUES(?,?,?,?,?)",
            reservationId, applicationId, animalId, applicantId, at(now));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    public HandoverRow handover(long id, boolean lock) {
        return jdbc.query("SELECT * FROM adoption_handover WHERE id=?" + (lock ? " FOR UPDATE" : ""), HAND, id)
            .stream().findFirst().orElse(null);
    }

    public void confirmAdopter(long id, Instant now) {
        jdbc.update("UPDATE adoption_handover SET adopter_confirmed_at=COALESCE(adopter_confirmed_at,?),version=version+1 WHERE id=?",
            at(now), id);
    }

    public void confirmStaff(long id, long staffId, Instant now) {
        jdbc.update("UPDATE adoption_handover SET staff_confirmed_at=COALESCE(staff_confirmed_at,?),staff_id=COALESCE(staff_id,?),"
            + "version=version+1 WHERE id=?", at(now), staffId, id);
    }

    public void finishHandover(long id) {
        jdbc.update("UPDATE adoption_handover SET state='DONE',version=version+1 WHERE id=?", id);
    }

    public void cancelHandover(long reservationId) {
        jdbc.update("UPDATE adoption_handover SET state='CANCELLED',version=version+1 WHERE reservation_id=? AND state='PENDING'", reservationId);
    }

    public List<HandoverRow> pendingHandovers(int offset, int limit) {
        return jdbc.query("SELECT * FROM adoption_handover WHERE state='PENDING' ORDER BY id LIMIT ? OFFSET ?", HAND, limit, offset);
    }

    // ---------- 领养 ----------
    public long insertAdoption(long animalId, long applicantId, long handoverId, Instant now) {
        jdbc.update("INSERT INTO adoption(animal_id,applicant_id,handover_id,adopted_at,adoption_key) VALUES(?,?,?,?,'ACTIVE')",
            animalId, applicantId, handoverId, at(now));
        return jdbc.queryForObject("SELECT LAST_INSERT_ID()", Long.class);
    }

    public boolean hasActiveAdoption(long animalId) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM adoption WHERE animal_id=? AND adoption_key='ACTIVE'", Long.class, animalId) > 0;
    }

    // ---------- 条件确认 ----------
    public void acknowledgeCondition(long applicationId, long conditionVersion, Instant now) {
        jdbc.update("INSERT INTO adoption_condition_ack(application_id,condition_version,acknowledged_at) VALUES(?,?,?) "
            + "ON DUPLICATE KEY UPDATE acknowledged_at=acknowledged_at", applicationId, conditionVersion, at(now));
    }

    public boolean acknowledged(long applicationId, long conditionVersion) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM adoption_condition_ack WHERE application_id=? AND condition_version=?",
            Long.class, applicationId, conditionVersion) > 0;
    }

    public String nickname(long accountId) {
        return jdbc.query("SELECT nickname FROM account WHERE id=?", (r, n) -> r.getString(1), accountId)
            .stream().findFirst().orElse("");
    }
}
