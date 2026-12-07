package cn.edu.sar.domain.followup;

import java.time.Instant;
import java.util.List;

/**
 * D 的领养模块登记到本进程的能力。C6 只读领养事实，并在接回时调用 endAdoption 结束当前领养；
 * 不直接读写 adoption 表。模块未接入时由调用方按 503 处理。
 */
public interface AdoptionFacts {
    record EndedByDeath(long adoptionId) {}
    record Adoption(long id, long animalId, long userId, Instant effectiveAt, Instant endedAt, String endReason,
                    String animalName, String adopterNickname) {
        public boolean active() { return endedAt == null; }
    }
    Adoption find(long adoptionId);
    default Adoption lock(long adoptionId) { return find(adoptionId); }
    /** 某用户的领养编号，用于“我的退养”筛选，避免跨包直读 adoption。 */
    List<Long> idsOf(long userId);
    List<Adoption> history(long animalId, Long adoptionId, Instant from, Instant to, int offset, int limit);
    long countHistory(long animalId, Long adoptionId, Instant from, Instant to);
    /** 包间服务 endAdoption(adoptionId,cause,sourceId)，同一来源事实重放不重复结束。 */
    void end(long adoptionId, String cause, long sourceId);
}
