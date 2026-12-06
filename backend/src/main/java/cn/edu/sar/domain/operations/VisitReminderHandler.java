package cn.edu.sar.domain.operations;

import cn.edu.sar.persistence.followup.FollowUpRepository;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import org.springframework.stereotype.Component;

/** 把 VISIT_REMINDER 事件变成收件人的一条站内消息；同一事件键只产生一条消息。 */
@Component
public class VisitReminderHandler implements OutboxHandler {
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private final FollowUpRepository repo;
    private final MessageService messages;
    public VisitReminderHandler(FollowUpRepository repo, MessageService messages) { this.repo = repo; this.messages = messages; }
    public String eventType() { return "VISIT_REMINDER"; }
    public void handle(OutboxService.Event event) {
        String recipient = event.payload().get("recipientId");
        if (recipient == null) throw new IllegalStateException("VISIT_REMINDER without recipient");
        long visitId = Long.parseLong(event.payload().get("visitId"));
        var visit = repo.visit(visitId, false);
        String due = visit == null ? "" : visit.dueAt().atZone(ZoneOffset.UTC).format(DAY);
        String sequence = visit == null ? "" : String.valueOf(visit.sequenceNo());
        String status = event.payload().get("status");
        String summary;
        if ("SUPPLEMENT".equals(status)) summary = "第" + sequence + "次回访仍待补充材料（应访日 " + due + "），请尽快补齐";
        else if ("OVERDUE".equals(status)) summary = "第" + sequence + "次回访已逾期（应访日 " + due + "），请尽快补交反馈";
        else summary = "第" + sequence + "次回访应在 " + due + " 前提交反馈";
        messages.deliver(event.eventKey(), Long.parseLong(recipient), summary);
    }
}
