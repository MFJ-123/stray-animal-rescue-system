package cn.edu.sar.domain.followup;

import java.time.Instant;
import java.util.List;

/** C6 的对外返回结构，字段与说明书表7.37—表7.41 对齐，全部为扁平标量。 */
public final class FollowUpModels {
    private FollowUpModels() {}
    public record Visit(long id, long adoptionId, int sequenceNo, Instant dueAt, Long reviewerId, boolean overdue,
                        String state, String cancelReason, long version) {}
    public record Feedback(long id, long visitId, long authorId, String detail, String decision, String opinion,
                           List<Long> attachmentIds, Long replacesId, Instant submittedAt) {}
    public record VisitDetail(Visit visit, List<Feedback> feedbacks) {}
    /** 回访计划可由交接流程或补建入口触发，重放只返回既有编号。 */
    public record VisitPlan(List<Long> visitIds, int created) {}
    public record ReturnCase(long id, long adoptionId, String reason, String state, Long receiverId,
                             Instant receivedAt, long version) {}
    public record ReturnReceipt(long returnId, long adoptionId, long receiverId, Instant receivedAt) {}
    public record CreditEvent(long id, long userId, long animalId, long adoptionId, String sourceType, long sourceId,
                              String basis, Instant createdAt) {}
    public record CreditDecision(long id, long eventId, long userId, long actorId, Long parentId, String state,
                                 String reason, Instant createdAt, boolean reviewRequired) {}
    public record HistoryEntry(long adoptionId, long animalId, String animalName, String adopterNickname,
                               Instant effectiveAt, Instant endedAt, String endReason) {}
}
