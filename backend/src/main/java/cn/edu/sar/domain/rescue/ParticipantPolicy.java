package cn.edu.sar.domain.rescue;

import cn.edu.sar.common.security.CurrentAccess.Actor;
import cn.edu.sar.common.security.ObjectPolicy;
import cn.edu.sar.persistence.rescue.ParticipantRepository;
import cn.edu.sar.persistence.rescue.RescueTaskRepository;
import org.springframework.stereotype.Component;
import static cn.edu.sar.domain.b.BCommands.*;

@Component
public class ParticipantPolicy implements ObjectPolicy {
    private final ParticipantRepository participants;
    private final RescueTaskRepository tasks;

    public ParticipantPolicy(ParticipantRepository participants, RescueTaskRepository tasks) {
        this.participants = participants;
        this.tasks = tasks;
    }

    @Override public String resourceType() { return "PARTICIPANT"; }

    @Override public Decision decide(Actor actor, String objectId, String action) {
        var participant = participants.find(parseId(objectId)).orElseThrow(() -> missing());
        var task = tasks.find(participant.taskId()).orElseThrow(() -> missing());
        boolean self = participant.userId() == actor.id();
        boolean owner = TaskPolicy.isOwner(task, actor.id()) && actor.roles().contains("VOLUNTEER");
        boolean admin = actor.roles().contains("RESCUE_ADMIN");
        return switch (action) {
            case "SELF" -> self ? Decision.allow() : Decision.deny();
            case "CONFIRM" -> owner ? Decision.allow() : Decision.deny();
            case "READ" -> self || owner || admin ? Decision.allow() : Decision.deny();
            default -> Decision.deny();
        };
    }
}
