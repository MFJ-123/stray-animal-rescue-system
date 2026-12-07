package cn.edu.sar.persistence.clue;

import cn.edu.sar.domain.operations.StatisticsService.MetricsSource;
import cn.edu.sar.domain.operations.StatisticsService.Row;
import java.time.LocalDate;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class ClueSubmissionMetrics implements MetricsSource {
    private final JdbcClient jdbc;

    public ClueSubmissionMetrics(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override public String dimension() { return "CLUE"; }

    @Override
    public List<Row> summary(LocalDate from, LocalDate to, String region) {
        String sql = "SELECT COUNT(*) FROM clue WHERE created_at >= ? AND created_at < ?";
        var bounds = List.of(from.atStartOfDay(), to.plusDays(1).atStartOfDay());
        var query = region == null || region.isBlank()
            ? jdbc.sql(sql).params(bounds)
            : jdbc.sql(sql + " AND region = ?").params(bounds).param(region.strip());
        return List.of(new Row(dimension(), "CLUE_SUBMITTED", query.query(Long.class).single()));
    }
}
