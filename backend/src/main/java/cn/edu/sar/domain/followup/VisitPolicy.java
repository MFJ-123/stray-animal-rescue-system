package cn.edu.sar.domain.followup;

import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.common.security.ObjectPolicy;
import java.util.Set;
import org.springframework.stereotype.Component;

/** VISIT 的对象权限：被指定的回访人可读可交；领养管理员可读可核验。 */
@Component
public class VisitPolicy implements ObjectPolicy {
    private static final Set<String> FIELD = Set.of("id", "adoptionId", "sequenceNo", "dueAt", "reviewerId", "overdue", "state", "cancelReason", "version");
    private final VisitService visits;
    public VisitPolicy(VisitService visits) { this.visits = visits; }
    public String resourceType() { return "VISIT"; }
    public Decision decide(CurrentAccess.Actor actor, String objectId, String action) {
        long id;
        try { id = Long.parseLong(objectId); } catch (NumberFormatException invalid) { return Decision.deny(); }
        var visit = visits.find(id);
        if (visit == null) return Decision.deny();
        boolean adopter = visits.isAdopter(actor.id(), visit.adoptionId());
        boolean assignee = visits.isAssignee(actor.id(), visit);
        boolean admin = actor.roles().contains("ADOPTION_ADMIN") || actor.roles().contains("SYSTEM_ADMIN");
        boolean allowed = switch (action == null ? "" : action) {
            case "READ" -> adopter || assignee || admin;
            case "SUBMIT_FEEDBACK" -> adopter;
            case "REVIEW" -> actor.roles().contains("ADOPTION_ADMIN") || assignee;
            default -> false;
        };
        return allowed ? Decision.allow(FIELD.toArray(String[]::new)) : Decision.deny();
    }
}
