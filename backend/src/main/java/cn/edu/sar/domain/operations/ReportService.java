package cn.edu.sar.domain.operations;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.common.api.Versions;
import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.domain.access.AccessModels.Page;
import cn.edu.sar.persistence.followup.FollowUpRepository;
import java.time.Clock;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 内容举报与处置（SAR-SYS-0037）。只针对公开内容；隐藏改变可见性，源记录保留。 */
@Service
public class ReportService {
    private static final Set<String> KINDS = Set.of("SPAM", "ABUSE", "PRIVACY", "FALSE", "OTHER");
    private final FollowUpRepository repo;
    private final CurrentAccess access;
    private final Clock clock;
    private final AuditWriter audits;
    private final OutboxService events;
    private final List<VisibilityFacts> visibility;
    public ReportService(FollowUpRepository repo, CurrentAccess access, Clock clock, AuditWriter audits,
                         OutboxService events, List<VisibilityFacts> visibility) {
        this.repo = repo; this.access = access; this.clock = clock; this.audits = audits; this.events = events; this.visibility = visibility;
    }
    @Transactional
    public FollowUpRepository.Report submit(long actor, String objectType, long objectId, String kind, String detail, String requestId) {
        if (objectType == null || !objectType.matches("[A-Z][A-Z0-9_]{0,31}") || objectId <= 0 || !KINDS.contains(kind))
            throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "举报对象或类别无效");
        if (visibility.stream().noneMatch(provider -> provider.isPublic(objectType, objectId)))
            throw new BusinessException(HttpStatus.NOT_FOUND, "PUBLIC_CONTENT_NOT_FOUND", "只能举报当前公开的线索或领养页面");
        long id = repo.insertReport(actor, objectType, objectId, kind, detail, clock.instant());
        audits.append(new AuditWriter.Change(actor, "OPERATIONS", "REPORT", id, "REPORT_SUBMITTED", "NONE", "PENDING", detail, requestId));
        events.append("REPORT:" + id + ":SUBMITTED", "REPORT_SUBMITTED", "REPORT", id, Map.of(
            "reportId", Long.toString(id), "reporterId", Long.toString(actor)));
        return repo.report(id, false);
    }
    @Transactional
    public FollowUpRepository.Report resolve(long actor, long id, String resolution, String reason, long expectedVersion, String requestId) {
        access.requireRole(actor, "SYSTEM_ADMIN");
        var current = repo.report(id, true);
        if (current == null) throw new BusinessException(HttpStatus.NOT_FOUND, "REPORT_NOT_FOUND", "举报不存在");
        if (!current.state().equals("PENDING")) throw new BusinessException(HttpStatus.CONFLICT, "REPORT_STATE", "该举报已经处置，请刷新查看");
        Versions.require(expectedVersion, current.version());
        if (!Set.of("KEEP", "HIDE").contains(resolution))
            throw new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", "处置结论只能是保留或隐藏");
        if (resolution.equals("HIDE")) {
            boolean handled = false;
            for (VisibilityFacts facts : visibility) handled |= facts.hide(current.objectType(), current.objectId(), id, reason);
            if (!handled)
                throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "VISIBILITY_UNAVAILABLE", "该内容的可见性联动尚未接入，暂不能隐藏");
        }
        repo.resolveReport(id, actor, resolution, reason, clock.instant());
        audits.append(new AuditWriter.Change(actor, "OPERATIONS", "REPORT", id, "REPORT_RESOLVED", "PENDING", "RESOLVED", reason, requestId));
        events.append("REPORT:" + id + ":RESOLVED:" + resolution, "REPORT_RESOLVED", "REPORT", id, Map.of(
            "reportId", Long.toString(id), "decision", resolution));
        return repo.report(id, false);
    }
    public Page<FollowUpRepository.Report> list(long actor, String state, int page, int size) {
        boolean admin = access.load(actor).roles().contains("SYSTEM_ADMIN");
        int offset = (page - 1) * size;
        if (admin) return new Page<>(repo.reports(state, offset, size), repo.countReports(state), page, size);
        return new Page<>(repo.reportsBy(actor, offset, size), repo.countReportsBy(actor), page, size);
    }
    public FollowUpRepository.Report find(long id) { return repo.report(id, false); }
}
