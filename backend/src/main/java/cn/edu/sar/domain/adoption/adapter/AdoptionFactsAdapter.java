package cn.edu.sar.domain.adoption.adapter;

import static cn.edu.sar.persistence.access.AccessRepository.at;

import cn.edu.sar.domain.followup.AdoptionFacts;
import cn.edu.sar.persistence.adoption.AdoptionRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * 向 C6 提供领养事实：只读查询 + 退养接回时结束当前领养。
 * 已结束的领养也必须返回，E 用它判断是否还能提交反馈、要不要发提醒。
 */
@Component
public class AdoptionFactsAdapter implements AdoptionFacts {

    private final AdoptionRepository repo;
    private final Clock clock;

    public AdoptionFactsAdapter(AdoptionRepository repo, Clock clock) {
        this.repo = repo;
        this.clock = clock;
    }

    private JdbcTemplate jdbc() {
        return repo.jdbc();
    }

    @Override
    public Adoption find(long adoptionId) {
        return find(adoptionId, false);
    }

    @Override
    public Adoption lock(long adoptionId) {
        return find(adoptionId, true);
    }

    private Adoption find(long adoptionId, boolean lock) {
        var rows = jdbc().query(
            "SELECT id, animal_id, applicant_id, adopted_at, ended_at, end_reason FROM adoption WHERE id=?"
                + (lock ? " FOR UPDATE" : ""),
            (r, n) -> new Object[]{
                r.getLong("id"), r.getLong("animal_id"), r.getLong("applicant_id"),
                r.getTimestamp("adopted_at").toInstant(),
                r.getTimestamp("ended_at") == null ? null : r.getTimestamp("ended_at").toInstant(),
                r.getString("end_reason")},
            adoptionId);
        return rows.isEmpty() ? null : toFacts(rows.get(0));
    }

    @Override
    public List<Long> idsOf(long userId) {
        // E 通过 List<AdoptionFacts> 组合多个提供方：返回 null 表示"本模块没有该用户的记录"，
        // 返回空列表会被当成权威答案，挡住其他提供方（例如测试替身）。
        var ids = jdbc().queryForList(
            "SELECT id FROM adoption WHERE applicant_id=? ORDER BY adopted_at DESC", Long.class, userId);
        return ids.isEmpty() ? null : ids;
    }

    @Override
    public List<Adoption> history(long animalId, Long adoptionId, Instant from, Instant to, int offset, int limit) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT id, animal_id, applicant_id, adopted_at, ended_at, end_reason FROM adoption WHERE 1=1";
        if (animalId > 0) { sql += " AND animal_id=?"; args.add(animalId); }
        if (adoptionId != null) { sql += " AND id=?"; args.add(adoptionId); }
        if (from != null) { sql += " AND adopted_at>=?"; args.add(at(from)); }
        if (to != null) { sql += " AND adopted_at<=?"; args.add(at(to)); }
        sql += " ORDER BY adopted_at DESC LIMIT ? OFFSET ?";
        args.add(limit); args.add(offset);
        var rows = jdbc().query(sql, (r, n) -> new Object[]{
            r.getLong("id"), r.getLong("animal_id"), r.getLong("applicant_id"),
            r.getTimestamp("adopted_at").toInstant(),
            r.getTimestamp("ended_at") == null ? null : r.getTimestamp("ended_at").toInstant(),
            r.getString("end_reason")}, args.toArray());
        List<Adoption> result = new ArrayList<>(rows.size());
        for (Object[] row : rows) result.add(toFacts(row));
        return result;
    }

    @Override
    public long countHistory(long animalId, Long adoptionId, Instant from, Instant to) {
        List<Object> args = new ArrayList<>();
        String sql = "SELECT COUNT(*) FROM adoption WHERE 1=1";
        if (animalId > 0) { sql += " AND animal_id=?"; args.add(animalId); }
        if (adoptionId != null) { sql += " AND id=?"; args.add(adoptionId); }
        if (from != null) { sql += " AND adopted_at>=?"; args.add(at(from)); }
        if (to != null) { sql += " AND adopted_at<=?"; args.add(at(to)); }
        Long count = jdbc().queryForObject(sql, Long.class, args.toArray());
        return count == null ? 0 : count;
    }

    @Override
    public void end(long adoptionId, String cause, long sourceId) {
        // 同一来源事实重放不会重复结束：只有仍为 ACTIVE 的记录会被更新。
        jdbc().update("UPDATE adoption SET adoption_key=NULL, ended_at=?, end_reason=?, version=version+1 "
                + "WHERE id=? AND adoption_key='ACTIVE'",
            at(clock.instant()), cause, adoptionId);
    }

    private Adoption toFacts(Object[] row) {
        long id = (Long) row[0];
        long animalId = (Long) row[1];
        long userId = (Long) row[2];
        Instant adoptedAt = (Instant) row[3];
        Instant endedAt = (Instant) row[4];
        String endReason = (String) row[5];
        return new Adoption(id, animalId, userId, adoptedAt, endedAt, endReason,
            animalName(animalId), nickname(userId));
    }

    private String animalName(long animalId) {
        // 只读投影，避免依赖 C 的服务造成 Bean 循环
        var rows = jdbc().query("SELECT name FROM animal WHERE id=?", (r, n) -> r.getString(1), animalId);
        return rows.isEmpty() ? "" : rows.get(0);
    }

    private String nickname(long userId) {
        var rows = jdbc().query("SELECT nickname FROM account WHERE id=?", (r, n) -> r.getString(1), userId);
        return rows.isEmpty() ? "" : rows.get(0);
    }
}
