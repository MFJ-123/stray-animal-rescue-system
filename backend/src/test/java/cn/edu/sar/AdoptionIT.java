package cn.edu.sar;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.domain.access.AccessModels.User;
import cn.edu.sar.domain.access.AccessService;
import cn.edu.sar.domain.adoption.AnimalCarePort;
import cn.edu.sar.domain.adoption.FollowUpPort;
import cn.edu.sar.domain.adoption.AdoptionModels.ApplicationView;
import cn.edu.sar.domain.adoption.AdoptionService;
import cn.edu.sar.persistence.access.AccessRepository;
import cn.edu.sar.persistence.adoption.AdoptionRepository;
import java.time.*;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import static org.assertj.core.api.Assertions.*;

/** C5 领养：预留唯一性、到期释放、条件版本与双向交接。 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdoptionIT {
    static final String PASSWORD = "FixtureOnly123";

    @Autowired AdoptionService adoptions;
    @Autowired AdoptionRepository repo;
    @Autowired AccessService access;
    @Autowired AccessRepository accounts;
    @Autowired TestClock clock;
    @Autowired StubIntegration stub;

    long admin;

    @BeforeEach void setup() {
        clock.now.set(Instant.parse("2026-12-01T00:00:00Z"));
        stub.reset();
        var existing = accounts.byName("adoptionitadmin");
        admin = existing == null ? Long.parseLong(access.register("adoptionitadmin", PASSWORD, "领养管理员").id())
            : existing.id();
        accounts.jdbc().update("INSERT IGNORE INTO role_grant(user_id,role) VALUES(?,?)", admin, "ADOPTION_ADMIN");
    }

    User user() {
        return access.register("da" + UUID.randomUUID().toString().replace("-", "").substring(0, 14), PASSWORD, "领养测试");
    }

    long id(User user) { return Long.parseLong(user.id()); }
    long animal() { return 900_000 + (long) (Math.random() * 90_000); }
    long count(String sql, Object... args) { return repo.jdbc().queryForObject(sql, Long.class, args); }
    static long num(String value) { return Long.parseLong(value); }

    @Test void oneAnimalKeepsOnlyOneActiveReservation() {
        long animal = animal();
        var first = adoptions.submit(id(user()), animal, "家庭稳定，可长期照护，已征得家人同意。", "req-submit-1");
        var second = adoptions.submit(id(user()), animal, "有养宠经验，居住环境适合，愿意配合回访。", "req-submit-2");

        adoptions.review(admin, num(first.id()), "APPROVE", "", 1, first.version(), "req-review-1");

        assertThatThrownBy(() -> adoptions.review(admin, num(second.id()), "APPROVE", "", 1, second.version(), "req-review-2"))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.code()).isEqualTo("RESERVATION_CONFLICT"));
        assertThat(count("SELECT COUNT(*) FROM adoption_reservation WHERE animal_id=? AND active_key='ACTIVE'", animal)).isEqualTo(1);
    }

    @Test void withdrawingReleasesReservationAndCancelsHandover() {
        long animal = animal();
        var applicant = adoptions.submit(id(user()), animal, "希望领养这只动物，家中无其他宠物。", "req-submit-3");
        var reserved = adoptions.review(admin, num(applicant.id()), "APPROVE", "", 1, applicant.version(), "req-review-3");

        var withdrawn = adoptions.withdraw(num(reserved.applicantId()), num(reserved.id()), reserved.version(), "req-withdraw-1");

        assertThat(withdrawn.state()).isEqualTo("CANCELLED");
        assertThat(count("SELECT COUNT(*) FROM adoption_reservation WHERE animal_id=? AND active_key='ACTIVE'", animal)).isZero();
        assertThat(count("SELECT COUNT(*) FROM adoption_handover WHERE application_id=? AND state='PENDING'", num(reserved.id()))).isZero();
    }

    @Test void expiryReleasesReservationAndTerminatesApplication() {
        long animal = animal();
        var applicant = adoptions.submit(id(user()), animal, "愿意承担疫苗与日常医疗费用。", "req-submit-4");
        var reserved = adoptions.review(admin, num(applicant.id()), "APPROVE", "", 1, applicant.version(), "req-review-4");

        clock.now.set(clock.instant().plus(AdoptionService.RESERVATION_TTL).plusSeconds(60));
        int released = adoptions.expireDue(clock.instant(), 50);

        assertThat(released).isGreaterThanOrEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM adoption_reservation WHERE animal_id=? AND active_key='ACTIVE'", animal)).isZero();
        assertThat(count("SELECT COUNT(*) FROM adoption_application WHERE id=? AND state='TERMINATED'", num(reserved.id()))).isEqualTo(1);

        // 到期释放后，同一动物可以再次通过申请。
        var another = adoptions.submit(id(user()), animal, "已了解领养条件，愿意接受回访。", "req-submit-5");
        var reReserved = adoptions.review(admin, num(another.id()), "APPROVE", "", 1, another.version(), "req-review-5");
        assertThat(reReserved.state()).isEqualTo("RESERVED");
    }

    @Test void singleConfirmationDoesNotCreateAdoption() {
        long animal = animal();
        stub.conditionVersion.set(2);
        var applicant = adoptions.submit(id(user()), animal, "家庭成员均同意领养，居住条件稳定。", "req-submit-6");
        var reserved = adoptions.review(admin, num(applicant.id()), "APPROVE", "", 2, applicant.version(), "req-review-6");

        assertThatThrownBy(() -> adoptions.confirmHandover(num(reserved.applicantId()), num(reserved.handoverId()), 0, "req-confirm-1"))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.code()).isEqualTo("CONDITION_NOT_ACKNOWLEDGED"));
        assertThatThrownBy(() -> adoptions.acknowledgeCondition(num(reserved.applicantId()), num(reserved.id()), 1))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.code()).isEqualTo("CONDITION_VERSION_CONFLICT"));

        adoptions.acknowledgeCondition(num(reserved.applicantId()), num(reserved.id()), 2);
        var afterAdopter = adoptions.confirmHandover(num(reserved.applicantId()), num(reserved.handoverId()), 0, "req-confirm-2");

        assertThat(afterAdopter.adopterConfirmed()).isTrue();
        assertThat(afterAdopter.staffConfirmed()).isFalse();
        assertThat(count("SELECT COUNT(*) FROM adoption WHERE animal_id=?", animal)).isZero();
    }

    @Test void applicantRepeatingConfirmationNeverCreatesAdoption() {
        long animal = animal();
        var adopter = user();
        var application = adoptions.submit(id(adopter), animal, "重复点击确认不应生成领养记录。", "req-submit-r1");
        var reserved = adoptions.review(admin, num(application.id()), "APPROVE", "", 1, application.version(), "req-review-r1");
        adoptions.acknowledgeCondition(id(adopter), num(reserved.id()), 1);

        for (int i = 0; i < 3; i++) {
            var repeated = adoptions.confirmHandover(id(adopter), num(reserved.handoverId()), 0, "req-confirm-r" + i);
            assertThat(repeated.adopterConfirmed()).isTrue();
            assertThat(repeated.staffConfirmed()).isFalse();
        }

        assertThat(count("SELECT COUNT(*) FROM adoption WHERE animal_id=?", animal)).isZero();
        assertThat(count("SELECT COUNT(*) FROM adoption_application WHERE id=? AND state='RESERVED'", num(reserved.id()))).isEqualTo(1);
    }
    @Test void reviewerCannotReviewOwnApplication() {
        long animal = animal();
        // 管理员自己提交申请，本人审核必须被拒，且不能生成预留
        var own = adoptions.submit(admin, animal, "管理员本人提交的申请，不能自己审。", "req-submit-s1");
        assertThatThrownBy(() -> adoptions.review(admin, num(own.id()), "APPROVE", "", 1, own.version(), "req-review-s1"))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.code()).isEqualTo("SELF_REVIEW_FORBIDDEN"));
        assertThat(count("SELECT COUNT(*) FROM adoption_reservation WHERE animal_id=? AND active_key='ACTIVE'", animal)).isZero();

        // 换一个管理员审核可以正常通过
        var other = user();
        accounts.jdbc().update("INSERT IGNORE INTO role_grant(user_id,role) VALUES(?,?)", id(other), "ADOPTION_ADMIN");
        var approved = adoptions.review(id(other), num(own.id()), "APPROVE", "", 1, own.version(), "req-review-s2");
        assertThat(approved.state()).isEqualTo("RESERVED");
    }

    @Test void bothConfirmationsCreateOneAdoptionAndTerminateOtherApplications() {
        long animal = animal();
        stub.conditionVersion.set(3);
        var adopter = user();
        var first = adoptions.submit(id(adopter), animal, "愿意签署领养协议并接受三次回访。", "req-submit-7");
        var competitor = adoptions.submit(id(user()), animal, "同样希望领养，希望被优先考虑。", "req-submit-8");
        var reserved = adoptions.review(admin, num(first.id()), "APPROVE", "", 3, first.version(), "req-review-7");

        stub.caretaker = 990001L;
        adoptions.acknowledgeCondition(id(adopter), num(reserved.id()), 3);
        adoptions.confirmHandover(id(adopter), num(reserved.handoverId()), 0, "req-confirm-3");
        var handover = repo.handover(num(reserved.handoverId()), false);
        assertThat(handover).isNotNull();
        var done = adoptions.confirmHandover(admin, num(reserved.handoverId()), handover.version(), "req-confirm-4");

        assertThat(done.staffConfirmed()).isTrue();
        assertThat(done.state()).isEqualTo("DONE");
        assertThat(count("SELECT COUNT(*) FROM adoption WHERE animal_id=? AND adoption_key='ACTIVE'", animal)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM adoption_application WHERE id=? AND state='TERMINATED'", num(competitor.id()))).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM adoption_reservation WHERE animal_id=? AND active_key='ACTIVE'", animal)).isZero();
        assertThat(count("SELECT COUNT(*) FROM outbox_event WHERE event_type='ADOPTION_HANDED_OVER'")).isGreaterThanOrEqualTo(1);
        assertThat(stub.careTransfers.get()).isEqualTo(1);
        assertThat(stub.visitCreates.get()).isEqualTo(1);
        assertThat(stub.lastReviewer).as("回访默认指派交接前的临时照护人").isEqualTo(990001L);
    }

    @Test void restrictedApplicantIsRejectedAtSubmitAndReview() {
        long animal = animal();
        var applicant = user();

        stub.blocked = true;
        assertThatThrownBy(() -> adoptions.submit(id(applicant), animal, "受限用户尝试提交申请。", "req-submit-b1"))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.code()).isEqualTo("APPLICANT_RESTRICTED"));

        stub.blocked = false;
        var application = adoptions.submit(id(applicant), animal, "资格正常时提交申请，稍后被限制。", "req-submit-b2");
        stub.blocked = true;
        assertThatThrownBy(() -> adoptions.review(admin, num(application.id()), "APPROVE", "", 1,
                application.version(), "req-review-b1"))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.code()).isEqualTo("APPLICANT_RESTRICTED"));
        assertThat(count("SELECT COUNT(*) FROM adoption_reservation WHERE animal_id=? AND active_key='ACTIVE'", animal)).isZero();
    }

    @Test void conditionVersionUpdatedAfterAckBlocksHandover() {
        long animal = animal();
        var adopter = user();
        var application = adoptions.submit(id(adopter), animal, "先按旧版本确认，随后条件被更新。", "req-submit-c1");
        var reserved = adoptions.review(admin, num(application.id()), "APPROVE", "", 1, application.version(), "req-review-c1");
        adoptions.acknowledgeCondition(id(adopter), num(reserved.id()), 1);

        // C 在申请人确认之后发布了新版本
        stub.conditionVersion.set(2);
        assertThatThrownBy(() -> adoptions.confirmHandover(id(adopter), num(reserved.handoverId()), 0, "req-confirm-c1"))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.code()).isEqualTo("CONDITION_VERSION_CONFLICT"));

        // 按新版本重新确认后，申请记录的版本与 C 同步，交接可以继续
        adoptions.acknowledgeCondition(id(adopter), num(reserved.id()), 2);
        var confirmed = adoptions.confirmHandover(id(adopter), num(reserved.handoverId()), 0, "req-confirm-c2");
        assertThat(confirmed.adopterConfirmed()).isTrue();
        assertThat(confirmVersionOf(num(reserved.id()))).isEqualTo(2);
    }

    private long confirmVersionOf(long applicationId) {
        return count("SELECT condition_version FROM adoption_application WHERE id=?", applicationId);
    }

    @Test void visitCreationFailureRollsBackWholeHandover() {
        long animal = animal();
        var adopter = user();
        var application = adoptions.submit(id(adopter), animal, "交接时模拟回访创建失败。", "req-submit-d1");
        var reserved = adoptions.review(admin, num(application.id()), "APPROVE", "", 1, application.version(), "req-review-d1");
        adoptions.acknowledgeCondition(id(adopter), num(reserved.id()), 1);
        adoptions.confirmHandover(id(adopter), num(reserved.handoverId()), 0, "req-confirm-d1");

        stub.failVisits = true;
        var handover = repo.handover(num(reserved.handoverId()), false);
        assertThatThrownBy(() -> adoptions.confirmHandover(admin, num(reserved.handoverId()), handover.version(), "req-confirm-d2"))
            .isInstanceOf(IllegalStateException.class);

        // 领养记录、状态、预留、交接、事件全部回滚
        assertThat(count("SELECT COUNT(*) FROM adoption WHERE animal_id=?", animal)).isZero();
        assertThat(count("SELECT COUNT(*) FROM adoption_application WHERE id=? AND state='RESERVED'", num(reserved.id()))).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM adoption_reservation WHERE animal_id=? AND active_key='ACTIVE'", animal)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM adoption_handover WHERE id=? AND state='PENDING'", num(reserved.handoverId()))).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM outbox_event WHERE event_type='ADOPTION_HANDED_OVER' AND object_id NOT IN (SELECT id FROM adoption)")).isZero();
    }

    @Test void repeatedConfirmationStaysSingleAdoption() {
        long animal = animal();
        var adopter = user();
        var application = adoptions.submit(id(adopter), animal, "确认条件后完成交接，愿意遵守承诺。", "req-submit-9");
        var reserved = adoptions.review(admin, num(application.id()), "APPROVE", "", 1, application.version(), "req-review-8");
        adoptions.acknowledgeCondition(id(adopter), num(reserved.id()), 1);
        adoptions.confirmHandover(id(adopter), num(reserved.handoverId()), 0, "req-confirm-5");
        var handover = repo.handover(num(reserved.handoverId()), false);
        adoptions.confirmHandover(admin, num(reserved.handoverId()), handover.version(), "req-confirm-6");

        // 重复确认不再新增领养，也不会重复登记回访事件。
        var again = repo.handover(num(reserved.handoverId()), false);
        assertThat(again.state()).isEqualTo("DONE");
        assertThat(count("SELECT COUNT(*) FROM adoption WHERE animal_id=?", animal)).isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM outbox_event WHERE event_type='ADOPTION_HANDED_OVER' AND object_id=(SELECT id FROM adoption WHERE animal_id=?)",
            animal)).isEqualTo(1);
    }

    /** 测试替身：真实实现由 C/E 合入后提供，这里模拟校验结果与调用次数。 */
    static class StubIntegration implements AnimalCarePort, FollowUpPort {
        final AtomicInteger adoptableChecks = new AtomicInteger();
        final AtomicInteger eligibleChecks = new AtomicInteger();
        final AtomicInteger careTransfers = new AtomicInteger();
        final AtomicInteger visitCreates = new AtomicInteger();
        volatile long caretaker = 0;           // 交接前的临时照护人
        volatile Long lastReviewer;            // D 传给 E 的默认核验人
        final java.util.concurrent.atomic.AtomicLong conditionVersion = new java.util.concurrent.atomic.AtomicLong(1);
        volatile boolean blocked = false;      // 模拟申请人被限制
        volatile boolean failVisits = false;   // 模拟回访创建失败

        void reset() {
            adoptableChecks.set(0); eligibleChecks.set(0); careTransfers.set(0); visitCreates.set(0);
            caretaker = 0; lastReviewer = null;
            conditionVersion.set(1); blocked = false; failVisits = false;
        }

        public boolean animalAvailable() { return true; }
        public void requireAdoptable(long animalId) { adoptableChecks.incrementAndGet(); }
        public long caretakerOf(long animalId) { return caretaker; }
        public void finishCareForAdoption(long actor, long animalId, long adopterId, long adoptionId) { careTransfers.incrementAndGet(); }
        public void reserve(long actor, long animalId) { }
        public void releaseReservation(long actor, long animalId, String reason) { }
        public boolean followUpAvailable() { return true; }
        public void requireEligible(long applicantId) {
            eligibleChecks.incrementAndGet();
            if (blocked) throw new cn.edu.sar.common.api.BusinessException(
                org.springframework.http.HttpStatus.CONFLICT, "APPLICANT_RESTRICTED", "申请人领养资格受限");
        }
        public PublishedTerms latestPublishedTerms(long animalId) { return new PublishedTerms(conditionVersion.get(), "测试领养条件"); }
        public long currentConditionVersion(long animalId) { return conditionVersion.get(); }
        public void checkHandover(long animalId, long expectedConditionVersion) {
            adoptableChecks.incrementAndGet();
            if (expectedConditionVersion != conditionVersion.get())
                throw new cn.edu.sar.common.api.BusinessException(
                    org.springframework.http.HttpStatus.CONFLICT, "CONDITION_VERSION_CONFLICT",
                    "领养条件已更新", java.util.Map.of("currentVersion", conditionVersion.get()));
        }
        public void createVisitsForAdoption(long adoptionId, long animalId, long applicantId, Instant handoverAt, Long reviewerId) {
            visitCreates.incrementAndGet(); lastReviewer = reviewerId;
            if (failVisits) throw new IllegalStateException("回访计划创建失败");
        }
        public void releaseReservationForAnimal(long animalId, String reason) { }
        public void endAdoptionOnDeath(long animalId, String basis) { }
    }

    static class TestClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now.get(); }
    }

    @TestConfiguration static class Fixtures {
        @Bean @Primary TestClock adoptionClock() { return new TestClock(); }
        @Bean @Primary StubIntegration adoptionIntegration() { return new StubIntegration(); }
    }
}
