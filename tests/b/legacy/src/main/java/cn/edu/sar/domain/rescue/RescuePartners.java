package cn.edu.sar.domain.rescue;

import java.util.List;
import java.util.function.Supplier;
import com.fasterxml.jackson.databind.JsonNode;

/** Implemented by the shared session, events and animal/attachment modules. All writes join the caller transaction. */
public interface RescuePartners {
    record Actor(long id, boolean rescueAdmin, boolean volunteer) {}
    record Change(String id, String state, int version) {
        static Change of(long id, String state, int version) { return new Change(Long.toString(id), state, version); }
    }
    Actor currentActor();
    List<Long> rescueAdministrators();
    String requestId();
    void lockActiveVolunteer(long userId);
    void validateClassification(String species, String region);
    void bindPhotos(long actorId, String objectType, long objectId, List<Long> attachmentIds);
    List<String> photoIds(long actorId, String objectType, long objectId);
    void requireLinkableAnimal(long actorId, long animalId);
    Change once(long actorId, String operation, String requestKey, JsonNode payload, Supplier<Change> action);
    /** Record immutable audit and an outbox event, including only the supplied recipients and safe action code. */
    void record(long actorId, String objectType, long objectId, String action, String beforeState,
                String afterState, int version, List<Long> recipients);
    /** Unique event key is enforced by A's outbox, addressed to rescue administrators. */
    void remindAdministrators(String eventKey, long taskId);
}
