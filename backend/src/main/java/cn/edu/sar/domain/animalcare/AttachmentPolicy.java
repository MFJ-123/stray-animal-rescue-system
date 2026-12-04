package cn.edu.sar.domain.animalcare;

import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.common.security.ObjectPolicy;
import cn.edu.sar.domain.animalcare.AnimalModels.Animal;
import cn.edu.sar.domain.animalcare.AnimalModels.Attachment;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import cn.edu.sar.persistence.animalcare.AttachmentRepository;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;

/** ATTACHMENT 对象策略：原图只给上传人、对应照护者和管理员，公开副本仅随已发布动物。 */
@Component
public class AttachmentPolicy implements ObjectPolicy {
    private static final Set<String> FIELDS = Set.of("id", "ownerId", "objectType", "objectId", "mediaType",
        "sizeBytes", "publicCopy", "createdAt");
    private final AttachmentRepository attachments;
    private final AnimalRepository animals;
    private final List<AttachmentParentAccess> parentAccess;
    public AttachmentPolicy(AttachmentRepository attachments, AnimalRepository animals,
                            List<AttachmentParentAccess> parentAccess) {
        this.attachments = attachments;
        this.animals = animals;
        this.parentAccess = parentAccess;
    }
    @Override public String resourceType() { return "ATTACHMENT"; }

    @Override public Decision decide(CurrentAccess.Actor actor, String objectId, String action) {
        long id;
        try { id = Long.parseLong(objectId); } catch (NumberFormatException invalid) { return Decision.deny(); }
        Attachment attachment = attachments.find(id, false);
        if (attachment == null) return Decision.deny();
        if ("CLUE_REVIEW".equals(attachment.objectType()) || "TASK_PROGRESS".equals(attachment.objectType())) {
            boolean allowed = "READ".equals(action) && parentAccess.stream().anyMatch(policy ->
                policy.allows(actor, attachment.objectType(), Long.parseLong(attachment.objectId())));
            return allowed ? new Decision(true, FIELDS) : Decision.deny();
        }
        boolean owner = attachment.ownerId().equals(Long.toString(actor.id()));
        Animal animal = null;
        if ("ANIMAL".equals(attachment.objectType()) && attachment.objectId() != null) {
            try { animal = animals.find(Long.parseLong(attachment.objectId()), false); } catch (NumberFormatException invalid) { animal = null; }
        }
        boolean keeper = animal != null && animal.keeperId() != null && animal.keeperId() == actor.id();
        boolean rescue = actor.roles().contains("RESCUE_ADMIN");
        boolean adoption = actor.roles().contains("ADOPTION_ADMIN");
        return switch (action) {
            case "READ" -> owner || rescue || adoption || keeper ? new Decision(true, FIELDS) : Decision.deny();
            case "READ_PUBLIC" -> attachment.publicCopy() && animal != null && animal.state().equals("AVAILABLE")
                && !animal.deathConfirmed() ? new Decision(true, FIELDS) : Decision.deny();
            default -> Decision.deny();
        };
    }
}
