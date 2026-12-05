package cn.edu.sar.web.operations;

import cn.edu.sar.common.api.ApiResponse;
import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.common.web.AccessInterceptor;
import cn.edu.sar.domain.operations.StatisticsService;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Set;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 业务统计与脱敏导出（SAR-SYS-0038）。 */
@RestController
@RequestMapping("/api/v1")
public class StatisticsController {
    /** SAR-SYS-0038 办理身份：救助管理员、领养管理员、系统管理员按各自授权范围查询或导出。 */
    private static final Set<String> READERS = Set.of("RESCUE_ADMIN", "ADOPTION_ADMIN", "SYSTEM_ADMIN");
    private final StatisticsService statistics;
    private final CurrentAccess access;
    public StatisticsController(StatisticsService statistics, CurrentAccess access) {
        this.statistics = statistics; this.access = access;
    }
    private void requireReader(long actor) {
        var roles = access.load(actor).roles();
        if (READERS.stream().noneMatch(roles::contains))
            throw new BusinessException(HttpStatus.FORBIDDEN, "FORBIDDEN", "当前角色没有统计查询权限");
    }
    @GetMapping("/reports/summary")
    public Object summary(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                          @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                          @RequestParam(defaultValue = "FOLLOWUP") String dimension,
                          @RequestParam(required = false) String region, HttpServletRequest request) {
        long actor = AccessInterceptor.current(request).id();
        requireReader(actor);
        return ApiResponse.success(statistics.summary(from, to, dimension, region), request);
    }
    @GetMapping("/reports/export")
    public ResponseEntity<byte[]> export(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                         @RequestParam(defaultValue = "FOLLOWUP") String dimension,
                                         @RequestParam(required = false) String region, HttpServletRequest request) {
        long actor = AccessInterceptor.current(request).id();
        requireReader(actor);
        String csv = statistics.exportCsv(from, to, dimension, region);
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"summary.csv\"")
            .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
            .body(csv.getBytes(StandardCharsets.UTF_8));
    }
}
