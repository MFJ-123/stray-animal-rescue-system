package cn.edu.sar.domain.adoption;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.common.api.Versions;
import cn.edu.sar.domain.adoption.AdoptionModels.*;
import cn.edu.sar.domain.followup.CreditService.EligibilityLimited;
import cn.edu.sar.domain.operations.AuditWriter;
import cn.edu.sar.domain.operations.OutboxService;
import cn.edu.sar.persistence.adoption.AdoptionRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.*;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.annotation.Propagation;

/**
 * C5 领养申请与交接。交接由本服务开启外层事务：先处理到期预留，再改动本包记录，
 * 审计与 outbox 在同一事务内登记；跨包（A 授权、C 照护、E 回访）由调用方在同一事务中完成。
 */
@Service
public class AdoptionService {
    /** 预留期 7 个自然日。 */
    public static final Duration RESERVATION_TTL = Duration.ofDays(7);
    private static final Set<String> APPLICANT_EDITABLE = Set.of("SUBMITTED", "UNDER_REVIEW");

    private final AdoptionRepository repo;
    private final AuditWriter audits;
    private final OutboxService events;
    private final Clock clock;
    private final AnimalCarePort animalCare;
    private final FollowUpPort followUp;

    public AdoptionService(AdoptionRepository repo, AuditWriter audits, OutboxService events, Clock clock,
                           org.springframework.beans.factory.ObjectProvider<AnimalCarePort> animalCare,
                           org.springframework.beans.factory.ObjectProvider<FollowUpPort> followUp) {
        this.repo = repo;
        this.audits = audits;
        this.events = events;
        this.clock = clock;
        this.animalCare = animalCare.getIfAvailable(() -> AnimalCarePort.UNAVAILABLE);
        this.followUp = followUp.getIfAvailable(() -> FollowUpPort.UNAVAILABLE);
    }

    // ---------------------------------------------------------------- 申请
    @Transactional
    public ApplicationView submit(long actor, long animalId, String material, String requestId) {
        followUp.requireEligible(actor);
        requireAnimal(animalId);
        animalCare.requireAdoptable(animalId);
        // 受限用户在任何入口都不能推进：提交阶段就拒绝。
        String text = material(material);
        Instant now = clock.instant();
        long id = repo.insertApplication(animalId, actor, text, animalCare.currentConditionVersion(animalId), now);
        audits.append(new AuditWriter.Change(actor, "ADOPTION", "APPLICATION", id, "SUBMIT",
            "", "SUBMITTED", "", requestId));
        events.append("adoption:" + id + ":submitted", "ADOPTION_APPLICATION_SUBMITTED", "ADOPTION_APPLICATION", id,
            Map.of("applicationId", Long.toString(id), "animalId", Long.toString(animalId), "applicantId", Long.toString(actor)));
        return view(repo.application(id, false));
    }

    @Transactional
    public ApplicationView supplement(long actor, long applicationId, String material, long expectedVersion, String requestId) {
        ApplicationRow row = owned(applicationId, actor, true);
        Versions.require(expectedVersion, row.version());
        if (!APPLICANT_EDITABLE.contains(row.state()))
            throw new BusinessException(HttpStatus.CONFLICT, "INVALID_STATE", "当前状态不能补充材料");
        Instant now = clock.instant();
        repo.updateApplication(applicationId, row.state(), null, row.decisionNote(), material(material),
            row.conditionVersion(), expectedVersion, now);
        audits.append(new AuditWriter.Change(actor, "ADOPTION", "APPLICATION", applicationId, "SUPPLEMENT",
            row.state(), row.state(), "", requestId));
        return view(repo.application(applicationId, false));
    }

    @Transactional
    public ApplicationView withdraw(long actor, long applicationId, long expectedVersion, String requestId) {
        ApplicationRow row = owned(applicationId, actor, true);
        Versions.require(expectedVersion, row.version());
        if (!Set.of("SUBMITTED", "UNDER_REVIEW", "RESERVED").contains(row.state()))
            throw new BusinessException(HttpStatus.CONFLICT, "INVALID_STATE", "当前状态不能撤回申请");
        Instant now = clock.instant();
        ReservationRow reservation = repo.reservationByApplication(applicationId, true);
        if (reservation != null && reservation.active()) {
            repo.releaseReservation(reservation.id(), "WITHDRAWN", now);
            repo.cancelHandover(reservation.id());
            animalCare.releaseReservation(actor, row.animalId(), "WITHDRAWN");
        }
        repo.updateApplication(applicationId, "CANCELLED", null, row.decisionNote(), null, row.conditionVersion(), expectedVersion, now);
        audits.append(new AuditWriter.Change(actor, "ADOPTION", "APPLICATION", applicationId, "WITHDRAW",
            row.state(), "CANCELLED", "", requestId));
        events.append("adoption:" + applicationId + ":withdrawn", "ADOPTION_APPLICATION_WITHDRAWN",
            "ADOPTION_APPLICATION", applicationId,
            Map.of("applicationId", Long.toString(applicationId), "animalId", Long.toString(row.animalId())));
        return view(repo.application(applicationId, false));
    }

