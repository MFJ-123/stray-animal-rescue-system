package cn.edu.sar.domain.followup;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.common.api.Versions;
import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.domain.access.AccessModels.Account;
import cn.edu.sar.domain.followup.FollowUpModels.*;
import cn.edu.sar.domain.operations.*;
import cn.edu.sar.persistence.access.AccessRepository;
import cn.edu.sar.persistence.followup.FollowUpRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.*;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 信用事件与资格决定、复核（SAR-SYS-0035）。同一核实事实只登记一次，第二次限制转人工复核。 */
@Service
public class CreditService {
    public record EligibilityLimited(long userId, long actor, String requestId) {}
    private final FollowUpRepository repo;
    private final AccessRepository accounts;
    private final CurrentAccess access;
    private final Clock clock;
    private final AuditWriter audits;
    private final OutboxService events;
    private final ApplicationEventPublisher domainEvents;
    public CreditService(FollowUpRepository repo, AccessRepository accounts, CurrentAccess access, Clock clock,
                         AuditWriter audits, OutboxService events, ApplicationEventPublisher domainEvents) {
        this.repo = repo; this.accounts = accounts; this.access = access; this.clock = clock; this.audits = audits; this.events = events;
        this.domainEvents = domainEvents;
    }
    @Transactional
    public CreditDecision decide(long actor, long userId, long animalId, long adoptionId, String sourceType, long sourceId,
                                 String basis, String decision, long expectedVersion, String requestId) {
        access.requireRole(actor, "ADOPTION_ADMIN");
        Account user = accounts.find(userId, true);
        if (user == null) throw new BusinessException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "账户不存在");
        Versions.require(expectedVersion, user.version());
        if (!Set.of("LIMITED", "CLEARED").contains(decision)) throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "决定只能是限制或解除");
        Instant now = clock.instant();
        long eventId = repo.ensureCreditEvent(userId, animalId, adoptionId, sourceType, sourceId, basis, now);
        var existing = repo.decisions(eventId);
        for (CreditDecision prior : existing) {
            if (prior.parentId() == null && prior.state().equals(decision)) return decorated(prior);
            if (prior.parentId() == null && decision.equals("LIMITED") && prior.state().equals("REVIEW"))
                throw new BusinessException(HttpStatus.CONFLICT, "DECISION_PENDING_REVIEW", "该事实的限制决定正在人工复核");
        }
        // 解除只能回到产生限制的那条事件链上办理：新登记一条“解除”不会影响别的受限事实，提示走复核。
        boolean sameChainLimited = existing.stream().anyMatch(prior -> prior.parentId() == null && prior.state().equals("LIMITED"));
        if (decision.equals("CLEARED") && !sameChainLimited && repo.hasUnresolvedLimit(userId))
            throw new BusinessException(HttpStatus.CONFLICT, "CLEARED_REQUIRES_REVIEW",
                "该账户仍有一条未解除的限制，请到“我的信用”里对该决定申请复核，由管理员办理解除");
        boolean second = decision.equals("LIMITED") && repo.countLimited(userId) >= 1;
        String state = second ? "REVIEW" : decision;
        long id = repo.insertDecision(eventId, userId, actor, null, state, basis, now);
        if (state.equals("LIMITED")) domainEvents.publishEvent(new EligibilityLimited(userId, actor, requestId));
        audits.append(new AuditWriter.Change(actor, "FOLLOWUP", "USER", userId, "CREDIT_DECISION_" + state, "NONE", state, basis, requestId));
        events.append("CREDIT:" + id + ":" + state, "CREDIT_DECISION", "USER", userId, Map.of(
            "decisionId", Long.toString(id), "eventId", Long.toString(eventId), "userId", Long.toString(userId), "decision", state));
        return decorated(repo.decision(id, false));
    }
    @Transactional
    public CreditDecision reviewDecision(long actor, long decisionId, String state, String reason, long expectedVersion, String requestId) {
        String target = state == null || state.isBlank() ? "REVIEW" : state;
        if (!Set.of("REVIEW", "LIMITED", "CLEARED").contains(target))
            throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "复核结论只能是待复核、维持限制或解除");
        if (target.equals("REVIEW")) {
            CreditDecision limited = repo.decision(decisionId, true);
            if (limited == null) throw new BusinessException(HttpStatus.NOT_FOUND, "DECISION_NOT_FOUND", "决定不存在");
            assertCanReview(actor, decisionId);
            if (!limited.state().equals("LIMITED"))
                throw new BusinessException(HttpStatus.CONFLICT, "DECISION_STATE", "只能对已限制的决定申请复核");
            boolean pending = repo.decisions(limited.eventId()).stream()
                .anyMatch(value -> value.parentId() != null && value.parentId() == limited.id() && value.state().equals("REVIEW"));
            if (pending) throw new BusinessException(HttpStatus.CONFLICT, "REVIEW_PENDING", "该决定已有待处理复核");
            long reviewId = repo.insertDecision(limited.eventId(), limited.userId(), actor, limited.id(), "REVIEW", reason, clock.instant());
            audits.append(new AuditWriter.Change(actor, "FOLLOWUP", "USER", limited.userId(), "CREDIT_REVIEW_REQUESTED", "LIMITED", "REVIEW", reason, requestId));
            events.append("CREDIT:" + reviewId + ":REVIEW", "CREDIT_DECISION", "USER", limited.userId(), Map.of(
                "decisionId", Long.toString(reviewId), "eventId", Long.toString(limited.eventId()),
                "userId", Long.toString(limited.userId()), "decision", "REVIEW"));
            return decorated(repo.decision(reviewId, false));
        }
        access.requireRole(actor, "ADOPTION_ADMIN");
        CreditDecision preview = repo.decision(decisionId, false);
        if (preview == null) throw new BusinessException(HttpStatus.NOT_FOUND, "DECISION_NOT_FOUND", "决定不存在");
        Account user = accounts.find(preview.userId(), true);
        CreditDecision parent = repo.decision(decisionId, true);
        if (parent == null) throw new BusinessException(HttpStatus.NOT_FOUND, "DECISION_NOT_FOUND", "决定不存在");
        if (!parent.state().equals("REVIEW")) throw new BusinessException(HttpStatus.CONFLICT, "DECISION_STATE", "该决定不在待复核状态");
        // 锁住原记录后再看是否已有最终结论：两名管理员先后提交“维持”和“解除”时只有一个生效。
        boolean decided = repo.decisions(parent.eventId()).stream()
            .anyMatch(value -> value.parentId() != null && value.parentId() == parent.id()
                && Set.of("LIMITED", "CLEARED").contains(value.state()));
        if (decided) throw new BusinessException(HttpStatus.CONFLICT, "REVIEW_ALREADY_DECIDED", "该复核已有最终结论，请刷新查看");
        if (user == null) throw new BusinessException(HttpStatus.NOT_FOUND, "ACCOUNT_NOT_FOUND", "账户不存在");
        Versions.require(expectedVersion, user.version());
        long id = repo.insertDecision(parent.eventId(), parent.userId(), actor, parent.id(), target, reason, clock.instant());
        if (target.equals("LIMITED")) domainEvents.publishEvent(new EligibilityLimited(parent.userId(), actor, requestId));
        audits.append(new AuditWriter.Change(actor, "FOLLOWUP", "USER", parent.userId(), "CREDIT_REVIEWED", "REVIEW", target, reason, requestId));
        events.append("CREDIT:" + id + ":" + target, "CREDIT_DECISION", "USER", parent.userId(), Map.of(
            "decisionId", Long.toString(id), "eventId", Long.toString(parent.eventId()), "userId", Long.toString(parent.userId()), "decision", target));
        return decorated(repo.decision(id, false));
    }
    /** 登记页的候选事实：只列这个用户真实产生的退养单与回访。 */
    public List<CreditFact> factsOf(long actor, long userId) {
        access.requireRole(actor, "ADOPTION_ADMIN");
        return repo.creditFacts(userId);
    }

    /**
     * 账户是否处在未解除的信用限制中（SAR-SYS-0035 维护的限制口径）。
     * 供领养模块在提交申请、审核通过、交接确认三处查询；只读，可在调用方事务内安全使用。
     */
    public boolean isLimited(long userId) {
        return repo.hasUnresolvedLimit(userId);
    }

    /**
     * 领养前置校验：受限账户直接拒绝，错误码 APPLICANT_LIMITED（409），与“越权”区分开。
     * 需要自行组装提示时改用 {@link #isLimited(long)}。
     */
    @Transactional
    public void requireEligible(long userId) {
        accounts.find(userId, true);
        if (repo.hasUnresolvedLimitForUpdate(userId)) {
            throw new BusinessException(HttpStatus.CONFLICT, "APPLICANT_LIMITED", "该账户存在未解除的信用限制，暂不能办理领养");
        }
    }

    /** 复核申请的办理身份：本人或被授权的领养管理员。 */
    public void assertCanReview(long actor, long decisionId) {
        CreditDecision parent = repo.decision(decisionId, false);
        if (parent == null) throw new BusinessException(HttpStatus.NOT_FOUND, "DECISION_NOT_FOUND", "决定不存在");
        if (parent.userId() == actor) return;
        access.requireRole(actor, "ADOPTION_ADMIN");
    }
    /** 幂等重放时复查：信用决定只属于领养管理员。 */
    public void assertCanDecide(long actor) { access.requireRole(actor, "ADOPTION_ADMIN"); }
    public List<CreditDecision> ofUser(long actor, long userId) {
        var roles = access.load(actor).roles();
        // 验收用例 TC-21：查询范围只限本人与领养管理员，系统管理角色不得越权查看他人信用记录。
        if (actor != userId && !roles.contains("ADOPTION_ADMIN"))
            throw new BusinessException(HttpStatus.FORBIDDEN, "OBJECT_FORBIDDEN", "无权查看他人的信用记录");
        return repo.decisionsOfUser(userId, 50).stream().map(CreditService::decorated).toList();
    }
    private static CreditDecision decorated(CreditDecision value) {
        if (value == null) return null;
        return new CreditDecision(value.id(), value.eventId(), value.userId(), value.actorId(), value.parentId(), value.state(),
            value.reason(), value.createdAt(), value.state().equals("REVIEW"));
    }
}
