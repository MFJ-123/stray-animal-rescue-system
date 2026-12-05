package cn.edu.sar.domain.animalcare;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.common.command.IdempotencyService;
import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.common.security.ObjectAuthorization;
import cn.edu.sar.domain.access.AccessModels.Account;
import cn.edu.sar.domain.access.AccessService;
import cn.edu.sar.domain.animalcare.AnimalModels.*;
import cn.edu.sar.domain.operations.AuditWriter;
import cn.edu.sar.domain.operations.OutboxService;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import cn.edu.sar.persistence.animalcare.AttachmentRepository;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class AnimalCareServiceTest {
    private AnimalRepository animals;
    private AttachmentRepository attachments;
    private AttachmentService files;
    private ObjectAuthorization objects;
    private IdempotencyService commands;
    private AuditWriter audits;
    private OutboxService events;
    private AccessService access;
    private CurrentAccess current;
    private AnimalCareService service;
    private final Instant now = Instant.parse("2026-12-02T04:00:00Z");

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        animals = mock(AnimalRepository.class);
        attachments = mock(AttachmentRepository.class);
        files = mock(AttachmentService.class);
        objects = mock(ObjectAuthorization.class);
        commands = mock(IdempotencyService.class);
        audits = mock(AuditWriter.class);
        events = mock(OutboxService.class);
        access = mock(AccessService.class);
        current = mock(CurrentAccess.class);
        service = new AnimalCareService(animals, attachments, files, objects, commands, audits, events, access, current,
            Optional.empty(), Optional.empty(), Optional.empty(), Clock.fixed(now, ZoneOffset.UTC));
        doAnswer(invocation -> ((Supplier<?>) invocation.getArgument(6)).get())
            .when(commands).execute(anyLong(), anyString(), anyString(), any(), any(), any(), any());
        when(audits.append(any())).thenReturn(1L);
        when(access.requireAccount(anyLong(), anyBoolean())).thenReturn(new Account(5, "a", "h", "小林", "", "ACTIVE", true, 1, 1));
        when(current.load(anyLong())).thenReturn(new CurrentAccess.Actor(5, Set.of("RESCUE_ADMIN"), "ACTIVE", 1));
        when(files.parseIds(anyList())).thenAnswer(invocation -> {
            List<String> values = invocation.getArgument(0);
            return values.stream().map(Long::parseLong).toList();
        });
    }

    private Animal animal(String state, boolean dead, Long keeper) {
        return new Animal(9, "A000009", 1, "DOG", "犬", keeper, "小林", "小黑", "FEMALE", "2024-01-01",
            "约 2 岁", "亲人", "社区移交", state, false, dead, 3,
            now, now, null, null, null);
    }

    private Publication publication(long revision) {
        return new Publication(1, revision, "领养条件", "亲人", "按时投喂", List.of("11"), now);
    }

    private CareTransfer transfer(Instant fromAt, Instant toAt, long version) {
        return transfer(fromAt, toAt, version, "PENDING");
    }

    private CareTransfer transfer(Instant fromAt, Instant toAt, long version, String state) {
        return new CareTransfer("11", "9", "5", "小林", "6", "小周", state, fromAt, toAt, null, version, now, false);
    }

    @Test
    void createsArchiveAndDerivesPermanentCode() {
        when(animals.type(1L)).thenReturn(new AnimalType("1", "DOG", "犬"));
        when(animals.insertAnimal(eq(1L), eq(5L), eq("小黑"), eq("FEMALE"), isNull(), eq("约 2 岁"), eq("亲人"),
            eq("社区移交"), any())).thenReturn(9L);

        var result = service.create(5, 1L, "小黑", "FEMALE", null, "约 2 岁", "亲人", "社区移交", null, 5L,
            List.of("11"), "request-key-1");

        assertThat(result.animalId()).isEqualTo("9");
        assertThat(result.code()).isEqualTo("A000009");
        assertThat(result.state()).isEqualTo("CARE");
        verify(files).bind(5, List.of(11L), "ANIMAL", 9L);
    }

    @Test
    void linksTaskWhenCreatingAnimal() {
        AnimalCarePorts.TaskModulePort tasks = mock(AnimalCarePorts.TaskModulePort.class);
        when(tasks.available()).thenReturn(true);
        AnimalCareService withTasks = new AnimalCareService(animals, attachments, files, objects, commands, audits, events, access, current,
            Optional.of(tasks), Optional.empty(), Optional.empty(), Clock.fixed(now, ZoneOffset.UTC));
        when(animals.type(1L)).thenReturn(new AnimalType("1", "DOG", "犬"));
        when(animals.insertAnimal(eq(1L), eq(5L), eq("小黑"), eq("FEMALE"), isNull(), eq("约 2 岁"), eq("亲人"),
            eq("社区移交"), any())).thenReturn(9L);

        var result = withTasks.create(5, 1L, "小黑", "FEMALE", null, "约 2 岁", "亲人", "社区移交", 77L, 5L,
            List.of("11"), "request-key-link");

        verify(tasks).link(77L, 9L);
        assertThat(result.taskId()).isEqualTo("77");
    }

    @Test
    void refusesCreateWithoutPhotos() {        when(animals.type(1L)).thenReturn(new AnimalType("1", "DOG", "犬"));
        assertThatThrownBy(() -> service.create(5, 1L, "小黑", "FEMALE", null, "", "亲人", "社区移交", null, 5L,
            List.of(), "request-key-2"))
            .isInstanceOfSatisfying(BusinessException.class, failure -> assertThat(failure.code()).isEqualTo("INVALID_ARGUMENT"));
        verify(animals, never()).insertAnimal(anyLong(), any(), anyString(), anyString(), any(), anyString(), anyString(), anyString(), any());
    }

    @Test
    void cancelsPendingTransferWithoutChangingKeeper() {
        AtomicReference<CareTransfer> state = new AtomicReference<>(transfer(null, null, 0));
        when(animals.transfer(eq(11L), anyBoolean())).thenAnswer(invocation -> state.get());
        when(animals.find(9, true)).thenReturn(animal("CARE", false, 5L));
        doAnswer(invocation -> { state.set(transfer(null, null, 0, "CANCELLED")); return null; })
            .when(animals).cancelTransfer(eq(11L), eq("重复交接"), any());

        var result = service.cancelTransfer(5, 11, "重复交接", 0, "request-key-cancel");

        assertThat(result.state()).isEqualTo("CANCELLED");
        verify(animals).cancelTransfer(11L, "重复交接", now);
        verify(animals, never()).updateKeeper(anyLong(), anyLong(), any());
    }

    @Test
    void cancelsOpenTransferWhenDeathConfirmed() {
        when(animals.find(9, true)).thenReturn(animal("CARE", false, 5L));
        when(animals.find(9, false)).thenReturn(animal("CARE", false, 5L));
        when(animals.deathReport(12L, true)).thenReturn(new DeathReport("12", "9", "5", "小林", now,
            "动物已无生命体征，现场确认", "PENDING", "", null, null, null));
        when(animals.openTransfer(9L)).thenReturn(Optional.of(transfer(null, null, 0)));

        var result = service.reviewDeath(5, 9, 12L, "CONFIRMED", "现场核实依据充分，照片与见证人陈述一致", List.of(), 3, "request-key-death");

        assertThat(result.deathConfirmed()).isTrue();
        verify(animals).cancelTransfer(11L, "死亡核实", now);
    }

    @Test
    void singleConfirmationKeepsKeeper() {
        AtomicReference<CareTransfer> state = new AtomicReference<>(transfer(null, null, 0));
        when(animals.transfer(eq(11L), anyBoolean())).thenAnswer(invocation -> state.get());
        when(animals.find(9, true)).thenReturn(animal("CARE", false, 5L));
        when(animals.find(9, false)).thenReturn(animal("CARE", false, 5L));
        doAnswer(invocation -> { state.set(transfer(now, null, 1)); return null; }).when(animals).confirmFrom(eq(11L), any());

        var result = service.confirmTransfer(5, 11, 0, "request-key-3");

        assertThat(result.state()).isEqualTo("PENDING");
        assertThat(result.blocker()).contains("尚需另一方确认");
        verify(animals, never()).updateKeeper(anyLong(), anyLong(), any());
        verify(animals, never()).finishTransfer(anyLong(), any());
    }

    @Test
    void secondConfirmationTransfersResponsibility() {
        AtomicReference<CareTransfer> state = new AtomicReference<>(transfer(now, null, 1));
        when(animals.transfer(eq(11L), anyBoolean())).thenAnswer(invocation -> state.get());
        when(animals.find(9, true)).thenReturn(animal("CARE", false, 5L));
        when(animals.find(9, false)).thenReturn(animal("CARE", false, 5L));
        doAnswer(invocation -> { state.set(transfer(now, now, 2)); return null; }).when(animals).confirmTo(eq(11L), any());
        doAnswer(invocation -> { state.set(transfer(now, now, 3, "CONFIRMED")); return null; }).when(animals).finishTransfer(eq(11L), any());

        var result = service.confirmTransfer(6, 11, 1, "request-key-4");

        assertThat(result.state()).isEqualTo("CONFIRMED");
        verify(animals).finishTransfer(eq(11L), any());
        verify(animals).updateKeeper(eq(9L), eq(6L), any());
    }

    @Test
    void deadAnimalCannotBePublished() {
        when(animals.find(9, true)).thenReturn(animal("CARE", true, 5L));
        assertThatThrownBy(() -> service.publish(5, 9, "条件".repeat(10), "亲人", "按时投喂", List.of("11"), 3, "request-key-5"))
            .isInstanceOfSatisfying(BusinessException.class, failure -> assertThat(failure.code()).isEqualTo("ANIMAL_DEATH_CONFIRMED"));
        verify(animals, never()).insertPublication(anyLong(), anyLong(), anyString(), anyString(), anyString(), anyList(), anyLong(), any());
    }

    @Test
    void archiveListsOpenBusinessAsBlockers() {
        when(animals.find(9, false)).thenReturn(animal("CARE", false, 5L));
        when(animals.transfers(9)).thenReturn(List.of(transfer(null, null, 0)));

        assertThatThrownBy(() -> service.archive(5, 9, "转交其他机构", 3, "request-key-6"))
            .isInstanceOfSatisfying(BusinessException.class, failure -> {
                assertThat(failure.code()).isEqualTo("ARCHIVE_BLOCKED");
                assertThat(failure.data()).isNotNull();
            });
        verify(animals, never()).archive(anyLong(), anyString(), any());
    }

    @Test
    void requireAdoptableReadsWithoutLocking() {
        when(animals.find(9, false)).thenReturn(animal("AVAILABLE", false, 5L));
        when(animals.transfers(9)).thenReturn(List.of());
        when(animals.publication(9)).thenReturn(publication(4));

        service.requireAdoptable(9);

        verify(animals).find(9, false);
        verify(animals, never()).find(9, true);
    }

    @Test
    void requireAdoptableRejectsOpenCareTransfer() {
        when(animals.find(9, false)).thenReturn(animal("RESERVED", false, 5L));
        when(animals.transfers(9)).thenReturn(List.of(transfer(null, null, 0)));

        assertThatThrownBy(() -> service.requireAdoptable(9))
            .isInstanceOfSatisfying(BusinessException.class,
                failure -> assertThat(failure.code()).isEqualTo("CARE_TRANSFER_OPEN"));
    }

    @Test
    void currentConditionVersionReturnsLatestRevisionWithoutLocking() {
        when(animals.find(9, false)).thenReturn(animal("RESERVED", false, 5L));
        when(animals.publication(9)).thenReturn(publication(4));

        assertThat(service.currentConditionVersion(9)).isEqualTo(4);
        verify(animals).find(9, false);
        verify(animals, never()).find(9, true);
    }

    @Test
    void currentConditionVersionRequiresPublishedTerms() {
        when(animals.find(9, false)).thenReturn(animal("AVAILABLE", false, 5L));

        assertThatThrownBy(() -> service.currentConditionVersion(9))
            .isInstanceOfSatisfying(BusinessException.class,
                failure -> assertThat(failure.code()).isEqualTo("PUBLICATION_MISSING"));
    }

    @Test
    void adoptionHandoverLocksAnimalBeforeReadOnlyKeeperCheck() {
        when(animals.find(9, true)).thenReturn(animal("RESERVED", false, 5L));
        when(access.requireAccount(6L, false)).thenReturn(new Account(6, "b", "h", "小周", "", "ACTIVE", true, 1, 1));

        service.finishCareForAdoption(5, 9, 6, 77);

        var order = inOrder(animals, access);
        order.verify(animals).find(9, true);
        order.verify(access).requireAccount(6L, false);
        verify(access, never()).requireAccount(6L, true);
        verify(animals).updateKeeper(9, 6, now);
        verify(animals).updateState(9, "ADOPTED", now);
    }
}
