package cn.edu.sar.web.rescue;

import cn.edu.sar.common.api.ApiResponse;
import cn.edu.sar.domain.rescue.TaskQueries;
import cn.edu.sar.domain.rescue.TaskQueries.ParticipantView;
import cn.edu.sar.domain.rescue.TaskService;
import cn.edu.sar.domain.rescue.TaskService.ParticipantAction;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;
import static cn.edu.sar.domain.b.BCommands.parseId;
import static cn.edu.sar.web.rescue.RescueHttp.*;

@RestController
@RequestMapping("/api/v1/participants")
public class ParticipantController {
    public record Reason(@NotNull @PositiveOrZero Long expectedVersion, @NotBlank @Size(max=500) String reason) {}
    private final TaskService tasks;
    private final TaskQueries queries;

    public ParticipantController(TaskService tasks, TaskQueries queries) {
        this.tasks = tasks;
        this.queries = queries;
    }

    @GetMapping("/{participantId}")
    public ApiResponse<ParticipantView> detail(@PathVariable String participantId, HttpServletRequest request) {
        return ApiResponse.success(queries.participant(actor(request), parseId(participantId)), request);
    }

    @PostMapping("/{participantId}/confirm")
    public ApiResponse<ParticipantChange> confirm(@PathVariable String participantId, @Valid @RequestBody Expected body,
                                                   HttpServletRequest request) {
        return update(participantId, body.expectedVersion(), ParticipantAction.CONFIRM, null, request);
    }

    @PostMapping("/{participantId}/withdraw")
    public ApiResponse<ParticipantChange> withdraw(@PathVariable String participantId, @Valid @RequestBody Expected body,
                                                    HttpServletRequest request) {
        return update(participantId, body.expectedVersion(), ParticipantAction.WITHDRAW, null, request);
    }

    @PostMapping("/{participantId}/exit")
    public ApiResponse<ParticipantChange> exit(@PathVariable String participantId, @Valid @RequestBody Reason body,
                                                HttpServletRequest request) {
        return update(participantId, body.expectedVersion(), ParticipantAction.EXIT, body.reason(), request);
    }

    @PostMapping("/{participantId}/reject")
    public ApiResponse<ParticipantChange> reject(@PathVariable String participantId, @Valid @RequestBody Reason body,
                                                  HttpServletRequest request) {
        return update(participantId, body.expectedVersion(), ParticipantAction.REJECT, body.reason(), request);
    }

    private ApiResponse<ParticipantChange> update(String id, long expected, ParticipantAction action, String reason,
                                                   HttpServletRequest request) {
        var result = tasks.participant(actor(request), parseId(id), expected, action, reason);
        return ApiResponse.success(new ParticipantChange(result), request);
    }
}
