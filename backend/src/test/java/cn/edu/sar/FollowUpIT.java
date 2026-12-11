package cn.edu.sar;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.domain.access.*;
import cn.edu.sar.domain.followup.*;
import cn.edu.sar.domain.followup.AdoptionFacts.Adoption;
import cn.edu.sar.domain.followup.FollowUpModels.Feedback;
import cn.edu.sar.domain.followup.FollowUpModels.Visit;
import cn.edu.sar.domain.operations.*;
import cn.edu.sar.jobs.OutboxJob;
import cn.edu.sar.persistence.access.AccessRepository;
import cn.edu.sar.persistence.followup.FollowUpRepository;
import java.time.*;
import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.*;
import org.springframework.context.annotation.*;
import org.springframework.transaction.*;
import org.springframework.transaction.support.TransactionTemplate;
import static org.assertj.core.api.Assertions.*;

/** C6/C7 的验收用例：回访计划唯一、反馈核验、逾期提醒、举报处置与统计口径。需要 MySQL（见 tests/README.md）。 */
@SpringBootTest(properties = "sar.followup.reminders-enabled=false")
class FollowUpIT {
    @Autowired VisitService visits;
    @Autowired ReturnService returns;
    @Autowired CreditService credit;
    @Autowired MessageService messages;
    @Autowired ReportService reports;
    @Autowired StatisticsService statistics;
    @Autowired OutboxService events;
    @Autowired OutboxJob job;
    @Autowired AccessService access;
    @Autowired AccessRepository accounts;
    @Autowired FollowUpRepository repo;
    @Autowired PlatformTransactionManager transactions;
    @Autowired TestClock clock;
    @Autowired FakeAdoptions adoptions;
    TransactionTemplate tx;
    final List<Long> createdAdmins = new ArrayList<>();
    /** 用例里为了验证越权而临时授过管理角色的账户，结束时一并收回，避免影响「最后一名管理员」这类用例。 */
    final List<Long> temporaryGrants = new ArrayList<>();
    long adoptAdmin, reviewer, other, reporter, system, adopter;
    long adoptionId = 900000L + new Random().nextInt(99999);

    String suffix() { return UUID.randomUUID().toString().replace("-", ""); }

    @BeforeEach void setup() {
        clock.now.set(Instant.parse("2026-11-17T01:00:00Z"));
        tx = new TransactionTemplate(transactions);
        system = administrator();
        adoptAdmin = account("ADOPTION_ADMIN");
        reviewer = volunteer();
        other = volunteer();
        reporter = account(null);
        adopter = account(null);
        adoptions.adopt(adoptionId, 4200L + new Random().nextInt(999), adopter, clock.instant());
    }

    private long publicAnimal() {
        String name = suffix().substring(0, 16);
        accounts.jdbc().update("""
            INSERT INTO animal(type_id,name,source,state,created_at,updated_at)
            SELECT id,?,'验收','AVAILABLE',UTC_TIMESTAMP(),UTC_TIMESTAMP() FROM animal_type WHERE code='CAT'
            """, name);
        return accounts.jdbc().queryForObject("SELECT id FROM animal WHERE name=?", Long.class, name);
    }

    long account(String role) {
        long id = Long.parseLong(access.register("fu" + suffix().substring(0, 16), "FixtureOnly123", "回访测试").id());
        if (role != null) accounts.jdbc().update("INSERT INTO role_grant(user_id,role) VALUES(?,?)", id, role);
        return id;
    }

