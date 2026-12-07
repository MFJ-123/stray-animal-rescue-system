package cn.edu.sar;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.persistence.clue.ClueFollowRepository;
import cn.edu.sar.persistence.clue.ClueRepository;
import cn.edu.sar.persistence.clue.ClueReviewRepository;
import cn.edu.sar.persistence.rescue.ParticipantRepository;
import cn.edu.sar.persistence.rescue.RescueTaskRepository;
import cn.edu.sar.persistence.rescue.TaskAnimalRepository;
import cn.edu.sar.persistence.rescue.TaskProgressRepository;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Supplier;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.context.annotation.AnnotationConfigApplicationContext;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.jdbc.support.JdbcTransactionManager;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.transaction.annotation.EnableTransactionManagement;
import org.springframework.transaction.support.TransactionTemplate;

/** Dedicated, initially empty MySQL schemas. The production migrations include A, B and C4. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BMigrationIT {
    private static final Instant NOW = Instant.parse("2026-12-02T02:30:00.123456Z");
    private static final List<Integer> REQUIRED_VERSIONS = List.of(1, 2, 3, 4, 5, 7, 8, 9, 11, 13);
    private static final List<String> B_TABLES = List.of(
        "clue", "clue_review", "clue_follow", "rescue_task", "participant", "task_progress", "task_animal"
    );

    private AnnotationConfigApplicationContext context;
    private DataSource upgrade;
    private JdbcClient jdbc;
    private TransactionTemplate transaction;
    private ClueRepository clues;
    private ClueReviewRepository reviews;
    private ClueFollowRepository follows;
    private RescueTaskRepository tasks;
    private ParticipantRepository participants;
    private TaskProgressRepository progress;
    private TaskAnimalRepository animals;
    private long typeId;
    private long animalId;

    @Configuration(proxyBeanMethods = false)
    @EnableTransactionManagement(proxyTargetClass = true)
    static class Transactions {}

    @BeforeAll
    void migrateFreshAndUpgrade() {
        String freshUrl = System.getenv("SAR_B_MYSQL_EMPTY_URL");
        String upgradeUrl = System.getenv("SAR_B_MYSQL_UPGRADE_URL");
        assumeTrue(freshUrl != null && upgradeUrl != null, "Configure both dedicated B MySQL schemas");
        DataSource fresh = dataSource(freshUrl);
        upgrade = dataSource(upgradeUrl);
        String freshName = requireEmptyTestSchema(fresh);
        String upgradeName = requireEmptyTestSchema(upgrade);
        assertThat(freshName).isNotEqualTo(upgradeName);

        Flyway freshFlyway = flyway(fresh, null);
        freshFlyway.migrate();
        List<Integer> versions = verifyApplied(fresh, freshFlyway);
        assertThat(versions).containsSubsequence(REQUIRED_VERSIONS).doesNotContain(10);

        assertThat(flyway(upgrade, "5").migrate().migrationsExecuted).isEqualTo(5);
        JdbcClient upgrading = JdbcClient.create(upgrade);
        long retainedAccount = insertAccount(upgrading);
        int lastBeforeApproval = versions.stream().filter(version -> version < 13).max(Integer::compareTo).orElseThrow();
        assertThat(flyway(upgrade, Integer.toString(lastBeforeApproval)).migrate().migrationsExecuted)
            .isEqualTo((int) versions.stream().filter(version -> version > 5 && version < 13).count());
        upgrading.sql("""
            INSERT INTO clue (reporter_id, type_id, region, detail_location, found_at, description, state,
                public_summary, published_at, created_at, updated_at)
            SELECT ?, id, '旧区域', '历史地点', UTC_TIMESTAMP(6), '历史线索', 'VERIFIED',
                '历史公开摘要', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6), UTC_TIMESTAMP(6)
            FROM animal_type WHERE code = 'DOG'
            """).param(retainedAccount).update();
        Flyway upgradeFlyway = flyway(upgrade, null);
        assertThat(upgradeFlyway.migrate().migrationsExecuted).isEqualTo((int) versions.stream().filter(version -> version >= 13).count());
        assertThat(verifyApplied(upgrade, upgradeFlyway)).containsExactlyElementsOf(versions);
        assertThat(upgrading.sql("SELECT JSON_UNQUOTE(JSON_EXTRACT(public_fields, '$[0]')) FROM clue WHERE reporter_id=?")
            .param(retainedAccount).query(String.class).single()).isEqualTo("publicSummary");
        assertThat(upgrading.sql("SELECT JSON_LENGTH(public_fields) FROM clue WHERE reporter_id=?")
            .param(retainedAccount).query(Integer.class).single()).isEqualTo(1);
        assertThat(upgrading.sql("SELECT COUNT(*) FROM account WHERE id = ?")
            .param(retainedAccount).query(Long.class).single()).isEqualTo(1L);

        context = new AnnotationConfigApplicationContext();
        context.register(Transactions.class, ClueRepository.class, ClueReviewRepository.class,
            ClueFollowRepository.class, RescueTaskRepository.class, ParticipantRepository.class,
            TaskProgressRepository.class, TaskAnimalRepository.class);
        context.registerBean(JdbcClient.class, () -> upgrading);
        context.registerBean(JdbcTransactionManager.class, () -> new JdbcTransactionManager(upgrade));
        context.registerBean(ObjectMapper.class, () -> new ObjectMapper());
        context.refresh();
        transaction = new TransactionTemplate(context.getBean(JdbcTransactionManager.class));
        jdbc = upgrading;
        clues = context.getBean(ClueRepository.class);
        reviews = context.getBean(ClueReviewRepository.class);
        follows = context.getBean(ClueFollowRepository.class);
        tasks = context.getBean(RescueTaskRepository.class);
        participants = context.getBean(ParticipantRepository.class);
        progress = context.getBean(TaskProgressRepository.class);
        animals = context.getBean(TaskAnimalRepository.class);

        assertThat(jdbc.sql("SELECT code FROM animal_type WHERE active ORDER BY id").query(String.class).list())
            .containsExactly("DOG", "CAT", "OTHER");
        typeId = jdbc.sql("SELECT id FROM animal_type WHERE code = 'DOG'").query(Long.class).single();
        jdbc.sql("INSERT INTO animal (type_id, name, source, state, created_at, updated_at) VALUES (?, '数据库测试犬', '测试', 'CARE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))").param(typeId).update();
        animalId = jdbc.sql("SELECT id FROM animal WHERE type_id = ?").param(typeId).query(Long.class).single();
    }

    @AfterAll
    void closeContext() {
        if (context != null) context.close();
    }

    @Test
    void showCreateTableConfirmsIndexesColumnsAndForeignKeys() {
        var expected = Map.of(
            "clue", List.of("fk_clue_type", "ix_clue_candidate", "ix_clue_public", "ix_clue_public_updated",
                "ix_clue_master", "ix_clue_reporter"),
            "clue_review", List.of("fk_clue_review_actor", "fk_clue_review_replaces", "ix_clue_review_history"),
            "clue_follow", List.of("PRIMARY KEY (`clue_id`,`user_id`)", "fk_clue_follow_clue", "fk_clue_follow_user"),
            "rescue_task", List.of("`open_clue_id` bigint GENERATED ALWAYS AS", "STORED",
                "UNIQUE KEY `uq_rescue_task_open_clue`", "ix_rescue_task_owner", "ix_rescue_task_clue", "ix_rescue_task_remind"),
            "participant", List.of("`active_user_id` bigint GENERATED ALWAYS AS", "STORED",
                "UNIQUE KEY `uq_participant_active_user`", "ix_participant_task_state", "ix_participant_user_state"),
            "task_progress", List.of("fk_task_progress_actor", "fk_task_progress_result", "ix_task_progress_history"),
            "task_animal", List.of("PRIMARY KEY (`task_id`,`animal_id`)", "fk_task_animal_task",
                "fk_task_animal_animal", "ix_task_animal_animal")
        );
        for (String table : B_TABLES) {
            String ddl = jdbc.sql("SHOW CREATE TABLE " + table)
                .query((row, i) -> row.getString(2)).single();
            assertThat(ddl).contains("ENGINE=InnoDB", "utf8mb4").contains(expected.get(table).toArray(String[]::new));
            System.out.printf("SHOW CREATE TABLE %s verified%n", table);
        }
        long invalidTimes = jdbc.sql("""
            SELECT COUNT(*) FROM information_schema.columns
            WHERE table_schema = DATABASE()
              AND table_name IN ('clue','clue_review','clue_follow','rescue_task','participant','task_progress','task_animal')
              AND (column_name LIKE '%_at' OR column_name = 'open_since')
              AND (data_type <> 'datetime' OR datetime_precision <> 6)
            """).query(Long.class).single();
        assertThat(invalidTimes).isZero();
        List<String> versionTables = jdbc.sql("""
            SELECT table_name FROM information_schema.columns
            WHERE table_schema = DATABASE() AND table_name IN ('clue','rescue_task','participant')
              AND column_name = 'version' AND column_type = 'bigint' AND is_nullable = 'NO' AND column_default = '0'
            """).query(String.class).list();
        assertThat(versionTables).containsExactlyInAnyOrder("clue", "rescue_task", "participant");
    }

    @Test
    void openClueSlotBlocksOverlapAndFreesOnBothTerminalStates() {
        long owner = insertAccount(jdbc);
        long clueId = insertClue(owner, "北区", NOW);
        long task1 = insertTask(clueId, owner);
        assertThat(tasks.findOpenByClue(clueId).orElseThrow().taskId()).isEqualTo(task1);
        expectConflict(() -> insertTask(clueId, null), "CLUE_HAS_OPEN_TASK");
        assertThat(tasks.countOpenOwnedBy(owner)).isEqualTo(1);

        updateTask(task1, 0, RescueTaskRepository.State.CLAIMED, RescueTaskRepository.State.IN_PROGRESS, owner);
        updateTask(task1, 1, RescueTaskRepository.State.IN_PROGRESS, RescueTaskRepository.State.PENDING_ACCEPTANCE, owner);
        updateTask(task1, 2, RescueTaskRepository.State.PENDING_ACCEPTANCE, RescueTaskRepository.State.COMPLETED, owner);
        assertThat(tasks.find(task1).orElseThrow().openClueId()).isNull();
        assertThat(tasks.findOpenByClue(clueId)).isEmpty();
        assertThat(tasks.countOpenOwnedBy(owner)).isZero();

        long task2 = insertTask(clueId, null);
        updateTask(task2, 0, RescueTaskRepository.State.OPEN, RescueTaskRepository.State.CANCELLED, null);
        assertThat(tasks.find(task2).orElseThrow().openClueId()).isNull();
        long task3 = insertTask(clueId, null);
        assertThat(tasks.findOpenByClue(clueId).orElseThrow().taskId()).isEqualTo(task3);

        // The same index guards transitions back into unfinished states.
        expectConflict(() -> updateTask(task2, 1, RescueTaskRepository.State.CANCELLED,
            RescueTaskRepository.State.OPEN, null), "CLUE_HAS_OPEN_TASK");
        assertThat(tasks.find(task2).orElseThrow().state()).isEqualTo(RescueTaskRepository.State.CANCELLED);
    }

    @Test
    void concurrentInsertsLeaveExactlyOneOpenTask() throws Exception {
        long clueId = insertClue(insertAccount(jdbc), "北区", NOW);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        try {
            java.util.concurrent.Callable<String> contender = () -> {
                if (!start.await(5, TimeUnit.SECONDS)) throw new IllegalStateException("Start latch timed out");
                try {
                    insertTask(clueId, null);
                    return "INSERTED";
                } catch (BusinessException conflict) {
                    return conflict.code();
                }
            };
            var first = pool.submit(contender);
            var second = pool.submit(contender);
            start.countDown();
            assertThat(List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS)))
                .containsExactlyInAnyOrder("INSERTED", "CLUE_HAS_OPEN_TASK");
            assertThat(jdbc.sql("SELECT COUNT(*) FROM rescue_task WHERE clue_id = ?").param(clueId)
                .query(Long.class).single()).isEqualTo(1L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void participantSlotReleasesWhenWithdrawnAndExited() {
        long user = insertAccount(jdbc);
        long task = insertTask(insertClue(user, "北区", NOW), user);
        long first = register(task, user);
        expectConflict(() -> register(task, user), "ACTIVE_PARTICIPATION_EXISTS");
        updateParticipant(first, 0, ParticipantRepository.State.PENDING, ParticipantRepository.State.WITHDRAWN);
        assertThat(participants.find(first).orElseThrow().activeUserId()).isNull();
        long second = register(task, user);
        updateParticipant(second, 0, ParticipantRepository.State.PENDING, ParticipantRepository.State.ACTIVE);
        assertThat(participants.countConfirmed(task)).isEqualTo(1);
        updateParticipant(second, 1, ParticipantRepository.State.ACTIVE, ParticipantRepository.State.EXITED);
        assertThat(participants.find(second).orElseThrow().activeUserId()).isNull();
        long third = register(task, user);
        assertThat(participants.countConfirmed(task)).isZero();
        assertThat(participants.findHistory(task)).extracting(ParticipantRepository.Participant::id)
            .containsExactly(first, second, third);
        expectConflict(() -> updateParticipant(second, 2, ParticipantRepository.State.EXITED,
            ParticipantRepository.State.ACTIVE), "ACTIVE_PARTICIPATION_EXISTS");
    }

    @Test
    void zeroRowUpdatesReportVersionOrStateConflictAndRespectTransaction() {
        long actor = insertAccount(jdbc);
        long clue = insertClue(actor, "北区", NOW);
        var details = new ClueRepository.Details(typeId, "北区", NOW.toString(), NOW, "内部说明");
        verifyClue(clue, "已批准摘要", NOW);
        expectConflict(() -> write(() -> clues.updateDetails(clue, 0, ClueRepository.State.PENDING_REVIEW, details, NOW)),
            "VERSION_CONFLICT");
        expectConflict(() -> write(() -> clues.updateDetails(clue, 1, ClueRepository.State.PENDING_REVIEW, details, NOW)),
            "STATE_CONFLICT");
        long task = insertTask(clue, null);
        updateTask(task, 0, RescueTaskRepository.State.OPEN, RescueTaskRepository.State.CLAIMED, actor);
        expectConflict(() -> updateTask(task, 0, RescueTaskRepository.State.OPEN, RescueTaskRepository.State.CANCELLED,
            null), "VERSION_CONFLICT");
        expectConflict(() -> write(() -> tasks.advanceVersion(task, 1, RescueTaskRepository.State.OPEN, NOW)), "STATE_CONFLICT");
        long registration = register(task, actor);
        updateParticipant(registration, 0, ParticipantRepository.State.PENDING, ParticipantRepository.State.WITHDRAWN);
        expectConflict(() -> updateParticipant(registration, 0, ParticipantRepository.State.PENDING,
            ParticipantRepository.State.ACTIVE), "VERSION_CONFLICT");
        expectConflict(() -> updateParticipant(registration, 1, ParticipantRepository.State.PENDING,
            ParticipantRepository.State.ACTIVE), "STATE_CONFLICT");
        assertThatThrownBy(() -> tasks.lock(task)).isInstanceOf(IllegalTransactionStateException.class);
        assertThatThrownBy(() -> write(() -> {
            tasks.advanceVersion(task, 1, RescueTaskRepository.State.CLAIMED, NOW);
            throw new IllegalStateException("force outer rollback");
        })).hasMessage("force outer rollback");
        assertThat(tasks.find(task).orElseThrow().version()).isEqualTo(1);
    }

    @Test
    void publicProjectionCandidateWindowAndOrderedPointLocks() {
        long actor = insertAccount(jdbc);
        long source = insertClue(actor, "西区", NOW);
        long inside = insertClue(actor, "西区", NOW.plus(Duration.ofHours(24)));
        long outside = insertClue(actor, "西区", NOW.plus(Duration.ofHours(24)).plusNanos(1_000));
        long other = insertClue(actor, "南区", NOW);
        verifyClue(inside, "批准公开", NOW);
        verifyClue(outside, "批准公开", null);
        verifyClue(other, "批准公开", NOW);
        var candidateIds = clues.findCandidates(clues.find(source).orElseThrow(), 50)
            .stream().map(ClueRepository.Candidate::clueId).toList();
        assertThat(candidateIds).containsExactly(inside);
        assertThat(clues.find(inside).orElseThrow().foundAt()).isEqualTo(NOW.plus(Duration.ofHours(24)));
        var filter = new ClueRepository.PublicFilter("西区", typeId, ClueRepository.State.VERIFIED,
            "批准", ClueRepository.PublicSort.PUBLISHED, 1, 20);
        var page = clues.findPublic(filter);
        assertThat(page.total()).isEqualTo(1);
        assertThat(page.items()).extracting(ClueRepository.PublicClue::clueId).containsExactly(inside);
        assertThat(clues.findPublic(source)).isEmpty();
        assertThat(clues.findPublic(outside)).isEmpty();
        assertThat(clues.findPublic(new ClueRepository.PublicFilter("西区", null, null,
            "仅限本人详细位置", ClueRepository.PublicSort.UPDATED, 1, 20)).items()).isEmpty();
        assertThat(write(() -> clues.lockInOrder(List.of(inside, source, inside))))
            .extracting(ClueRepository.Clue::id).containsExactly(source, inside);
        long reviewId = write(() -> reviews.append(inside, actor, "VERIFIED", "审查依据", NOW, null, null));
        assertThat(reviews.findByClue(inside)).extracting(ClueReviewRepository.Review::id).containsExactly(reviewId);

        var follow = new ClueFollowRepository.Key(inside, actor);
        write(() -> { follows.insert(follow, NOW); return null; });
        assertThat(write(() -> follows.lockInOrder(List.of(follow, follow))))
            .containsExactly(new ClueFollowRepository.Follow(follow, NOW));
        // A primary-key duplicate outside the two named generated-column constraints stays a JDBC exception.
        assertThatThrownBy(() -> write(() -> { follows.insert(follow, NOW); return null; }))
            .isInstanceOf(DuplicateKeyException.class);
    }

    @Test
    void reminderBoundaryAnimalForeignKeyAndResultRoundTrip() {
        long actor = insertAccount(jdbc);
        long neighborhoodClue = insertClue(actor, "北区", NOW);
        long task = insertTask(neighborhoodClue, null);
        var exact = NOW.plus(Duration.ofHours(24));
        assertThat(tasks.findReminderCandidates(exact.minusNanos(1_000), 50))
            .extracting(RescueTaskRepository.ReminderCandidate::taskId).doesNotContain(task);
        assertThat(tasks.findReminderCandidates(exact, 50))
            .contains(new RescueTaskRepository.ReminderCandidate(task, neighborhoodClue));
        boolean marked = write(() -> tasks.markRemindedIfDue(task, exact));
        boolean repeated = write(() -> tasks.markRemindedIfDue(task, exact));
        assertThat(marked).isTrue();
        assertThat(repeated).isFalse();
        assertThat(tasks.find(task).orElseThrow().version()).isZero();

        var link = new TaskAnimalRepository.Link(task, animalId);
        write(() -> { animals.insert(link); return null; });
        assertThat(write(() -> animals.lockInOrder(List.of(link)))).containsExactly(link);
        assertThat(tasks.findOpenByAnimal(animalId)).extracting(RescueTaskRepository.OpenTask::taskId).containsExactly(task);
        assertThatThrownBy(() -> write(() -> {
            animals.insert(new TaskAnimalRepository.Link(task, Long.MAX_VALUE));
            return null;
        })).isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("fk_task_animal_animal");
        assertThatThrownBy(() -> insertTask(Long.MAX_VALUE, null))
            .isInstanceOf(DataIntegrityViolationException.class).hasMessageContaining("fk_rescue_task_clue");

        long progressId = write(() -> progress.append(new TaskProgressRepository.Entry(task, actor,
            "RESULT_SUBMITTED", "仅供数据库验证", false, null, "PLACED", null, List.of(animalId, animalId),
            List.of(actor), null, null, null, null, 0L, NOW)));
        var result = progress.findLatestResult(task).orElseThrow();
        assertThat(result.id()).isEqualTo(progressId);
        assertThat(result.entry().animalIds()).containsExactly(animalId);
        assertThat(result.entry().recipientIds()).containsExactly(actor);
        assertThat(result.entry().createdAt()).isEqualTo(NOW);
    }

    private static DataSource dataSource(String url) {
        return new DriverManagerDataSource(url, System.getenv("SAR_B_MYSQL_USER"), System.getenv("SAR_B_MYSQL_PASSWORD"));
    }

    private static String requireEmptyTestSchema(DataSource source) {
        JdbcClient sql = JdbcClient.create(source);
        String schema = sql.sql("SELECT DATABASE()").query(String.class).single();
        assertThat(schema).startsWith("sar_b_");
        assertThat(sql.sql("SELECT COUNT(*) FROM information_schema.tables WHERE table_schema = DATABASE()")
            .query(Long.class).single()).as("Use a fresh dedicated test schema").isZero();
        String version = sql.sql("SELECT VERSION()").query(String.class).single();
        assertThat(version).startsWith("8.0.46");
        assertThat(sql.sql("SELECT @@default_storage_engine").query(String.class).single()).isEqualTo("InnoDB");
        assertThat(sql.sql("SELECT @@character_set_database").query(String.class).single()).isEqualTo("utf8mb4");
        System.out.printf("SELECT VERSION() = %s, schema = %s, engine = InnoDB, charset = utf8mb4%n", version, schema);
        return schema;
    }

    private static Flyway flyway(DataSource source, String target) {
        var config = Flyway.configure().dataSource(source)
            .locations("classpath:db/migration")
            .cleanDisabled(true).validateMigrationNaming(true);
        if (target != null) config.target(target);
        return config.load();
    }

    private static List<Integer> verifyApplied(DataSource source, Flyway flyway) {
        flyway.validate();
        assertThat(flyway.migrate().migrationsExecuted).isZero();
        List<Integer> applied = JdbcClient.create(source).sql("""
            SELECT version FROM flyway_schema_history WHERE success = TRUE ORDER BY installed_rank
            """).query(String.class).list().stream().map(Integer::parseInt).toList();
        System.out.println("Flyway successful versions: " + applied);
        return applied;
    }

    private static long insertAccount(JdbcClient jdbc) {
        String login = "bit" + UUID.randomUUID().toString().replace("-", "").substring(0, 15);
        jdbc.sql("""
            INSERT INTO account (account, password_hash, nickname, volunteer_state, created_at)
            VALUES (?, 'unused-test-hash', '数据库测试账户', 'ACTIVE', UTC_TIMESTAMP(6))
            """).param(login).update();
        return jdbc.sql("SELECT id FROM account WHERE account = ?").param(login).query(Long.class).single();
    }

    private long insertClue(long actor, String region, Instant foundAt) {
        return write(() -> clues.insert(actor,
            new ClueRepository.Details(typeId, region, "仅限本人详细位置", foundAt, "仅内部使用的线索材料"), NOW));
    }

    private void verifyClue(long id, String summary, Instant publishedAt) {
        write(() -> clues.updateState(id, 0, ClueRepository.State.PENDING_REVIEW,
            new ClueRepository.StateChange(ClueRepository.State.VERIFIED, null, null, summary, "NORMAL", publishedAt, null),
            java.util.Set.of("publicSummary", "region", "typeId", "state", "publishedAt"), NOW));
    }

    private long insertTask(long clue, Long owner) {
        return write(() -> tasks.insert(new RescueTaskRepository.NewTask(clue, owner, 2, "北区", "仅测试", "NORMAL"), NOW));
    }

    private void updateTask(long id, long version, RescueTaskRepository.State before, RescueTaskRepository.State after, Long owner) {
        write(() -> tasks.updateState(id, version, before, new RescueTaskRepository.StateChange(after, owner,
            null, after == RescueTaskRepository.State.OPEN ? NOW : null,
            after == RescueTaskRepository.State.COMPLETED ? NOW : null), NOW));
    }

    private long register(long task, long user) {
        return write(() -> participants.insert(task, user, NOW));
    }

    private void updateParticipant(long id, long version, ParticipantRepository.State before, ParticipantRepository.State after) {
        write(() -> participants.updateState(id, version, before, after, null, NOW));
    }

    private <T> T write(Supplier<T> operation) {
        return transaction.execute(status -> operation.get());
    }

    private static void expectConflict(Runnable command, String code) {
        assertThatThrownBy(command::run).isInstanceOfSatisfying(BusinessException.class, failure -> {
            assertThat(failure.status()).isEqualTo(HttpStatus.CONFLICT);
            assertThat(failure.code()).isEqualTo(code);
        });
    }
}
