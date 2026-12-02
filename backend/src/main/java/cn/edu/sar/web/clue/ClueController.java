package cn.edu.sar.web.clue;

import cn.edu.sar.common.api.ApiResponse;
import cn.edu.sar.domain.b.BCommands.Change;
import cn.edu.sar.domain.b.CRescuePort;
import cn.edu.sar.domain.clue.ClueService;
import cn.edu.sar.domain.clue.ClueService.*;
import cn.edu.sar.domain.workflow.RescueWorkflow;
import cn.edu.sar.persistence.clue.ClueRepository.Details;
import cn.edu.sar.persistence.clue.ClueRepository.State;
import cn.edu.sar.web.rescue.TextIdentifier;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.web.bind.annotation.*;
import static cn.edu.sar.domain.b.BCommands.*;
import static cn.edu.sar.web.rescue.RescueHttp.*;

@RestController
@RequestMapping("/api/v1")
public class ClueController {
    public record ReportBody(@NotNull @TextIdentifier.Scalar String typeId, @NotBlank @Size(max=32) String region,
                             @NotBlank @Size(max=500) String detailLocation, @NotNull Instant foundAt,
                             @NotBlank @Size(min=20,max=500) String description,
                             @NotNull @Size(min=1,max=6) @TextIdentifier.Elements List<@NotNull String> attachmentIds,
                             @NotNull @Pattern(regexp=KEY) String requestKey) {}
    public record SupplementBody(@NotNull @PositiveOrZero Long expectedVersion, @NotBlank @Size(max=500) String detail,
                                 @Size(max=6) @TextIdentifier.Elements List<@NotNull String> attachmentIds) {}
    public record ReviewBody(@NotNull @PositiveOrZero Long expectedVersion, @NotNull Decision decision,
                             @Size(max=500) String reason, @Size(max=500) String publicSummary,
                             @Size(max=8) Set<@NotBlank String> publicFields, Priority priority) {}
    public record MergeBody(@NotNull @TextIdentifier.Scalar String targetId, @NotNull @PositiveOrZero Long expectedVersion,
                            @NotBlank @Size(max=500) String reason) {}
    public record CloseBody(@NotNull Outcome outcome, @NotNull @PositiveOrZero Long expectedVersion,
                            @NotBlank @Size(max=500) String reason) {}
    public record ReopenBody(@NotNull @TextIdentifier.Scalar String cancelledTaskId, @NotNull @PositiveOrZero Long expectedVersion,
                             @NotBlank @Size(max=500) String reason) {}
    public record ReasonBody(@NotNull @PositiveOrZero Long expectedVersion, @NotBlank @Size(max=500) String reason) {}
    public record FollowBody(@NotNull @Pattern(regexp=KEY) String requestKey) {}
    public record ClueChange(String clueId, String state, long version, String reviewId,
                             String masterId, String handling, String taskId, String outcome) {
        public ClueChange(Change c, Outcome outcome) {
            this(c.clueId(), c.state(), c.version(), c.recordId(), c.masterId(), c.handling(), c.taskId(),
                outcome == null ? null : outcome.name());
        }
    }

    private final ClueService clues;
    private final RescueWorkflow workflow;

    public ClueController(ClueService clues, RescueWorkflow workflow) {
        this.clues = clues;
        this.workflow = workflow;
    }

    @PostMapping("/clues")
    public ApiResponse<ClueChange> report(@Valid @RequestBody ReportBody body, HttpServletRequest request) {
        var details = new Details(parseId(body.typeId()), content(body.region(), 1, 32), content(body.detailLocation(), 1, 500),
            body.foundAt(), content(body.description(), 20, 500));
        var change = clues.report(actor(request), body.requestKey(), new Report(details, ids(body.attachmentIds(), 1, 6)));
        return ApiResponse.success(new ClueChange(change, null), request);
    }

    @GetMapping("/clues/{clueId}")
    public ApiResponse<ClueDetail> detail(@PathVariable String clueId, HttpServletRequest request) {
        return ApiResponse.success(clues.detail(actor(request), parseId(clueId)), request);
    }

    @GetMapping({"/me/clues", "/clues/mine"})
    public ApiResponse<InternalPage> mine(@RequestParam(required=false) State state,
                                         @RequestParam(defaultValue="1") @Min(1) int page,
                                         @RequestParam(defaultValue="20") @Min(1) @Max(50) int pageSize,
                                         HttpServletRequest request) {
        return ApiResponse.success(clues.listInternal(actor(request), false, state, page, pageSize), request);
    }

