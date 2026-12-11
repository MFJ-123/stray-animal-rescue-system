package cn.edu.sar.web.followup;

import jakarta.validation.constraints.*;
import java.util.List;

/** C6 的写命令请求体；requestKey 与 expectedVersion 分别负责重放去重和版本冲突。 */
public final class FollowUpCommands {
    private FollowUpCommands() {}
    public record ReturnRequest(@Positive long adoptionId, @NotBlank @Size(max = 500) String reason,
                                @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}
    public record ReceiveRequest(@Positive long receiverId, @NotBlank @Size(max = 500) String basis,
                                 @PositiveOrZero long expectedVersion,
                                 @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}
    /** SAR-SYS-0031 允许当前领养人在实际接回之前撤销退养申请。 */
    public record WithdrawRequest(@Size(max = 500) String reason, @PositiveOrZero long expectedVersion,
                                  @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}
    public record FeedbackRequest(@NotBlank @Size(min = 20, max = 500) String detail,
                                  @NotNull @Size(min = 1, max = 6) List<@Positive Long> attachmentIds,
                                  @PositiveOrZero long expectedVersion,
                                  @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}
    public record ReviewRequest(@NotBlank @Pattern(regexp = "COMPLETED|NEEDS_SUPPLEMENT") String decision,
                                @Size(max = 500) String opinion, @PositiveOrZero long expectedVersion,
                                @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}
    /** SAR-SYS-0035 作出资格决定：文档请求字段为 userId、animalId、sourceId、basis、decision、expectedVersion。 */
    public record CreditRequest(@Positive long userId, @PositiveOrZero long animalId,
                                @PositiveOrZero long adoptionId,
                                @Pattern(regexp = "|[A-Z][A-Z0-9_]{0,31}") String sourceType,
                                @Positive long sourceId, @NotBlank @Size(max = 500) String basis,
                                @NotBlank @Pattern(regexp = "LIMITED|CLEARED") String decision,
                                @PositiveOrZero long expectedVersion,
                                @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}
    /** SAR-SYS-0035 复核：文档请求字段为 reason、expectedVersion；state 省略表示本人申请复核。 */
    public record CreditReviewRequest(@Pattern(regexp = "|REVIEW|LIMITED|CLEARED") String state,
                                      @NotBlank @Size(max = 500) String reason, @PositiveOrZero long expectedVersion,
                                      @NotBlank @Pattern(regexp = "[A-Za-z0-9_-]{8,64}") String requestKey) {}
}
