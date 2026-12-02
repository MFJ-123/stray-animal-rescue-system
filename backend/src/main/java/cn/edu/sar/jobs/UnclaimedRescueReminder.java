package cn.edu.sar.jobs;

import cn.edu.sar.domain.rescue.TaskService;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "sar.rescue.reminder.enabled", havingValue = "true", matchIfMissing = true)
public class UnclaimedRescueReminder {
    private static final Logger log = LoggerFactory.getLogger(UnclaimedRescueReminder.class);
    private final TaskService tasks;
    private final Clock clock;

    public UnclaimedRescueReminder(TaskService tasks, Clock clock) {
        this.tasks = tasks;
        this.clock = clock;
    }

    @Scheduled(fixedRate = 60_000, initialDelay = 60_000)
    public void scan() {
        var now = clock.instant();
        for (var candidate : tasks.reminderCandidates(now, 200)) {
            try {
                tasks.remindUnclaimed(candidate.taskId(), now);
            } catch (RuntimeException failure) {
                log.warn("Rescue task reminder failed for {}: {}", candidate.taskId(), failure.getClass().getSimpleName());
            }
        }
    }
}
