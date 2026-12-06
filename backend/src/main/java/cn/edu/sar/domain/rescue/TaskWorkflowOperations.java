package cn.edu.sar.domain.rescue;

import cn.edu.sar.domain.b.BCommands;
import cn.edu.sar.domain.b.BCommands.Actor;
import cn.edu.sar.domain.b.CRescueDependencies;
import cn.edu.sar.persistence.rescue.ParticipantRepository;
import cn.edu.sar.persistence.rescue.ParticipantRepository.Participant;
import cn.edu.sar.persistence.rescue.RescueTaskRepository;
import cn.edu.sar.persistence.rescue.RescueTaskRepository.*;
import cn.edu.sar.persistence.rescue.TaskProgressRepository;
import cn.edu.sar.persistence.rescue.TaskProgressRepository.Entry;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.TreeSet;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import static cn.edu.sar.domain.b.BCommands.*;

@Service
public class TaskWorkflowOperations {
    public record ProgressInput(String detail, Long replacesId, List<Long> attachmentIds) {}
    private final RescueTaskRepository tasks;
    private final ParticipantRepository participants;
    private final TaskProgressRepository progress;
    private final BCommands commands;
    private final CRescueDependencies dependencies;

    public TaskWorkflowOperations(RescueTaskRepository tasks, ParticipantRepository participants,
                                  TaskProgressRepository progress, BCommands commands, CRescueDependencies dependencies) {
        this.tasks = tasks;
        this.participants = participants;
        this.progress = progress;
        this.commands = commands;
        this.dependencies = dependencies;
    }

    public Task find(long taskId) { return tasks.find(taskId).orElseThrow(() -> missing()); }

    @Transactional(propagation = Propagation.MANDATORY)
    public Task lock(long taskId) { return tasks.lock(taskId).orElseThrow(() -> missing()); }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Task> lockInOrder(Collection<Long> ids) { return tasks.lockInOrder(ids); }

    public Optional<OpenTask> openByClue(long clueId) { return tasks.findOpenByClue(clueId); }

    public List<OpenTask> openByAnimal(long animalId) { return tasks.findOpenByAnimal(animalId); }

    public void requireOwnerCapacity(long owner) {
        if (tasks.countOpenOwnedBy(owner) >= 3) throw conflict("OWNER_QUOTA", "负责人已有三项未结救助任务");
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Change create(Actor actor, NewTask input, Instant now) {
        if (input.ownerId() != null) requireOwnerCapacity(input.ownerId());
        long taskId = tasks.insert(input, now);
        var state = input.ownerId() == null ? State.OPEN : State.CLAIMED;
        long history = progress.append(new Entry(taskId, actor.id(), "CREATED", "", true, null, null, null, null,
            input.ownerId() == null ? List.of() : List.of(input.ownerId()), null, null, null, input.ownerId(), null, now));
        commands.fact(actor, "TASK", taskId, "TASK_CREATED", "", state.name(), 0, history, null);
        return new Change(id(input.clueId()), id(taskId), null, state.name(), 0, id(input.ownerId()), id(history), null, null, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Change start(Actor actor, Task task, Instant now) {
        long v = move(task, State.IN_PROGRESS, task.ownerId(), null, task.openSince(), null, now);
        long history = history(actor, task, "STARTED", "", now);
        commands.fact(actor, "TASK", task.id(), "TASK_STARTED", task.state().name(), State.IN_PROGRESS.name(), v, history, null);
        return view(task, State.IN_PROGRESS, v, task.ownerId(), history);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Change recordProgress(Actor actor, Task task, ProgressInput input, boolean starts, Instant now) {
        boolean owner = TaskPolicy.isOwner(task, actor.id());
        String action = owner ? "PROGRESS" : "OBSERVATION";
        if (input.replacesId() != null) {
            var original = progress.lock(input.replacesId()).orElseThrow(() -> missing());
            if (original.entry().taskId() != task.id() || original.entry().actorId() != actor.id()) throw forbidden();
            if (!action.equals(original.entry().kind()) || progress.findHistory(task.id()).stream()
                    .anyMatch(p -> Objects.equals(p.entry().replacesId(), input.replacesId()) && action.equals(p.entry().kind()))) {
                throw conflict("PROGRESS_ALREADY_REPLACED", "该进度已更正或不可更正");
            }
        }
        long history = progress.append(new Entry(task.id(), actor.id(), action, content(input.detail(), 1, 500), owner,
            null, null, null, null, null, input.replacesId(), null, null, null, task.version(), now));
        if (!input.attachmentIds().isEmpty()) {
            dependencies.require().bindAttachments(actor.id(), "TASK_PROGRESS", history, input.attachmentIds());
        }
        long v = starts ? move(task, State.IN_PROGRESS, task.ownerId(), null, task.openSince(), null, now)
            : tasks.advanceVersion(task.id(), task.version(), task.state(), now);
        if (starts) commands.fact(actor, "TASK", task.id(), "TASK_STARTED", task.state().name(), State.IN_PROGRESS.name(), v, history, null);
        commands.audit(actor, "TASK", task.id(), owner ? "TASK_PROGRESS_ADDED" : "TASK_OBSERVATION_ADDED",
            task.state().name(), State.IN_PROGRESS.name());
        return view(task, State.IN_PROGRESS, v, task.ownerId(), history);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Change cancel(Actor actor, Task task, String reason, Instant now) {
        if (!TaskPolicy.isOpen(task)) throw wrongState(task.state(), task.version());
        var active = lockRegistrations(task.id());
        var recipients = new TreeSet<Long>();
        if (task.ownerId() != null) recipients.add(task.ownerId());
        active.forEach(p -> recipients.add(p.userId()));
        long history = progress.append(new Entry(task.id(), actor.id(), "CANCELLED", reason, true, null, null, null,
            null, List.copyOf(recipients), null, null, null, null, task.version(), now));
        finishRegistrations(active, reason, now);
        long v = move(task, State.CANCELLED, task.ownerId(), task.resultKind(), task.openSince(), now, now);
        commands.fact(actor, "TASK", task.id(), "TASK_CANCELLED", task.state().name(), State.CANCELLED.name(), v, history,
            "B:TASK:" + task.id() + ":CANCELLED");
        return view(task, State.CANCELLED, v, task.ownerId(), history);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Participant> lockRegistrations(long taskId) {
        return participants.lockInOrder(participants.findActiveRegistrations(taskId).stream().map(Participant::id).toList());
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void finishRegistrations(List<Participant> selected, String reason, Instant now) {
        for (var participant : selected) {
            var next = participant.state() == ParticipantRepository.State.PENDING
                ? ParticipantRepository.State.CLOSED : ParticipantRepository.State.ENDED;
            participants.updateState(participant.id(), participant.version(), participant.state(), next, reason, now);
        }
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long move(Task task, State next, Long owner, String result, Instant since, Instant ended, Instant now) {
        return tasks.updateState(task.id(), task.version(), task.state(), new StateChange(next, owner, result, since, ended), now);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public long history(Actor actor, Task task, String kind, String detail, Instant now) {
        return progress.append(new Entry(task.id(), actor.id(), kind, detail, true, null, null, null, null,
            null, null, null, null, null, task.version(), now));
    }

    public static Change view(Task task, State state, long version, Long owner, Long history) {
        return new Change(id(task.clueId()), id(task.id()), null, state.name(), version, id(owner), id(history), null, null, null);
    }
}