    @GetMapping({"/admin/clues", "/clues/review-queue"})
    public ApiResponse<InternalPage> queue(@RequestParam(required=false) State state,
                                          @RequestParam(defaultValue="1") @Min(1) int page,
                                          @RequestParam(defaultValue="20") @Min(1) @Max(50) int pageSize,
                                          HttpServletRequest request) {
        return ApiResponse.success(clues.listInternal(actor(request), true, state, page, pageSize), request);
    }

    @PostMapping("/clues/{clueId}/supplements")
    public ApiResponse<ClueChange> supplement(@PathVariable String clueId, @Valid @RequestBody SupplementBody body,
                                               HttpServletRequest request) {
        var result = clues.supplement(actor(request), parseId(clueId), body.expectedVersion(), body.detail(),
            ids(body.attachmentIds(), 0, 6));
        return ApiResponse.success(new ClueChange(result, null), request);
    }

    @PostMapping("/clues/{clueId}/withdraw")
    public ApiResponse<ClueChange> withdraw(@PathVariable String clueId, @Valid @RequestBody ReasonBody body,
                                             HttpServletRequest request) {
        var result = workflow.withdrawClue(actor(request), parseId(clueId), body.expectedVersion(), body.reason());
        return ApiResponse.success(new ClueChange(result, null), request);
    }

    @PostMapping("/clues/{clueId}/review")
    public ApiResponse<ClueChange> review(@PathVariable String clueId, @Valid @RequestBody ReviewBody body,
                                           HttpServletRequest request) {
        var input = new ReviewInput(body.decision(), body.reason(), body.publicSummary(), body.publicFields(), body.priority());
        return ApiResponse.success(new ClueChange(clues.review(actor(request), parseId(clueId), body.expectedVersion(), input),
            null), request);
    }

    @GetMapping("/clues/{clueId}/candidates")
    public ApiResponse<List<CandidateView>> candidates(@PathVariable String clueId, HttpServletRequest request) {
        return ApiResponse.success(clues.candidates(actor(request), parseId(clueId)), request);
    }

    @PostMapping("/clues/{clueId}/merge")
    public ApiResponse<ClueChange> merge(@PathVariable String clueId, @Valid @RequestBody MergeBody body,
                                        HttpServletRequest request) {
        var result = workflow.mergeClues(actor(request), parseId(clueId), parseId(body.targetId()),
            body.expectedVersion(), body.reason());
        return ApiResponse.success(new ClueChange(result, null), request);
    }

    @PostMapping("/clues/{clueId}/follows")
    public ApiResponse<FollowResult> follow(@PathVariable String clueId, @Valid @RequestBody FollowBody body,
                                            HttpServletRequest request) {
        return ApiResponse.success(clues.follow(actor(request), parseId(clueId), body.requestKey()), request);
    }

    @DeleteMapping("/clues/{clueId}/follows/current")
    public ApiResponse<FollowResult> unfollow(@PathVariable String clueId, HttpServletRequest request) {
        return ApiResponse.success(clues.unfollow(actor(request), parseId(clueId)), request);
    }

    @PostMapping("/clues/{clueId}/close")
    public ApiResponse<ClueChange> close(@PathVariable String clueId, @Valid @RequestBody CloseBody body,
                                         HttpServletRequest request) {
        var result = workflow.closeClue(actor(request), parseId(clueId), body.expectedVersion(), body.outcome(), body.reason());
        return ApiResponse.success(new ClueChange(result, body.outcome()), request);
    }

    @PostMapping("/clues/{clueId}/reopen")
    public ApiResponse<ClueChange> reopen(@PathVariable String clueId, @Valid @RequestBody ReopenBody body,
                                          HttpServletRequest request) {
        var result = workflow.reopen(actor(request), parseId(clueId), parseId(body.cancelledTaskId()),
            body.expectedVersion(), body.reason());
        return ApiResponse.success(new ClueChange(result, null), request);
    }

    @GetMapping("/clues/{clueId}/reviews/{reviewId}/attachments/{attachmentId}")
    public ApiResponse<CRescuePort.Download> download(@PathVariable String clueId, @PathVariable String reviewId,
                                                       @PathVariable String attachmentId, HttpServletRequest request) {
        return ApiResponse.success(clues.download(actor(request), parseId(clueId), parseId(reviewId), parseId(attachmentId)),
            request);
    }
}
