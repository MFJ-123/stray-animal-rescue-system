package cn.edu.sar.domain.animalcare;

import cn.edu.sar.common.security.CurrentAccess.Actor;
import cn.edu.sar.domain.animalcare.AnimalModels.Animal;
import cn.edu.sar.domain.animalcare.AnimalModels.CareLog;
import cn.edu.sar.domain.animalcare.AnimalModels.DeathReport;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * C4 附件的父对象授权：不存在“只要是管理员就能读原图”，必须回到附件绑定的
 * 动物、照护记录或死亡报告，再按当前办理阶段判断。
 */
@Component
public class C4AttachmentAccess implements AttachmentParentAccess {
    private static final Set<String> ADOPTION_VISIBLE_STATES = Set.of("AVAILABLE", "RESERVED", "ADOPTED");

    private final AnimalRepository animals;
    private final AnimalPolicy animalPolicy;

    public C4AttachmentAccess(AnimalRepository animals, AnimalPolicy animalPolicy) {
        this.animals = animals;
        this.animalPolicy = animalPolicy;
    }

    @Override
    public boolean allows(Actor actor, String objectType, long objectId) {
        return switch (objectType) {
            case "ANIMAL" -> animalPolicy.decide(actor, Long.toString(objectId), "DOWNLOAD").allowed();
            case "CARE_LOG" -> allowsCareLog(actor, objectId);
            case "DEATH_REPORT" -> allowsDeathReport(actor, objectId);
            default -> false;
        };
    }

    private boolean allowsCareLog(Actor actor, long careLogId) {
        CareLog log = animals.careLog(careLogId, false);
        if (log == null) return false;
        if (log.authorId().equals(Long.toString(actor.id()))) return true;
        Animal animal = parentAnimal(log.animalId());
        if (animal == null) return false;
        if (animal.keeperId() != null && animal.keeperId() == actor.id()) return true;
        if (actor.roles().contains("ADOPTION_ADMIN") && ADOPTION_VISIBLE_STATES.contains(animal.state()))
            return true;
        return actor.roles().contains("RESCUE_ADMIN")
            && !Set.of("ADOPTED", "ARCHIVED").contains(animal.state());
    }

    private boolean allowsDeathReport(Actor actor, long reportId) {
        DeathReport report = animals.deathReport(reportId, false);
        if (report == null) return false;
        if (report.reporterId().equals(Long.toString(actor.id()))) return true;
        if (report.reviewerId() != null && report.reviewerId().equals(Long.toString(actor.id()))) return true;
        Animal animal = parentAnimal(report.animalId());
        if (animal == null) return false;
        if (animal.keeperId() != null && animal.keeperId() == actor.id()) return true;
        if ("ADOPTED".equals(animal.state())) return actor.roles().contains("ADOPTION_ADMIN");
        return actor.roles().contains("RESCUE_ADMIN");
    }

    private Animal parentAnimal(String animalId) {
        try {
            return animals.find(Long.parseLong(animalId), false);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }
}
