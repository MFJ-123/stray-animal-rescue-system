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

    @Autowired cn.edu.sar.domain.followup.ReturnService returns;
    @Autowired cn.edu.sar.domain.operations.ReportService reports;
    @Autowired cn.edu.sar.domain.operations.StatisticsService stats;
    @Autowired cn.edu.sar.domain.clue.ClueService clues;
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
        assertThat(repo.application(num(application.id()), false).conditionVersion()).isEqualTo(1);
        var reserved = adoptions.review(admin, num(application.id()), "APPROVE", "", 0, application.version(), key());
        assertThat(reserved.conditionText()).contains("定期回访");
        adoptions.acknowledgeCondition(num(applicant.id()), num(reserved.id()), reserved.conditionVersion());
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

    @Test void legacyReservedApplicationCanConfirmPublishedTermsFromItsOwnView() {
        long animal = publishedAnimal();
        long owner = num(applicant().id());
        var submitted = adoptions.submit(owner, animal, "愿意接受回访。", key());
        var reserved = adoptions.review(admin, num(submitted.id()), "APPROVE", "", 0, submitted.version(), key());
        long id = num(reserved.id());
        repo.jdbc().update("UPDATE adoption_application SET condition_version=0 WHERE id=?", id);

        var shown = adoptions.mine(owner, "RESERVED", 1, 20).items().get(0);
        assertThat(shown.conditionText()).contains("定期回访");
        assertThat(shown.conditionVersion()).isEqualTo(1);
        assertThat(shown.conditionAcknowledged()).isFalse();
        adoptions.acknowledgeCondition(owner, id, shown.conditionVersion());
        assertThat(repo.application(id, false).conditionVersion()).isEqualTo(1);
        assertThat(adoptions.confirmHandover(owner, num(shown.handoverId()), 0, key()).adopterConfirmed()).isTrue();
    }

    @Test void keeperListAndCountOnlyIncludeAssignedAnimals() {
        long own = publishedAnimal(), other = publishedAnimal();
        long keeper = num(applicant().id());
        repo.jdbc().update("UPDATE animal SET keeper_id=?,state='CARE' WHERE id=?", keeper, own);
        var scoped = animals.list(keeper, "", null, "", 1, 20, false);
        assertThat(scoped.total()).isOne();
        assertThat(scoped.items().get(0).get("id")).isEqualTo(Long.toString(own));
        assertThat(animals.detail(keeper, own)).doesNotContainKey("source");
        assertThatThrownBy(() -> animals.detail(keeper, other))
            .isInstanceOf(cn.edu.sar.common.api.BusinessException.class);
        assertThat(animals.publicDetail(other)).doesNotContainKeys("source", "keeperId", "photoIds");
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

    @Test void receivedReturnEndsAdoptionAndRestoresCare() {
        long animalId = publishedAnimal();
        var owner = applicant();
        long ownerId = num(owner.id()), keeper = num(applicant().id());
        assertThat(returns.list(ownerId, null, 1, 10).total()).isZero();
        long handover = num(readyToHandover(animalId, owner));
        adoptions.confirmHandover(admin, handover, repo.handover(handover, false).version(), key());
        long adoptionId = count("SELECT id FROM adoption WHERE animal_id=?", animalId);
        var pending = returns.request(ownerId, adoptionId, "搬迁后无法继续照护", key());
        assertThat(count("SELECT COUNT(*) FROM adoption WHERE id=? AND ended_at IS NULL", adoptionId)).isOne();
        var receipt = returns.receive(admin, pending.id(), keeper, "已到站核实接收", pending.version(), key());
        assertThat(receipt.unresolvedVisits()).isEqualTo("CANCELLED");
        assertThat(count("SELECT COUNT(*) FROM animal WHERE id=? AND state='CARE' AND keeper_id=?", animalId, keeper)).isOne();
        assertThat(count("SELECT COUNT(*) FROM adoption WHERE id=? AND ended_at IS NOT NULL AND end_reason='RETURNED'", adoptionId)).isOne();
        assertThat(count("SELECT COUNT(*) FROM visit WHERE adoption_id=? AND state='CANCELLED'", adoptionId)).isEqualTo(3);
        assertThat(returns.history(admin, null, adoptionId, null, null, 1, 10).items())
            .anyMatch(entry -> entry.adoptionId() == adoptionId && entry.endedAt() != null);
    }

    private long publicClue(String region, LocalDateTime submitted) {
        String description = key();
        repo.jdbc().update("""
            INSERT INTO clue(reporter_id,type_id,region,detail_location,found_at,description,state,
                public_summary,public_fields,published_at,created_at,updated_at)
            SELECT ?,id,?,'站点',UTC_TIMESTAMP(),?,'VERIFIED','已核实',JSON_ARRAY('publicSummary'),
                UTC_TIMESTAMP(),?,UTC_TIMESTAMP() FROM animal_type WHERE code='CAT'
            """, admin, region, description, submitted);
        return count("SELECT id FROM clue WHERE description=?", description);
    }

    @Test void clueStatsCountSubmissionDayAndExportSameTotal() {
        String region = key().substring(0, 16);
        var day = LocalDate.of(2025, 4, 3);
        publicClue(region, day.atStartOfDay());
        publicClue(region, day.atTime(23, 59, 59));
        publicClue(region, day.plusDays(1).atStartOfDay());
        publicClue(region + "B", day.atTime(12, 0));
        assertThat(stats.summary(day, day, "CLUE", region).rows()).singleElement()
            .satisfies(row -> assertThat(row.value()).isEqualTo(2));
        assertThat(stats.exportCsv(day, day, "CLUE", region)).endsWith("CLUE,CLUE_SUBMITTED,2\n");
    }

    @Test void hidingReportRemovesPublicContentAndPreservesRecords() {
        long animalId = publishedAnimal();
        long clueId = publicClue("举报测试", LocalDateTime.now(clock));
        long reporter = num(applicant().id());
        animals.publicDetail(animalId);
        clues.publicDetail(clueId);
        long before = animals.publicList(null, "", 1, 1).total();
        var filter = new cn.edu.sar.persistence.clue.ClueRepository.PublicFilter(null, null, null, null,
            cn.edu.sar.persistence.clue.ClueRepository.PublicSort.PUBLISHED, 1, 1);
        long clueCount = clues.publicList(filter).total();
        for (String type : List.of("ANIMAL", "CLUE")) {
            long target = type.equals("ANIMAL") ? animalId : clueId;
            var report = reports.submit(reporter, type, target, "PRIVACY", "公开内容涉及个人信息", key());
            reports.resolve(admin, report.id(), "HIDE", "已核实，停止公开展示", report.version(), key());
            assertThat(reports.find(report.id()).resolution()).isEqualTo("HIDE");
            assertThat(count("SELECT COUNT(*) FROM audit_log WHERE object_type='REPORT' AND object_id=? AND action='REPORT_RESOLVED'", report.id())).isOne();
        }
        assertThat(animals.publicList(null, "", 1, 1).total()).isEqualTo(before - 1);
        assertThat(clues.publicList(filter).total()).isEqualTo(clueCount - 1);
        assertThatThrownBy(() -> animals.publicDetail(animalId)).isInstanceOf(cn.edu.sar.common.api.BusinessException.class);
        assertThatThrownBy(() -> clues.publicDetail(clueId)).isInstanceOf(cn.edu.sar.common.api.BusinessException.class);
        assertThat(animals.detail(admin, animalId)).isNotEmpty();
        assertThat(count("SELECT COUNT(*) FROM clue WHERE id=? AND state='VERIFIED'", clueId)).isOne();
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
