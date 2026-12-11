package cn.edu.sar.web.followup;

import cn.edu.sar.common.api.ApiResponse;
import cn.edu.sar.common.command.IdempotencyService;
import cn.edu.sar.common.security.ObjectAuthorization;
import cn.edu.sar.common.web.AccessInterceptor;
import cn.edu.sar.common.web.RequestIdFilter;
import cn.edu.sar.domain.followup.*;
import cn.edu.sar.domain.operations.MessageService;
import cn.edu.sar.domain.followup.FollowUpModels.*;
import cn.edu.sar.web.followup.FollowUpCommands.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.time.LocalDate;
import java.util.Map;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.*;

/** C6 退养与回访的 HTTP 入口（SAR-SYS-0031～0035）。 */
@RestController
@RequestMapping("/api/v1")
public class FollowUpController {
    private final VisitService visitService;
    private final ReturnService returnService;
    private final CreditService creditService;
    private final IdempotencyService commands;
    private final ObjectAuthorization objects;
    private final MessageService messages;
    public FollowUpController(VisitService visitService, ReturnService returnService, CreditService creditService,
                              IdempotencyService commands, ObjectAuthorization objects, MessageService messages) {
        this.visitService = visitService; this.returnService = returnService; this.creditService = creditService;
        this.commands = commands; this.objects = objects; this.messages = messages;
    }
    private long actor(HttpServletRequest request) { return AccessInterceptor.current(request).id(); }
    private Object ok(Object data, HttpServletRequest request) { return ApiResponse.success(data, request); }
    /** 幂等摘要必须带上路径里的目标编号：换一条记录复用同一请求键时要返回冲突，而不是复用上一条的结果。 */
    private static Map<String, Object> targeted(long id, Object body) {
        return Map.of("targetId", Long.toString(id), "body", body);
    }

