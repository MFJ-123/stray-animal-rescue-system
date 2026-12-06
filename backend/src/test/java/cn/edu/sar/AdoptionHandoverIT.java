package cn.edu.sar;

import cn.edu.sar.domain.access.AccessModels.User;
import cn.edu.sar.domain.access.AccessService;
import cn.edu.sar.domain.adoption.AdoptionService;
import cn.edu.sar.domain.animalcare.AnimalCareService;
import cn.edu.sar.persistence.access.AccessRepository;
import cn.edu.sar.persistence.adoption.AdoptionRepository;
import java.time.*;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import cn.edu.sar.domain.followup.VisitService;
import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.doThrow;

/**
 * 使用真实 C4 与 C6 服务的联调测试：
 * 交接成功生成 3 条回访；回访创建失败时整笔交接回滚。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AdoptionHandoverIT {
    static final String PASSWORD = "FixtureOnly123";

    @Autowired AdoptionService adoptions;
    @Autowired AnimalCareService animals;
    @Autowired AccessService access;
    @Autowired AccessRepository accounts;
    @Autowired AdoptionRepository repo;
    @Autowired TestClock clock;
    @MockitoSpyBean VisitService visits;

    long admin;

    @BeforeEach void setup() {
        clock.now.set(Instant.parse("2026-12-06T09:00:00Z"));
        var existing = accounts.byName("handoveritadmin");
        admin = existing == null ? Long.parseLong(access.register("handoveritadmin", PASSWORD, "联调管理员").id())
            : existing.id();
        for (String role : List.of("SYSTEM_ADMIN", "RESCUE_ADMIN", "ADOPTION_ADMIN")) {
            accounts.jdbc().update("INSERT IGNORE INTO role_grant(user_id,role) VALUES(?,?)", admin, role);
        }
    }

    String key() { return UUID.randomUUID().toString(); }
    long num(String value) { return Long.parseLong(value); }
    long count(String sql, Object... args) { return repo.jdbc().queryForObject(sql, Long.class, args); }

    User applicant() {
        User user = access.register("ha" + UUID.randomUUID().toString().replace("-", "").substring(0, 14),
            PASSWORD, "领养人");
        // C 的照护人校验要求有效志愿者，联调时把申请人置为志愿者
        accounts.jdbc().update("UPDATE account SET volunteer_state='ACTIVE' WHERE id=?", num(user.id()));
        return user;
    }

    long publishedAnimal() {
        Long typeId = accounts.jdbc().queryForObject("SELECT id FROM animal_type WHERE code='CAT'", Long.class);
        var ts = java.sql.Timestamp.from(clock.instant());
        // 直接构造已发布动物（建档/发布流程本身由 C 的用例覆盖，这里只准备交接所需状态）
        accounts.jdbc().update("INSERT INTO animal(type_id, keeper_id, name, sex, source, state, created_at, updated_at) "
                + "VALUES(?,?,'联调猫','UNKNOWN','救助站','AVAILABLE',?,?)", typeId, admin, ts, ts);
        long animalId = accounts.jdbc().queryForObject("SELECT LAST_INSERT_ID()", Long.class);
        accounts.jdbc().update("INSERT INTO terms_version(animal_id, revision, content, traits, care_notes, "
                + "public_photos, publisher_id, published_at) VALUES(?,1,'需定期回访、按时疫苗','亲人','室内饲养','',?,?)",
            animalId, admin, ts);
        return animalId;
    }

    /** 走到“申请人已确认、等待管理员确认”的状态。 */
    String readyToHandover(long animalId, User applicant) {
        var application = adoptions.submit(num(applicant.id()), animalId, "愿意签署领养协议并接受三次回访。", key());
        var reserved = adoptions.review(admin, num(application.id()), "APPROVE", "", 1, application.version(), key());
        adoptions.acknowledgeCondition(num(applicant.id()), num(reserved.id()), 1);
        adoptions.confirmHandover(num(applicant.id()), num(reserved.handoverId()), 0, key());
        return reserved.handoverId();
    }

    @Test void handoverCreatesAdoptionCareTransferAndThreeVisits() {
        long animalId = publishedAnimal();
        var applicant = applicant();
        String handoverId = readyToHandover(animalId, applicant);
        var handover = repo.handover(num(handoverId), false);

        adoptions.confirmHandover(admin, num(handoverId), handover.version(), key());

        long adoptionId = count("SELECT id FROM adoption WHERE animal_id=? AND adoption_key='ACTIVE'", animalId);
        assertThat(adoptionId).isPositive();
        // C：责任人转给领养人，动物进入 ADOPTED
        assertThat(count("SELECT keeper_id FROM animal WHERE id=?", animalId)).isEqualTo(num(applicant.id()));
        assertThat(count("SELECT COUNT(*) FROM animal WHERE id=? AND state='ADOPTED'", animalId)).isEqualTo(1);
        // E：三条回访，序号 1/2/3，日期为交接后 7/30/90 天
        assertThat(count("SELECT COUNT(*) FROM visit WHERE adoption_id=?", adoptionId)).isEqualTo(3);
        assertThat(count("SELECT COUNT(*) FROM visit WHERE adoption_id=? AND sequence_no BETWEEN 1 AND 3",
            adoptionId)).isEqualTo(3);
        var dues = repo.jdbc().queryForList(
            "SELECT due_at FROM visit WHERE adoption_id=? ORDER BY sequence_no", java.sql.Timestamp.class, adoptionId);
        for (int i = 0; i < 3; i++) {
            long days = Duration.between(clock.instant(), dues.get(i).toInstant()).toDays();
            assertThat(days).isEqualTo(new int[]{7, 30, 90}[i]);
        }
    }

    @Test void visitFailureRollsBackAdoptionAndCareTransfer() {
        long animalId = publishedAnimal();
        var applicant = applicant();
        String handoverId = readyToHandover(animalId, applicant);
        var handover = repo.handover(num(handoverId), false);
        long visitsBefore = count("SELECT COUNT(*) FROM visit");

        // 只让本用例的 E 服务失败，不动数据库结构，避免影响同一轮的其他 IT
        doThrow(new IllegalStateException("E 不可用")).when(visits).createVisits(anyLong(), any(), any());

        assertThatThrownBy(() -> adoptions.confirmHandover(admin, num(handoverId), handover.version(), key()))
            .isInstanceOf(IllegalStateException.class);

        // D 与 C 的写入都应回滚
        assertThat(count("SELECT COUNT(*) FROM adoption WHERE animal_id=?", animalId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM animal WHERE id=? AND state='RESERVED'", animalId)).isEqualTo(1);
        assertThat(count("SELECT keeper_id FROM animal WHERE id=?", animalId)).isNotEqualTo(num(applicant.id()));
        assertThat(count("SELECT COUNT(*) FROM adoption_application WHERE animal_id=? AND state='RESERVED'", animalId))
            .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM adoption_handover WHERE id=? AND state='PENDING'", num(handoverId)))
            .isEqualTo(1);
        assertThat(count("SELECT COUNT(*) FROM visit")).isEqualTo(visitsBefore);
    }

    static class TestClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(Instant.EPOCH);
        public ZoneId getZone() { return ZoneOffset.UTC; }
        public Clock withZone(ZoneId zone) { return this; }
        public Instant instant() { return now.get(); }
    }

    @TestConfiguration static class Fixtures {
        @Bean @Primary TestClock handoverClock() { return new TestClock(); }
    }
}
