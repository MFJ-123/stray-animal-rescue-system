package cn.edu.sar.domain.adoption;

import java.time.Instant;
import java.util.List;

/** C5 领养申请与交接的对外视图。字段只含可公开的标量，不返回材料原文以外的个人信息。 */
public final class AdoptionModels {
    private AdoptionModels() {}

    public record ApplicationView(String id, String animalId, String applicantId, String nickname, String material,
                                  String state, String decisionNote, long conditionVersion, String conditionText, boolean conditionAcknowledged,
                                  String reservationId, Instant reservationExpiresAt, String handoverId,
                                  long version, Instant createdAt, Instant updatedAt) {}

    public record ReservationView(String id, String applicationId, String animalId, Instant reservedAt,
                                  Instant expiresAt, boolean active) {}

    public record HandoverView(String id, String applicationId, String animalId, String applicantId, String nickname,
                               String state, boolean adopterConfirmed, boolean staffConfirmed,
                               Instant expiresAt, long version, Instant createdAt) {}

    public record AdoptionView(String id, String animalId, String applicantId, Instant adoptedAt) {}

    public record Page<T>(List<T> items, long total, int page, int pageSize) {}

    /** 申请与预留的内部行，供仓储在事务内读取。 */
    public record ApplicationRow(long id, long animalId, long applicantId, String material, String state,
                                 Long reviewerId, String decisionNote, long conditionVersion, long version,
                                 Instant createdAt, Instant updatedAt) {}

    public record ReservationRow(long id, long applicationId, long animalId, Instant reservedAt, Instant expiresAt,
                                 Instant releasedAt, String releaseReason, boolean active, long version) {}

    public record HandoverRow(long id, long reservationId, long applicationId, long animalId, long applicantId, Instant adopterConfirmedAt,
                              Instant staffConfirmedAt, Long staffId, String state, long version, Instant createdAt) {}
}
