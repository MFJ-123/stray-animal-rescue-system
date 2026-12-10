package cn.edu.sar;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.domain.access.AccessService;
import cn.edu.sar.domain.access.AccessModels.Responsibility;
import cn.edu.sar.domain.access.ResponsibilityProvider;
import cn.edu.sar.domain.access.SessionService;
import cn.edu.sar.domain.animalcare.AnimalCareService;
import cn.edu.sar.domain.b.BCommands.Actor;
import cn.edu.sar.domain.b.BCommands.Change;
import cn.edu.sar.domain.b.CRescueDependencies;
import cn.edu.sar.domain.b.CRescuePort;
import cn.edu.sar.domain.clue.ClueService;
import cn.edu.sar.domain.clue.ClueService.*;
import cn.edu.sar.domain.operations.OutboxService;
import cn.edu.sar.domain.rescue.TaskQueries;
import cn.edu.sar.domain.rescue.TaskResponsibilityProvider;
import cn.edu.sar.domain.rescue.TaskService;
import cn.edu.sar.domain.rescue.TaskService.ParticipantAction;
import cn.edu.sar.domain.rescue.TaskService.ResultInput;
import cn.edu.sar.domain.rescue.TaskService.ResultKind;
import cn.edu.sar.domain.rescue.TaskWorkflowOperations.ProgressInput;
import cn.edu.sar.domain.workflow.RescueWorkflow;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import cn.edu.sar.persistence.clue.ClueRepository.Details;
import cn.edu.sar.persistence.rescue.RescueTaskRepository.NewTask;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.http.Cookie;
import java.time.*;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import static cn.edu.sar.domain.b.BCommands.*;
import static org.assertj.core.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

@SpringBootTest(properties = {"sar.outbox.enabled=false", "sar.rescue.reminder.enabled=false"})
@AutoConfigureMockMvc
class BBackendIT {
    private static final String PASSWORD = "BFixtureOnly123";
    private static final String DESCRIPTION = "受伤动物在该区域短暂停留，现场信息已经由上报者检查。";
    private static final String LOCATION = "建筑后方仅供执行者确认的位置";
    @Autowired JdbcTemplate jdbc;
    @Autowired AccessService access;
    @Autowired SessionService sessions;
    @Autowired ClueService clues;
    @Autowired AnimalCareService care;
    @Autowired AnimalRepository animals;
    @Autowired RescueWorkflow workflow;
    @Autowired TaskService tasks;
    @Autowired TaskQueries queries;
    @Autowired TaskResponsibilityProvider responsibilities;
    @Autowired OutboxService outbox;
    @Autowired PlatformTransactionManager transactions;
    @Autowired FixtureClock clock;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    private Actor admin;
    private Actor reporter;
    private Actor owner;
    private Actor helper;
    private long type;

    @BeforeEach void setup() {
        assertThat(jdbc.queryForObject("SELECT VERSION()", String.class)).startsWith("8.0.46");
        String schema = jdbc.queryForObject("SELECT DATABASE()", String.class);
        assertThat(schema.startsWith("sar_b_")
            || ("true".equals(System.getenv("CI")) && "sar_foundation_ci".equals(schema))).isTrue();
        clock.now.set(Instant.parse("2026-12-02T03:00:00Z"));
        type = jdbc.queryForObject("SELECT id FROM animal_type WHERE code='DOG'", Long.class);
        admin = user(false);
        reporter = user(false);
        owner = user(true);
        helper = user(true);
        jdbc.update("INSERT INTO role_grant (user_id,role) VALUES (?,'RESCUE_ADMIN')", admin.id());
    }

