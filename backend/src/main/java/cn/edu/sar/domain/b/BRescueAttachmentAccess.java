package cn.edu.sar.domain.b;

import cn.edu.sar.common.security.CurrentAccess.Actor;
import cn.edu.sar.domain.animalcare.AttachmentParentAccess;
import cn.edu.sar.domain.clue.CluePolicy;
import cn.edu.sar.domain.rescue.TaskPolicy;
import cn.edu.sar.persistence.clue.ClueReviewRepository;
import cn.edu.sar.persistence.rescue.TaskProgressRepository;
import cn.edu.sar.persistence.rescue.RescueTaskRepository;
import org.springframework.stereotype.Component;

@Component
public class BRescueAttachmentAccess implements AttachmentParentAccess {
    private final ClueReviewRepository reviews;
    private final TaskProgressRepository progress;
    private final CluePolicy clues;
    private final TaskPolicy tasks;
    private final RescueTaskRepository taskRecords;

    public BRescueAttachmentAccess(ClueReviewRepository reviews, TaskProgressRepository progress,
                                   CluePolicy clues, TaskPolicy tasks, RescueTaskRepository taskRecords) {
        this.reviews = reviews;
        this.progress = progress;
        this.clues = clues;
        this.tasks = tasks;
        this.taskRecords = taskRecords;
    }

    @Override
    public boolean allows(Actor actor, String objectType, long objectId) {
        return switch (objectType) {
            case "CLUE_REVIEW" -> reviews.find(objectId).map(review ->
                clues.decide(actor, Long.toString(review.clueId()), "DOWNLOAD").readableFields()
                    .contains("description")).orElse(false);
            case "TASK_PROGRESS" -> progress.find(objectId).map(record -> mayReadProgress(actor, record.entry())).orElse(false);
            default -> false;
        };
    }

    private boolean mayReadProgress(Actor actor, TaskProgressRepository.Entry entry) {
        if (!tasks.decide(actor, Long.toString(entry.taskId()), "DOWNLOAD").allowed()) return false;
        return entry.confirmed() || entry.actorId() == actor.id() || actor.roles().contains("RESCUE_ADMIN")
            || taskRecords.find(entry.taskId()).filter(task -> TaskPolicy.isOwner(task, actor.id())).isPresent();
    }
}
