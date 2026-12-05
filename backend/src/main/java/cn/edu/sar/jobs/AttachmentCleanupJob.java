package cn.edu.sar.jobs;

import cn.edu.sar.domain.animalcare.AttachmentService;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 清理超过 24 小时仍未绑定业务的临时上传，避免匿名上传长期占用磁盘。 */
@Component
@ConditionalOnProperty(name = "sar.attachments.cleanup-enabled", havingValue = "true", matchIfMissing = true)
public class AttachmentCleanupJob {
    private static final Logger log = LoggerFactory.getLogger(AttachmentCleanupJob.class);
    private final AttachmentService files;
    public AttachmentCleanupJob(AttachmentService files) { this.files = files; }

    @Scheduled(cron = "${sar.attachments.cleanup-cron:0 30 3 * * *}")
    public void run() {
        try {
            int removed = files.cleanup();
            if (removed > 0) log.info("Removed {} unbound attachment(s)", removed);
        } catch (RuntimeException failure) {
            log.warn("Attachment cleanup failed: {}", failure.getClass().getSimpleName());
        }
    }
}
