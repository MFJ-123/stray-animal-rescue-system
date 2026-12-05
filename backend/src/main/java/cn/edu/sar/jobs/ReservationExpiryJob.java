package cn.edu.sar.jobs;

import cn.edu.sar.domain.adoption.AdoptionService;
import java.time.Clock;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * 预留到期释放的补偿扫描。与页面上的确认、审核调用同一个业务服务，
 * 到期判断以服务端时钟为准，页面请求也会先处理到期预留。
 */
@Component
@ConditionalOnProperty(name = "sar.adoption.expiry-enabled", havingValue = "true", matchIfMissing = true)
public class ReservationExpiryJob {
    private static final Logger log = LoggerFactory.getLogger(ReservationExpiryJob.class);
    private final AdoptionService service;
    private final Clock clock;

    public ReservationExpiryJob(AdoptionService service, Clock clock) {
        this.service = service;
        this.clock = clock;
    }

    @Scheduled(fixedDelayString = "${sar.adoption.expiry-delay-ms:60000}",
               initialDelayString = "${sar.adoption.expiry-delay-ms:60000}")
    public void run() {
        try {
            int released = service.expireDue(clock.instant(), 200);
            if (released > 0) log.info("Released {} expired adoption reservations", released);
        } catch (RuntimeException failure) {
            log.warn("Reservation expiry scan failed: {}", failure.getClass().getSimpleName());
        }
    }
}
