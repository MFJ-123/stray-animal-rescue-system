package cn.edu.sar.web.rescue;

import cn.edu.sar.common.api.ApiResponse;
import cn.edu.sar.domain.b.CRescuePort;
import cn.edu.sar.domain.clue.ClueService.Priority;
import cn.edu.sar.domain.rescue.TaskQueries;
import cn.edu.sar.domain.rescue.TaskQueries.*;
import cn.edu.sar.domain.rescue.TaskService;
import cn.edu.sar.domain.rescue.TaskService.*;
import cn.edu.sar.domain.rescue.TaskWorkflowOperations.ProgressInput;
import cn.edu.sar.domain.workflow.RescueWorkflow;
import cn.edu.sar.persistence.rescue.RescueTaskRepository.NewTask;
import cn.edu.sar.persistence.rescue.RescueTaskRepository.State;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;
import org.springframework.web.bind.annotation.*;
import static cn.edu.sar.domain.b.BCommands.*;
import static cn.edu.sar.web.rescue.RescueHttp.*;

@RestController
@RequestMapping("/api/v1/tasks")
public class TaskController {
    public record CreateBody(@NotNull @TextIdentifier.Scalar String clueId, @NotBlank @Size(max=500) String area,
                             @NotBlank @Size(max=500) String detail, @NotNull @Min(0) @Max(5) Integer collaboratorLimit,
                             @TextIdentifier.Scalar String ownerId, Priority priority, @NotNull @Pattern(regexp=KEY) String requestKey) {}
    public record ClaimBody(@NotNull @PositiveOrZero Long expectedVersion, @NotNull @Pattern(regexp=KEY) String requestKey) {}
    public record ApplyBody(@NotNull @Pattern(regexp=KEY) String requestKey) {}
    public record ProgressBody(@NotNull @PositiveOrZero Long expectedVersion, @NotBlank @Size(max=500) String detail,
                               @TextIdentifier.Scalar String replacesId, @Size(max=6) @TextIdentifier.Elements List<@NotNull String> attachmentIds) {}
    public record ConfirmProgressBody(@NotNull @PositiveOrZero Long expectedVersion, @NotNull @TextIdentifier.Scalar String progressId,
                                      @Size(max=500) String publicNote) {}
    public record OwnerExitBody(@NotNull @PositiveOrZero Long expectedVersion, @NotBlank @Size(max=500) String reason) {}
    public record TransferBody(@NotNull @PositiveOrZero Long expectedVersion, @TextIdentifier.Scalar String newOwnerId,
                               @NotBlank @Size(max=500) String reason) {}
    public record ResultBody(@NotNull @PositiveOrZero Long expectedVersion, @NotNull ResultKind kind,
                             @NotBlank @Size(min=20,max=500) String detail, @TextIdentifier.Elements List<@NotNull String> animalIds,
                             @Size(max=500) String missingReason) {}
    public record AcceptanceBody(@NotNull @PositiveOrZero Long expectedVersion, @NotNull Decision decision,
                                 @Size(max=500) String reason) {}
    public record CancelBody(@NotNull @PositiveOrZero Long expectedVersion, @NotBlank @Size(max=500) String reason,
                             @Pattern(regexp=KEY) String requestKey) {}
    public record PriorityBody(@NotNull @PositiveOrZero Long expectedVersion, @NotNull Priority priority,
                               @NotBlank @Size(max=500) String reason) {}

    private final TaskService tasks;
    private final TaskQueries queries;
    private final RescueWorkflow workflow;

    public TaskController(TaskService tasks, TaskQueries queries, RescueWorkflow workflow) {
        this.tasks = tasks;
        this.queries = queries;
        this.workflow = workflow;
    }

    @GetMapping
    public ApiResponse<Page> list(@RequestParam(defaultValue="available") Scope scope,
                                  @RequestParam(required=false) @Size(max=32) String region,
                                  @RequestParam(required=false) State state, @RequestParam(required=false) Priority priority,
                                  @RequestParam(defaultValue="priority") Sort sort, @RequestParam(defaultValue="1") @Min(1) int page,
                                  @RequestParam(defaultValue="20") @Min(1) @Max(50) int pageSize, HttpServletRequest request) {
        return ApiResponse.success(queries.listOpenTasks(actor(request), scope, region, state,
            priority == null ? null : priority.name(), sort, page, pageSize), request);
    }

    @GetMapping("/{taskId}")
    public ApiResponse<Detail> detail(@PathVariable String taskId, HttpServletRequest request) {
        return ApiResponse.success(queries.detail(actor(request), parseId(taskId)), request);
    }

    @PostMapping
    public ApiResponse<TaskChange> create(@Valid @RequestBody CreateBody body, HttpServletRequest request) {
        var input = new NewTask(parseId(body.clueId()), optionalId(body.ownerId()), body.collaboratorLimit(),
            content(body.area(), 1, 500), content(body.detail(), 1, 500),
            body.priority() == null ? Priority.NORMAL.name() : body.priority().name());
        return ApiResponse.success(new TaskChange(workflow.createTask(actor(request), input, body.requestKey())), request);
    }

