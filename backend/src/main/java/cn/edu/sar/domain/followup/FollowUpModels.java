package cn.edu.sar.domain.followup;

import java.time.Instant;
import java.util.List;

/** C6 的对外返回结构，字段与说明书表7.37—表7.41 对齐，全部为扁平标量。 */
public final class FollowUpModels {
    private FollowUpModels() {}
    /** supplementAt 是最近一次“要求补充”的时刻，用于三日宽限；未处于待补充时为空。 */
    public record Visit(long id, long adoptionId, int sequenceNo, Instant dueAt, Long reviewerId, boolean overdue,
                        Instant supplementAt, String state, String cancelReason, long version) {}
    /** version 是反馈自身的版本：首次提交为 1，每被要求补充后重新提交再加一（SAR-SYS-0034 返回“反馈版本”）。 */
    public record Feedback(long id, long visitId, long authorId, String detail, int version, String decision, String opinion,
                           List<Long> attachmentIds, Long replacesId, Instant submittedAt) {}
    /**
     * 回访对应的动物与领养人快照，用于列表与详情展示；领养编号没有对应领养记录时整段为空。
     * 只读地联表取展示字段，不参与任何判定。
     */
    public record VisitSubject(Long animalId, String animalName, Long adopterId, String adopterAccount, String adopterNickname) {}
    /** feedbackVersion 是最新一条反馈的版本，尚无反馈时为 0。 */
    public record VisitDetail(Visit visit, List<Feedback> feedbacks, int feedbackVersion, VisitSubject subject) {}
    /**
     * 列表行：回访加上“我与它是什么关系”，供界面决定显示提交反馈还是核验入口。
     * ADOPTER 当前领养人，REVIEWER 被指定的核验人，ADMIN 管理角色，OTHER 其他可见者。
     */
    public record VisitRow(Visit visit, String relation, VisitSubject subject) {}
    /** 回访计划可由交接流程或补建入口触发，重放只返回既有编号。 */
    public record VisitPlan(List<Long> visitIds, int created) {}
    public record ReturnCase(long id, long adoptionId, String reason, String state, Long receiverId,
                             Instant receivedAt, long version) {}
    /** 确认接回的返回：领养结束时刻、当前责任人、未结回访状态（SAR-SYS-0031 返回定义）。 */
    public record ReturnReceipt(long returnId, long adoptionId, long receiverId, Instant receivedAt,
                                String unresolvedVisits) {}
    public record CreditEvent(long id, long userId, long animalId, long adoptionId, String sourceType, long sourceId,
                              String basis, Instant createdAt) {}
    /** 可登记信用的真实事实：管理员的退养单、逾期或待反馈的回访，前端只让选，不再手填编号。 */
    public record CreditFact(long sourceId, String sourceType, long animalId, long adoptionId, String label) {}
    public record CreditDecision(long id, long eventId, long userId, long actorId, Long parentId, String state,
                                 String reason, Instant createdAt, boolean reviewRequired) {}
    public record HistoryEntry(long adoptionId, long animalId, String animalName, String adopterNickname,
                               Instant effectiveAt, Instant endedAt, String endReason) {}
}
