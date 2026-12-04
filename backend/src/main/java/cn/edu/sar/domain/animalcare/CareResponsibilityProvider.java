package cn.edu.sar.domain.animalcare;

import cn.edu.sar.domain.access.AccessModels.Responsibility;
import cn.edu.sar.domain.access.ResponsibilityProvider;
import cn.edu.sar.domain.animalcare.AnimalModels.Animal;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import java.util.List;
import java.util.Objects;
import org.springframework.stereotype.Component;

/** 把 C4 的“在照动物”接入 A 的资格暂停检查，补齐 CARE 责任提供方。 */
@Component
public class CareResponsibilityProvider implements ResponsibilityProvider {
    private final AnimalRepository animals;

    public CareResponsibilityProvider(AnimalRepository animals) {
        this.animals = animals;
    }

    @Override
    public String module() {
        return "CARE";
    }

    @Override
    public List<Responsibility> findOpen(long userId) {
        return animals.animalsKeptBy(userId).stream()
            .map(this::responsibility)
            .filter(Objects::nonNull)
            .toList();
    }

    private Responsibility responsibility(long animalId) {
        Animal animal = animals.find(animalId, false);
        if (animal == null) return null;
        return new Responsibility("CARE", Long.toString(animalId),
            "照护动物「" + animal.name() + "」尚未完成交接", "/animalcare/" + animalId);
    }
}
