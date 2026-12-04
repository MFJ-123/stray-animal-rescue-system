package cn.edu.sar.domain.animalcare;

import cn.edu.sar.domain.animalcare.AnimalModels.Animal;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class CareResponsibilityProviderTest {
    private AnimalRepository animals;
    private CareResponsibilityProvider provider;

    @BeforeEach
    void setUp() {
        animals = mock(AnimalRepository.class);
        provider = new CareResponsibilityProvider(animals);
    }

    private Animal animal(long id, String name) {
        return new Animal(id, "A00000" + id, 1, "DOG", "犬", 5L, "小林", name, "FEMALE", "2024-01-01",
            "约 2 岁", "亲人", "社区移交", "CARE", false, false, 3,
            Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-02T00:00:00Z"), null, null, null);
    }

    @Test
    void exposesOpenCareAnimalsAsCareResponsibilities() {
        when(animals.animalsKeptBy(5)).thenReturn(List.of(9L, 10L));
        when(animals.find(9, false)).thenReturn(animal(9, "小黑"));
        when(animals.find(10, false)).thenReturn(animal(10, "小黄"));

        var open = provider.findOpen(5);

        assertThat(provider.module()).isEqualTo("CARE");
        assertThat(open).hasSize(2);
        assertThat(open.get(0).type()).isEqualTo("CARE");
        assertThat(open.get(0).objectId()).isEqualTo("9");
        assertThat(open.get(0).path()).isEqualTo("/animalcare/9");
        assertThat(open.get(0).description()).contains("小黑", "交接");
    }

    @Test
    void disappearsAfterCareHandover() {
        when(animals.animalsKeptBy(5)).thenReturn(List.of());
        assertThat(provider.findOpen(5)).isEmpty();
    }
}
