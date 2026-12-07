package cn.edu.sar.web.animalcare;

import com.fasterxml.jackson.annotation.JsonAlias;
import jakarta.validation.constraints.*;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** C4 写命令。所有写请求都带 requestKey，服务端按幂等回执去重。 */
public final class AnimalCareCommands {
    private AnimalCareCommands() {}

    public record CreateAnimal(@NotNull @Positive Long typeId,
        @Size(max = 80) String name,
        @Pattern(regexp = "MALE|FEMALE|UNKNOWN") String sex,
        LocalDate birthDate,
        @Size(max = 80) String ageEstimate,
        @Size(max = 32) String region,
        @NotBlank @Size(min = 2, max = 500) String traits,
        @NotBlank @Size(min = 2, max = 200) String source,
        @Positive Long taskId,
        @NotNull @Positive Long keeperId,
        @NotNull @Size(min = 1, max = 6) @JsonAlias("photoIds") List<@NotNull @Positive Long> attachmentIds,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record AddPhotos(@NotNull @Size(min = 1, max = 6) @JsonAlias("photoIds") List<@NotNull @Positive Long> attachmentIds,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record LinkAnimal(@NotNull @Positive Long animalId,
        @NotNull @PositiveOrZero Long expectedVersion,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record CareLog(@NotNull LocalDate date,
        @NotBlank @Pattern(regexp = "CARE|VISIT") String kind,
        @NotBlank @Size(min = 5, max = 500) String detail,
        @Size(max = 500) String source,
        @Pattern(regexp = "|[0-9]{1,19}") String replacesId,
        @Size(max = 6) List<@NotNull @Positive Long> attachmentIds,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record CreateTransfer(@NotNull @Positive Long animalId,
        @NotNull @Positive Long toId,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record ConfirmTransfer(@NotNull @PositiveOrZero Long expectedVersion,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record CancelTransfer(@NotBlank @Size(min = 2, max = 200) String reason,
        @NotNull @PositiveOrZero Long expectedVersion,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record Publish(@NotBlank @Size(min = 20, max = 2000) String terms,
        @NotBlank @Size(min = 5, max = 500) String traits,
        @NotBlank @Size(min = 5, max = 500) String careNotes,
        @NotNull @Size(min = 1, max = 6) List<@NotNull @Positive Long> publicPhotoIds,
        @NotNull @PositiveOrZero Long expectedVersion,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record PublicationStatus(@NotBlank @Pattern(regexp = "PAUSE|RESUME") String action,
        @NotBlank @Size(min = 5, max = 200) String reason,
        @NotNull @PositiveOrZero Long expectedVersion,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record DeathReport(@NotNull Instant occurredAt,
        @NotBlank @Size(min = 10, max = 500) String fact,
        @Size(max = 4) List<@NotNull @Positive Long> attachmentIds,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record DeathReview(@NotNull @Positive Long reportId,
        @NotBlank @Pattern(regexp = "CONFIRMED|REJECTED") String decision,
        @NotBlank @Size(min = 10, max = 500) String basis,
        @Size(max = 4) List<@NotNull @Positive Long> attachmentIds,
        @NotNull @PositiveOrZero Long expectedVersion,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record Archive(@NotBlank @Size(min = 5, max = 200) String reason,
        @NotNull @PositiveOrZero Long expectedVersion,
        @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}
}
