package cn.edu.sar.persistence;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.common.api.Versions;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.support.KeyHolder;

/** Shared value conversions and error mapping for the C2/C3 JDBC repositories. */
public final class RescueJdbcValues {
    private static final Pattern MYSQL_DUPLICATE_INDEX =
        Pattern.compile("(?i)for key ['`\"](?:[a-z0-9_]+\\.)*([a-z0-9_]+)['`\"]\\s*$");

    private RescueJdbcValues() {}

    public static LocalDateTime utc(Instant value) {
        return value == null ? null : LocalDateTime.ofInstant(value, ZoneOffset.UTC);
    }

    public static Instant instant(ResultSet row, String column) throws SQLException {
        var value = row.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }

    public static long generatedId(KeyHolder key) {
        return Objects.requireNonNull(key.getKey(), "Missing generated ID").longValue();
    }

    public record Current(long version, String state) {}

    public static void requireExpectedVersion(long expectedVersion) {
        Versions.require(expectedVersion, expectedVersion);
    }

    public static void requireUpdated(int updated, long expectedVersion, Supplier<Optional<Current>> lookup) {
        if (updated == 1) return;
        var current = lookup.get();
        if (current.isPresent()) {
            var row = current.get();
            Versions.require(expectedVersion, row.version());
            throw new BusinessException(HttpStatus.CONFLICT, "STATE_CONFLICT", "记录状态已变化",
                Map.of("currentVersion", row.version(), "currentState", row.state()));
        }
        throw new BusinessException(HttpStatus.CONFLICT, "STATE_CONFLICT", "记录已不存在");
    }

    public static RuntimeException uniqueConflict(
        DuplicateKeyException failure, String index, String code, String message
    ) {
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (!(cause instanceof SQLException sql)) continue;
            for (SQLException detail = sql; detail != null; detail = detail.getNextException()) {
                if (detail.getErrorCode() != 1062 || !"23000".equals(detail.getSQLState())
                    || detail.getMessage() == null) continue;
                var match = MYSQL_DUPLICATE_INDEX.matcher(detail.getMessage());
                if (match.find() && index.equalsIgnoreCase(match.group(1))) {
                    return new BusinessException(HttpStatus.CONFLICT, code, message);
                }
            }
        }
        return failure;
    }
}
