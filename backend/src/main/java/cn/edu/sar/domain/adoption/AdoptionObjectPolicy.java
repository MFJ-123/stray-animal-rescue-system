package cn.edu.sar.domain.adoption;

import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.common.security.ObjectPolicy;
import cn.edu.sar.persistence.adoption.AdoptionRepository;
import java.util.Set;
import org.springframework.stereotype.Component;

/** 领养申请的对象权限：本人可读写自己的申请，领养管理员可读写全部。 */
@Component
public class AdoptionObjectPolicy implements ObjectPolicy {
    public static final String TYPE = "ADOPTION_APPLICATION";
    private static final Set<String> FIELDS = Set.of("id", "animalId", "applicantId", "nickname", "material",
        "state", "decisionNote", "conditionVersion", "conditionText", "conditionAcknowledged", "reservationId",
        "reservationExpiresAt", "handoverId", "version", "createdAt", "updatedAt");

    private final AdoptionRepository repo;

    public AdoptionObjectPolicy(AdoptionRepository repo) { this.repo = repo; }

    @Override public String resourceType() { return TYPE; }

    @Override public Decision decide(CurrentAccess.Actor actor, String objectId, String action) {
        if (actor.roles().contains("ADOPTION_ADMIN")) return Decision.allow(FIELDS.toArray(String[]::new));
        long id;
        try { id = Long.parseLong(objectId); } catch (NumberFormatException invalid) { return Decision.deny(); }
        var application = repo.application(id, false);
        if (application == null) return Decision.deny();
        if (application.applicantId() != actor.id()) return Decision.deny();
        if ("READ".equals(action) || "UPDATE".equals(action)) return Decision.allow(FIELDS.toArray(String[]::new));
        return Decision.deny();
    }
}
