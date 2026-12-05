package cn.edu.sar.domain.clue;

import cn.edu.sar.domain.b.BCommands;
import cn.edu.sar.domain.b.BCommands.Actor;
import cn.edu.sar.persistence.clue.ClueRepository;
import cn.edu.sar.persistence.clue.ClueRepository.*;
import cn.edu.sar.persistence.clue.ClueReviewRepository;
import java.time.Instant;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import static cn.edu.sar.domain.b.BCommands.*;

@Service
public class ClueWorkflowOperations {
    private final ClueRepository clues;
    private final ClueReviewRepository reviews;
    private final BCommands commands;

    public ClueWorkflowOperations(ClueRepository clues, ClueReviewRepository reviews, BCommands commands) {
        this.clues = clues;
        this.reviews = reviews;
        this.commands = commands;
    }

    public Clue find(long clueId) { return clues.find(clueId).orElseThrow(() -> missing()); }

    @Transactional(propagation = Propagation.MANDATORY)
    public Clue lock(long clueId) { return clues.lock(clueId).orElseThrow(() -> missing()); }

    @Transactional(propagation = Propagation.MANDATORY)
    public List<Clue> lockInOrder(List<Long> ids) {
        var locked = clues.lockInOrder(ids);
        if (locked.size() != ids.stream().distinct().count()) throw missing();
        return locked;
    }

    public void getVerifiedClue(Clue locked) {
        if (locked.masterId() != null || locked.state() != State.VERIFIED) {
            throw wrongState(locked.state(), locked.version());
        }
    }

    public boolean hasChildren(long id) { return !clues.findChildIds(id).isEmpty(); }

    public List<Long> idsInRegion(String region) { return clues.findIdsByRegion(region); }

    @Transactional(propagation = Propagation.MANDATORY)
    public Long markProcessing(Actor actor, Clue locked, Instant now) {
        if (locked.state() == State.PROCESSING && locked.masterId() == null) return null;
        getVerifiedClue(locked);
        clues.updateState(locked.id(), locked.version(), locked.state(),
            new StateChange(State.PROCESSING, null, locked.outcome(), locked.publicSummary(), locked.priority(),
                locked.publishedAt(), locked.closedAt()), now);
        return reviews.append(locked.id(), actor.id(), "CLUE_PROCESSING", "", now, null, null);
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public Change change(Actor actor, Clue clue, State target, String action, String reason,
                         Long master, String outcome, Long taskId, Instant now) {
        boolean termination = "CLUE_TERMINATION_REQUESTED".equals(action);
        boolean hidden = target == State.WITHDRAWN || target == State.MERGED;
        if (termination && reviews.findByClue(clue.id()).stream()
                .anyMatch(r -> action.equals(r.action()) && java.util.Objects.equals(r.relatedTaskId(), taskId))) {
            throw conflict("TERMINATION_ALREADY_REQUESTED", "已提交该任务的终止申请");
        }
        var change = new StateChange(target, master, outcome, hidden ? null : clue.publicSummary(), clue.priority(),
            hidden ? null : clue.publishedAt(), target == State.CLOSED ? now : null);
        long version = clues.updateState(clue.id(), clue.version(), clue.state(), change, now);
        long history = reviews.append(clue.id(), actor.id(), action, reason, now, null, taskId);
        commands.fact(actor, "CLUE", clue.id(), action, clue.state().name(), target.name(), version, history, null);
        return new Change(id(clue.id()), id(taskId), null, target.name(), version, null, id(history), id(master),
            termination ? "TERMINATION_REQUESTED" : target == State.WITHDRAWN ? "WITHDRAWN" : null, null);
    }
}