    // ---------------------------------------------------------------- 审核 + 预留
    @Transactional
    public ApplicationView review(long admin, long applicationId, String action, String note,
                                  long conditionVersion, long expectedVersion, String requestId) {
        if ("APPROVE".equals(action)) {
            var application = repo.application(applicationId, false);
            if (application != null) followUp.requireEligible(application.applicantId());
        }
        expireDue(clock.instant(), 50);
        ApplicationRow row = locked(applicationId);
        Versions.require(expectedVersion, row.version());
        // 本人回避：管理员即使是审核角色，也不能处理自己提交的申请。
        if (row.applicantId() == admin)
            throw new BusinessException(HttpStatus.FORBIDDEN, "SELF_REVIEW_FORBIDDEN", "不能审核本人提交的领养申请");
        if (!Set.of("SUBMITTED", "UNDER_REVIEW").contains(row.state()))
            throw new BusinessException(HttpStatus.CONFLICT, "INVALID_STATE", "当前状态不能审核");
        Instant now = clock.instant();
        String text = note == null ? "" : note.trim();
        if (text.length() > 500) throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "审核意见过长");
        if (conditionVersion < 0) throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "条件版本不能为负数");

        switch (action) {
            case "NEED_INFO" -> {
                repo.updateApplication(applicationId, "UNDER_REVIEW", admin, text, null, row.conditionVersion(), expectedVersion, now);
                repo.insertReview(applicationId, admin, "NEED_INFO", text, now);
                audits.append(new AuditWriter.Change(admin, "ADOPTION", "APPLICATION", applicationId, "REQUEST_INFO",
                    row.state(), "UNDER_REVIEW", text, requestId));
            }
            case "REJECT" -> {
                repo.updateApplication(applicationId, "REJECTED", admin, text, null, row.conditionVersion(), expectedVersion, now);
                repo.insertReview(applicationId, admin, "REJECT", text, now);
                audits.append(new AuditWriter.Change(admin, "ADOPTION", "APPLICATION", applicationId, "REJECT",
                    row.state(), "REJECTED", text, requestId));
                events.append("adoption:" + applicationId + ":rejected", "ADOPTION_APPLICATION_REJECTED",
                    "ADOPTION_APPLICATION", applicationId,
                    Map.of("applicationId", Long.toString(applicationId), "decision", "REJECTED"));
            }
            case "APPROVE" -> {
                animalCare.requireAdoptable(row.animalId());
                // 资格在提交后被暂停时，审核通过这一入口也必须拦住。
                animalCare.reserve(admin, row.animalId());
                try {
                    long reservationId = repo.insertReservation(applicationId, row.animalId(), now, now.plus(RESERVATION_TTL));
                    repo.insertHandover(reservationId, applicationId, row.animalId(), row.applicantId(), now);
                } catch (DuplicateKeyException conflict) {
                    throw new BusinessException(HttpStatus.CONFLICT, "RESERVATION_CONFLICT",
                        "该动物已有有效预留，请释放后再通过申请");
                }
                repo.updateApplication(applicationId, "RESERVED", admin, text, null, animalCare.currentConditionVersion(row.animalId()), expectedVersion, now);
                repo.insertReview(applicationId, admin, "APPROVE", text, now);
                audits.append(new AuditWriter.Change(admin, "ADOPTION", "APPLICATION", applicationId, "RESERVE",
                    row.state(), "RESERVED", text, requestId));
                events.append("adoption:" + applicationId + ":reserved", "ADOPTION_APPLICATION_RESERVED",
                    "ADOPTION_APPLICATION", applicationId,
                    Map.of("applicationId", Long.toString(applicationId), "animalId", Long.toString(row.animalId())));
            }
            default -> throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "不支持的审核动作");
        }
        return view(repo.application(applicationId, false));
    }

    @Transactional
    public void acknowledgeCondition(long actor, long applicationId, long conditionVersion) {
        ApplicationRow row = owned(applicationId, actor, true);
        if (!Set.of("RESERVED", "SUBMITTED", "UNDER_REVIEW").contains(row.state()))
            throw new BusinessException(HttpStatus.CONFLICT, "INVALID_STATE", "当前状态不能确认领养条件");
        // 以 C 当前发布的版本为准；申请里保存的旧版本不允许继续使用。
        long current = animalCare.currentConditionVersion(row.animalId());
        if (conditionVersion != current)
            throw new BusinessException(HttpStatus.CONFLICT, "CONDITION_VERSION_CONFLICT",
                "领养条件已更新，请阅读当前版本后重新确认", Map.of("currentVersion", current));
        Instant now = clock.instant();
        if (row.conditionVersion() != current)
            repo.updateApplication(applicationId, row.state(), null, row.decisionNote(), null,
                current, row.version(), now);
        repo.acknowledgeCondition(applicationId, current, now);
    }

    // ---------------------------------------------------------------- 交接
    @Transactional
    public HandoverView confirmHandover(long actor, long handoverId, long expectedVersion, String requestId) {
        Instant now = clock.instant();
        HandoverRow handover = repo.handover(handoverId, false);
        if (handover == null) throw new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "交接记录不存在");
        boolean applicant = actor == handover.applicantId();
        boolean staff = isAdoptionAdmin(actor);
        if (!applicant && !staff) throw new BusinessException(HttpStatus.FORBIDDEN, "FORBIDDEN", "只有申请人或领养管理员可以确认交接");

        ApplicationRow preview = repo.application(handover.applicationId(), false);
        if (preview == null) throw new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "申请不存在");
        followUp.requireEligible(preview.applicantId());

        // 统一加锁顺序「动物 → 申请 → 预留 → 交接」：
        // 先让 C 锁定动物行并核对条件版本，避免与 C 的暂停/死亡路径（动物 → 申请）反向加锁而死锁。
        animalCare.checkHandover(preview.animalId(), preview.conditionVersion());

        // 到期释放按 申请 → 预留 顺序加锁
        expireDue(now, 200);

        ApplicationRow application = locked(handover.applicationId());
        ReservationRow reservation = repo.reservationByApplication(application.id(), true);
        if (reservation == null || !reservation.active())
            throw new BusinessException(HttpStatus.CONFLICT, "RESERVATION_EXPIRED", "预留已到期或被释放，请重新申请");
        HandoverRow lockedHandover = repo.handover(handoverId, true);
        if (lockedHandover == null) throw new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "交接记录不存在");
        // 申请人没有并发冲突面：重复确认用 COALESCE 保留首次时间；管理员确认才校验版本。
        if (staff) Versions.require(expectedVersion, lockedHandover.version());
        if (!"PENDING".equals(lockedHandover.state()))
            throw new BusinessException(HttpStatus.CONFLICT, "INVALID_STATE", "该交接已完成或已取消");

        if (applicant && !repo.acknowledged(application.id(), application.conditionVersion()))
            throw new BusinessException(HttpStatus.CONFLICT, "CONDITION_NOT_ACKNOWLEDGED", "请先确认当前版本的领养条件与承诺");

        // 按当前身份严格区分两方：申请人只能记申请人确认，管理员只能记管理员确认。
        // 同一方重复确认只保留本方结果（SQL 用 COALESCE 保留首次时间），不会因为重复操作转成另一方。
        if (applicant) repo.confirmAdopter(handoverId, now);
        else repo.confirmStaff(handoverId, actor, now);
        HandoverRow updated = repo.handover(handoverId, true);
        audits.append(new AuditWriter.Change(actor, "ADOPTION", "HANDOVER", handoverId, "CONFIRM_HANDOVER",
            "PENDING", updated.adopterConfirmedAt() != null && updated.staffConfirmedAt() != null ? "BOTH_CONFIRMED" : "ONE_CONFIRMED",
            "", requestId));

        if (updated.adopterConfirmedAt() == null || updated.staffConfirmedAt() == null)
            return handoverView(updated, reservation);

        if (repo.hasActiveAdoption(application.animalId()))
            throw new BusinessException(HttpStatus.CONFLICT, "ADOPTION_CONFLICT", "该动物已有生效中的领养记录");

        animalCare.requireAdoptable(application.animalId());
        long adoptionId = repo.insertAdoption(application.animalId(), application.applicantId(), handoverId, now);
        // 责任转移与回访建档必须和领养写入在同一事务内，任一步失败整体回滚。
        // 回访默认指派给交接前的临时照护人；必须在 finishCareForAdoption 之前取，否则拿到的是领养人。
        // 照护人就是领养人本人时不指派，避免自己核验自己的回访。
        long caretaker = animalCare.caretakerOf(application.animalId());
        Long reviewer = caretaker > 0 && caretaker != application.applicantId() ? caretaker : null;
        animalCare.finishCareForAdoption(actor, application.animalId(), application.applicantId(), adoptionId);
        followUp.createVisitsForAdoption(adoptionId, application.animalId(), application.applicantId(), now, reviewer);
        repo.finishHandover(handoverId);
        repo.releaseReservation(reservation.id(), "HANDED_OVER", now);
        repo.updateApplication(application.id(), "COMPLETED", null, application.decisionNote(), null,
            application.conditionVersion(), application.version(), now);
        repo.terminatePendingApplications(application.animalId(), application.id(), actor, now);

        audits.append(new AuditWriter.Change(actor, "ADOPTION", "ADOPTION", adoptionId, "HANDOVER_COMPLETED",
            "PENDING", "ADOPTED", "", requestId));
        // E 据此生成 7/30/90 日回访计划；事件与业务写入同事务。
        events.append("adoption:" + adoptionId + ":handed-over", "ADOPTION_HANDED_OVER", "ADOPTION", adoptionId,
            Map.of("adoptionId", Long.toString(adoptionId), "animalId", Long.toString(application.animalId()),
                   "applicantId", Long.toString(application.applicantId())));
        return handoverView(repo.handover(handoverId, false), reservation);
    }

    /** 交接确认前的身份复核：申请人本人或领养管理员；对象权限每次写入都重新判定。 */
    @Transactional(readOnly = true)
    public void assertCanConfirm(long actor, long handoverId) {
        HandoverRow row = repo.handover(handoverId, false);
        if (row == null) throw new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "交接记录不存在");
        if (row.applicantId() != actor && !isAdoptionAdmin(actor))
            throw new BusinessException(HttpStatus.FORBIDDEN, "FORBIDDEN", "只有申请人或领养管理员可以确认交接");
    }
    @EventListener
    @Transactional(propagation = Propagation.MANDATORY)
    public void terminateForCredit(EligibilityLimited limit) {
        Instant now = clock.instant();
        for (ApplicationRow application : repo.lockOpenApplications(limit.userId())) {
            ReservationRow reservation = repo.reservationByApplication(application.id(), true);
            if (reservation != null && reservation.active()) {
                repo.releaseReservation(reservation.id(), "TERMINATED", now);
                repo.cancelHandover(reservation.id());
                animalCare.releaseReservation(limit.actor(), application.animalId(), "CREDIT_LIMITED");
            }
            repo.updateApplication(application.id(), "TERMINATED", null, "领养资格受限", null,
                application.conditionVersion(), application.version(), now);
            audits.append(new AuditWriter.Change(limit.actor(), "ADOPTION", "APPLICATION", application.id(),
                "TERMINATE_CREDIT_LIMIT", application.state(), "TERMINATED", "领养资格受限", limit.requestId()));
        }
    }

    // ---------------------------------------------------------------- 到期释放
    /** 定时扫描与页面操作共用这一处规则；只释放，不改写已完成的历史。 */
    @Transactional
    public int expireDue(Instant now, int limit) {
        int released = 0;
        // 先锁申请、再锁预留，和交接路径保持同一加锁顺序，避免与定时任务互相死锁。
        for (ReservationRow candidate : repo.dueReservationsNoLock(now, limit)) {
            ApplicationRow application = repo.application(candidate.applicationId(), true);
            ReservationRow reservation = repo.reservationByApplication(candidate.applicationId(), true);
            if (reservation == null || !reservation.active() || reservation.expiresAt().isAfter(now)) continue;
            repo.releaseReservation(reservation.id(), "EXPIRED", now);
            repo.cancelHandover(reservation.id());
            if (application != null) animalCare.releaseReservation(application.applicantId(), reservation.animalId(), "EXPIRED");
            if (application != null && "RESERVED".equals(application.state())) {
                repo.updateApplication(application.id(), "TERMINATED", null, "EXPIRED", null,
                    application.conditionVersion(), application.version(), now);
                audits.append(new AuditWriter.Change(0, "ADOPTION", "RESERVATION", reservation.id(), "EXPIRE",
                    "ACTIVE", "EXPIRED", "", "-"));
                events.append("adoption:" + application.id() + ":expired", "ADOPTION_RESERVATION_EXPIRED",
                    "ADOPTION_APPLICATION", application.id(),
                    Map.of("applicationId", Long.toString(application.id()), "animalId", Long.toString(reservation.animalId())));
            }
            released++;
        }
        return released;
    }

    // ---------------------------------------------------------------- 查询
    @Transactional(readOnly = true)
    public Page<ApplicationView> mine(long actor, String state, int page, int pageSize) {
        long total = repo.applicationCount(actor, state);
        var items = repo.applications(actor, state, (page - 1) * pageSize, pageSize).stream().map(this::view).toList();
        return new Page<>(items, total, page, pageSize);
    }

    @Transactional(readOnly = true)
    public Page<ApplicationView> all(String state, int page, int pageSize) {
        long total = repo.applicationCount(null, state);
        var items = repo.applications(null, state, (page - 1) * pageSize, pageSize).stream().map(this::view).toList();
        return new Page<>(items, total, page, pageSize);
    }

    @Transactional(readOnly = true)
    public Page<HandoverView> pendingHandovers(int page, int pageSize) {
        var items = repo.pendingHandovers((page - 1) * pageSize, pageSize).stream().map(row -> {
            var reservation = repo.reservationByApplication(row.applicationId(), false);
            return handoverView(row, reservation);
        }).toList();
        return new Page<>(items, items.size(), page, pageSize);
    }

    // ---------------------------------------------------------------- 辅助
    private ApplicationRow locked(long id) {
        ApplicationRow row = repo.application(id, true);
        if (row == null) throw new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "申请不存在");
        return row;
    }

    private ApplicationRow owned(long id, long actor, boolean lock) {
        ApplicationRow row = lock ? locked(id) : repo.application(id, false);
        if (row == null) throw new BusinessException(HttpStatus.NOT_FOUND, "NOT_FOUND", "申请不存在");
        if (row.applicantId() != actor)
            throw new BusinessException(HttpStatus.FORBIDDEN, "OBJECT_FORBIDDEN", "只能操作自己的申请");
        return row;
    }

    private boolean isAdoptionAdmin(long actor) {
        var roles = repo.jdbc().queryForList("SELECT role FROM role_grant WHERE user_id=?", String.class, actor);
        return roles.contains("ADOPTION_ADMIN");
    }

    private void requireAnimal(long animalId) {
        if (animalId <= 0) throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "动物编号不正确");
    }

    private String material(String material) {
        String text = material == null ? "" : material.trim();
        if (text.isEmpty() || text.length() > 1000)
            throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "申请说明需为 1—1000 字");
        return text;
    }

    private ApplicationView view(ApplicationRow row) {
        var reservation = repo.reservationByApplication(row.id(), false);
        String handoverId = null;
        if (reservation != null) {
            var rows = repo.jdbc().queryForList("SELECT id FROM adoption_handover WHERE reservation_id=?", reservation.id());
            if (!rows.isEmpty()) handoverId = String.valueOf(rows.get(0).get("id"));
        }
        var terms = "RESERVED".equals(row.state()) ? animalCare.latestPublishedTerms(row.animalId()) : null;
        long version = terms == null ? row.conditionVersion() : terms.version();
        return new ApplicationView(Long.toString(row.id()), Long.toString(row.animalId()), Long.toString(row.applicantId()),
            repo.nickname(row.applicantId()), row.material(), row.state(), row.decisionNote(), version,
            terms == null ? null : terms.content(), repo.acknowledged(row.id(), version), reservation == null ? null : Long.toString(reservation.id()),
            reservation == null ? null : reservation.expiresAt(), handoverId, row.version(), row.createdAt(), row.updatedAt());
    }

    private HandoverView handoverView(HandoverRow row, ReservationRow reservation) {
        return new HandoverView(Long.toString(row.id()), Long.toString(row.applicationId()), Long.toString(row.animalId()),
            Long.toString(row.applicantId()), repo.nickname(row.applicantId()), row.state(),
            row.adopterConfirmedAt() != null, row.staffConfirmedAt() != null,
            reservation == null ? null : reservation.expiresAt(), row.version(), row.createdAt());
    }
}
