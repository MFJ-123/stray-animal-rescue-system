package cn.edu.sar.domain.operations;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.domain.followup.FollowUpModels;
import cn.edu.sar.persistence.followup.FollowUpRepository;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

/** 业务统计与导出（SAR-SYS-0038）。本模块只统计回访与退养，其余口径由所属模块提供。 */
@Service
public class StatisticsService {
    public record Row(String dimension, String key, long value) {}
    public record Summary(LocalDate from, LocalDate to, String dimension, String region, List<Row> rows, Instant generatedAt) {}
    public interface MetricsSource {
        String dimension();
        List<Row> summary(LocalDate from, LocalDate to, String region);
    }
    private final FollowUpRepository repo;
    private final Clock clock;
    private final List<MetricsSource> sources;
    public StatisticsService(FollowUpRepository repo, Clock clock, List<MetricsSource> sources) {
        this.repo = repo; this.clock = clock; this.sources = sources;
    }
    public Summary summary(LocalDate from, LocalDate to, String dimension, String region) {
        LocalDate end = to == null ? LocalDate.now(clock) : to;
        LocalDate start = from == null ? end.minusDays(29) : from;
        if (start.isAfter(end)) throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "统计起止日期颠倒");
        if (ChronoUnit.DAYS.between(start, end) > 366)
            throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "统计区间不能超过一年");
        String scope = dimension == null || dimension.isBlank() ? "FOLLOWUP" : dimension;
        Instant fromAt = start.atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant toAt = end.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        if (scope.equals("FOLLOWUP")) {
            var rows = new ArrayList<Row>();
            for (String state : List.of("PLANNED", "SUBMITTED", "COMPLETED", "NEEDS_SUPPLEMENT", "CANCELLED"))
                rows.add(new Row("FOLLOWUP", "VISIT_" + state, repo.countVisitsByState(state, fromAt, toAt)));
            rows.add(new Row("FOLLOWUP", "VISIT_OVERDUE", repo.countOverdueVisits(fromAt, toAt)));
            rows.add(new Row("FOLLOWUP", "RETURN_RECEIVED", repo.countReturnsReceived(fromAt, toAt)));
            rows.add(new Row("FOLLOWUP", "CREDIT_LIMITED", repo.countLimitedDecisions(fromAt, toAt)));
            return new Summary(start, end, scope, region, List.copyOf(rows), clock.instant());
        }
        var source = sources.stream().filter(value -> value.dimension().equals(scope)).findFirst()
            .orElseThrow(() -> new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "STATISTICS_UNAVAILABLE", scope + " 维度的统计口径尚未接入"));
        return new Summary(start, end, scope, region, List.copyOf(source.summary(start, end, region)), clock.instant());
    }
    /** 与界面同口径的脱敏导出：只有维度、口径键与计数。 */
    public String exportCsv(LocalDate from, LocalDate to, String dimension, String region) {
        var summary = summary(from, to, dimension, region);
        var text = new StringBuilder("\uFEFF维度,口径,数量\n");
        for (Row row : summary.rows()) text.append(row.dimension()).append(',').append(row.key()).append(',').append(row.value()).append('\n');
        return text.toString();
    }
}
