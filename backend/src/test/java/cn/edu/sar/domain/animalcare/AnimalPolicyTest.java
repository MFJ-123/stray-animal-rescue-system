package cn.edu.sar.domain.animalcare;

import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.domain.animalcare.AnimalModels.Animal;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import java.time.Instant;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AnimalPolicyTest {
    private AnimalRepository animals;
    private AnimalPolicy policy;

    @BeforeEach
    void setUp() {
        animals = mock(AnimalRepository.class);
        policy = new AnimalPolicy(animals);
    }

    private Animal animal(String state, boolean dead, Long keeper) {
        return new Animal(9, "A000009", 1, "DOG", "犬", keeper, "小林", "小黑", "FEMALE", "2024-01-01",
            "约 2 岁", "亲人", "社区移交", state, false, dead, 3,
            Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-02T00:00:00Z"), null, null, null);
    }

    private CurrentAccess.Actor actor(long id, String... roles) {
        return new CurrentAccess.Actor(id, Set.of(roles), "ACTIVE", 1);
    }

    @Test
    void publicReadOnlyForAvailableLivingAnimal() {
        when(animals.find(9, false)).thenReturn(animal("AVAILABLE", false, 5L));
        var decision = policy.decide(actor(0, "ANONYMOUS"), "9", "READ_PUBLIC");
        assertThat(decision.allowed()).isTrue();
        assertThat(decision.readableFields()).contains("publicPhotoIds", "termsVersion").doesNotContain("traits", "source", "keeperId");

        when(animals.find(9, false)).thenReturn(animal("CARE", false, 5L));
        assertThat(policy.decide(actor(0, "ANONYMOUS"), "9", "READ_PUBLIC").allowed()).isFalse();
        when(animals.find(9, false)).thenReturn(animal("AVAILABLE", true, 5L));
        assertThat(policy.decide(actor(0, "ANONYMOUS"), "9", "READ_PUBLIC").allowed()).isFalse();
    }

    @Test
    void keeperSeesOwnAnimalButNotSource() {
        when(animals.find(9, false)).thenReturn(animal("CARE", false, 5L));
        var decision = policy.decide(actor(5), "9", "READ");
        assertThat(decision.allowed()).isTrue();
        assertThat(decision.readableFields()).contains("photoIds", "traits").doesNotContain("source", "keeperId");

        assertThat(policy.decide(actor(6), "9", "READ").allowed()).isFalse();
        assertThat(policy.decide(actor(6), "9", "CARE").allowed()).isFalse();
        assertThat(policy.decide(actor(5), "9", "CARE").allowed()).isTrue();
    }

    @Test
    void publishBelongsToAdoptionAdminAndDeathReviewDependsOnState() {
        when(animals.find(9, false)).thenReturn(animal("CARE", false, 5L));
        assertThat(policy.decide(actor(7, "ADOPTION_ADMIN"), "9", "PUBLISH").allowed()).isTrue();
        assertThat(policy.decide(actor(8, "RESCUE_ADMIN"), "9", "PUBLISH").allowed()).isFalse();
        assertThat(policy.decide(actor(7, "ADOPTION_ADMIN"), "9", "DEATH_REVIEW").allowed()).isFalse();

        when(animals.find(9, false)).thenReturn(animal("ADOPTED", false, 5L));
        assertThat(policy.decide(actor(8, "RESCUE_ADMIN"), "9", "DEATH_REVIEW").allowed()).isFalse();
        assertThat(policy.decide(actor(7, "ADOPTION_ADMIN"), "9", "DEATH_REVIEW").allowed()).isTrue();
    }

    @Test
    void invalidOrMissingObjectIsDenied() {
        when(animals.find(9, false)).thenReturn(null);
        assertThat(policy.decide(actor(8, "RESCUE_ADMIN"), "9", "READ").allowed()).isFalse();
        assertThat(policy.decide(actor(8, "RESCUE_ADMIN"), "abc", "READ").allowed()).isFalse();
        assertThat(policy.decide(actor(8, "RESCUE_ADMIN"), "9", "UNKNOWN").allowed()).isFalse();
    }
}
