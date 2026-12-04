package cn.edu.sar.domain.rescue;

import cn.edu.sar.common.security.CurrentAccess.Actor;
import cn.edu.sar.common.security.ObjectPolicy;
import cn.edu.sar.domain.clue.ClueExecutionAccess;
import cn.edu.sar.persistence.rescue.ParticipantRepository;
import cn.edu.sar.persistence.rescue.RescueTaskRepository;
import cn.edu.sar.persistence.rescue.RescueTaskRepository.Task;
import cn.edu.sar.persistence.rescue.TaskProgressRepository;
import java.util.Objects;
import org.springframework.stereotype.Component;
import static cn.edu.sar.domain.b.BCommands.*;

@Component
public class TaskPolicy implements ObjectPolicy, ClueExecutionAccess {
    private final RescueTaskRepository tasks;
    private final ParticipantRepository participants;
    private final TaskProgressRepository progress;

    public TaskPolicy(RescueTaskRepository tasks, ParticipantRepository participants, TaskProgressRepository progress) {
        this.tasks = tasks;
        this.participants = participants;
        this.progress = progress;
    }

    @Override public String resourceType() { return "TASK"; }

    public static boolean isOwner(Task task, long accountId) { return Objects.equals(task.ownerId(), accountId); }
    public static boolean isOpen(Task task) { return task.openClueId() != null; }

    public boolean formerOwner(Task task, long actor) {
        return !isOwner(task, actor) && progress.findHistory(task.id()).stream()
            .anyMatch(p -> Objects.equals(p.entry().previousOwnerId(), actor));
    }

    private boolean active(long task, long user) {
        return participants.findActiveRegistration(task, user)
            .filter(p -> p.state() == ParticipantRepository.State.ACTIVE).isPresent();
    }

    @Override public boolean mayReadForExecution(long actor, long clueId) {
        return tasks.findOpenByClue(clueId).map(t -> Objects.equals(t.ownerId(), actor) || active(t.taskId(), actor))
            .orElse(false);
    }

    @Override public Decision decide(Actor actor, String objectId, String action) {
        var task = tasks.find(parseId(objectId)).orElseThrow(() -> missing());
        boolean admin = actor.roles().contains("RESCUE_ADMIN");
        boolean volunteer = actor.roles().contains("VOLUNTEER");
        boolean owns = isOwner(task, actor.id());
        boolean owner = volunteer && owns;
        return switch (action) {
            case "ADMIN" -> admin ? Decision.allow() : Decision.deny();
            case "VOLUNTEER" -> volunteer && !formerOwner(task, actor.id()) ? Decision.allow() : Decision.deny();
            case "OWNER" -> owner ? Decision.allow() : Decision.deny();
            case "CONTRIBUTE" -> volunteer && !formerOwner(task, actor.id()) && (owns || active(task.id(), actor.id()))
                ? Decision.allow() : Decision.deny();
            case "READ", "DOWNLOAD" -> {
                if (admin || (isOpen(task) && volunteer && !formerOwner(task, actor.id())
                    && (owns || active(task.id(), actor.id())))) {
                    yield Decision.allow("taskId", "clueId", "region", "state", "version", "priority", "collaboratorLimit",
                        "createdAt", "ownerId", "area", "detail", "detailLocation", "resultKind");
                }
                if ("READ".equals(action) && ((volunteer && isOpen(task)) || owns || participants.findHistory(task.id()).stream()
                    .anyMatch(p -> p.userId() == actor.id()))) {
                    yield Decision.allow("taskId", "clueId", "region", "state", "version", "priority", "collaboratorLimit", "createdAt");
                }
                yield Decision.deny();
            }
            default -> Decision.deny();
        };
    }
}
