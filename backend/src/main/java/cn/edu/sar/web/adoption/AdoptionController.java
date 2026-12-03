package cn.edu.sar.web.adoption;

import cn.edu.sar.common.api.ApiResponse;
import cn.edu.sar.common.command.IdempotencyService;
import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.common.security.ObjectAuthorization;
import cn.edu.sar.common.web.AccessInterceptor;
import cn.edu.sar.common.web.RequestIdFilter;
import cn.edu.sar.domain.adoption.AdoptionModels.*;
import cn.edu.sar.domain.adoption.AdoptionObjectPolicy;
import cn.edu.sar.domain.adoption.AdoptionService;
import cn.edu.sar.web.adoption.AdoptionCommands.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.Map;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/v1/adoptions")
public class AdoptionController {
    private final AdoptionService service;
    private final IdempotencyService commands;
    private final CurrentAccess access;
    private final ObjectAuthorization objects;

    public AdoptionController(AdoptionService service, IdempotencyService commands,
                              CurrentAccess access, ObjectAuthorization objects) {
        this.service = service; this.commands = commands; this.access = access; this.objects = objects;
    }

    private long actor(HttpServletRequest request) { return AccessInterceptor.current(request).id(); }

    private Object ok(Object data, HttpServletRequest request) { return ApiResponse.success(data, request); }

    // ---------------- 申请 ----------------
    @PostMapping("/applications")
    public Object submit(@RequestBody @Valid Submit input, HttpServletRequest request) {
        long actor = actor(request);
        return ok(commands.execute(actor, "ADOPTION.APPLICATION.SUBMIT.V1", input.requestKey(),
            Map.of("animalId", input.animalId(), "material", input.material()), ApplicationView.class,
            () -> access.requireRole(actor, "USER"),
            () -> service.submit(actor, input.animalId(), input.material(), RequestIdFilter.get(request))), request);
    }

    @PatchMapping("/applications/{id}")
    public Object supplement(@PathVariable @Positive long id, @RequestBody @Valid Supplement input, HttpServletRequest request) {
        long actor = actor(request);
        return ok(commands.execute(actor, "ADOPTION.APPLICATION.SUPPLEMENT.V1", input.requestKey(),
            Map.of("id", id, "material", input.material(), "expectedVersion", input.expectedVersion()), ApplicationView.class,
            () -> objects.require(actor, AdoptionObjectPolicy.TYPE, Long.toString(id), "UPDATE"),
            () -> service.supplement(actor, id, input.material(), input.expectedVersion(), RequestIdFilter.get(request))), request);
    }

    @PostMapping("/applications/{id}/withdraw")
    public Object withdraw(@PathVariable @Positive long id, @RequestBody @Valid VersionOnly input, HttpServletRequest request) {
        long actor = actor(request);
        return ok(commands.execute(actor, "ADOPTION.APPLICATION.WITHDRAW.V1", input.requestKey(),
            Map.of("id", id, "expectedVersion", input.expectedVersion()), ApplicationView.class,
            () -> objects.require(actor, AdoptionObjectPolicy.TYPE, Long.toString(id), "UPDATE"),
            () -> service.withdraw(actor, id, input.expectedVersion(), RequestIdFilter.get(request))), request);
    }

    @PostMapping("/applications/{id}/condition-ack")
    public Object acknowledge(@PathVariable @Positive long id, @RequestBody @Valid ConditionAck input, HttpServletRequest request) {
        long actor = actor(request);
        return ok(commands.execute(actor, "ADOPTION.CONDITION.ACK.V1", input.requestKey(),
            Map.of("id", id, "conditionVersion", input.conditionVersion()), Map.class,
            () -> objects.require(actor, AdoptionObjectPolicy.TYPE, Long.toString(id), "UPDATE"),
            () -> { service.acknowledgeCondition(actor, id, input.conditionVersion()); return Map.of("acknowledged", true); }), request);
    }

    // ---------------- 审核 ----------------
    @PostMapping("/applications/{id}/review")
    public Object review(@PathVariable @Positive long id, @RequestBody @Valid Review input, HttpServletRequest request) {
        long actor = actor(request);
        return ok(commands.execute(actor, "ADOPTION.APPLICATION.REVIEW.V1", input.requestKey(),
            Map.of("id", id, "action", input.action(), "note", input.note() == null ? "" : input.note(),
                "conditionVersion", input.conditionVersion(), "expectedVersion", input.expectedVersion()), ApplicationView.class,
            () -> access.requireRole(actor, "ADOPTION_ADMIN"),
            () -> service.review(actor, id, input.action(), input.note(), input.conditionVersion(),
                input.expectedVersion(), RequestIdFilter.get(request))), request);
    }

    // ---------------- 交接 ----------------
    @PostMapping("/handovers/{id}/confirm")
    public Object confirm(@PathVariable @Positive long id, @RequestBody @Valid VersionOnly input, HttpServletRequest request) {
        long actor = actor(request);
        return ok(commands.execute(actor, "ADOPTION.HANDOVER.CONFIRM.V1", input.requestKey(),
            Map.of("id", id, "expectedVersion", input.expectedVersion()), HandoverView.class,
            () -> service.assertCanConfirm(actor, id),
            () -> service.confirmHandover(actor, id, input.expectedVersion(), RequestIdFilter.get(request))), request);
    }

    // ---------------- 查询 ----------------
    @GetMapping("/applications/mine")
    public Object mine(@RequestParam(defaultValue = "") @Size(max = 20) String state,
                       @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
                       @RequestParam(defaultValue = "20") @Min(1) @Max(50) int pageSize,
                       HttpServletRequest request) {
        return ok(service.mine(actor(request), state, page, pageSize), request);
    }

    @GetMapping("/applications")
    public Object all(@RequestParam(defaultValue = "") @Size(max = 20) String state,
                      @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
                      @RequestParam(defaultValue = "20") @Min(1) @Max(50) int pageSize,
                      HttpServletRequest request) {
        long actor = actor(request);
        access.requireRole(actor, "ADOPTION_ADMIN");
        return ok(service.all(state, page, pageSize), request);
    }

    @GetMapping("/handovers")
    public Object handovers(@RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
                            @RequestParam(defaultValue = "20") @Min(1) @Max(50) int pageSize,
                            HttpServletRequest request) {
        long actor = actor(request);
        access.requireRole(actor, "ADOPTION_ADMIN");
        return ok(service.pendingHandovers(page, pageSize), request);
    }
}
