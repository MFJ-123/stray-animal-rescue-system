package cn.edu.sar.domain.adoption;

import java.time.Instant;

/**
 * C5 对 C（动物照护）和 E（退养回访）的调用端口。默认实现失败关闭：
 * 模块未接入时拒绝承诺成功，不把“没检查”当成“检查通过”。
 * 各模块合入后由适配器实现本接口，Spring 中只允许一个 Bean。
 */
public interface AdoptionIntegration {

    /** 动物照护模块是否已接入。 */
    boolean animalAvailable();

    /**
     * 动物可领养校验：存在、处于可领养发布状态、未确认死亡、没有未结的照护交接。
     * 任一不满足都必须抛业务异常，不能静默跳过。
     */
    void requireAdoptable(long animalId);

    /** 交接完成后把照护责任转给领养人，必须与领养写入同一事务。 */
    void finishCareForAdoption(long actor, long animalId, long adopterId, long adoptionId);

    /** 退养回访模块是否已接入。 */
    boolean followUpAvailable();

    /** 申请人领养资格校验：被人工限制或存在未结严重事件时拒绝。 */
    void requireEligible(long applicantId);

    /**
     * C 当前有效的领养条件版本。交接前必须读取并核对，
     * 防止“申请人确认的是旧版本、条件随后被更新”仍被接受。
     */
    long currentConditionVersion(long animalId);

    /** 交接完成后建立第 7、30、90 日三次回访，必须与领养写入同一事务。 */
    void createVisitsForAdoption(long adoptionId, long animalId, long applicantId, Instant handoverAt);

    void releaseReservationForAnimal(long animalId, String reason);

    void endAdoptionOnDeath(long animalId, String basis);

    /** 模块未接入时的占位实现：所有检查与写入一律拒绝。 */
    AdoptionIntegration UNAVAILABLE = new AdoptionIntegration() {
        @Override public boolean animalAvailable() { return false; }
        @Override public boolean followUpAvailable() { return false; }
        @Override public void requireAdoptable(long animalId) { throw unavailable("动物照护"); }
        @Override public void finishCareForAdoption(long actor, long animalId, long adopterId, long adoptionId) {
            throw unavailable("动物照护");
        }
        @Override public void requireEligible(long applicantId) { throw unavailable("退养回访"); }
        @Override public long currentConditionVersion(long animalId) { throw unavailable("动物照护"); }
        @Override public void createVisitsForAdoption(long adoptionId, long animalId, long applicantId, Instant handoverAt) {
            throw unavailable("退养回访");
        }
        @Override public void releaseReservationForAnimal(long animalId, String reason) { throw unavailable("领养申请"); }
        @Override public void endAdoptionOnDeath(long animalId, String basis) { throw unavailable("领养申请"); }
    };

    private static cn.edu.sar.common.api.BusinessException unavailable(String module) {
        return new cn.edu.sar.common.api.BusinessException(
            org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "MODULE_UNAVAILABLE",
            module + "模块尚未接入，不能确认该步骤");
    }
}
