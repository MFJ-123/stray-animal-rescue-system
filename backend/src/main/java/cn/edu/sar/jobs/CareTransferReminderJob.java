package cn.edu.sar.jobs;

import cn.edu.sar.domain.animalcare.AnimalModels.CareTransfer;
import cn.edu.sar.domain.operations.AuditWriter;
import cn.edu.sar.domain.operations.OutboxService;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import java.time.*;
import java.util.Map;
import org.slf4j.*;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * 照护交接超时提醒：超过 48 小时仍未双方确认的交接，只生成提醒（审计 + 事件 + reminded_at），
 * 绝不自动完成交接或转移责任。
 */
@Component
@ConditionalOnProperty(name = "sar.care.reminder-enabled", havingValue = "true", matchIfMissing = true)
public class CareTransferReminderJob {
    private static final Logger log = LoggerFactory.getLogger(CareTransferReminderJob.class);
    private static final long TIMEOUT_SECONDS = 48 * 3600;
    private final AnimalRepository animals;
    private final AuditWriter audits;
    private final OutboxService events;
    private final TransactionTemplate transaction;
    private final Clock clock;
    public CareTransferReminderJob(AnimalRepository animals, AuditWriter audits, OutboxService events,
                                   PlatformTransactionManager manager, Clock clock) {
        this.animals = animals; this.audits = audits; this.events = events;
        this.transaction = new TransactionTemplate(manager); this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${sar.care.reminder-delay-ms:1800000}",
               initialDelayString = "${sar.care.reminder-delay-ms:1800000}")
    public void run() {
        Instant cutoff = clock.instant().minusSeconds(TIMEOUT_SECONDS);
        for (CareTransfer transfer : animals.overdueTransfers(cutoff)) {
            try {
                transaction.executeWithoutResult(status -> remind(transfer));
            } catch (RuntimeException failure) {
                log.warn("Care transfer reminder failed for {}: {}", transfer.id(), failure.getClass().getSimpleName());
            }
        }
    }

    private void remind(CareTransfer transfer) {
        long id = Long.parseLong(transfer.id());
        if (animals.remindTransfer(id, clock.instant()) != 1) return;
        long audit = audits.append(new AuditWriter.Change(0, "ANIMALCARE", "CARE_TRANSFER", id,
            "CARE_TRANSFER_REMINDED", "PENDING", "PENDING", "超过48小时未完成照护交接，系统提醒", "care-transfer-reminder"));
        events.append("CARE_TRANSFER:" + id + ":REMINDED:V" + transfer.version(), "CARE_TRANSFER_REMINDED",
            "CARE_TRANSFER", id, Map.of("animalId", transfer.animalId(), "fromId", transfer.fromId(),
                "toId", transfer.toId(), "auditId", Long.toString(audit), "status", "PENDING"));
    }
}
