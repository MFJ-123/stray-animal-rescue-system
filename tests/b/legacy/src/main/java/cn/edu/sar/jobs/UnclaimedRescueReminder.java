package cn.edu.sar.jobs;

import cn.edu.sar.domain.rescue.TaskService;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
public class UnclaimedRescueReminder {
    private final TaskService tasks;
    public UnclaimedRescueReminder(TaskService tasks) { this.tasks=tasks; }
    @Scheduled(fixedDelay=60000)
    public void scan() { tasks.remindUnclaimed(); }
}
