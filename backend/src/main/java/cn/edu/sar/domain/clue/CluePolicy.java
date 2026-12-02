package cn.edu.sar.domain.clue;

import cn.edu.sar.common.security.CurrentAccess.Actor;
import cn.edu.sar.common.security.ObjectPolicy;
import cn.edu.sar.persistence.clue.ClueRepository;
import org.springframework.stereotype.Component;
import static cn.edu.sar.domain.b.BCommands.*;

@Component
public class CluePolicy implements ObjectPolicy {
    private final ClueRepository clues;
    private final ClueExecutionAccess execution;

    public CluePolicy(ClueRepository clues, ClueExecutionAccess execution) {
        this.clues = clues;
        this.execution = execution;
    }

    @Override public String resourceType() { return "CLUE"; }

    @Override public Decision decide(Actor actor, String objectId, String action) {
        long id = parseId(objectId);
        if ("READ_PUBLIC".equals(action)) {
            if (clues.findPublic(id).isEmpty()) throw missing();
            return Decision.allow("clueId", "typeId", "typeName", "region", "state", "publicSummary", "publishedAt", "updatedAt");
        }
        var clue = clues.find(id).orElseThrow(() -> missing());
        boolean admin = actor.roles().contains("RESCUE_ADMIN");
        boolean reporter = clue.reporterId() == actor.id();
        return switch (action) {
            case "ADMIN" -> admin ? Decision.allow() : Decision.deny();
            case "REPORTER" -> reporter ? Decision.allow() : Decision.deny();
            case "FOLLOW" -> clues.findPublic(id).isPresent() ? Decision.allow() : Decision.deny();
            case "READ", "DOWNLOAD" -> {
                if (reporter || admin) {
                    yield Decision.allow("clueId", "typeId", "region", "detailLocation", "foundAt", "description",
                        "state", "version", "masterId", "outcome", "priority", "createdAt", "updatedAt");
                }
                if (actor.roles().contains("VOLUNTEER") && execution.mayReadForExecution(actor.id(), id)) {
                    yield Decision.allow("clueId", "typeId", "region", "detailLocation", "foundAt",
                        "state", "priority", "updatedAt");
                }
                yield Decision.deny();
            }
            default -> Decision.deny();
        };
    }
}
