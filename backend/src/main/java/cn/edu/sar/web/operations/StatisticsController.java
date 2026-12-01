package cn.edu.sar.web.operations;

import cn.edu.sar.common.api.ApiResponse;
import cn.edu.sar.common.web.AccessInterceptor;
import cn.edu.sar.domain.operations.StatisticsService;
import jakarta.servlet.http.HttpServletRequest;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;

/** 业务统计与脱敏导出（SAR-SYS-0038）。 */
@RestController
@RequestMapping("/api/v1")
public class StatisticsController {
    private final StatisticsService statistics;
    public StatisticsController(StatisticsService statistics) { this.statistics = statistics; }
    @GetMapping({"/reports/summary", "/statistics/summary"})
    public Object summary(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                          @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                          @RequestParam(defaultValue = "FOLLOWUP") String dimension,
                          @RequestParam(required = false) String region, HttpServletRequest request) {
        return ApiResponse.success(statistics.summary(from, to, dimension, region), request);
    }
    @GetMapping({"/reports/export", "/statistics/export"})
    public ResponseEntity<byte[]> export(@RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                         @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                         @RequestParam(defaultValue = "FOLLOWUP") String dimension,
                                         @RequestParam(required = false) String region, HttpServletRequest request) {
        AccessInterceptor.current(request);
        String csv = statistics.exportCsv(from, to, dimension, region);
        return ResponseEntity.ok()
            .header(HttpHeaders.CONTENT_DISPOSITION, "attachment; filename=\"summary.csv\"")
            .contentType(new MediaType("text", "csv", StandardCharsets.UTF_8))
            .body(csv.getBytes(StandardCharsets.UTF_8));
    }
}
