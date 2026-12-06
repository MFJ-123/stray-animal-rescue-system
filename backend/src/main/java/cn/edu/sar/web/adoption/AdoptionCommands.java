package cn.edu.sar.web.adoption;

import jakarta.validation.constraints.*;

/** C5 领养接口的请求体。写入类都带 requestKey，重复提交由公共幂等机制去重。 */
public final class AdoptionCommands {
    private AdoptionCommands() {}

    public record Submit(@Positive long animalId,
                         @NotBlank @Size(min = 1, max = 1000) String material,
                         @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record Supplement(@NotBlank @Size(min = 1, max = 1000) String material,
                             @PositiveOrZero long expectedVersion,
                             @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record VersionOnly(@PositiveOrZero long expectedVersion,
                              @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record Review(@NotBlank @Pattern(regexp = "APPROVE|REJECT|NEED_INFO") String action,
                         @Size(max = 500) String note,
                         @PositiveOrZero long conditionVersion,
                         @PositiveOrZero long expectedVersion,
                         @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}

    public record ConditionAck(@PositiveOrZero long conditionVersion,
                               @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}
}
