package cn.edu.sar.jobs;

import cn.edu.sar.domain.followup.VisitService;
import java.time.Clock;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.*;
import org.springframework.stereotype.Component;

/** 每分钟把到期的回访登记为事件；真正的消息由 outbox 消费者写入。 */
@Component
@ConditionalOnProperty(name = "sar.followup.reminders-enabled", havingValue = "true", matchIfMissing = true)
public class VisitReminderJob {
    private static final Logger log = LoggerFactory.getLogger(VisitReminderJob.class);
    private final VisitService visits;
    private final Clock clock;
    public VisitReminderJob(VisitService visits, Clock clock) { this.visits = visits; this.clock = clock; }
    @Scheduled(fixedDelayString = "${sar.followup.reminder-delay-ms:60000}", initialDelayString = "${sar.followup.reminder-delay-ms:60000}")
    public void run() {
        try {
            int queued = visits.remindVisits(clock.instant());
            if (queued > 0) log.info("Queued {} visit reminders", queued);
        } catch (RuntimeException failure) {
            log.warn("Visit reminder scan failed: {}", failure.getClass().getSimpleName());
        }
    }
    @Configuration @EnableScheduling static class Scheduling {}
}
