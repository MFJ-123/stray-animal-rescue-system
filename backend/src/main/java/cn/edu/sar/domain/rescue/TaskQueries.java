package cn.edu.sar.domain.rescue;

import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.common.security.ObjectAuthorization;
import cn.edu.sar.domain.b.BCommands.Actor;
import cn.edu.sar.domain.b.CRescueDependencies;
import cn.edu.sar.domain.b.CRescuePort;
import cn.edu.sar.domain.clue.ClueWorkflowOperations;
import cn.edu.sar.persistence.rescue.ParticipantRepository;
import cn.edu.sar.persistence.rescue.ParticipantRepository.Participant;
import cn.edu.sar.persistence.rescue.RescueTaskRepository;
import cn.edu.sar.persistence.rescue.RescueTaskRepository.*;
import cn.edu.sar.persistence.rescue.TaskProgressRepository;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import static cn.edu.sar.domain.b.BCommands.*;

@Service
@Transactional(readOnly = true)
public class TaskQueries {
    public enum Scope { available, mine, admin }
    public enum Sort { priority, updated }
    public record Page(List<Map<String, Object>> items, long total, int page, int pageSize) {}
    public record ParticipantView(String participantId, String taskId, String userId, String state, long version,
                                  String reason, Instant createdAt, Instant endedAt) {}
    public record ProgressView(String progressId, String kind, String detail, boolean confirmed, String publicNote,
                               String resultKind, String missingReason, List<String> animalIds, String replacesId,
                               String resultId, Instant createdAt) {}
    public record Detail(Map<String, Object> task, List<ParticipantView> participants, List<ProgressView> progress) {}

    private final RescueTaskRepository tasks;
    private final ParticipantRepository participants;
    private final TaskProgressRepository progress;
    private final TaskWorkflowOperations operations;
    private final ClueWorkflowOperations clues;
    private final ObjectAuthorization authorization;
    private final CurrentAccess access;
    private final CRescueDependencies dependencies;

    public TaskQueries(RescueTaskRepository tasks, ParticipantRepository participants, TaskProgressRepository progress,
                       TaskWorkflowOperations operations, ClueWorkflowOperations clues, ObjectAuthorization authorization,
                       CurrentAccess access, CRescueDependencies dependencies) {
        this.tasks = tasks;
        this.participants = participants;
        this.progress = progress;
        this.operations = operations;
        this.clues = clues;
        this.authorization = authorization;
        this.access = access;
        this.dependencies = dependencies;
    }

    public Page listOpenTasks(Actor actor, Scope scope, String region, State state, String priority, Sort sort, int page, int size) {
        var current = access.load(actor.id());
        if (scope == Scope.admin && !current.roles().contains("RESCUE_ADMIN")) throw forbidden();
        if (scope == Scope.available && !current.roles().contains("VOLUNTEER")
            && !current.roles().contains("RESCUE_ADMIN")) throw forbidden();
        var result = tasks.list(scope.name(), actor.id(), state, priority, region == null ? null : clues.idsInRegion(region),
            sort == Sort.updated, page, size);
        return new Page(result.items().stream().map(task -> projection(actor, task)).toList(), result.total(), page, size);
    }

    public Detail detail(Actor actor, long taskId) {
        var task = operations.find(taskId);
        var dto = projection(actor, task);
        boolean internal = dto.containsKey("detail");
        boolean manages = access.load(actor.id()).roles().contains("RESCUE_ADMIN")
            || internal && TaskPolicy.isOwner(task, actor.id());
        var people = participants.findHistory(taskId).stream().filter(p -> manages || p.userId() == actor.id())
            .map(TaskQueries::participantView).toList();
        var history = internal ? progress.findHistory(taskId).stream()
            .filter(p -> manages || p.entry().confirmed() || p.entry().actorId() == actor.id())
            .map(p -> new ProgressView(id(p.id()), p.entry().kind(), p.entry().detail(), p.entry().confirmed(),
                p.entry().publicNote(), p.entry().resultKind(), p.entry().missingReason(),
                p.entry().animalIds() == null ? null : p.entry().animalIds().stream().map(String::valueOf).toList(),
                id(p.entry().replacesId()), id(p.entry().resultEntryId()), p.entry().createdAt())).toList()
            : List.<ProgressView>of();
        return new Detail(dto, people, history);
    }

    public ParticipantView participant(Actor actor, long id) {
        authorization.require(actor.id(), "PARTICIPANT", id(id), "READ");
        return participantView(participants.find(id).orElseThrow(() -> missing()));
    }

    public CRescuePort.Download download(Actor actor, long taskId, long progressId, long attachmentId) {
        authorization.require(actor.id(), "TASK", id(taskId), "DOWNLOAD");
        var record = progress.findHistory(taskId).stream().filter(p -> p.id() == progressId).findFirst()
            .orElseThrow(() -> missing());
        var user = access.load(actor.id());
        if (!record.entry().confirmed() && record.entry().actorId() != actor.id()
            && !TaskPolicy.isOwner(operations.find(taskId), actor.id()) && !user.roles().contains("RESCUE_ADMIN")) {
            throw forbidden();
        }
        return dependencies.require().authorizeDownload(actor.id(), "TASK_PROGRESS", progressId, attachmentId);
    }

    private Map<String, Object> projection(Actor actor, Task task) {
        var clue = clues.find(task.clueId());
        var dto = new LinkedHashMap<String, Object>();
        dto.put("taskId", id(task.id())); dto.put("clueId", id(task.clueId())); dto.put("region", clue.region());
        dto.put("state", task.state().name()); dto.put("version", task.version()); dto.put("priority", task.priority());
        dto.put("collaboratorLimit", task.collaboratorLimit()); dto.put("createdAt", task.createdAt().toString());
        dto.put("ownerId", id(task.ownerId())); dto.put("area", task.actionArea()); dto.put("detail", task.actionDetail());
        dto.put("detailLocation", clue.detailLocation()); dto.put("resultKind", task.resultKind());
        return authorization.project(actor.id(), "TASK", id(task.id()), dto);
    }

    private static ParticipantView participantView(Participant p) {
        return new ParticipantView(id(p.id()), id(p.taskId()), id(p.userId()), p.state().name(), p.version(), p.reason(),
            p.createdAt(), p.endedAt());
    }
}
