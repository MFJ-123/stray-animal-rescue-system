package cn.edu.sar.domain.animalcare;

import java.time.Instant;
import java.util.List;

/** C4 对外模型。记录只承载已按对象权限筛过的字段，实体不直接序列化。 */
public final class AnimalModels {
    private AnimalModels() {}

    public record AnimalType(String id, String code, String name) {}
    public record KeeperOption(String id, String nickname, boolean volunteer) {}

    public record Publication(long termsId, long revision, String terms, String traits, String careNotes,
                              List<String> publicPhotoIds, Instant publishedAt) {}

    public record Animal(long id, String code, long typeId, String typeCode, String typeName,
                         Long keeperId, String keeperName, String name, String sex, String birthDate,
                         String ageEstimate, String traits, String source, String state,
                         boolean deathPending, boolean deathConfirmed, long version,
                         Instant createdAt, Instant updatedAt, Instant archivedAt, String archiveReason,
                         Publication publication) {}

    public record CareLog(String id, String animalId, String authorId, String authorName, String date,
                          String kind, String detail, String source, String replacesId, Instant createdAt,
                          List<String> attachmentIds) {
        public CareLog(String id, String animalId, String authorId, String authorName, String date,
                       String kind, String detail, String source, String replacesId, Instant createdAt) {
            this(id, animalId, authorId, authorName, date, kind, detail, source, replacesId, createdAt, List.of());
        }
    }

    public record CareTransfer(String id, String animalId, String fromId, String fromName, String toId,
                               String toName, String state, Instant fromAt, Instant toAt, String reason,
                               long version, Instant createdAt, boolean overdue) {}

    public record DeathReport(String id, String animalId, String reporterId, String reporterName,
                              Instant occurredAt, String fact, String conclusion, String basis,
                              String reviewerId, String reviewerName, Instant reviewedAt) {}

    public record Attachment(String id, String ownerId, String objectType, String objectId, String mediaType,
                             long sizeBytes, boolean publicCopy, Instant createdAt) {}

    public record Blocker(String type, String objectId, String description) {}

    public record HandoverCheck(String animalId, String state, long version, String blockerId, boolean blocked,
                                boolean deathConfirmed) {}

    public record Page<T>(List<T> items, long total, int page, int pageSize) {}
}
