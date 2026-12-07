package cn.edu.sar.domain.animalcare;

import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.common.security.ObjectPolicy;
import cn.edu.sar.domain.animalcare.AnimalModels.Animal;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import java.util.Set;
import org.springframework.stereotype.Component;

/** ANIMAL 对象策略：管理员看业务资料，照护者只看本人负责的动物，公众只看已发布可申请的动物。 */
@Component
public class AnimalPolicy implements ObjectPolicy {
    public static final Set<String> ADMIN_FIELDS = Set.of("id", "code", "name", "typeId", "typeCode", "typeName",
        "keeperId", "keeperName", "sex", "birthDate", "ageEstimate", "traits", "source", "state",
        "deathPending", "deathConfirmed", "version", "createdAt", "updatedAt", "archivedAt", "archiveReason",
        "termsVersion", "terms", "publicTraits", "careNotes", "publicPhotoIds", "publishedAt", "photoIds");
    public static final Set<String> KEEPER_FIELDS = Set.of("id", "code", "name", "typeName", "sex", "birthDate",
        "ageEstimate", "traits", "state", "deathPending", "deathConfirmed", "version", "updatedAt",
        "termsVersion", "terms", "publicTraits", "careNotes", "publicPhotoIds", "publishedAt", "photoIds");
    public static final Set<String> PUBLIC_FIELDS = Set.of("id", "code", "name", "typeName", "sex", "ageEstimate",
        "state", "termsVersion", "terms", "publicTraits", "careNotes", "publicPhotoIds", "publishedAt");
    private final AnimalRepository animals;
    public AnimalPolicy(AnimalRepository animals) { this.animals = animals; }

    @Override public String resourceType() { return "ANIMAL"; }

    @Override public Decision decide(CurrentAccess.Actor actor, String objectId, String action) {
        long id;
        try { id = Long.parseLong(objectId); } catch (NumberFormatException invalid) { return Decision.deny(); }
        Animal animal = animals.find(id, false);
        if (animal == null) return Decision.deny();
        boolean keeper = animal.keeperId() != null && animal.keeperId() == actor.id();
        boolean rescue = actor.roles().contains("RESCUE_ADMIN");
        boolean adoption = actor.roles().contains("ADOPTION_ADMIN");
        return switch (action) {
            case "READ" -> {
                if (rescue || adoption) yield new Decision(true, ADMIN_FIELDS);
                if (keeper) yield new Decision(true, KEEPER_FIELDS);
                yield Decision.deny();
            }
            case "READ_PUBLIC" -> animal.state().equals("AVAILABLE") && !animal.deathConfirmed() && !animals.reportHidden(id)
                ? new Decision(true, PUBLIC_FIELDS) : Decision.deny();
            case "MANAGE" -> rescue ? new Decision(true, ADMIN_FIELDS) : Decision.deny();
            case "CARE" -> rescue || keeper ? new Decision(true, ADMIN_FIELDS) : Decision.deny();
            case "DOWNLOAD" -> {
                if (keeper) yield new Decision(true, ADMIN_FIELDS);
                if (rescue && !animal.state().equals("ADOPTED")) yield new Decision(true, ADMIN_FIELDS);
                if (adoption && !animal.state().equals("ARCHIVED")) yield new Decision(true, ADMIN_FIELDS);
                yield Decision.deny();
            }
            case "PUBLISH" -> adoption ? new Decision(true, ADMIN_FIELDS) : Decision.deny();
            case "DEATH_REPORT" -> rescue || adoption || keeper ? new Decision(true, ADMIN_FIELDS) : Decision.deny();
            case "DEATH_REVIEW" -> {
                boolean adopted = animal.state().equals("ADOPTED");
                yield adopted ? (adoption ? new Decision(true, ADMIN_FIELDS) : Decision.deny())
                              : (rescue ? new Decision(true, ADMIN_FIELDS) : Decision.deny());
            }
            case "ARCHIVE" -> rescue || adoption ? new Decision(true, ADMIN_FIELDS) : Decision.deny();
            default -> Decision.deny();
        };
    }
}