    /** 管理角色都授上，受理申请与处置举报都要用；已有“管理角色齐全”的系统管理员时直接复用，避免影响“最后一名系统管理员”的用例。 */
    long administrator() {
        Long existing = accounts.jdbc().query(
            "SELECT g.user_id FROM role_grant g WHERE g.role='SYSTEM_ADMIN'"
                + " AND EXISTS(SELECT 1 FROM role_grant r WHERE r.user_id=g.user_id AND r.role='RESCUE_ADMIN')"
                + " ORDER BY g.user_id LIMIT 1",
            rs -> rs.next() ? rs.getLong(1) : null);
        if (existing != null) {
            return existing;
        }
        long id = account(null);
        for (String role : AccessService.MANAGEMENT_ROLES) {
            accounts.jdbc().update("INSERT IGNORE INTO role_grant(user_id,role) VALUES(?,?)", id, role);
        }
        createdAdmins.add(id);
        return id;
    }

    /** 本类临时造出来的管理员在用例结束后撤掉全部角色，避免其他用例看到多个管理员或残留管理角色。 */
    @AfterEach void releaseCreatedAdministrators() {
        for (Long id : createdAdmins) {
            accounts.jdbc().update("DELETE FROM role_grant WHERE user_id=?", id);
        }
        for (Long id : temporaryGrants) {
            accounts.jdbc().update("DELETE FROM role_grant WHERE user_id=?", id);
        }
        createdAdmins.clear();
        temporaryGrants.clear();
    }

    /** 信用事件按“来源类型+来源编号”全局去重，这里每次用新编号，避免复用旧库时命中上一轮的核实事实。 */
    long fact() { return 700000L + new Random().nextInt(99999); }

    /** 注册后走申请受理，拿到 ACTIVE 的志愿者资格；回访人与接回人都要求这一状态。 */
    long volunteer() {
        long id = account(null);
        var application = access.apply(id, "我愿意参与救助并遵守工作安排", "fuapply" + suffix(), "r");
        access.review(system, Long.parseLong(application.id()), "APPROVED", "材料完整审核通过授予资格", 0, "r");
        return id;
    }

    @Test void visitPlanIsCreatedOncePerSequenceAndCannotExceedThree() {
        var plan = visits.createVisits(adoptionId, clock.instant(), reviewer);
        assertThat(plan.created()).isEqualTo(3);
        assertThat(visits.createVisits(adoptionId, clock.instant(), reviewer).created()).isZero();
        var mine = visits.list(reviewer, true, adoptionId, null, 1, 20);
        assertThat(mine.items()).hasSize(3).extracting(row -> row.visit().sequenceNo()).containsExactly(1, 2, 3);
        assertThat(mine.items()).extracting(row -> row.visit().dueAt())
            .containsExactly(clock.instant().plus(7, java.time.temporal.ChronoUnit.DAYS),
                clock.instant().plus(30, java.time.temporal.ChronoUnit.DAYS),
                clock.instant().plus(90, java.time.temporal.ChronoUnit.DAYS));
    }

    /** “我的回访”按参与关系返回：领养人看得到自己要反馈的那条，被指定的志愿者看得到要核验的那条。 */
    @Test void myVisitsCoverBothAdopterAndAssignee() {
        visits.createVisits(adoptionId, clock.instant(), reviewer);
        var adopterRows = visits.list(adopter, true, null, null, 1, 20);
        assertThat(adopterRows.items()).hasSize(3)
            .extracting(row -> row.visit().adoptionId()).containsOnly(adoptionId);
        assertThat(adopterRows.items()).extracting(row -> row.relation()).containsOnly("ADOPTER");
        assertThat(visits.countPending(adopter)).isEqualTo(3);
        assertThat(visits.list(reviewer, true, null, null, 1, 20).items()).hasSize(3)
            .extracting(row -> row.relation()).containsOnly("REVIEWER");
        assertThat(visits.list(other, true, null, null, 1, 20).items()).isEmpty();
        var first = adopterRows.items().get(0).visit();
        assertThat(visits.feedback(adopter, first.id(), "动物已适应新家，饮食与作息正常，按要求回访。", List.of(1L),
            first.version(), suffix()).visit().state()).isEqualTo("SUBMITTED");
    }

