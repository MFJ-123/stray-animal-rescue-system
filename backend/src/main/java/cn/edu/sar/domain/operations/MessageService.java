package cn.edu.sar.domain.operations;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.domain.access.AccessModels.Page;
import cn.edu.sar.persistence.followup.FollowUpRepository;
import java.time.Clock;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** 站内消息（SAR-SYS-0036）。送达由事件驱动，读消息不改变任何业务状态。 */
@Service
public class MessageService {
    private final FollowUpRepository repo;
    private final Clock clock;
    public MessageService(FollowUpRepository repo, Clock clock) { this.repo = repo; this.clock = clock; }
    public record Notice(long id, String eventKey, String summary, boolean read, java.time.Instant createdAt) {}
    public record Inbox(List<Notice> items, long total, long unreadCount, int page, int pageSize) {}

    /** 只允许在已有事务里调用：消息与产生它的业务事实同生共死。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void deliver(String eventKey, long recipientId, String summary) {
        if (eventKey == null || recipientId <= 0) throw new IllegalArgumentException("Invalid message delivery");
        String text = summary == null ? "" : summary.strip();
        if (text.isEmpty()) text = "业务状态已更新，请到工作台查看";
        repo.deliverMessage(eventKey, recipientId, text.length() > 500 ? text.substring(0, 500) : text, clock.instant());
    }
    public Inbox inbox(long actor, Boolean read, int page, int size) {
        int offset = (page - 1) * size;
        var items = repo.messages(actor, read, offset, size).stream().map(MessageService::notice).toList();
        return new Inbox(items, repo.countMessages(actor, read), repo.unreadMessages(actor), page, size);
    }
    public Page<Notice> page(long actor, Boolean read, int page, int size) {
        int offset = (page - 1) * size;
        return new Page<>(repo.messages(actor, read, offset, size).stream().map(MessageService::notice).toList(),
            repo.countMessages(actor, read), page, size);
    }
    @Transactional
    public void markRead(long actor, long messageId) {
        if (repo.readMessage(messageId, actor, clock.instant()) == 0)
            throw new BusinessException(HttpStatus.NOT_FOUND, "MESSAGE_NOT_FOUND", "消息不存在");
    }
    @Transactional
    public int markAllRead(long actor) { return repo.readAll(actor, clock.instant()); }
    private static Notice notice(FollowUpRepository.Message value) {
        return new Notice(value.id(), value.eventKey(), value.summary(), value.readAt() != null, value.createdAt());
    }
}
