package cn.edu.sar.domain.adoption;

/**
 * C5 对 C（动物照护）的调用端口。默认实现失败关闭，C 未接入时拒绝承诺成功。
 * 真实实现见 {@code AnimalCareAdapter}，直接委托 {@code AnimalCareService}。
 */
public interface AnimalCarePort {

    /** 动物存在、未确认死亡、处于可领养状态、无未结照护交接、已发布条件。只读。 */
    void requireAdoptable(long animalId);

    record PublishedTerms(long version, String content) {}

    PublishedTerms latestPublishedTerms(long animalId);

    /** 当前有效的领养条件版本（terms_version.revision）。只读。 */
    long currentConditionVersion(long animalId);

    /**
     * 交接前调用：锁定动物行并校验条件版本。
     * 动物不可交接或条件版本已变化时抛 409，保证后续「申请 → 预留 → 交接」的加锁顺序。
     */
    void checkHandover(long animalId, long expectedConditionVersion);

    /** 审核通过后把动物置为 RESERVED，加入调用方事务。 */
    void reserve(long actor, long animalId);

    /** 撤回/到期时把动物放回可申请状态。 */
    void releaseReservation(long actor, long animalId, String reason);

    /**
     * 交接前的当前照护人（临时照护人），用于把回访默认指派给他。只读，不改变责任归属。
     * 必须在 finishCareForAdoption 之前调用，否则拿到的是领养人。
     */
    long caretakerOf(long animalId);

    /** 交接完成后把照护责任转给领养人，加入调用方事务。 */
    void finishCareForAdoption(long actor, long animalId, long adopterId, long adoptionId);

    AnimalCarePort UNAVAILABLE = new AnimalCarePort() {
        @Override public PublishedTerms latestPublishedTerms(long animalId) { throw unavailable(); }
        @Override public void requireAdoptable(long animalId) { throw unavailable(); }
        @Override public long currentConditionVersion(long animalId) { throw unavailable(); }
        @Override public void checkHandover(long animalId, long expectedConditionVersion) { throw unavailable(); }
        @Override public void reserve(long actor, long animalId) { throw unavailable(); }
        @Override public void releaseReservation(long actor, long animalId, String reason) { throw unavailable(); }
        @Override public long caretakerOf(long animalId) { throw unavailable(); }
        @Override public void finishCareForAdoption(long actor, long animalId, long adopterId, long adoptionId) {
            throw unavailable();
        }
    };

    private static cn.edu.sar.common.api.BusinessException unavailable() {
        return new cn.edu.sar.common.api.BusinessException(
            org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "MODULE_UNAVAILABLE",
            "动物照护模块尚未接入，不能确认该步骤");
    }
}