    /** 需求 0034：当前领养人提交反馈，领养管理员或被指定的有效志愿者核验；两类无关账户都被拒绝。 */
    @Test void feedbackAndReviewFollowTheResponsibilityChain() {
        long visitId = visits.createVisits(adoptionId, clock.instant(), reviewer).visitIds().get(0);
        long version = visits.detail(reviewer, visitId).visit().version();
        assertThatThrownBy(() -> visits.feedback(other, visitId, "越权提交反馈内容二十个字以上。", List.of(1L), version, suffix()))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        assertThatThrownBy(() -> visits.feedback(reviewer, visitId, "回访人替领养人提交反馈，应被拒绝。", List.of(1L), version, suffix()))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        var submitted = visits.feedback(adopter, visitId, "动物已适应新家，饮食与作息正常，按要求回访。", List.of(1L), version, suffix());
        assertThat(submitted.visit().state()).isEqualTo("SUBMITTED");
        assertThatThrownBy(() -> visits.feedback(adopter, visitId, "重复提交应被状态挡住，内容凑够二十个字。", List.of(1L),
            submitted.visit().version(), suffix())).isInstanceOfSatisfying(BusinessException.class,
            e -> assertThat(e.status().value()).isEqualTo(409));
        assertThatThrownBy(() -> visits.review(adopter, visitId, "COMPLETED", "领养人不能核验自己的反馈", submitted.visit().version(), suffix()))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        assertThatThrownBy(() -> visits.review(other, visitId, "COMPLETED", "未被指派的志愿者不能核验", submitted.visit().version(), suffix()))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        var reviewed = visits.review(reviewer, visitId, "NEEDS_SUPPLEMENT", "缺少居住照片说明", submitted.visit().version(), suffix());
        assertThat(reviewed.visit().state()).isEqualTo("NEEDS_SUPPLEMENT");
        var supplemented = visits.feedback(adopter, visitId, "补充说明：已完成阳台防护网加装并拍照留档。", List.of(2L),
            reviewed.visit().version(), suffix());
        assertThat(supplemented.visit().state()).isEqualTo("SUBMITTED");
        assertThat(visits.review(adoptAdmin, visitId, "COMPLETED", "管理员核验通过", supplemented.visit().version(), suffix())
            .visit().state()).isEqualTo("COMPLETED");
        assertThat(visits.detail(adoptAdmin, visitId).feedbacks()).hasSize(2);
    }

    /** 只有本人与领养管理员能查信用记录，系统管理角色也不得越权（TC-21）。 */
    @Test void creditHistoryIsLimitedToOwnerAndAdoptionAdministrator() {
        credit.decide(adoptAdmin, adopter, 4200L, adoptionId, "MANUAL", fact(), "动物健康状态与交接记录不符",
            "LIMITED", 0, suffix());
        var systemOnly = account("SYSTEM_ADMIN");
        temporaryGrants.add(systemOnly);
        assertThatThrownBy(() -> credit.ofUser(systemOnly, adopter))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        assertThat(credit.ofUser(adopter, adopter)).isNotEmpty();
        assertThat(credit.ofUser(adoptAdmin, adopter)).isNotEmpty();
    }

    /** 同一份复核只能有一个最终结论：第二名管理员再提交就被拒。 */
    @Test void reviewAcceptsOnlyOneFinalConclusion() {
        var limited = credit.decide(adoptAdmin, adopter, 4200L, adoptionId, "MANUAL", fact(), "重复提交不实材料",
            "LIMITED", 0, suffix());
        var review = credit.reviewDecision(adopter, limited.id(), null, "材料由他人代填，申请复核", 0, suffix());
        assertThat(review.state()).isEqualTo("REVIEW");
        var decided = credit.reviewDecision(adoptAdmin, review.id(), "LIMITED", "维持限制", 0, suffix());
        assertThat(decided.state()).isEqualTo("LIMITED");
        assertThatThrownBy(() -> credit.reviewDecision(adoptAdmin, review.id(), "CLEARED", "另一名管理员试图解除", 0, suffix()))
            .isInstanceOfSatisfying(BusinessException.class, e -> {
                assertThat(e.status().value()).isEqualTo(409);
                assertThat(e.code()).isEqualTo("REVIEW_ALREADY_DECIDED");
            });
    }