    @GetMapping("/visits")
    public Object visits(@RequestParam(defaultValue = "true") boolean mine, @RequestParam(required = false) Long adoptionId,
                         @RequestParam(defaultValue = "") @Pattern(regexp = "|PLANNED|SUBMITTED|COMPLETED|NEEDS_SUPPLEMENT|CANCELLED") String state,
                         @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
                         @RequestParam(defaultValue = "20") @Min(1) @Max(50) int pageSize, HttpServletRequest request) {
        return ok(visitService.list(actor(request), mine, adoptionId, state, page, pageSize), request);
    }
    @GetMapping("/visits/{id}")
    public Object visit(@PathVariable @Positive long id, HttpServletRequest request) {
        long actor = actor(request);
        objects.require(actor, "VISIT", Long.toString(id), "READ");
        return ok(visitService.detail(actor, id), request);
    }
    @PostMapping("/visits/{id}/feedback")
    public Object feedback(@PathVariable @Positive long id, @RequestBody @Valid FeedbackRequest input, HttpServletRequest request) {
        long actor = actor(request);
        var result = commands.execute(actor, "FOLLOWUP.VISIT_FEEDBACK.V1", input.requestKey(), targeted(id, input), VisitDetail.class,
            () -> visitService.assertCanFeedback(actor, id),
            () -> visitService.feedback(actor, id, input.detail(), input.attachmentIds(), input.expectedVersion(), RequestIdFilter.get(request)));
        return ok(result, request);
    }
    @PostMapping("/visits/{id}/review")
    public Object review(@PathVariable @Positive long id, @RequestBody @Valid ReviewRequest input, HttpServletRequest request) {
        long actor = actor(request);
        var result = commands.execute(actor, "FOLLOWUP.VISIT_REVIEW.V1", input.requestKey(), targeted(id, input), VisitDetail.class,
            () -> visitService.assertCanReview(actor, id),
            () -> visitService.review(actor, id, input.decision(), input.opinion(), input.expectedVersion(), RequestIdFilter.get(request)));
        return ok(result, request);
    }
    @PostMapping("/returns")
    public Object requestReturn(@RequestBody @Valid ReturnRequest input, HttpServletRequest request) {
        long actor = actor(request);
        var result = commands.execute(actor, "FOLLOWUP.RETURN_REQUEST.V1", input.requestKey(), input, ReturnCase.class,
            () -> returnService.assertCanRequest(actor, input.adoptionId()),
            () -> returnService.request(actor, input.adoptionId(), input.reason(), RequestIdFilter.get(request)));
        return ok(result, request);
    }
    @PostMapping("/returns/{id}/receive")
    public Object receive(@PathVariable @Positive long id, @RequestBody @Valid ReceiveRequest input, HttpServletRequest request) {
        long actor = actor(request);
        var result = commands.execute(actor, "FOLLOWUP.RETURN_RECEIVE.V1", input.requestKey(), targeted(id, input), ReturnReceipt.class,
            () -> returnService.assertCanReceive(actor),
            () -> returnService.receive(actor, id, input.receiverId(), input.basis(), input.expectedVersion(), RequestIdFilter.get(request)));
        return ok(result, request);
    }
    /** 撤销退养申请：文档只写了“本人可撤销”，接口按 /clues/{id}/withdraw 的既有惯例补为 POST /returns/{id}/withdraw。 */
    @PostMapping("/returns/{id}/withdraw")
    public Object withdraw(@PathVariable @Positive long id, @RequestBody @Valid WithdrawRequest input, HttpServletRequest request) {
        long actor = actor(request);
        var result = commands.execute(actor, "FOLLOWUP.RETURN_WITHDRAW.V1", input.requestKey(), targeted(id, input), ReturnCase.class,
            () -> returnService.assertCanWithdraw(actor, id),
            () -> returnService.withdraw(actor, id, input.reason(), input.expectedVersion(), RequestIdFilter.get(request)));
        return ok(result, request);
    }
    @GetMapping("/returns")
    public Object returns(@RequestParam(defaultValue = "") @Pattern(regexp = "|PENDING|CANCELLED|RECEIVED") String state,
                          @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
                          @RequestParam(defaultValue = "20") @Min(1) @Max(50) int pageSize, HttpServletRequest request) {
        return ok(returnService.list(actor(request), state, page, pageSize), request);
    }
    /** 领养历史属于 SAR-SYS-0032，由本模块提供，请勿在其他控制器重复映射 /adoptions/history。 */
    @GetMapping("/adoptions/history")
    public Object history(@RequestParam(required = false) Long animalId, @RequestParam(required = false) Long adoptionId,
                          @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                          @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                          @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
                          @RequestParam(defaultValue = "20") @Min(1) @Max(50) int pageSize, HttpServletRequest request) {
        return ok(returnService.history(actor(request), animalId, adoptionId, from, to, page, pageSize), request);
    }
    @GetMapping("/credit-decisions/candidates")
    public Object creditFacts(@RequestParam @Positive long userId, HttpServletRequest request) {
        long actor = actor(request);
        return ok(creditService.factsOf(actor, userId), request);
    }
    @PostMapping("/credit-decisions")
    public Object decide(@RequestBody @Valid CreditRequest input, HttpServletRequest request) {
        long actor = actor(request);
        String sourceType = input.sourceType() == null || input.sourceType().isBlank() ? "MANUAL" : input.sourceType();
        var result = commands.execute(actor, "FOLLOWUP.CREDIT_DECIDE.V1", input.requestKey(), input, CreditDecision.class,
            () -> creditService.assertCanDecide(actor),
            () -> creditService.decide(actor, input.userId(), input.animalId(), input.adoptionId(), sourceType,
                input.sourceId(), input.basis(), input.decision(), input.expectedVersion(), RequestIdFilter.get(request)));
        return ok(result, request);
    }
    @PostMapping("/credit-decisions/{id}/reviews")
    public Object reviewDecision(@PathVariable @Positive long id, @RequestBody @Valid CreditReviewRequest input, HttpServletRequest request) {
        long actor = actor(request);
        var result = commands.execute(actor, "FOLLOWUP.CREDIT_REVIEW.V1", input.requestKey(), targeted(id, input), CreditDecision.class,
            () -> creditService.assertCanReview(actor, id),
            () -> creditService.reviewDecision(actor, id, input.state(), input.reason(), input.expectedVersion(), RequestIdFilter.get(request)));
        return ok(result, request);
    }
    @GetMapping("/users/{id}/credit-decisions")
    public Object credit(@PathVariable @Positive long id, HttpServletRequest request) {
        long actor = actor(request);
        return ok(creditService.ofUser(actor, id), request);
    }
    @GetMapping("/followup/summary")
    public Object summary(HttpServletRequest request) {
        long actor = actor(request);
        return ok(Map.of("pendingVisits", visitService.countPending(actor),
            "unreadMessages", messages.inbox(actor, null, 1, 1).unreadCount(),
            "openReturns", returnService.countOpen(actor)), request);
    }
}
