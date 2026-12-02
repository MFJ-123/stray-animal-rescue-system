package cn.edu.sar.domain.b;

import java.util.List;

/** C owns validation and locks. Implementations join the caller's transaction and never commit it. */
public interface CRescuePort {
    void requireAnimalType(long actorId, long typeId);

    /** Validate binding ownership and acquire attachment locks in the supplied ascending order. */
    void bindAttachments(long actorId, String objectType, long objectId, List<Long> attachmentIds);

    /** Return only an authorized download reference, never storage credentials or an unchecked URL. */
    Download authorizeDownload(long actorId, String objectType, long objectId, long attachmentId);

    /** Acquire/validate the animal row before the clue/task locks. Any denial must throw. */
    void checkAnimal(long actorId, long animalId);

    /** Use the already acquired animal lock to check unfinished care transfer. */
    void checkPendingCareTransfer(long actorId, long animalId);

    record Download(String attachmentId, String downloadPath) {}
}
