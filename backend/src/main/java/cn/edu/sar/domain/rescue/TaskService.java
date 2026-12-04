package cn.edu.sar.domain.rescue;

import cn.edu.sar.common.command.IdempotencyService;
import cn.edu.sar.common.security.ObjectAuthorization;
import cn.edu.sar.domain.access.AccessService;
import cn.edu.sar.domain.b.BCommands;
import cn.edu.sar.domain.b.BCommands.Actor;
import cn.edu.sar.domain.b.CRescueDependencies;
import cn.edu.sar.domain.clue.ClueWorkflowOperations;
import cn.edu.sar.persistence.rescue.ParticipantRepository;
import cn.edu.sar.persistence.rescue.ParticipantRepository.Participant;
import cn.edu.sar.persistence.rescue.RescueTaskRepository;
import cn.edu.sar.persistence.rescue.RescueTaskRepository.*;
import cn.edu.sar.persistence.rescue.TaskAnimalRepository;
import cn.edu.sar.persistence.rescue.TaskAnimalRepository.Link;
import cn.edu.sar.persistence.rescue.TaskProgressRepository;
import cn.edu.sar.persistence.rescue.TaskProgressRepository.Entry;
import cn.edu.sar.persistence.rescue.TaskProgressRepository.Progress;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.TreeSet;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import static cn.edu.sar.domain.b.BCommands.*;
import static cn.edu.sar.domain.rescue.TaskWorkflowOperations.view;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class TaskService {
    public enum Decision { APPROVE, RETURN }
    public enum ResultKind { RESCUED, NOT_FOUND, OTHER }
    public enum ParticipantAction { CONFIRM, REJECT, WITHDRAW, EXIT }
    public record ResultInput(ResultKind kind, String detail, List<Long> animalIds, String missingReason) {}
    public record Acceptance(Change change, String resultId, Decision decision, String reason) {}
    private final RescueTaskRepository tasks;
    private final ParticipantRepository participants;
    private final TaskProgressRepository history;
    private final TaskAnimalRepository taskAnimals;
    private final TaskWorkflowOperations operations;
    private final ClueWorkflowOperations clues;
    private final AccessService access;
    private final IdempotencyService receipts;
    private final ObjectAuthorization authorization;
    private final BCommands commands;
    private final CRescueDependencies dependencies;
    private final Clock clock;

    public TaskService(RescueTaskRepository tasks, ParticipantRepository participants, TaskProgressRepository history,
                       TaskAnimalRepository taskAnimals, TaskWorkflowOperations operations, ClueWorkflowOperations clues,
                       AccessService access, IdempotencyService receipts, ObjectAuthorization authorization,
                       BCommands commands, CRescueDependencies dependencies, Clock clock) {
        this.tasks = tasks;
        this.participants = participants;
        this.history = history;
        this.taskAnimals = taskAnimals;
        this.operations = operations;
        this.clues = clues;
        this.access = access;
        this.receipts = receipts;
        this.authorization = authorization;
        this.commands = commands;
        this.dependencies = dependencies;
        this.clock = clock;
    }

    public Change claim(Actor actor, long taskId, long expected, String requestKey) {
        var hint = operations.find(taskId);
        commands.prelock(actor);
        access.lockActiveVolunteer(actor.id());
        var locked = new AtomicReference<Task>();
        return receipts.execute(actor.id(), "B.TASK.CLAIM.V1", requestKey,
            Map.of("taskId", id(taskId), "expectedVersion", expected), Change.class, () -> {
                var task = lock(hint);
                require(actor, task, "VOLUNTEER");
                // A returned receipt cannot confer an older owner tenure, even after reassignment to the same person.
                var ownership = history.findHistory(taskId).stream().filter(p -> p.entry().nextOwnerId() != null
                    || p.entry().previousOwnerId() != null).toList();
                boolean oldClaim = ownership.stream().anyMatch(p -> "CLAIMED".equals(p.entry().kind())
                    && p.entry().actorId() == actor.id() && Objects.equals(p.entry().taskVersionBefore(), expected));
                if (oldClaim) {
                    var latest = ownership.stream().max(java.util.Comparator.comparingLong(Progress::id)).orElseThrow().entry();
                    if (!TaskPolicy.isOpen(task) || !TaskPolicy.isOwner(task, actor.id()) || !"CLAIMED".equals(latest.kind())
                        || !Objects.equals(latest.taskVersionBefore(), expected)) throw forbidden();
                }
                locked.set(task);
            }, () -> {
                var task = locked.get();
                version(expected, task.version(), task.state());
                requireState(task, State.OPEN);
                operations.requireOwnerCapacity(actor.id());
                Instant now = clock.instant();
                long v = operations.move(task, State.CLAIMED, actor.id(), null, task.openSince(), null, now);
                long entry = ownership(actor, task, "CLAIMED", "", actor.id(), List.of(actor.id()), now);
                commands.fact(actor, "TASK", taskId, "TASK_CLAIMED", State.OPEN.name(), State.CLAIMED.name(), v, entry, null);
                return view(task, State.CLAIMED, v, actor.id(), entry);
            });
    }

    public Change apply(Actor actor, long taskId, String requestKey) {
        var hint = operations.find(taskId);
        commands.prelock(actor);
        access.lockActiveVolunteer(actor.id());
        var locked = new AtomicReference<Task>();
        return receipts.execute(actor.id(), "B.PARTICIPANT.APPLY.V1", requestKey, Map.of("taskId", id(taskId)),
            Change.class, () -> {
                var task = lock(hint);
                require(actor, task, "VOLUNTEER");
                locked.set(task);
            }, () -> {
                var task = locked.get();
                requireState(task, State.CLAIMED, State.IN_PROGRESS);
                if (TaskPolicy.isOwner(task, actor.id())) throw forbidden();
                if (task.collaboratorLimit() == 0) throw conflict("NO_COLLABORATION", "任务未开放协作");
                long participant = participants.insert(taskId, actor.id(), clock.instant());
                commands.fact(actor, "PARTICIPANT", participant, "TASK_PARTICIPANT_APPLIED", "", "PENDING", 0, taskId, null);
                return participantView(participant, taskId, ParticipantRepository.State.PENDING, 0);
            });
    }

    public Change participant(Actor actor, long participantId, long expected, ParticipantAction action, String reason) {
        var hint = participants.find(participantId).orElseThrow(() -> missing());
        var taskHint = operations.find(hint.taskId());
        boolean manager = action == ParticipantAction.CONFIRM || action == ParticipantAction.REJECT;
        commands.prelock(actor, action == ParticipantAction.CONFIRM ? hint.userId() : null);
        if (manager) access.lockActiveVolunteer(actor.id());
        if (action == ParticipantAction.CONFIRM) {
            authorization.require(actor.id(), "PARTICIPANT", id(participantId), "CONFIRM");
            access.lockActiveVolunteer(hint.userId());
        }
        var task = lock(taskHint);
        var current = participants.lock(participantId).orElseThrow(() -> missing());
        authorization.require(actor.id(), "PARTICIPANT", id(participantId), manager ? "CONFIRM" : "SELF");
        version(expected, current.version(), current.state());
        var required = action == ParticipantAction.EXIT ? ParticipantRepository.State.ACTIVE : ParticipantRepository.State.PENDING;
        if (current.state() != required) throw wrongState(current.state(), current.version());
        if (manager) requireState(task, State.CLAIMED, State.IN_PROGRESS);
        if (action == ParticipantAction.CONFIRM && (TaskPolicy.isOwner(task, hint.userId())
            || participants.countConfirmed(task.id()) >= task.collaboratorLimit())) {
            throw conflict("COLLABORATOR_LIMIT", "协作名额已满或该志愿者已是负责人");
        }
        var next = switch (action) {
            case CONFIRM -> ParticipantRepository.State.ACTIVE;
            case REJECT -> ParticipantRepository.State.CLOSED;
            case WITHDRAW -> ParticipantRepository.State.WITHDRAWN;
            case EXIT -> ParticipantRepository.State.EXITED;
        };
        long v = participants.updateState(participantId, expected, required, next,
            content(reason, action == ParticipantAction.REJECT || action == ParticipantAction.EXIT ? 1 : 0, 500), clock.instant());
        commands.fact(actor, "PARTICIPANT", participantId, "TASK_PARTICIPANT_" + action.name(), required.name(), next.name(),
            v, task.id(), null);
        return participantView(participantId, task.id(), next, v);
    }

    public Change requestOwnerExit(Actor actor, long taskId, long expected, String reason) {
        var hint = operations.find(taskId);
        commands.prelock(actor);
        access.lockActiveVolunteer(actor.id());
        var task = lock(hint);
        require(actor, task, "OWNER");
        version(expected, task.version(), task.state());
        requireState(task, State.CLAIMED, State.IN_PROGRESS);
        Instant now = clock.instant();
        long entry = operations.history(actor, task, "OWNER_EXIT_REQUESTED", content(reason, 1, 500), now);
        long v = tasks.advanceVersion(taskId, expected, task.state(), now);
        commands.fact(actor, "TASK", taskId, "TASK_OWNER_EXIT_REQUESTED", task.state().name(), task.state().name(), v, entry, null);
        return view(task, task.state(), v, task.ownerId(), entry);
    }

    public Change transfer(Actor actor, long taskId, long expected, Long nextOwner, String reason) {
        var hint = operations.find(taskId);
        commands.prelock(actor, nextOwner, hint.ownerId());
        access.requireRole(actor.id(), "RESCUE_ADMIN");
        if (nextOwner != null) access.lockActiveVolunteer(nextOwner);
        var task = lock(hint);
        require(actor, task, "ADMIN");
        version(expected, task.version(), task.state());
        requireState(task, State.OPEN, State.CLAIMED, State.IN_PROGRESS);
        if (!Objects.equals(hint.ownerId(), task.ownerId())) throw wrongState(task.state(), task.version());
        if (Objects.equals(nextOwner, task.ownerId())) throw conflict("OWNER_UNCHANGED", "任务负责人未变化");
        if (nextOwner != null) operations.requireOwnerCapacity(nextOwner);
        String explanation = content(reason, 1, 500);
        Instant now = clock.instant();
        var involved = operations.lockRegistrations(taskId);
        var recipients = new TreeSet<Long>();
        involved.forEach(p -> recipients.add(p.userId()));
        if (task.ownerId() != null) recipients.add(task.ownerId());
        if (nextOwner != null) recipients.add(nextOwner);
        long entry = ownership(actor, task, "TRANSFERRED", explanation, nextOwner, List.copyOf(recipients), now);
        operations.finishRegistrations(involved.stream().filter(p -> Objects.equals(nextOwner, p.userId())).toList(),
            explanation, now);
        var next = nextOwner == null ? State.OPEN : State.CLAIMED;
        long v = operations.move(task, next, nextOwner, null, next == State.OPEN ? now : task.openSince(), null, now);
        commands.fact(actor, "TASK", taskId, "TASK_TRANSFERRED", task.state().name(), next.name(), v, entry, null);
        return view(task, next, v, nextOwner, entry);
    }

    public Change confirmProgress(Actor actor, long taskId, long expected, long progressId, String publicNote) {
        var hint = operations.find(taskId);
        commands.prelock(actor);
        access.lockActiveVolunteer(actor.id());
        var task = lock(hint);
        require(actor, task, "OWNER");
        version(expected, task.version(), task.state());
        requireState(task, State.IN_PROGRESS);
        var observation = history.lock(progressId).orElseThrow(() -> missing());
        if (observation.entry().taskId() != taskId) throw forbidden();
        if (history.findHistory(taskId).stream().anyMatch(p -> "OBSERVATION".equals(p.entry().kind())
            && Objects.equals(p.entry().replacesId(), progressId))) throw wrongState(task.state(), task.version());
        Instant now = clock.instant();
        String note = content(publicNote, 0, 500);
        history.confirmObservation(taskId, progressId, note);
        long entry = history.append(new Entry(taskId, actor.id(), "OBSERVATION_CONFIRMED", "", true,
            note, null, null, null, null, progressId, null, null, null, task.version(), now));
        long v = tasks.advanceVersion(taskId, expected, task.state(), now);
        if (note == null) commands.audit(actor, "TASK", taskId, "TASK_PROGRESS_CONFIRMED", task.state().name(), task.state().name());
        else commands.fact(actor, "TASK", taskId, "TASK_PROGRESS_PUBLISHED", task.state().name(), task.state().name(), v, entry, null);
        return view(task, task.state(), v, task.ownerId(), entry);
    }

    public Change submitResult(Actor actor, long taskId, long expected, ResultInput input) {
        var hint = operations.find(taskId);
        String summary = content(input.detail(), 20, 500);
        String missing = content(input.missingReason(), input.animalIds().isEmpty() ? 1 : 0, 500);
        if (!input.animalIds().isEmpty() && missing != null) throw invalid("请提交关联动物或未建档原因");
        commands.prelock(actor);
        access.lockActiveVolunteer(actor.id());
        if (!TaskPolicy.isOwner(operations.find(taskId), actor.id())) throw forbidden();
        checkAnimals(actor, input.animalIds());
        var task = lock(hint);
        require(actor, task, "OWNER");
        version(expected, task.version(), task.state());
        requireState(task, State.IN_PROGRESS);
        Instant now = clock.instant();
        var existing = taskAnimals.findAnimalIds(taskId);
        for (long animal : input.animalIds()) {
            if (!existing.contains(animal)) taskAnimals.insert(new Link(taskId, animal));
        }
        long entry = history.append(new Entry(taskId, actor.id(), "RESULT_SUBMITTED", summary, true, null,
            input.kind().name(), missing, input.animalIds(), null, null, null, null, null, task.version(), now));
        long v = operations.move(task, State.PENDING_ACCEPTANCE, task.ownerId(), null, task.openSince(), null, now);
        commands.fact(actor, "TASK", taskId, "TASK_RESULT_SUBMITTED", task.state().name(), State.PENDING_ACCEPTANCE.name(), v, entry, null);
        return view(task, State.PENDING_ACCEPTANCE, v, task.ownerId(), entry);
    }

    public Acceptance accept(Actor actor, long taskId, long expected, Decision decision, String reason) {
        var hint = operations.find(taskId);
        var discovered = history.findLatestResult(taskId);
        commands.prelock(actor);
        access.requireRole(actor.id(), "RESCUE_ADMIN");
        if (decision == Decision.APPROVE && hint.state() == State.PENDING_ACCEPTANCE && expected == hint.version()) {
            discovered.ifPresent(p -> checkAnimals(actor, p.entry().animalIds()));
        }
        var task = lock(hint);
        require(actor, task, "ADMIN");
        version(expected, task.version(), task.state());
        requireState(task, State.PENDING_ACCEPTANCE);
        var result = history.findLatestResult(taskId).orElseThrow(() -> conflict("RESULT_MISSING", "缺少本轮结果"));
        if (hint.state() != State.PENDING_ACCEPTANCE || hint.version() != task.version()
            || discovered.map(Progress::id).orElse(0L) != result.id()) {
            throw wrongState(task.state(), task.version());
        }
        boolean approved = decision == Decision.APPROVE;
        String explanation = content(reason, approved ? 0 : 1, 500);
        Instant now = clock.instant();
        var active = operations.lockRegistrations(taskId);
        history.lock(result.id()).orElseThrow(() -> missing());
        var recipients = new TreeSet<Long>();
        if (task.ownerId() != null) recipients.add(task.ownerId());
        active.forEach(p -> recipients.add(p.userId()));
        String action = approved ? "TASK_COMPLETED" : "TASK_RESULT_RETURNED";
        long entry = history.append(new Entry(taskId, actor.id(), approved ? "ACCEPTED" : "RESULT_RETURNED",
            explanation == null ? "" : explanation, approved, null, result.entry().resultKind(), result.entry().missingReason(),
            result.entry().animalIds(), List.copyOf(recipients), null, result.id(), null, null, task.version(), now));
        if (approved) operations.finishRegistrations(active, "任务验收通过", now);
        var next = approved ? State.COMPLETED : State.IN_PROGRESS;
        long v = operations.move(task, next, task.ownerId(), approved ? result.entry().resultKind() : null,
            task.openSince(), approved ? now : null, now);
        commands.fact(actor, "TASK", taskId, action, task.state().name(), next.name(), v, entry, null);
        return new Acceptance(view(task, next, v, task.ownerId(), entry), id(result.id()), decision, explanation);
    }

    public Change cancelTask(Actor actor, long taskId, long expected, String reason, String key) {
        var hint = operations.find(taskId);
        commands.prelock(actor);
        String explanation = content(reason, 1, 500);
        if (key == null) return cancelLocked(actor, expected, explanation, authorizedLock(actor, hint));
        var locked = new AtomicReference<Task>();
        return receipts.execute(actor.id(), "B.TASK.CANCEL.V1", key,
            Map.of("taskId", id(taskId), "expectedVersion", expected, "reason", explanation), Change.class,
            () -> locked.set(authorizedLock(actor, hint)),
            () -> cancelLocked(actor, expected, explanation, locked.get()));
    }

    public Change priority(Actor actor, long taskId, long expected, String priority, String reason) {
        var hint = operations.find(taskId);
        commands.prelock(actor);
        var task = authorizedLock(actor, hint);
        version(expected, task.version(), task.state());
        if (!TaskPolicy.isOpen(task)) throw wrongState(task.state(), task.version());
        Instant now = clock.instant();
        long entry = operations.history(actor, task, "PRIORITY_CHANGED", content(reason, 1, 500), now);
        long v = tasks.updatePriority(taskId, expected, task.state(), priority, now);
        commands.audit(actor, "TASK", taskId, "TASK_PRIORITY_CHANGED", task.priority(), priority);
        return view(task, task.state(), v, task.ownerId(), entry);
    }

    @Transactional(readOnly = true)
    public List<ReminderCandidate> reminderCandidates(Instant now, int limit) {
        return tasks.findReminderCandidates(now, limit);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public boolean remindUnclaimed(long taskId, Instant now) {
        var hint = operations.find(taskId);
        var task = lock(hint);
        if (!tasks.markRemindedIfDue(taskId, now)) return false;
        commands.fact(new Actor(0, "b-task-reminder-" + taskId), "TASK", taskId, "TASK_UNCLAIMED",
            State.OPEN.name(), State.OPEN.name(), task.version(), null, "B:TASK:" + taskId + ":UNCLAIMED");
        return true;
    }

    private Task lock(Task hint) {
        clues.lock(hint.clueId());
        return operations.lock(hint.id());
    }

    private Task authorizedLock(Actor actor, Task hint) {
        var task = lock(hint);
        require(actor, task, "ADMIN");
        return task;
    }

    private Change cancelLocked(Actor actor, long expected, String reason, Task task) {
        version(expected, task.version(), task.state());
        return operations.cancel(actor, task, reason, clock.instant());
    }

    private void checkAnimals(Actor actor, List<Long> ids) {
        if (ids.isEmpty()) return;
        var c = dependencies.require();
        ids.stream().distinct().sorted().forEach(animal -> {
            c.checkAnimal(actor.id(), animal);
            c.checkPendingCareTransfer(actor.id(), animal);
        });
    }

    private long ownership(Actor actor, Task task, String kind, String reason, Long next, List<Long> recipients, Instant now) {
        return history.append(new Entry(task.id(), actor.id(), kind, reason, true, null, null, null, null,
            recipients, null, null, task.ownerId(), next, task.version(), now));
    }

    private void require(Actor actor, Task task, String action) {
        authorization.require(actor.id(), "TASK", id(task.id()), action);
    }

    private static void requireState(Task task, State... states) {
        if (!List.of(states).contains(task.state())) throw wrongState(task.state(), task.version());
    }

    private static Change participantView(long id, long task, ParticipantRepository.State state, long version) {
        return new Change(null, id(task), id(id), state.name(), version, null, null, null, null, null);
    }
}