    @Test void publicAndPrivateHttpUseRealSessionCsrfAndTypedPayloads() throws Exception {
        var clue = reported();
        String path = "/api/v1/clues/" + clue.clueId();
        Cookie reader = session(reporter);
        for (String url : List.of("/api/v1/public/clues", "/api/v1/public/clues/" + clue.clueId(),
                "/api/v1/public/animals", "/api/v1/public/animals/1", "/api/v1/animals/types", "/api/v1/public/attachments/1")) {
            mvc.perform(get(url)).andExpect(status().isUnauthorized());
        }
        mvc.perform(get("/api/v1/public/animals").cookie(reader)).andExpect(status().isOk());
        mvc.perform(get(path)).andExpect(status().isUnauthorized());
        mvc.perform(get(path).cookie(session(helper))).andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/public/clues/" + clue.clueId()).cookie(reader)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/public/clues").cookie(reader).param("pageSize", "0")).andExpect(status().isBadRequest());
        var cue = mvc.perform(get("/api/v1/csrf")).andExpect(status().isOk()).andReturn().getResponse();
        var csrf = cue.getCookie("XSRF-TOKEN");
        assertThat(csrf).isNotNull();
        mvc.perform(post(path + "/review").cookie(session(admin), csrf).header("X-XSRF-TOKEN", csrf.getValue())
            .contentType("application/json").content(json.writeValueAsString(Map.of("expectedVersion", 0,
                "decision", "VERIFIED", "publicFields", List.of("detailLocation"), "publicSummary", "允许公开的描述"))))
            .andExpect(status().isBadRequest());
        String summary = "允许公开的描述-" + unique();
        mvc.perform(post(path + "/review").cookie(session(admin), csrf).header("X-XSRF-TOKEN", csrf.getValue())
            .contentType("application/json").content(json.writeValueAsString(Map.of("expectedVersion", 0,
                "decision", "VERIFIED", "publicFields", List.of("publicSummary"), "publicSummary", summary))))
            .andExpect(status().isOk());
        var detailResponse = mvc.perform(get("/api/v1/public/clues/" + clue.clueId()).cookie(reader))
            .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(json.readTree(detailResponse.getContentAsByteArray()).get("data"))
            .isEqualTo(json.valueToTree(Map.of("publicSummary", summary)));
        var listResponse = mvc.perform(get("/api/v1/public/clues").cookie(reader).param("keyword", summary))
            .andExpect(status().isOk()).andReturn().getResponse();
        assertThat(json.readTree(listResponse.getContentAsByteArray()).at("/data/items"))
            .isEqualTo(json.valueToTree(List.of(Map.of("publicSummary", summary))));
        for (var filter : Map.of("region", "测试区域", "typeId", id(type), "state", "VERIFIED").entrySet()) {
            mvc.perform(get("/api/v1/public/clues").cookie(reader).param("keyword", summary).param(filter.getKey(), filter.getValue()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.total").value(0));
        }
        mvc.perform(get(path).cookie(session(reporter))).andExpect(status().isOk())
            .andExpect(jsonPath("$.data.clue.detailLocation").value(LOCATION));
        mvc.perform(post("/api/v1/tasks").cookie(session(admin), csrf).header("X-XSRF-TOKEN", csrf.getValue())
            .contentType("application/json").content(json.writeValueAsString(Map.of("clueId", parseId(clue.clueId()),
                "area", "地区", "detail", "说明", "collaboratorLimit", 1, "requestKey", unique()))))
            .andExpect(status().isBadRequest());
    }

    @Test void reportReplaySupplementAndFollowUseVersionsAndReceipts() {
        String key = unique();
        var body = reportInput();
        var original = clues.report(reporter, key, body);
        assertThat(clues.report(reporter, key, body)).isEqualTo(original);
        long id = parseId(original.clueId());
        expect(() -> clues.report(reporter, key, new Report(body.details(), List.of(Long.MAX_VALUE))), "REQUEST_KEY_CONFLICT");
        var supplement = clues.supplement(reporter, id, 0, "追加材料", List.of());
        assertThat(supplement.state()).isEqualTo("PENDING_REVIEW");
        assertThatThrownBy(() -> clues.supplement(reporter, id, 0, "旧版本", List.of()))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.data())
                .isEqualTo(Map.of("currentVersion", 1L, "currentState", "PENDING_REVIEW")));
        var checked = verify(supplement);
        assertThat(clues.supplement(reporter, id, checked.version(), "核实后追加", List.of()).state()).isEqualTo("VERIFIED");
        String followKey = unique();
        var following = clues.follow(helper, id, followKey);
        assertThat(clues.follow(helper, id, followKey)).isEqualTo(following);
        assertThat(clues.unfollow(helper, id).following()).isFalse();
        assertThat(count("SELECT COUNT(*) FROM clue_follow WHERE clue_id=?", id)).isZero();
    }

    @Test void claimProgressAndTransferRevokeOldButtonsAndReceiptEvenAfterReassignment() {
        var clue = verify(reported());
        var task = create(clue, null, 1);
        long id = parseId(task.taskId());
        String key = unique();
        var claimed = tasks.claim(owner, id, 0, key);
        assertThat(tasks.claim(owner, id, 0, key)).isEqualTo(claimed);
        var started = workflow.addProgress(owner, id, claimed.version(), new ProgressInput("首次进度", null, List.of()));
        assertThat(started.state()).isEqualTo("IN_PROGRESS");
        assertThat(started.clueState()).isEqualTo("PROCESSING");
        assertThat(jdbc.queryForObject("SELECT state FROM clue WHERE id=?", String.class, parseId(clue.clueId())))
            .isEqualTo("PROCESSING");
        var moved = tasks.transfer(admin, id, started.version(), helper.id(), "交接任务");
        assertThat(queries.detail(owner, id).task()).doesNotContainKey("detailLocation");
        expect(() -> tasks.claim(owner, id, 0, key), "OBJECT_FORBIDDEN");
        expect(() -> workflow.addProgress(owner, id, moved.version(), new ProgressInput("旧页面", null, List.of())), "OBJECT_FORBIDDEN");
        tasks.transfer(admin, id, moved.version(), owner.id(), "再次指派");
        expect(() -> tasks.claim(owner, id, 0, key), "OBJECT_FORBIDDEN");
    }

    @Test void concurrentClaimHasOneWinnerAndLimitIsThree() throws Exception {
        long task = parseId(create(verify(reported()), null, 1).taskId());
        var accounts = new ArrayList<Actor>();
        for (int i = 0; i < 100; i++) {
            String name = "b" + unique().substring(0, 15);
            jdbc.update("INSERT INTO account(account,password_hash,nickname,volunteer_state,created_at) VALUES (?,?,'并发夹具','ACTIVE',UTC_TIMESTAMP(6))",
                name, "non-login-fixture");
            accounts.add(new Actor(jdbc.queryForObject("SELECT id FROM account WHERE account=?", Long.class, name), unique()));
        }
        var pool = Executors.newFixedThreadPool(accounts.size());
        try {
            var start = new CountDownLatch(1);
            var ready = new CountDownLatch(accounts.size());
            List<Callable<String>> races = accounts.stream().<Callable<String>>map(actor -> () -> {
                ready.countDown();
                start.await();
                try { return tasks.claim(actor, task, 0, unique()).ownerId(); }
                catch (BusinessException e) {
                    assertThat(e.code()).isEqualTo("VERSION_CONFLICT");
                    return null;
                }
            }).toList();
            var results = races.stream().map(pool::submit).toList();
            assertThat(ready.await(15, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            var winners = new ArrayList<String>();
            for (var result : results) {
                String winner = result.get(45, TimeUnit.SECONDS);
                if (winner != null) winners.add(winner);
            }
            assertThat(winners).hasSize(1);
            long winner = parseId(winners.get(0));
            create(verify(reported()), winner, 0);
            create(verify(reported()), winner, 0);
            var fourth = create(verify(reported()), null, 0);
            expect(() -> tasks.claim(new Actor(winner, unique()), parseId(fourth.taskId()), 0, unique()), "OWNER_QUOTA");
            assertThat(responsibilities.findOpen(winner)).hasSize(3);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test void suspensionAndClaimSerializeThroughTheSameVolunteerAccount() throws Exception {
        long task = parseId(create(verify(reported()), null, 1).taskId());
        long version = access.me(owner.id()).version();
        var start = new CountDownLatch(1);
        try (var executor = newRace()) {
            var claim = executor.pool.submit(() -> {
                start.await();
                try { tasks.claim(owner, task, 0, unique()); return "CLAIMED"; }
                catch (BusinessException e) { return e.code(); }
            });
            var suspend = executor.pool.submit(() -> {
                start.await();
                try { return access.suspend(admin.id(), owner.id(), version, "暂停测试资格", unique()).volunteerState(); }
                catch (BusinessException e) { return e.code(); }
            });
            start.countDown();
            var results = List.of(claim.get(15, TimeUnit.SECONDS), suspend.get(15, TimeUnit.SECONDS));
            if (results.contains("CLAIMED")) {
                assertThat(results).containsExactly("CLAIMED", "OPEN_RESPONSIBILITIES");
                assertThat(responsibilities.findOpen(owner.id())).hasSize(1);
            } else {
                assertThat(results).containsExactly("VOLUNTEER_REQUIRED", "SUSPENDED");
                assertThat(responsibilities.findOpen(owner.id())).isEmpty();
            }
        }
    }

    @Test void participantConfirmationRacesWithSelfWithdrawal() throws Exception {
        long task = parseId(create(verify(reported()), owner.id(), 1).taskId());
        long registration = parseId(tasks.apply(helper, task, unique()).participantId());
        var start = new CountDownLatch(1);
        try (var executor = newRace()) {
            var confirm = executor.pool.submit(() -> changeRegistration(start, owner, registration, ParticipantAction.CONFIRM));
            var withdraw = executor.pool.submit(() -> changeRegistration(start, helper, registration, ParticipantAction.WITHDRAW));
            start.countDown();
            var results = List.of(confirm.get(15, TimeUnit.SECONDS), withdraw.get(15, TimeUnit.SECONDS));
            String saved = jdbc.queryForObject("SELECT state FROM participant WHERE id=?", String.class, registration);
            assertThat(saved).isIn("ACTIVE", "WITHDRAWN");
            assertThat(results).containsExactlyInAnyOrder(saved, "VERSION_CONFLICT");
            assertThat(count("SELECT version FROM participant WHERE id=?", registration)).isOne();
        }
    }

    private String changeRegistration(CountDownLatch start, Actor actor, long id, ParticipantAction action)
        throws InterruptedException {
        start.await();
        try { return tasks.participant(actor, id, 0, action, null).state(); }
        catch (BusinessException e) { return e.code(); }
    }

    private static Race newRace() { return new Race(Executors.newFixedThreadPool(2)); }

    private record Race(java.util.concurrent.ExecutorService pool) implements AutoCloseable {
        @Override public void close() { pool.shutdownNow(); }
    }

    @Test void participationSnapshotsAndTwoResultRoundsArePreserved() {
        var checked = verify(reported());
        var created = create(checked, owner.id(), 1);
        long task = parseId(created.taskId());
        var application = tasks.apply(helper, task, unique());
        assertThat(responsibilities.findOpen(helper.id())).isEmpty();
        var withdrawn = tasks.participant(helper, parseId(application.participantId()), 0, ParticipantAction.WITHDRAW, null);
        assertThat(withdrawn.state()).isEqualTo("WITHDRAWN");
        var again = tasks.apply(helper, task, unique());
        assertThat(again.participantId()).isNotEqualTo(application.participantId());
        tasks.participant(owner, parseId(again.participantId()), 0, ParticipantAction.CONFIRM, null);
        assertThat(responsibilities.findOpen(helper.id())).hasSize(1);
        var secondVolunteer = user(true);
        var other = tasks.apply(secondVolunteer, task, unique());
        expect(() -> tasks.participant(owner, parseId(other.participantId()), 0, ParticipantAction.CONFIRM, null), "COLLABORATOR_LIMIT");
        var running = workflow.startTask(owner, task, 0);
        var observed = workflow.addProgress(helper, task, running.version(), new ProgressInput("观察进展", null, List.of()));
        var revised = workflow.addProgress(helper, task, observed.version(),
            new ProgressInput("更正观察进展", parseId(observed.recordId()), List.of()));
        var confirmed = tasks.confirmProgress(owner, task, revised.version(), parseId(revised.recordId()), null);
        var round1 = tasks.submitResult(owner, task, confirmed.version(), new ResultInput(ResultKind.RESCUED, DESCRIPTION,
            List.of(), "本轮暂未建立档案"));
        var rejected = tasks.accept(admin, task, round1.version(), TaskService.Decision.RETURN, "补充档案");
        jdbc.update("INSERT INTO animal(type_id, keeper_id, name, source, state, created_at, updated_at) VALUES (?, ?, '任务测试动物', '测试', 'CARE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))", type, owner.id());
        long animal = jdbc.queryForObject("SELECT id FROM animal WHERE keeper_id=?", Long.class, owner.id());
        var round2 = tasks.submitResult(owner, task, rejected.change().version(),
            new ResultInput(ResultKind.RESCUED, DESCRIPTION, List.of(animal), null));
        var accepted = tasks.accept(admin, task, round2.version(), TaskService.Decision.APPROVE, null);
        assertThat(accepted.resultId()).isEqualTo(round2.recordId());
        assertThat(accepted.change().state()).isEqualTo("COMPLETED");
        assertThat(responsibilities.findOpen(owner.id())).isEmpty();
        assertThat(responsibilities.findOpen(helper.id())).isEmpty();
        assertThat(count("SELECT COUNT(*) FROM task_progress WHERE task_id=? AND kind='RESULT_SUBMITTED'", task)).isEqualTo(2);
        assertThat(count("SELECT COUNT(*) FROM task_animal WHERE task_id=? AND animal_id=?", task, animal)).isOne();
        assertThat(workflow.closeClue(admin, parseId(checked.clueId()), checked.version() + 1, Outcome.RESCUED, "工作完成")
            .state()).isEqualTo("CLOSED");
    }

    @Test void confirmedDeathBlocksNewRescueAssociationAndPreservesAuthorizedHistory() throws Exception {
        jdbc.update("""
            INSERT INTO animal(type_id, keeper_id, name, source, state, created_at, updated_at)
            VALUES (?, ?, '任务测试动物', '测试', 'CARE', UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
            """, type, owner.id());
        long animalId = jdbc.queryForObject("SELECT id FROM animal WHERE keeper_id=?", Long.class, owner.id());
        var historicalTask = create(verify(reported()), owner.id(), 0);
        long historicalId = parseId(historicalTask.taskId());
        var historicalRun = workflow.startTask(owner, historicalId, historicalTask.version());
        var result = new ResultInput(ResultKind.RESCUED, DESCRIPTION, List.of(animalId), null);
        var submitted = tasks.submitResult(owner, historicalId, historicalRun.version(), result);
        tasks.accept(admin, historicalId, submitted.version(), TaskService.Decision.APPROVE, null);

        var report = care.reportDeath(owner.id(), animalId, clock.instant(), "照护期间发现动物死亡并登记事实", List.of(), unique());
        assertThat(care.reviewDeath(admin.id(), animalId, parseId(report.reportId()), "CONFIRMED",
            "确认事实记录与复核材料内容相符", List.of(), report.version(), unique()).deathConfirmed()).isTrue();
        var animal = animals.find(animalId, false);
        assertThat(animal.deathPending()).isFalse();
        assertThat(animal.deathConfirmed()).isTrue();
        assertThat(animal.state()).isEqualTo("CARE");

        var newTask = create(verify(reported()), owner.id(), 0);
        long newId = parseId(newTask.taskId());
        var running = workflow.startTask(owner, newId, newTask.version());
        var csrf = mvc.perform(get("/api/v1/csrf")).andExpect(status().isOk())
            .andReturn().getResponse().getCookie("XSRF-TOKEN");
        assertThat(csrf).isNotNull();
        mvc.perform(post("/api/v1/tasks/" + newId + "/result").cookie(session(owner), csrf)
            .header("X-XSRF-TOKEN", csrf.getValue()).contentType("application/json")
            .content(json.writeValueAsString(Map.of("expectedVersion", running.version(), "kind", "RESCUED",
                "detail", DESCRIPTION, "animalIds", List.of(id(animalId))))))
            .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ANIMAL_DEATH_CONFIRMED"));
        assertThat(count("SELECT COUNT(*) FROM task_animal WHERE task_id=?", newId)).isZero();
        assertThat(count("SELECT COUNT(*) FROM task_progress WHERE task_id=? AND kind='RESULT_SUBMITTED'", newId)).isZero();
        assertThat(state(newTask)).isEqualTo("IN_PROGRESS");

        var history = mvc.perform(get("/api/v1/tasks/" + historicalId).cookie(session(admin)))
            .andExpect(status().isOk()).andExpect(jsonPath("$.data.task.state").value("COMPLETED"))
            .andReturn().getResponse();
        var progress = json.readTree(history.getContentAsByteArray()).at("/data/progress");
        assertThat(progress).anySatisfy(entry -> {
            assertThat(entry.path("kind").asText()).isEqualTo("RESULT_SUBMITTED");
            assertThat(entry.path("animalIds")).isEqualTo(json.valueToTree(List.of(id(animalId))));
        });
        assertThat(count("SELECT COUNT(*) FROM task_animal WHERE task_id=? AND animal_id=?", historicalId, animalId)).isOne();
    }

    @Test void crossPackageBlockersCancellationMergeAndReopen() {
        var source = verify(reported());
        var target = verify(reported());
        var open = create(source, null, 0);
        var merged = workflow.mergeClues(admin, parseId(source.clueId()), parseId(target.clueId()), source.version(), "同一线索");
        assertThat(merged.masterId()).isEqualTo(target.clueId());
        assertThat(state(open)).isEqualTo("CANCELLED");
        expect(() -> workflow.mergeClues(admin, parseId(target.clueId()), parseId(source.clueId()),
            target.version(), "反向合并"), "CLUE_MERGE_CYCLE");
        var claimed = create(target, owner.id(), 2);
        long task = parseId(claimed.taskId());
        assertThatThrownBy(() -> workflow.closeClue(admin, parseId(target.clueId()), target.version(), Outcome.OTHER, "暂不关闭"))
            .isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.data()).isEqualTo(Map.of("blockedTaskIds", List.of(id(task)))));
        var termination = workflow.withdrawClue(reporter, parseId(target.clueId()), target.version(), "申请终止");
        assertThat(termination.handling()).isEqualTo("TERMINATION_REQUESTED");
        var running = workflow.startTask(owner, task, 0);
        var apply = tasks.apply(helper, task, unique());
        tasks.participant(owner, parseId(apply.participantId()), 0, ParticipantAction.CONFIRM, null);
        long pending = parseId(tasks.apply(user(true), task, unique()).participantId());
        String key = unique();
        var cancelled = tasks.cancelTask(admin, task, running.version(), "决定取消", key);
        assertThat(tasks.cancelTask(admin, task, running.version(), "决定取消", key)).isEqualTo(cancelled);
        assertThat(jdbc.queryForObject("SELECT state FROM participant WHERE id=?", String.class, pending)).isEqualTo("CLOSED");
        assertThat(jdbc.queryForObject("SELECT state FROM participant WHERE id=?", String.class, parseId(apply.participantId())))
            .isEqualTo("ENDED");
        assertThat(count("SELECT JSON_LENGTH(recipient_ids_snapshot) FROM task_progress WHERE id=?", parseId(cancelled.recordId())))
            .isEqualTo(3);
        assertThat(workflow.reopen(admin, parseId(target.clueId()), task, termination.version() + 1, "重启协调")
            .state()).isEqualTo("VERIFIED");
    }

    @Test void auditAndOutboxFailuresRollBackTheBusinessHistoryAndReceipt() {
        var clue = verify(reported());
        var created = create(clue, null, 0);
        long task = parseId(created.taskId());
        var auditActor = new Actor(owner.id(), "b-audit-rollback");
        String claimKey = unique();
        // An enforced check causes the real audit INSERT to fail with the CI database account.
        jdbc.execute("""
            ALTER TABLE audit_log ADD CONSTRAINT ck_b_test_audit_failure
            CHECK (request_id <> 'b-audit-rollback')
            """);
        try {
            assertThatThrownBy(() -> tasks.claim(auditActor, task, 0, claimKey))
                .isInstanceOf(DataAccessException.class).hasMessageContaining("ck_b_test_audit_failure");
        } finally {
            jdbc.execute("ALTER TABLE audit_log DROP CHECK ck_b_test_audit_failure");
        }
        assertThat(state(created)).isEqualTo("OPEN");
        assertThat(count("SELECT COUNT(*) FROM task_progress WHERE task_id=? AND kind='CLAIMED'", task)).isZero();
        assertThat(count("SELECT COUNT(*) FROM idempotency_receipt WHERE request_key=?", claimKey)).isZero();
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE request_id=?", auditActor.requestId())).isZero();
        assertThat(count("SELECT COUNT(*) FROM outbox_event WHERE object_type='TASK' AND object_id=? AND event_type='TASK_CLAIMED'", task))
            .isZero();
        var claimed = tasks.claim(owner, task, 0, claimKey);
        var running = workflow.startTask(owner, task, claimed.version());
        String key = "B:TASK:" + task + ":CANCELLED";
        new TransactionTemplate(transactions).executeWithoutResult(status ->
            outbox.append(key, "TASK_CANCELLED", "TASK", task, Map.of("status", "FIXTURE")));
        String cancelKey = unique();
        expect(() -> tasks.cancelTask(admin, task, running.version(), "应整笔回滚", cancelKey), "EVENT_KEY_CONFLICT");
        assertThat(state(created)).isEqualTo("IN_PROGRESS");
        assertThat(count("SELECT COUNT(*) FROM task_progress WHERE task_id=? AND kind='CANCELLED'", task)).isZero();
        assertThat(count("SELECT COUNT(*) FROM audit_log WHERE object_type='TASK' AND object_id=? AND action='TASK_CANCELLED'", task))
            .isZero();
        assertThat(count("SELECT COUNT(*) FROM idempotency_receipt WHERE request_key=?", cancelKey)).isZero();
    }

    @Test void reminderUsesExactBoundaryAndMissingPortFailsClosed() {
        var created = create(verify(reported()), null, 0);
        long task = parseId(created.taskId());
        Instant now = clock.instant();
        assertThat(tasks.remindUnclaimed(task, now.plusSeconds(86399))).isFalse();
        assertThat(tasks.remindUnclaimed(task, now.plusSeconds(86400))).isTrue();
        assertThat(tasks.remindUnclaimed(task, now.plusSeconds(86400))).isFalse();
        assertThat(count("SELECT version FROM rescue_task WHERE id=?", task)).isZero();
        assertThat(count("SELECT COUNT(*) FROM outbox_event WHERE event_key=?", "B:TASK:" + task + ":UNCLAIMED")).isOne();
        var emptyProvider = new StaticListableBeanFactory().getBeanProvider(CRescuePort.class);
        assertThatThrownBy(() -> new CRescueDependencies(emptyProvider).require()).isInstanceOfSatisfying(BusinessException.class,
            e -> assertThat(e.status()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    private Actor user(boolean volunteer) {
        long id = parseId(access.register("b" + unique().substring(0, 15), PASSWORD, "项目测试").id());
        if (volunteer) jdbc.update("UPDATE account SET volunteer_state='ACTIVE' WHERE id=?", id);
        return new Actor(id, unique());
    }

    private Cookie session(Actor actor) {
        return new Cookie("SAR_SESSION", sessions.login(access.me(actor.id()).account(), PASSWORD, unique()).token());
    }

    private Report reportInput() {
        String key = unique();
        jdbc.update("INSERT INTO attachment(owner_id, storage_key, size_bytes, media_type, created_at) VALUES(?,?,32,'image/png',UTC_TIMESTAMP(6))",
            reporter.id(), key);
        long id = jdbc.queryForObject("SELECT id FROM attachment WHERE storage_key=?", Long.class, key);
        return new Report(new Details(type, "测试区域", LOCATION, clock.instant(), DESCRIPTION), List.of(id));
    }

    private Change reported() { return clues.report(reporter, unique(), reportInput()); }

    private Change verify(Change clue) {
        return clues.review(admin, parseId(clue.clueId()), clue.version(),
            new ReviewInput(ClueService.Decision.VERIFIED, null, "经批准公开的安全摘要", Set.of("publicSummary"), Priority.NORMAL));
    }

    private Change create(Change clue, Long owner, int limit) {
        return workflow.createTask(admin,
            new NewTask(parseId(clue.clueId()), owner, limit, "测试行动区域", "执行说明", "NORMAL"), unique());
    }

    private static String unique() { return UUID.randomUUID().toString().replace("-", ""); }

    private long count(String sql, Object... args) { return jdbc.queryForObject(sql, Long.class, args); }

    private String state(Change task) {
        return jdbc.queryForObject("SELECT state FROM rescue_task WHERE id=?", String.class, parseId(task.taskId()));
    }

    private static void expect(Runnable call, String code) {
        assertThatThrownBy(call::run).isInstanceOfSatisfying(BusinessException.class, e -> assertThat(e.code()).isEqualTo(code));
    }

    static class FixtureClock extends Clock {
        final AtomicReference<Instant> now = new AtomicReference<>(Instant.parse("2026-12-02T03:00:00Z"));
        @Override public Instant instant() { return now.get(); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return Clock.fixed(now.get(), zone); }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Fixtures {
        @Bean @Primary FixtureClock bClock() { return new FixtureClock(); }

        @Bean
        @ConditionalOnMissingBean(name = "followUpResponsibility")
        ResponsibilityProvider bFollowupTestResponsibilities() { return clearResponsibilities("FOLLOWUP"); }

        private ResponsibilityProvider clearResponsibilities(String module) {
            return new ResponsibilityProvider() {
                @Override public String module() { return module; }
                @Override public List<Responsibility> findOpen(long userId) { return List.of(); }
            };
        }

    }
}
