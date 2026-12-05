package cn.edu.sar.domain.adoption;

import java.time.Instant;

/**
 * C5 对 E（退养回访）的调用端口。E 未接入时失败关闭。
 */
public interface FollowUpPort {

    /** 申请人领养资格：被人工限制或存在未结严重事件时拒绝。 */
    void requireEligible(long applicantId);

    /** 交接完成后建立第 7、30、90 日三次回访，加入调用方事务。 */
    void createVisitsForAdoption(long adoptionId, long animalId, long applicantId, Instant handoverAt);

    FollowUpPort UNAVAILABLE = new FollowUpPort() {
        @Override public void requireEligible(long applicantId) { throw unavailable(); }
        @Override public void createVisitsForAdoption(long adoptionId, long animalId, long applicantId, Instant handoverAt) {
            throw unavailable();
        }
    };

    private static cn.edu.sar.common.api.BusinessException unavailable() {
        return new cn.edu.sar.common.api.BusinessException(
            org.springframework.http.HttpStatus.SERVICE_UNAVAILABLE, "MODULE_UNAVAILABLE",
            "退养回访模块尚未接入，不能确认该步骤");
    }
}
