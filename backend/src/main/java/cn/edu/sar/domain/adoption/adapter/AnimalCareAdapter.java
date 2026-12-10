package cn.edu.sar.domain.adoption.adapter;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.domain.adoption.AnimalCarePort;
import cn.edu.sar.domain.animalcare.AnimalModels.HandoverCheck;
import cn.edu.sar.domain.animalcare.AnimalCareService;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

/**
 * 领养模块对 C4 的真实适配器。C 的三个校验方法只读，finishCareForAdoption 加入本模块外层事务。
 */
@Component
public class AnimalCareAdapter implements AnimalCarePort {

    private final AnimalCareService animals;

    public AnimalCareAdapter(AnimalCareService animals) {
        this.animals = animals;
    }

    @Override
    public void requireAdoptable(long animalId) {
        animals.requireAdoptable(animalId);
    }

    @Override
    public PublishedTerms latestPublishedTerms(long animalId) {
        var publication = animals.latestPublication(animalId);
        return publication == null ? null : new PublishedTerms(publication.revision(), publication.terms());
    }

    @Override
    public long currentConditionVersion(long animalId) {
        return animals.currentConditionVersion(animalId);
    }

    @Override
    public void checkHandover(long animalId, long expectedConditionVersion) {
        HandoverCheck check = animals.checkHandover(animalId, expectedConditionVersion);
        if (check.blocked()) {
            String blocker = check.blockerId() == null ? "" : check.blockerId();
            if ("TERMS_CHANGED".equals(blocker)) {
                throw new BusinessException(HttpStatus.CONFLICT, "CONDITION_VERSION_CONFLICT",
                    "领养条件已更新，需申请人确认最新版本后再交接", Map.of("currentVersion",
                        animals.currentConditionVersion(animalId)));
            }
            throw new BusinessException(HttpStatus.CONFLICT, "ANIMAL_NOT_ADOPTABLE",
                "动物当前不可交接（" + blocker + "）", Map.of("blocker", blocker));
        }
    }

    @Override
    public void reserve(long actor, long animalId) {
        // checkHandover 会锁定动物行并返回当前版本，随后按版本推进为 RESERVED
        var check = animals.checkHandover(animalId, null);
        animals.reserve(actor, animalId, check.version());
    }

    @Override
    public void releaseReservation(long actor, long animalId, String reason) {
        animals.releaseReservation(actor, animalId, reason);
    }

    @Override
    public long caretakerOf(long animalId) {
        return animals.caretakerOf(animalId);
    }

    @Override
    public void finishCareForAdoption(long actor, long animalId, long adopterId, long adoptionId) {
        animals.finishCareForAdoption(actor, animalId, adopterId, adoptionId);
    }
}
