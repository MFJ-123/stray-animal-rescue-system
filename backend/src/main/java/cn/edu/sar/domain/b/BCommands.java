package cn.edu.sar.domain.b;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.common.api.Versions;
import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.domain.access.AccessService;
import cn.edu.sar.domain.operations.AuditWriter;
import cn.edu.sar.domain.operations.OutboxService;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

@Component
public class BCommands {
    public record Actor(long id, String requestId) {}
    public record Change(String clueId, String taskId, String participantId, String state, long version,
                         String ownerId, String recordId, String masterId, String handling, String clueState) {}

    private final AccessService access;
    private final CurrentAccess current;
    private final AuditWriter audit;
    private final OutboxService outbox;

    public BCommands(AccessService access, CurrentAccess current, AuditWriter audit, OutboxService outbox) {
        this.access = access;
        this.current = current;
        this.audit = audit;
        this.outbox = outbox;
    }

    public void prelock(Actor actor, Long... additional) {
        var ids = new java.util.TreeSet<Long>();
        ids.add(actor.id());
        Arrays.stream(additional).filter(Objects::nonNull).forEach(ids::add);
        ids.forEach(id -> access.requireAccount(id, true));
        current.load(actor.id());
    }

    public long audit(Actor actor, String type, long id, String action, String before, String after) {
        return audit.append(new AuditWriter.Change(actor.id(), "RESCUE", type, id, action, before, after, "", actor.requestId()));
    }

    public void fact(Actor actor, String type, long id, String action, String before, String after,
                     long version, Long recordId, String stableKey) {
        long auditId = audit(actor, type, id, action, before, after);
        var references = new HashMap<String, String>();
        references.put("auditId", id(auditId));
        references.put("status", after);
        references.put("version", Long.toString(version));
        if (recordId != null) {
            references.put(switch (type) {
                case "CLUE" -> "reviewId";
                case "PARTICIPANT" -> "taskId";
                default -> "progressId";
            }, id(recordId));
        }
        String key = stableKey == null ? "B:" + type + ":" + id + ":" + action + ":V" + version : stableKey;
        outbox.append(key, action, type, id, references);
    }

    public static String id(Long value) { return value == null ? null : Long.toString(value); }

    public static long parseId(String value) {
        try {
            if (value != null && value.matches("[1-9][0-9]{0,18}")) return Long.parseLong(value);
        } catch (NumberFormatException ignored) {
            // Also reject decimals outside the signed BIGINT range.
        }
        throw invalid("编号必须为正整数十进制字符串");
    }

    public static Long optionalId(String value) { return value == null ? null : parseId(value); }

    public static List<Long> ids(List<String> values, int minimum, int maximum) {
        if (values == null) values = List.of();
        if (values.size() < minimum || values.size() > maximum) throw invalid("编号数量不符合限制");
        return values.stream().map(BCommands::parseId).distinct().sorted().toList();
    }

    public static String content(String value, int min, int max) {
        if (value == null || value.isBlank()) {
            if (min == 0) return null;
            throw invalid("缺少必填文字");
        }
        String result = value.strip();
        int length = result.codePointCount(0, result.length());
        if (length < min || length > max) throw invalid("文字长度超出限制");
        return result;
    }

    public static void version(long expected, long actual, Enum<?> state) {
        try {
            Versions.require(expected, actual);
        } catch (BusinessException failure) {
            if (failure.status() != HttpStatus.CONFLICT) throw failure;
            throw new BusinessException(failure.status(), failure.code(), failure.getMessage(),
                Map.of("currentVersion", actual, "currentState", state.name()));
        }
    }

    public static BusinessException wrongState(Enum<?> state, long version) {
        return new BusinessException(HttpStatus.CONFLICT, "STATE_CONFLICT", "当前状态不可执行此操作",
            Map.of("currentVersion", version, "currentState", state.name()));
    }

    public static BusinessException blocked(List<String> taskIds) {
        return new BusinessException(HttpStatus.CONFLICT, "OPEN_TASKS", "存在未结救助任务",
            Map.of("blockedTaskIds", taskIds));
    }

    public static BusinessException invalid(String message) {
        return new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", message);
    }

    public static BusinessException missing() {
        return new BusinessException(HttpStatus.NOT_FOUND, "OBJECT_NOT_FOUND", "对象不存在");
    }

    public static BusinessException forbidden() {
        return new BusinessException(HttpStatus.FORBIDDEN, "OBJECT_FORBIDDEN", "无权操作此对象");
    }

    public static BusinessException conflict(String code, String message) {
        return new BusinessException(HttpStatus.CONFLICT, code, message);
    }
}