    /** D 侧在提交、审核、交接三处调用的资格校验：受限即拒（409 APPLICANT_LIMITED），复核期间仍受限，解除后放行。 */
    @Test void creditLimitIsVisibleToAdoptionModule() {
        assertThat(credit.isLimited(adopter)).isFalse();
        credit.requireEligible(adopter);
        var limited = credit.decide(adoptAdmin, adopter, 4200L, adoptionId, "MANUAL", fact(), "交接后连续两次无法联系",
            "LIMITED", 0, suffix());
        assertThat(credit.isLimited(adopter)).isTrue();
        assertThatThrownBy(() -> credit.requireEligible(adopter))
            .isInstanceOfSatisfying(BusinessException.class, e -> {
                assertThat(e.status().value()).isEqualTo(409);
                assertThat(e.code()).isEqualTo("APPLICANT_LIMITED");
            });
        var review = credit.reviewDecision(adopter, limited.id(), null, "已说明期间情况，申请复核", 0, suffix());
        assertThat(credit.isLimited(adopter)).as("复核还没有结论，仍算受限").isTrue();
        credit.reviewDecision(adoptAdmin, review.id(), "CLEARED", "复核属实，解除限制", 0, suffix());
        assertThat(credit.isLimited(adopter)).isFalse();
        credit.requireEligible(adopter);
    }

    /** 另起一条事实登记“解除”不能解除既有受限：应走复核，否则必须直接拒绝（409 CLEARED_REQUIRES_REVIEW）。 */
    @Test void clearingOutsideReviewIsRejected() {
        credit.decide(adoptAdmin, adopter, 4200L, adoptionId, "MANUAL", fact(), "交接后连续两次无法联系", "LIMITED", 0, suffix());
        assertThatThrownBy(() -> credit.decide(adoptAdmin, adopter, 4200L, adoptionId, "MANUAL", fact(), "换一条事实登记解除", "CLEARED", 0, suffix()))
            .isInstanceOfSatisfying(BusinessException.class, e -> {
                assertThat(e.status().value()).isEqualTo(409);
                assertThat(e.code()).isEqualTo("CLEARED_REQUIRES_REVIEW");
            });
    }

    /** D 的交接事务：createVisits 加入外层事务；后续步骤抛异常时三条计划一起回滚，重跑才重新生成。 */
    @Test void visitCreationJoinsCallerTransactionAndRollsBackWithIt() {
        long pending = 800000L + new Random().nextInt(99999);
        assertThatThrownBy(() -> tx.execute(status -> {
            assertThat(visits.createVisits(pending, clock.instant(), null).created()).isEqualTo(3);
            assertThat(repo.visitBySequence(pending, 1, false)).isNotNull();
            throw new IllegalStateException("交接的后续步骤失败");
        })).isInstanceOf(IllegalStateException.class);
        for (int sequence = 1; sequence <= 3; sequence++) {
            assertThat(repo.visitBySequence(pending, sequence, false)).as("第 %s 条已随外层事务回滚", sequence).isNull();
        }
        assertThat(visits.createVisits(pending, clock.instant(), null).created()).isEqualTo(3);
        assertThat(visits.createVisits(pending, clock.instant(), null).created()).as("同一领养重放不再新增").isZero();
    }

