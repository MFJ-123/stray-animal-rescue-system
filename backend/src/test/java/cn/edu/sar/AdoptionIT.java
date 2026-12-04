package cn.edu.sar;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.domain.access.AccessModels.User;
import cn.edu.sar.domain.access.AccessService;
import cn.edu.sar.domain.adoption.AdoptionIntegration;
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
    @Test void bothConfirmationsCreateOneAdoptionAndTerminateOtherApplications() {
        long animal = animal();
        var adopter = user();
        var first = adoptions.submit(id(adopter), animal, "愿意签署领养协议并接受三次回访。", "req-submit-7");
        var competitor = adoptions.submit(id(user()), animal, "同样希望领养，希望被优先考虑。", "req-submit-8");
        var reserved = adoptions.review(admin, num(first.id()), "APPROVE", "", 3, first.version(), "req-review-7");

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

    /** 测试替身：真实实现由 C/E 合入后提供，这里只记录调用次数。 */
    static class StubIntegration implements AdoptionIntegration {
        final AtomicInteger adoptableChecks = new AtomicInteger();
        final AtomicInteger careTransfers = new AtomicInteger();
        final AtomicInteger visitCreates = new AtomicInteger();
        void reset() { adoptableChecks.set(0); careTransfers.set(0); visitCreates.set(0); }
        public boolean animalAvailable() { return true; }
        public void requireAdoptable(long animalId) { adoptableChecks.incrementAndGet(); }
        public void finishCareForAdoption(long actor, long animalId, long adopterId, long adoptionId) { careTransfers.incrementAndGet(); }
        public boolean followUpAvailable() { return true; }
        public void requireEligible(long applicantId) { }
        public void createVisitsForAdoption(long adoptionId, long animalId, long applicantId, Instant handoverAt) { visitCreates.incrementAndGet(); }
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
