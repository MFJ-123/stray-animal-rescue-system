package cn.edu.sar.domain.operations;

import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.common.security.ObjectPolicy;
import java.util.Set;
import org.springframework.stereotype.Component;

/** REPORT 的对象权限：举报人可读自己的举报，处置只属于系统管理员。 */
@Component
public class ReportPolicy implements ObjectPolicy {
    private static final Set<String> FIELD = Set.of("id", "reporterId", "objectType", "objectId", "kind", "detail",
        "handlerId", "resolution", "reason", "state", "version", "createdAt", "resolvedAt");
    private final ReportService reports;
    public ReportPolicy(ReportService reports) { this.reports = reports; }
    public String resourceType() { return "REPORT"; }
    public Decision decide(CurrentAccess.Actor actor, String objectId, String action) {
        long id;
        try { id = Long.parseLong(objectId); } catch (NumberFormatException invalid) { return Decision.deny(); }
        var report = reports.find(id);
        if (report == null) return Decision.deny();
        boolean systemAdmin = actor.roles().contains("SYSTEM_ADMIN");
        boolean allowed = switch (action == null ? "" : action) {
            case "READ" -> systemAdmin || report.reporterId() == actor.id();
            case "MANAGE" -> systemAdmin;
            default -> false;
        };
        return allowed ? Decision.allow(FIELD.toArray(String[]::new)) : Decision.deny();
    }
}