    /** 交接前的照护人只有有效志愿者才当核验人；普通账户按系统生成处理，避免回访卡在无资格的人手里。 */
    @Test void onlyActiveVolunteerBecomesReviewer() {
        long plan = 860000L + new Random().nextInt(99999);
        long owner = account(null);
        adoptions.adopt(plan, 4400L, owner, clock.instant());
        visits.createVisits(plan, clock.instant(), account(null));
        assertThat(repo.visitBySequence(plan, 1, false).reviewerId()).as("普通用户不能当核验人").isNull();

        long assignee = volunteer();
        long second = plan + 1;
        adoptions.adopt(second, 4401L, owner, clock.instant());
        visits.createVisits(second, clock.instant(), assignee);
        assertThat(repo.visitBySequence(second, 1, false).reviewerId()).isEqualTo(assignee);
    }

    /** D 建计划时 reviewerId 为空（由领养管理员执行）：到点提醒改发当前领养人，不再无人接收。 */
    @Test void reminderFallsBackToAdopterWhenNoReviewerAssigned() {
        long handover = 850000L + new Random().nextInt(99999);
        long owner = account(null);
        adoptions.adopt(handover, 4300L, owner, clock.instant());
        long visitId = visits.createVisits(handover, clock.instant(), null).visitIds().get(0);
        clock.now.set(clock.instant().plus(8, java.time.temporal.ChronoUnit.DAYS));
        visits.remindVisits(clock.instant());
        job.run();
        job.run();
        var inbox = messages.inbox(owner, Boolean.FALSE, 1, 50);
        assertThat(inbox.items()).anySatisfy(item -> assertThat(item.eventKey()).startsWith("VISIT:" + visitId + ":"));
    }