    @PostMapping("/{taskId}/claim")
    public ApiResponse<TaskChange> claim(@PathVariable String taskId, @Valid @RequestBody ClaimBody body,
                                         HttpServletRequest request) {
        return ApiResponse.success(new TaskChange(tasks.claim(actor(request), parseId(taskId), body.expectedVersion(),
            body.requestKey())), request);
    }

    @PostMapping("/{taskId}/participants")
    public ApiResponse<ParticipantChange> apply(@PathVariable String taskId, @Valid @RequestBody ApplyBody body,
                                                 HttpServletRequest request) {
        return ApiResponse.success(new ParticipantChange(tasks.apply(actor(request), parseId(taskId), body.requestKey())), request);
    }

    @PostMapping("/{taskId}/start")
    public ApiResponse<TaskChange> start(@PathVariable String taskId, @Valid @RequestBody Expected body,
                                         HttpServletRequest request) {
        return ApiResponse.success(new TaskChange(workflow.startTask(actor(request), parseId(taskId), body.expectedVersion())), request);
    }

    @PostMapping("/{taskId}/progress")
    public ApiResponse<TaskChange> progress(@PathVariable String taskId, @Valid @RequestBody ProgressBody body,
                                            HttpServletRequest request) {
        var input = new ProgressInput(body.detail(), optionalId(body.replacesId()), ids(body.attachmentIds(), 0, 6));
        return ApiResponse.success(new TaskChange(workflow.addProgress(actor(request), parseId(taskId), body.expectedVersion(), input)),
            request);
    }

    @PostMapping("/{taskId}/confirm-progress")
    public ApiResponse<TaskChange> confirmProgress(@PathVariable String taskId, @Valid @RequestBody ConfirmProgressBody body,
                                                   HttpServletRequest request) {
        return ApiResponse.success(new TaskChange(tasks.confirmProgress(actor(request), parseId(taskId),
            body.expectedVersion(), parseId(body.progressId()), body.publicNote())), request);
    }

    @PostMapping("/{taskId}/owner-exit")
    public ApiResponse<TaskChange> ownerExit(@PathVariable String taskId, @Valid @RequestBody OwnerExitBody body,
                                             HttpServletRequest request) {
        return ApiResponse.success(new TaskChange(tasks.requestOwnerExit(actor(request), parseId(taskId), body.expectedVersion(),
            body.reason())), request);
    }

    @PostMapping("/{taskId}/transfer")
    public ApiResponse<TaskChange> transfer(@PathVariable String taskId, @Valid @RequestBody TransferBody body,
                                             HttpServletRequest request) {
        return ApiResponse.success(new TaskChange(tasks.transfer(actor(request), parseId(taskId), body.expectedVersion(),
            optionalId(body.newOwnerId()), body.reason())), request);
    }

    @PostMapping("/{taskId}/result")
    public ApiResponse<ResultChange> result(@PathVariable String taskId, @Valid @RequestBody ResultBody body,
                                             HttpServletRequest request) {
        var input = new ResultInput(body.kind(), body.detail(), ids(body.animalIds(), 0, Integer.MAX_VALUE), body.missingReason());
        var change = tasks.submitResult(actor(request), parseId(taskId), body.expectedVersion(), input);
        return ApiResponse.success(new ResultChange(change.taskId(), change.state(), change.version(), change.recordId()), request);
    }

    @PostMapping("/{taskId}/acceptance")
    public ApiResponse<AcceptanceChange> accept(@PathVariable String taskId, @Valid @RequestBody AcceptanceBody body,
                                                 HttpServletRequest request) {
        var result = tasks.accept(actor(request), parseId(taskId), body.expectedVersion(), body.decision(), body.reason());
        var change = result.change();
        return ApiResponse.success(new AcceptanceChange(change.taskId(), change.state(), change.version(), change.recordId(),
            result.decision().name(), result.resultId(), result.reason()), request);
    }

    @PostMapping("/{taskId}/cancel")
    public ApiResponse<TaskChange> cancel(@PathVariable String taskId, @Valid @RequestBody CancelBody body,
                                          HttpServletRequest request) {
        return ApiResponse.success(new TaskChange(tasks.cancelTask(actor(request), parseId(taskId), body.expectedVersion(),
            body.reason(), body.requestKey())), request);
    }

    @PostMapping("/{taskId}/priority")
    public ApiResponse<TaskChange> priority(@PathVariable String taskId, @Valid @RequestBody PriorityBody body,
                                            HttpServletRequest request) {
        return ApiResponse.success(new TaskChange(tasks.priority(actor(request), parseId(taskId), body.expectedVersion(),
            body.priority().name(), body.reason())), request);
    }

    @GetMapping("/{taskId}/progress/{progressId}/attachments/{attachmentId}")
    public ApiResponse<CRescuePort.Download> download(@PathVariable String taskId, @PathVariable String progressId,
                                                       @PathVariable String attachmentId, HttpServletRequest request) {
        return ApiResponse.success(queries.download(actor(request), parseId(taskId), parseId(progressId), parseId(attachmentId)), request);
    }
}
