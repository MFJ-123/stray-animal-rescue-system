package cn.edu.sar.domain.followup;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.common.api.Versions;
import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.domain.access.AccessModels.Page;
import cn.edu.sar.domain.followup.AdoptionFacts.Adoption;
import cn.edu.sar.domain.followup.FollowUpModels.*;
import cn.edu.sar.domain.operations.*;
import cn.edu.sar.persistence.followup.FollowUpRepository;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 回访计划、反馈与核验（SAR-SYS-0033、0034）。计划在交接完成时由领养模块调用建立。 */
@Service
public class VisitService {
    public static final int[] OFFSETS = {7, 30, 90};
    private final FollowUpRepository repo;
    private final Clock clock;
    private final CurrentAccess access;
    private final AuditWriter audits;
    private final OutboxService events;
    private final List<AdoptionFacts> adoptions;
    public VisitService(FollowUpRepository repo, Clock clock, CurrentAccess access, AuditWriter audits, OutboxService events,
                        List<AdoptionFacts> adoptions) {
        this.repo = repo; this.clock = clock; this.access = access; this.audits = audits; this.events = events;
        this.adoptions = adoptions;
    }
    /** 交接成功后调用；重复触发只返回既有三条计划。reviewerId 为空表示由领养管理员执行。 */
    @Transactional
    public VisitPlan createVisits(long adoptionId, Instant effectiveAt, Long reviewerId) {
        if (adoptionId <= 0) throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "领养编号无效");
        Long reviewer = assignableReviewer(reviewerId);
        Instant base = effectiveAt == null ? clock.instant() : effectiveAt;
        var ids = new ArrayList<Long>(OFFSETS.length);
        int created = 0;
        for (int i = 0; i < OFFSETS.length; i++) {
            int sequence = i + 1;
            boolean exists = repo.visitBySequence(adoptionId, sequence, false) != null;
            ids.add(repo.ensureVisit(adoptionId, sequence, base.plus(Duration.ofDays(OFFSETS[i])), reviewer));
            if (!exists) created++;
        }
        return new VisitPlan(List.copyOf(ids), created);
    }
    /** 只有有效志愿者才能当核验人；交接前的照护人若是工作人员或已停用，退化为系统生成，由领养管理员核验。 */
    private Long assignableReviewer(Long candidate) {
        if (candidate == null || candidate <= 0) return null;
        try {
            return "ACTIVE".equals(access.load(candidate).volunteerState()) ? candidate : null;
        } catch (RuntimeException absent) {
            return null;
        }
    }

    /** 分钟扫描：到应访日提醒一次，逾期后提醒并把计划标为逾期；待补充的按“要求补充满三日”再提醒一次。 */
    @Transactional
    public int remindVisits(Instant now) {
        int queued = 0;
        for (Visit visit : repo.dueVisits(now)) {
            boolean supplement = visit.state().equals("NEEDS_SUPPLEMENT") && visit.supplementAt() != null;
            if (supplement && now.isBefore(visit.supplementAt().plus(Duration.ofDays(3)))) continue;
            Long recipient = visit.reviewerId();
            if (recipient == null) {
                // 交接时未指定回访人（由领养管理员执行）：提醒改发当前领养人，否则这条提醒没人收。
                Adoption adoption = adoptionOrNull(visit.adoptionId());
                if (adoption == null || !adoption.active()) continue;
                recipient = adoption.userId();
            }
            boolean overdue = now.isAfter(visit.dueAt().plus(Duration.ofDays(3)));
            if (overdue && !visit.overdue())
                repo.updateVisit(visit.id(), visit.state(), true, visit.cancelReason(), visit.supplementAt());
            String key = supplement
                ? "VISIT:" + visit.id() + ":SUPPLEMENT:" + visit.supplementAt().getEpochSecond()
                : "VISIT:" + visit.id() + (overdue ? ":OVERDUE" : ":DUE:" + day(visit.dueAt()));
            events.append(key, "VISIT_REMINDER", "VISIT", visit.id(), Map.of(
                "visitId", Long.toString(visit.id()), "recipientId", Long.toString(recipient),
                "status", supplement ? "SUPPLEMENT" : overdue ? "OVERDUE" : "DUE"));
            queued++;
        }
        return queued;
    }
    /** 反馈由当前领养人提交（SAR-SYS-0034）；指定的回访人负责核验，不代填反馈。 */
    @Transactional
    public VisitDetail feedback(long actor, long visitId, String detail, List<Long> attachments, long expectedVersion, String requestId) {
        Visit visit = required(repo.visit(visitId, true));
        Adoption adoption = adopterOf(visit.adoptionId());
        if (adoption.userId() != actor) throw new BusinessException(HttpStatus.FORBIDDEN, "NOT_ADOPTER", "只有当前领养人可以提交回访反馈");
        if (!Set.of("PLANNED", "NEEDS_SUPPLEMENT").contains(visit.state())) throw new BusinessException(HttpStatus.CONFLICT, "VISIT_STATE", "该回访当前不接受新的反馈，请刷新查看");
        Versions.require(expectedVersion, visit.version());
        Feedback previous = repo.latestFeedback(visitId);
        // 反馈版本跟着“补充后重新提交”递增，旧反馈原样保留（SAR-SYS-0034 C）。
        int feedbackVersion = previous == null ? 1 : previous.version() + 1;
        long feedbackId = repo.insertFeedback(visitId, actor, detail, feedbackVersion, attachments, previous == null ? null : previous.id(), clock.instant());
        repo.updateVisit(visitId, "SUBMITTED", visit.overdue(), visit.cancelReason(), null);
        audits.append(new AuditWriter.Change(actor, "FOLLOWUP", "VISIT", visitId, "VISIT_FEEDBACK_SUBMITTED", visit.state(), "SUBMITTED", detail, requestId));
        events.append("VISIT:" + visitId + ":FEEDBACK:" + feedbackId, "VISIT_FEEDBACK_SUBMITTED", "VISIT", visitId, Map.of(
            "visitId", Long.toString(visitId), "feedbackId", Long.toString(feedbackId)));
        return detail(actor, visitId);
    }
    /** 核验由领养管理员或被指定的有效志愿者办理（SAR-SYS-0034）。 */
    @Transactional
    public VisitDetail review(long actor, long visitId, String decision, String opinion, long expectedVersion, String requestId) {
        Visit visit = required(repo.visit(visitId, true));
        requireReviewer(actor, visit);
        if (!visit.state().equals("SUBMITTED")) throw new BusinessException(HttpStatus.CONFLICT, "VISIT_STATE", "该回访不在待核验状态，请刷新查看");
        Versions.require(expectedVersion, visit.version());
        Feedback latest = repo.latestFeedback(visitId);
        if (latest == null) throw new BusinessException(HttpStatus.CONFLICT, "VISIT_FEEDBACK_MISSING", "回访人尚未提交反馈");
        repo.reviewFeedback(latest.id(), decision, opinion);
        String next = decision.equals("COMPLETED") ? "COMPLETED" : "NEEDS_SUPPLEMENT";
        repo.updateVisit(visitId, next, visit.overdue(), visit.cancelReason(),
            next.equals("NEEDS_SUPPLEMENT") ? clock.instant() : null);
        audits.append(new AuditWriter.Change(actor, "FOLLOWUP", "VISIT", visitId, "VISIT_REVIEWED", "SUBMITTED", next, opinion, requestId));
        events.append("VISIT:" + visitId + ":REVIEW:" + latest.id(), "VISIT_REVIEWED", "VISIT", visitId, Map.of(
            "visitId", Long.toString(visitId), "feedbackId", Long.toString(latest.id()), "decision", next));
        return detail(actor, visitId);
    }
    /** 当前用户参与且未结的回访数（待提交反馈或待核验），用于工作台摘要。 */
    public long countPending(long actor) { return repo.countOpenVisitsInvolving(actor, adoptionsOf(actor)); }
    public VisitDetail detail(long actor, long visitId) {
        Visit visit = repo.visit(visitId, false);
        if (visit == null) throw new BusinessException(HttpStatus.NOT_FOUND, "VISIT_NOT_FOUND", "回访计划不存在");
        if (!mayRead(actor, visit)) throw new BusinessException(HttpStatus.FORBIDDEN, "OBJECT_FORBIDDEN", "无权查看此回访");
        List<Feedback> history = repo.feedbacks(visitId);
        return new VisitDetail(visit, history, history.isEmpty() ? 0 : history.get(history.size() - 1).version(),
            repo.subject(visit.adoptionId()));
    }
    /** “我的回访”按参与关系返回：被指定的核验人，或该领养关系的当前领养人。 */
    public Page<VisitRow> list(long actor, boolean mine, Long adoptionId, String state, int page, int size) {
        Long reviewer = null;
        List<Long> adopted = null;
        var roles = access.load(actor).roles();
        boolean admin = roles.contains("ADOPTION_ADMIN") || roles.contains("SYSTEM_ADMIN");
        if (mine) {
            reviewer = actor;
            adopted = adoptionsOf(actor);
        } else if (!admin) throw new BusinessException(HttpStatus.FORBIDDEN, "OBJECT_FORBIDDEN", "只有领养管理员可以查看全部回访");
        int offset = (page - 1) * size;
        Set<Long> owned = adopted == null ? Set.of() : Set.copyOf(adopted);
        var items = repo.visits(reviewer, adopted, adoptionId, state, offset, size).stream()
            .map(row -> new VisitRow(row.visit(), relationOf(actor, row.visit(), owned, admin), row.subject())).toList();
        return new Page<>(items, repo.countVisits(reviewer, adopted, adoptionId, state), page, size);
    }
    /** 关系判定沿用上面已取到的角色，避免每行再查一次权限。 */
    private String relationOf(long actor, Visit visit, Set<Long> ownedAdoptions, boolean admin) {
        if (ownedAdoptions.contains(visit.adoptionId())) return "ADOPTER";
        if (Objects.equals(visit.reviewerId(), actor)) return "REVIEWER";
        return admin ? "ADMIN" : "OTHER";
    }
    /** 当前用户名下的领养编号；领养模块未接入时为空，列表退化为只看被指定的回访。 */
    private List<Long> adoptionsOf(long actor) {
        for (AdoptionFacts facts : adoptions) {
            List<Long> ids = facts.idsOf(actor);
            if (ids != null) return ids;
        }
        return List.of();
    }
    public boolean mayRead(long actor, Visit visit) {
        if (Objects.equals(visit.reviewerId(), actor)) return true;
        if (isAdopter(actor, visit.adoptionId())) return true;
        var roles = access.load(actor).roles();
        return roles.contains("ADOPTION_ADMIN") || roles.contains("SYSTEM_ADMIN");
    }
    /** 幂等重放时复查：只有当前领养人才能提交反馈。 */
    public void assertCanFeedback(long actor, long visitId) {
        Visit visit = required(repo.visit(visitId, false));
        if (!isAdopter(actor, visit.adoptionId()))
            throw new BusinessException(HttpStatus.FORBIDDEN, "NOT_ADOPTER", "只有当前领养人可以提交回访反馈");
    }
    /** 幂等重放时复查：核验只属于领养管理员或被指定的有效志愿者。 */
    public void assertCanReview(long actor, long visitId) { requireReviewer(actor, required(repo.visit(visitId, false))); }
    /** 判断某人是否为该领养的当前领养人；领养模块未接入时按“不是”处理，由后续查询给出可读提示。 */
    public boolean isAdopter(long actor, long adoptionId) {
        Adoption adoption = adoptionOrNull(adoptionId);
        return adoption != null && adoption.userId() == actor;
    }
    /** 判断某人是否为该回访被指定的、仍然有效的志愿者。 */
    public boolean isAssignee(long actor, Visit visit) {
        return visit.reviewerId() != null && visit.reviewerId() == actor
            && access.load(actor).volunteerState().equals("ACTIVE");
    }
    private void requireReviewer(long actor, Visit visit) {
        if (access.load(actor).roles().contains("ADOPTION_ADMIN")) return;
        if (isAssignee(actor, visit)) return;
        throw new BusinessException(HttpStatus.FORBIDDEN, "NOT_REVIEWER", "只有领养管理员或被指定的有效志愿者可以核验回访");
    }
    private Adoption adopterOf(long adoptionId) {
        if (adoptions.isEmpty()) throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "ADOPTION_UNAVAILABLE",
            "领养模块尚未接入，暂不能提交回访反馈");
        Adoption adoption = adoptionOrNull(adoptionId);
        if (adoption == null) throw new BusinessException(HttpStatus.NOT_FOUND, "ADOPTION_NOT_FOUND", "领养关系不存在");
        if (adoption.endedAt() != null) throw new BusinessException(HttpStatus.CONFLICT, "ADOPTION_ENDED", "该领养关系已经结束，无法提交回访反馈");
        return adoption;
    }
    private Adoption adoptionOrNull(long adoptionId) {
        for (AdoptionFacts facts : adoptions) {
            Adoption adoption = facts.find(adoptionId);
            if (adoption != null) return adoption;
        }
        return null;
    }
    /** 供对象权限策略复用，不改变当前登录身份。 */
    public Visit find(long visitId) { return repo.visit(visitId, false); }
    private static Visit required(Visit visit) {
        if (visit == null) throw new BusinessException(HttpStatus.NOT_FOUND, "VISIT_NOT_FOUND", "回访计划不存在");
        return visit;
    }
    private static String day(Instant value) {
        return LocalDate.ofInstant(value, ZoneOffset.UTC).toString().replace("-", "");
    }
}
