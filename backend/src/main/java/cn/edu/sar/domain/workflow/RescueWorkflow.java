package cn.edu.sar.domain.workflow;

import cn.edu.sar.common.command.IdempotencyService;
import cn.edu.sar.common.security.ObjectAuthorization;
import cn.edu.sar.domain.access.AccessService;
import cn.edu.sar.domain.b.BCommands;
import cn.edu.sar.domain.b.BCommands.Actor;
import cn.edu.sar.domain.clue.ClueService.Outcome;
import cn.edu.sar.domain.clue.ClueWorkflowOperations;
import cn.edu.sar.domain.rescue.TaskWorkflowOperations;
import cn.edu.sar.domain.rescue.TaskWorkflowOperations.ProgressInput;
import cn.edu.sar.persistence.clue.ClueRepository.Clue;
import cn.edu.sar.persistence.clue.ClueRepository.State;
import cn.edu.sar.persistence.rescue.RescueTaskRepository;
import cn.edu.sar.persistence.rescue.RescueTaskRepository.NewTask;
import cn.edu.sar.persistence.rescue.RescueTaskRepository.OpenTask;
import cn.edu.sar.persistence.rescue.RescueTaskRepository.Task;
import java.time.Clock;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static cn.edu.sar.domain.b.BCommands.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class RescueWorkflow {
    private final ClueWorkflowOperations clues;
    private final TaskWorkflowOperations tasks;
    private final BCommands commands;
    private final AccessService access;
    private final IdempotencyService receipts;
    private final ObjectAuthorization authorization;
    private final Clock clock;

    public RescueWorkflow(ClueWorkflowOperations clues, TaskWorkflowOperations tasks, BCommands commands,
                          AccessService access, IdempotencyService receipts, ObjectAuthorization authorization, Clock clock) {
        this.clues = clues;
        this.tasks = tasks;
        this.commands = commands;
        this.access = access;
        this.receipts = receipts;
        this.authorization = authorization;
        this.clock = clock;
    }

    public Change createTask(Actor actor, NewTask input, String key) {
        commands.prelock(actor, input.ownerId());
        access.requireRole(actor.id(), "RESCUE_ADMIN");
        if (input.ownerId() != null) access.lockActiveVolunteer(input.ownerId());
        var locked = new AtomicReference<Clue>();
        return receipts.execute(actor.id(), "B.TASK.CREATE.V1", key, input, Change.class,
            () -> {
                locked.set(clues.lock(input.clueId()));
                clueAccess(actor, input.clueId(), "ADMIN");
            }, () -> {
                clues.getVerifiedClue(locked.get());
                ensureNoOpen(input.clueId());
                return tasks.create(actor, input, clock.instant());
            });
    }

    public Change startTask(Actor actor, long taskId, long expected) {
        return progress(actor, taskId, expected, null);
    }

    public Change addProgress(Actor actor, long taskId, long expected, ProgressInput input) {
        return progress(actor, taskId, expected, input);
    }

    private Change progress(Actor actor, long taskId, long expected, ProgressInput input) {
        var hint = tasks.find(taskId);
        commands.prelock(actor);
        access.lockActiveVolunteer(actor.id());
        var clue = clues.lock(hint.clueId());
        var task = tasks.lock(taskId);
        boolean first = task.state() == RescueTaskRepository.State.CLAIMED;
        authorization.require(actor.id(), "TASK", id(taskId), input == null || first ? "OWNER" : "CONTRIBUTE");
        version(expected, task.version(), task.state());
        if (!first && (input == null || task.state() != RescueTaskRepository.State.IN_PROGRESS)) {
            throw wrongState(task.state(), task.version());
        }
        if (clue.id() != task.clueId()) throw conflict("CLUE_CHANGED", "任务线索关系已更新");
        var now = clock.instant();
        Long clueHistory = first ? clues.markProcessing(actor, clue, now) : null;
        var change = input == null ? tasks.start(actor, task, now) : tasks.recordProgress(actor, task, input, first, now);
        if (clueHistory != null) {
            commands.fact(actor, "CLUE", clue.id(), "CLUE_PROCESSING", State.VERIFIED.name(), State.PROCESSING.name(),
                clue.version() + 1, clueHistory, null);
        }
        return new Change(change.clueId(), change.taskId(), null, change.state(), change.version(), change.ownerId(),
            change.recordId(), null, null, State.PROCESSING.name());
    }

    public Change mergeClues(Actor actor, long sourceId, long targetId, long expected, String reason) {
        if (sourceId == targetId) throw conflict("CLUE_MERGE_CYCLE", "线索不能合并到自身");
        // Discovery reads are hints. Both roots are checked again under ordered locks.
        var proposed = clues.find(targetId);
        var discovered = new HashSet<>(List.of(sourceId, targetId));
        var seen = new HashSet<Long>();
        while (proposed.masterId() != null && seen.add(proposed.id())) {
            discovered.add(proposed.masterId());
            proposed = clues.find(proposed.masterId());
        }
        commands.prelock(actor);
        access.requireRole(actor.id(), "RESCUE_ADMIN");
        var locked = clues.lockInOrder(List.copyOf(discovered));
        var source = locked.stream().filter(c -> c.id() == sourceId).findFirst().orElseThrow();
        var target = locked.stream().filter(c -> c.id() == targetId).findFirst().orElseThrow();
        clueAccess(actor, sourceId, "ADMIN");
        clueAccess(actor, targetId, "ADMIN");
        version(expected, source.version(), source.state());
        if (target.masterId() != null || source.masterId() != null || clues.hasChildren(sourceId)) {
            throw conflict("CLUE_MERGE_CYCLE", "合并仅允许源为无从属的线索且目标为主线索");
        }
        requireMutable(source);
        if (target.state() != State.VERIFIED && target.state() != State.PROCESSING) {
            throw wrongState(target.state(), target.version());
        }
        var open = Stream.concat(tasks.openByClue(sourceId).stream(), tasks.openByClue(targetId).stream())
            .map(OpenTask::taskId).toList();
        var lockedTasks = tasks.lockInOrder(open);
        var blockers = lockedTasks.stream().filter(t -> t.state() != RescueTaskRepository.State.OPEN)
            .map(t -> id(t.id())).toList();
        if (!blockers.isEmpty()) throw blocked(blockers);
        String explanation = content(reason, 1, 500);
        var now = clock.instant();
        lockedTasks.stream().filter(t -> t.clueId() == sourceId).findFirst()
            .ifPresent(t -> tasks.cancel(actor, t, explanation, now));
        return clues.change(actor, source, State.MERGED, "CLUE_MERGED", explanation, targetId, null, null, now);
    }

    public Change withdrawClue(Actor actor, long clueId, long expected, String reason) {
        commands.prelock(actor);
        var clue = clues.lock(clueId);
        clueAccess(actor, clueId, "REPORTER");
        version(expected, clue.version(), clue.state());
        requireMutable(clue);
        if (clue.masterId() != null) {
            throw conflict("CLUE_HAS_RELATIONS", "请先处理该线索的合并关系");
        }
        String explanation = content(reason, 1, 500);
        var now = clock.instant();
        var open = tasks.openByClue(clueId).map(t -> tasks.lock(t.taskId()));
        if (open.isPresent() && open.get().state() != RescueTaskRepository.State.OPEN) {
            return clues.change(actor, clue, clue.state(), "CLUE_TERMINATION_REQUESTED", explanation,
                null, clue.outcome(), open.get().id(), now);
        }
        open.ifPresent(t -> tasks.cancel(actor, t, explanation, now));
        return clues.change(actor, clue, State.WITHDRAWN, "CLUE_WITHDRAWN", explanation, null, null,
            open.map(Task::id).orElse(null), now);
    }

    public Change closeClue(Actor actor, long clueId, long expected, Outcome outcome, String reason) {
        commands.prelock(actor);
        var clue = clues.lock(clueId);
        clueAccess(actor, clueId, "ADMIN");
        version(expected, clue.version(), clue.state());
        if (clue.masterId() != null || (clue.state() != State.VERIFIED && clue.state() != State.PROCESSING)) {
            throw wrongState(clue.state(), clue.version());
        }
        ensureNoOpen(clueId);
        return clues.change(actor, clue, State.CLOSED, "CLUE_CLOSED", content(reason, 1, 500),
            null, outcome.name(), null, clock.instant());
    }

    public Change reopen(Actor actor, long clueId, long cancelledTaskId, long expected, String reason) {
        commands.prelock(actor);
        var clue = clues.lock(clueId);
        clueAccess(actor, clueId, "ADMIN");
        version(expected, clue.version(), clue.state());
        if (clue.state() != State.PROCESSING || clue.masterId() != null) throw wrongState(clue.state(), clue.version());
        ensureNoOpen(clueId);
        var hint = tasks.find(cancelledTaskId);
        if (hint.clueId() != clueId) throw forbidden();
        var task = tasks.lock(cancelledTaskId);
        if (task.state() != RescueTaskRepository.State.CANCELLED) throw wrongState(clue.state(), clue.version());
        return clues.change(actor, clue, State.VERIFIED, "CLUE_REOPENED", content(reason, 1, 500),
            null, null, task.id(), clock.instant());
    }

    private void ensureNoOpen(long clueId) {
        tasks.openByClue(clueId).ifPresent(t -> { throw blocked(List.of(id(t.taskId()))); });
    }

    private void clueAccess(Actor actor, long clueId, String action) {
        authorization.require(actor.id(), "CLUE", id(clueId), action);
    }

    private void requireMutable(Clue clue) {
        if (!List.of(State.PENDING_REVIEW, State.NEEDS_INFO, State.VERIFIED, State.PROCESSING).contains(clue.state())) {
            throw wrongState(clue.state(), clue.version());
        }
    }
}
