package cn.edu.sar.domain.animalcare;

import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.domain.animalcare.AnimalModels.Animal;
import cn.edu.sar.domain.animalcare.AnimalModels.Attachment;
import cn.edu.sar.domain.animalcare.AnimalModels.CareLog;
import cn.edu.sar.domain.animalcare.AnimalModels.DeathReport;
import cn.edu.sar.domain.animalcare.AnimalModels.Publication;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import cn.edu.sar.persistence.animalcare.AttachmentRepository;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.*;

class AttachmentPolicyTest {
    private AttachmentRepository attachments;
    private AnimalRepository animals;
    private AttachmentPolicy policy;

    @BeforeEach
    void setUp() {
        attachments = mock(AttachmentRepository.class);
        animals = mock(AnimalRepository.class);
        var animalPolicy = new AnimalPolicy(animals);
        policy = new AttachmentPolicy(attachments, animals,
            List.of(new C4AttachmentAccess(animals, animalPolicy)));
    }

    private Animal animal(String state, Long keeper) {
        return new Animal(9, "A000009", 1, "DOG", "犬", keeper, "小林", "小黑", "FEMALE", "2024-01-01",
            "约 2 岁", "亲人", "社区移交", state, false, false, 3,
            Instant.parse("2026-01-01T00:00:00Z"), Instant.parse("2026-01-02T00:00:00Z"), null, null, null);
    }

    private Attachment attachment(long id, long owner, String type, long objectId, boolean publicCopy) {
        return new Attachment(Long.toString(id), Long.toString(owner), type, Long.toString(objectId), "image/jpeg",
            1024, publicCopy, Instant.parse("2026-01-02T00:00:00Z"));
    }

    private Publication publication(long revision, String... photoIds) {
        return new Publication(100 + revision, revision, "领养条件", "性格观察", "照护说明",
            List.of(photoIds), Instant.parse("2026-01-02T00:00:00Z"));
    }

    private CareLog careLog(long id, long animalId, long author) {
        return new CareLog(Long.toString(id), Long.toString(animalId), Long.toString(author), "小林", "2026-01-01",
            "CARE", "观察", "", null, Instant.parse("2026-01-01T00:00:00Z"));
    }

    private DeathReport deathReport(long id, long animalId, long reporter) {
        return new DeathReport(Long.toString(id), Long.toString(animalId), Long.toString(reporter), "小林",
            Instant.parse("2026-01-01T00:00:00Z"), "事实", "PENDING", "", null, null, null);
    }

    private CurrentAccess.Actor actor(long id, String... roles) {
        return new CurrentAccess.Actor(id, Set.of(roles), "ACTIVE", 1);
    }

    @Test
    void careLogOriginalIsReadableOnlyByItsAuthorKeeperOrPhaseAdmin() {
        when(attachments.find(31, false)).thenReturn(attachment(31, 5, "CARE_LOG", 21, false));
        when(animals.careLog(21, false)).thenReturn(careLog(21, 9, 5));
        when(animals.find(9, false)).thenReturn(animal("CARE", 5L));

        assertThat(policy.decide(actor(7, "ADOPTION_ADMIN"), "31", "READ").allowed()).isFalse();
        assertThat(policy.decide(actor(8, "RESCUE_ADMIN"), "31", "READ").allowed()).isTrue();
        assertThat(policy.decide(actor(5), "31", "READ").allowed()).isTrue();
    }

    @Test
    void adoptedAnimalCareHistoryIsReadableByAdoptionAdminNotRescueAdmin() {
        when(attachments.find(31, false)).thenReturn(attachment(31, 5, "CARE_LOG", 21, false));
        when(animals.careLog(21, false)).thenReturn(careLog(21, 9, 5));
        when(animals.find(9, false)).thenReturn(animal("ADOPTED", 5L));

        assertThat(policy.decide(actor(7, "ADOPTION_ADMIN"), "31", "READ").allowed()).isTrue();
        assertThat(policy.decide(actor(8, "RESCUE_ADMIN"), "31", "READ").allowed()).isFalse();
    }

    @Test
    void deathReportOriginalFollowsReportParticipantsAndAnimalPhase() {
        when(attachments.find(32, false)).thenReturn(attachment(32, 5, "DEATH_REPORT", 22, false));
        when(animals.deathReport(22, false)).thenReturn(deathReport(22, 9, 5));
        when(animals.find(9, false)).thenReturn(animal("CARE", 5L));

        assertThat(policy.decide(actor(7, "ADOPTION_ADMIN"), "32", "READ").allowed()).isFalse();
        assertThat(policy.decide(actor(8, "RESCUE_ADMIN"), "32", "READ").allowed()).isTrue();
        assertThat(policy.decide(actor(5), "32", "READ").allowed()).isTrue();
    }

    @Test
    void uploaderKeepsAccessAndPublicCopyStillRequiresLivingAvailableAnimal() {
        when(attachments.find(33, false)).thenReturn(attachment(33, 7, "ANIMAL", 9, true));
        when(animals.find(9, false)).thenReturn(animal("AVAILABLE", 5L));
        when(animals.publication(9)).thenReturn(publication(1, "33"));

        assertThat(policy.decide(actor(7, "ADOPTION_ADMIN"), "33", "READ").allowed()).isTrue();
        assertThat(policy.decide(actor(0, "ANONYMOUS"), "33", "READ_PUBLIC").allowed()).isTrue();

        when(animals.find(9, false)).thenReturn(animal("CARE", 5L));
        assertThat(policy.decide(actor(0, "ANONYMOUS"), "33", "READ_PUBLIC").allowed()).isFalse();
    }

    @Test
    void publicCopyMustBelongToCurrentPublicationVersion() {
        when(attachments.find(35, false)).thenReturn(attachment(35, 5, "ANIMAL", 9, true));
        when(attachments.find(36, false)).thenReturn(attachment(36, 5, "ANIMAL", 9, true));
        when(animals.find(9, false)).thenReturn(animal("AVAILABLE", 5L));
        when(animals.publication(9)).thenReturn(publication(2, "35"));

        assertThat(policy.decide(actor(0, "ANONYMOUS"), "35", "READ_PUBLIC").allowed()).isTrue();
        assertThat(policy.decide(actor(0, "ANONYMOUS"), "36", "READ_PUBLIC").allowed()).isFalse();
    }

    @Test
    void animalOriginalUsesStateBoundaryForAdmins() {
        when(attachments.find(34, false)).thenReturn(attachment(34, 5, "ANIMAL", 9, false));
        when(animals.find(9, false)).thenReturn(animal("ADOPTED", 5L));

        assertThat(policy.decide(actor(7, "ADOPTION_ADMIN"), "34", "READ").allowed()).isTrue();
        assertThat(policy.decide(actor(8, "RESCUE_ADMIN"), "34", "READ").allowed()).isFalse();
        assertThat(policy.decide(actor(5), "34", "READ").allowed()).isTrue();
    }
}
