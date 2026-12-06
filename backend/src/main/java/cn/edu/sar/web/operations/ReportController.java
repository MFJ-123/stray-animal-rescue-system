package cn.edu.sar.web.operations;

import cn.edu.sar.common.api.ApiResponse;
import cn.edu.sar.common.command.IdempotencyService;
import cn.edu.sar.common.security.ObjectAuthorization;
import cn.edu.sar.common.web.AccessInterceptor;
import cn.edu.sar.common.web.RequestIdFilter;
import cn.edu.sar.domain.operations.*;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import org.springframework.web.bind.annotation.*;

/** 公开内容举报与处置（SAR-SYS-0037）。 */
@RestController
@RequestMapping("/api/v1/reports")
public class ReportController {
    public record Submit(@NotBlank @Pattern(regexp = "[A-Z][A-Z0-9_]{0,31}") String objectType, @Positive long objectId,
                         @NotBlank @Pattern(regexp = "SPAM|ABUSE|PRIVACY|FALSE|OTHER") String kind,
                         @NotBlank @Size(max = 500) String detail,
                         @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}
    public record Resolve(@NotBlank @Pattern(regexp = "KEEP|HIDE") String decision, @NotBlank @Size(max = 500) String reason,
                          @PositiveOrZero long expectedVersion,
                          @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}
    private final ReportService reports;
    private final IdempotencyService commands;
    private final ObjectAuthorization objects;
    public ReportController(ReportService reports, IdempotencyService commands, ObjectAuthorization objects) {
        this.reports = reports; this.commands = commands; this.objects = objects;
    }
    private long actor(HttpServletRequest request) { return AccessInterceptor.current(request).id(); }
    @PostMapping
    public Object submit(@RequestBody @Valid Submit input, HttpServletRequest request) {
        long actor = actor(request);
        var result = commands.execute(actor, "OPERATIONS.REPORT_SUBMIT.V1", input.requestKey(), input, cn.edu.sar.persistence.followup.FollowUpRepository.Report.class,
            () -> { }, () -> reports.submit(actor, input.objectType(), input.objectId(), input.kind(), input.detail(), RequestIdFilter.get(request)));
        return ApiResponse.success(result, request);
    }
    @GetMapping
    public Object list(@RequestParam(defaultValue = "") @Pattern(regexp = "|PENDING|RESOLVED") String state,
                       @RequestParam(defaultValue = "1") @Min(1) @Max(1000000) int page,
                       @RequestParam(defaultValue = "20") @Min(1) @Max(50) int pageSize, HttpServletRequest request) {
        return ApiResponse.success(reports.list(actor(request), state, page, pageSize), request);
    }
    @GetMapping("/{id}")
    public Object detail(@PathVariable @Positive long id, HttpServletRequest request) {
        long actor = actor(request);
        objects.require(actor, "REPORT", Long.toString(id), "READ");
        var report = reports.find(id);
        if (report == null) throw new cn.edu.sar.common.api.BusinessException(
            org.springframework.http.HttpStatus.NOT_FOUND, "REPORT_NOT_FOUND", "举报不存在");
        // 处置要看得到举报对象、类别与理由，否则管理员无法判断；举报人编号与处置人编号按脱敏投影给出。
        return ApiResponse.success(objects.project(actor, "REPORT", Long.toString(id), java.util.Map.ofEntries(
            java.util.Map.entry("id", report.id()),
            java.util.Map.entry("objectType", report.objectType()),
            java.util.Map.entry("objectId", report.objectId()),
            java.util.Map.entry("kind", report.kind()),
            java.util.Map.entry("detail", report.detail()),
            java.util.Map.entry("state", report.state()),
            java.util.Map.entry("resolution", report.resolution() == null ? "" : report.resolution()),
            java.util.Map.entry("reason", report.reason() == null ? "" : report.reason()),
            java.util.Map.entry("version", report.version()),
            java.util.Map.entry("createdAt", report.createdAt().toString()),
            java.util.Map.entry("resolvedAt", report.resolvedAt() == null ? "" : report.resolvedAt().toString()))), request);
    }
    @PostMapping("/{id}/resolve")
    public Object resolve(@PathVariable @Positive long id, @RequestBody @Valid Resolve input, HttpServletRequest request) {
        long actor = actor(request);
        var result = commands.execute(actor, "OPERATIONS.REPORT_RESOLVE.V1", input.requestKey(),
            java.util.Map.of("targetId", Long.toString(id), "body", input), cn.edu.sar.persistence.followup.FollowUpRepository.Report.class,
            () -> objects.require(actor, "REPORT", Long.toString(id), "MANAGE"),
            () -> reports.resolve(actor, id, input.decision(), input.reason(), input.expectedVersion(), RequestIdFilter.get(request)));
        return ApiResponse.success(result, request);
    }
}
