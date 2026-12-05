package cn.edu.sar.domain.clue;

import cn.edu.sar.common.security.CurrentAccess.Actor;
import cn.edu.sar.common.security.ObjectPolicy;
import cn.edu.sar.persistence.clue.ClueRepository;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import static cn.edu.sar.domain.b.BCommands.*;

@Component
public class CluePolicy implements ObjectPolicy {
    static final Set<String> PUBLIC_FIELDS = Set.of("clueId", "typeId", "typeName", "region", "state",
        "publishedAt", "updatedAt", "publicSummary");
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
            var clue = clues.findPublic(id).orElseThrow(() -> missing());
            return new Decision(true, clue.publicFields().stream().filter(PUBLIC_FIELDS::contains)
                .collect(Collectors.toUnmodifiableSet()));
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