    /** 需求 0031「本人可撤销」：他人不能撤销，已接回的不能再撤销，撤销后记录保留。 */
    @Test void returnRequestCanBeWithdrawnByAdopterOnly() {
        var request = returns.request(adopter, adoptionId, "家中老人过敏，无法继续照护", suffix());
        assertThat(request.state()).isEqualTo("PENDING");
        assertThatThrownBy(() -> returns.withdraw(other, request.id(), "他人尝试撤销", request.version(), suffix()))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        var withdrawn = returns.withdraw(adopter, request.id(), "已与救助站沟通，继续照护", request.version(), suffix());
        assertThat(withdrawn.state()).isEqualTo("CANCELLED");
        assertThatThrownBy(() -> returns.withdraw(adopter, request.id(), "重复撤销", withdrawn.version(), suffix()))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.status().value()).isEqualTo(409));
        assertThat(returns.list(adopter, "CANCELLED", 1, 20).items()).anySatisfy(item -> assertThat(item.id()).isEqualTo(request.id()));
    }

    @Test void overdueReminderWritesOneMessagePerDay() {
        long visitId = visits.createVisits(adoptionId, clock.instant(), reviewer).visitIds().get(0);
        clock.now.set(clock.instant().plus(11, java.time.temporal.ChronoUnit.DAYS));
        // 同库其他用例也会留下到期回访，这里只断言“本次这条”提醒恰好一条。
        String key = "VISIT:" + visitId + ":OVERDUE";
        assertThat(visits.remindVisits(clock.instant())).isGreaterThanOrEqualTo(1);
        visits.remindVisits(clock.instant());
        job.run();
        job.run();
        var inbox = messages.inbox(reviewer, Boolean.FALSE, 1, 50);
        assertThat(inbox.unreadCount()).isGreaterThanOrEqualTo(1);
        assertThat(inbox.items()).filteredOn(item -> item.eventKey().equals(key)).singleElement()
            .satisfies(item -> assertThat(item.summary()).contains("逾期"));
        assertThat(visits.detail(reviewer, visitId).visit().overdue()).isTrue();
        messages.markAllRead(reviewer);
        assertThat(repo.countOpenVisitsOfReviewer(reviewer)).isEqualTo(3);
    }

    @Test void reportCanBeResolvedOncePerVersion() {
        var report = reports.submit(reporter, "ANIMAL", publicAnimal(), "SPAM", "重复发布广告内容，影响浏览。", suffix());
        assertThat(report.state()).isEqualTo("PENDING");
        assertThatThrownBy(() -> reports.resolve(reporter, report.id(), "KEEP", "本人尝试自处置", report.version(), suffix()))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.status().value()).isEqualTo(403));
        var resolved = reports.resolve(system, report.id(), "KEEP", "内容与救助相关，保留公开。", report.version(), suffix());
        assertThat(resolved.state()).isEqualTo("RESOLVED");
        assertThatThrownBy(() -> reports.resolve(system, report.id(), "HIDE", "过期版本应被拒绝", report.version(), suffix()))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.status().value()).isEqualTo(409));
        assertThat(reports.list(reporter, "RESOLVED", 1, 20).items()).anySatisfy(item -> assertThat(item.id()).isEqualTo(report.id()));
    }

    @Test void followupStatisticsUseLocalFactsAndRejectUnknownDimensions() {
        visits.createVisits(adoptionId, clock.instant(), reviewer);
        var summary = statistics.summary(LocalDate.now(clock).minusDays(1), LocalDate.now(clock).plusDays(1), "FOLLOWUP", null);
        assertThat(summary.rows()).anySatisfy(row -> assertThat(row.key()).isEqualTo("VISIT_PLANNED"));
        assertThat(summary.rows()).allSatisfy(row -> assertThat(row.dimension()).isEqualTo("FOLLOWUP"));
        assertThat(statistics.exportCsv(LocalDate.now(clock).minusDays(1), LocalDate.now(clock).plusDays(1), "FOLLOWUP", null))
            .startsWith("\uFEFF维度,口径,数量");
        assertThatThrownBy(() -> statistics.summary(null, null, "UNKNOWN_DIMENSION", null))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.status().value()).isEqualTo(503));
    }

    @Test void outboxKeepsVisitReminderProviderSingle() {
        assertThat(events).isNotNull();
        assertThat(credit).isNotNull();
    }

    static class TestClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now.get(); }
    }

    /** D 的领养模块尚未合入，这里用内存替身提供“某领养属于谁”的事实，供回访反馈与退养撤销判权限。 */
    static class FakeAdoptions implements AdoptionFacts {
        final Map<Long, Adoption> rows = new ConcurrentHashMap<>();
        void adopt(long id, long animalId, long userId, Instant effectiveAt) {
            rows.put(id, new Adoption(id, animalId, userId, effectiveAt, null, null, "小白", "领养人"));
        }
        public Adoption find(long adoptionId) { return rows.get(adoptionId); }
        public List<Long> idsOf(long userId) {
            return rows.values().stream().filter(value -> value.userId() == userId).map(Adoption::id).toList();
        }
        public List<Adoption> history(long animalId, Long adoptionId, Instant from, Instant to, int offset, int limit) {
            return rows.values().stream()
                .filter(value -> adoptionId == null || value.id() == adoptionId)
                .filter(value -> animalId <= 0 || value.animalId() == animalId)
                .skip(offset).limit(limit).toList();
        }
        public long countHistory(long animalId, Long adoptionId, Instant from, Instant to) {
            return history(animalId, adoptionId, from, to, 0, Integer.MAX_VALUE).size();
        }
        public void end(long adoptionId, String cause, long sourceId) {
            Adoption value = rows.get(adoptionId);
            if (value != null && value.active()) {
                rows.put(adoptionId, new Adoption(value.id(), value.animalId(), value.userId(), value.effectiveAt(),
                    Instant.now(), cause, value.animalName(), value.adopterNickname()));
            }
        }
    }

    /** 0033「待补充超三日再提醒」：要求补充满三日才提醒一次，同一条计划不重复投递。 */
    @Test void supplementReminderWaitsThreeDaysAndFiresOnce() {
        long visitId = visits.createVisits(adoptionId, clock.instant(), reviewer).visitIds().get(0);
        // 到应访日之后再提交与核验，才轮到“待补充”的提醒。
        clock.now.set(clock.instant().plus(8, java.time.temporal.ChronoUnit.DAYS));
        long planned = visits.detail(adopter, visitId).visit().version();
        var submitted = visits.feedback(adopter, visitId, "已拍摄新环境与食盆照片，猫咪适应良好。", List.of(1L, 2L), planned, suffix());
        visits.review(reviewer, visitId, "NEEDS_SUPPLEMENT", "照片未拍到饮用水，请补充。", submitted.visit().version(), suffix());
        clock.now.set(clock.instant().plus(2, java.time.temporal.ChronoUnit.DAYS));
        visits.remindVisits(clock.instant());
        job.run();
        job.run();
        assertThat(supplementReminders(visitId)).as("补充满三日之内不提醒").isEmpty();
        clock.now.set(clock.instant().plus(1, java.time.temporal.ChronoUnit.DAYS));
        visits.remindVisits(clock.instant());
        visits.remindVisits(clock.instant());
        job.run();
        job.run();
        assertThat(supplementReminders(visitId)).as("超三日提醒且只提醒一次").hasSize(1);
    }

    List<MessageService.Notice> supplementReminders(long visitId) {
        return messages.inbox(reviewer, Boolean.FALSE, 1, 50).items().stream()
            .filter(item -> item.eventKey().startsWith("VISIT:" + visitId + ":SUPPLEMENT:")).toList();
    }

    /** 0034 返回“反馈版本：Ver”：首次为 1，被要求补充后重新提交为 2，旧反馈仍然保留。 */
    @Test void feedbackVersionIncrementsAfterSupplement() {
        long visitId = visits.createVisits(adoptionId, clock.instant(), reviewer).visitIds().get(0);
        long planned = visits.detail(adopter, visitId).visit().version();
        var first = visits.feedback(adopter, visitId, "第一次反馈：猫咪已接种疫苗，精神状态正常。", List.of(1L), planned, suffix());
        assertThat(first.feedbackVersion()).as("首次提交的反馈版本").isEqualTo(1);
        assertThat(first.feedbacks()).extracting(Feedback::version).containsExactly(1);
        visits.review(reviewer, visitId, "NEEDS_SUPPLEMENT", "缺少居住环境照片，请补充。", first.visit().version(), suffix());
        long supplementing = visits.detail(adopter, visitId).visit().version();
        var second = visits.feedback(adopter, visitId, "第二次反馈：补上居住环境照片，猫咪夜间在阳台休息。", List.of(1L, 2L), supplementing, suffix());
        assertThat(second.feedbackVersion()).as("补充后重新提交的反馈版本").isEqualTo(2);
        assertThat(second.feedbacks()).extracting(Feedback::version).containsExactly(1, 2);
        assertThat(second.feedbacks().get(1).replacesId()).as("补充保留旧反馈并以替代关系串起来").isEqualTo(second.feedbacks().get(0).id());
    }

    /** 举报列表分页总数：非管理员只统计本人举报，不能拿全站条数凑分页。 */
    @Test void nonAdminReportTotalCountsOnlyOwnReports() {
        reports.submit(reporter, "ANIMAL", publicAnimal(), "SPAM", "重复发布广告内容，影响浏览。", suffix());
        reports.submit(reporter, "ANIMAL", publicAnimal(), "SPAM", "再次重复发布广告内容。", suffix());
        reports.submit(other, "ANIMAL", publicAnimal(), "SPAM", "他人提交的举报内容。", suffix());
        var mine = reports.list(reporter, "", 1, 20);
        assertThat(mine.items()).allSatisfy(item -> assertThat(item.reporterId()).isEqualTo(reporter));
        assertThat(mine.total()).as("总数与本人可见条数一致").isEqualTo(mine.items().size());
    }

    @TestConfiguration static class Fixtures {
        @Bean @Primary TestClock followUpClock() { return new TestClock(); }
        @Bean @Primary FakeAdoptions fakeAdoptions() { return new FakeAdoptions(); }
    }
}
