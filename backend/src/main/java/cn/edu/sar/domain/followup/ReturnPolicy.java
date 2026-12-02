package cn.edu.sar.domain.followup;

import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.common.security.ObjectPolicy;
import java.util.Set;
import org.springframework.stereotype.Component;

/** RETURN_CASE 的对象权限：领养人可读自己的退养申请，接回只属于领养管理员。 */
@Component
public class ReturnPolicy implements ObjectPolicy {
    private static final Set<String> FIELD = Set.of("id", "adoptionId", "reason", "state", "receiverId", "receivedAt", "version");
    private final ReturnService returns;
    public ReturnPolicy(ReturnService returns) { this.returns = returns; }
    public String resourceType() { return "RETURN_CASE"; }
    public Decision decide(CurrentAccess.Actor actor, String objectId, String action) {
        long id;
        try { id = Long.parseLong(objectId); } catch (NumberFormatException invalid) { return Decision.deny(); }
        var value = returns.find(id);
        if (value == null) return Decision.deny();
        boolean allowed = switch (action == null ? "" : action) {
            case "READ" -> returns.mayRead(actor.id(), value);
            case "RECEIVE" -> actor.roles().contains("ADOPTION_ADMIN");
            default -> false;
        };
        return allowed ? Decision.allow(FIELD.toArray(String[]::new)) : Decision.deny();
    }
}
