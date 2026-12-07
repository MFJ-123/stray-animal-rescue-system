package cn.edu.sar.domain.followup;

import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.common.api.Versions;
import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.domain.access.AccessModels.Page;
import cn.edu.sar.domain.access.AccessService;
import cn.edu.sar.domain.followup.AdoptionFacts.Adoption;
import cn.edu.sar.domain.followup.FollowUpModels.*;
import cn.edu.sar.domain.operations.*;
import cn.edu.sar.persistence.followup.FollowUpRepository;
import org.springframework.beans.factory.ObjectProvider;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** 退养申请与接回（SAR-SYS-0031）。接回在同一个事务里结束领养、安排新照护人并取消未结回访。 */
@Service
public class ReturnService {
    private final FollowUpRepository repo;
    private final AccessService access;
    private final CurrentAccess current;
    private final Clock clock;
    private final AuditWriter audits;
    private final OutboxService events;
    private final MessageService messages;
    private final List<AdoptionFacts> adoptions;
    private final ObjectProvider<AnimalCareFacts> care;
    public ReturnService(FollowUpRepository repo, AccessService access, CurrentAccess current, Clock clock, AuditWriter audits,
                         OutboxService events, MessageService messages, List<AdoptionFacts> adoptions, ObjectProvider<AnimalCareFacts> care) {
        this.repo = repo; this.access = access; this.current = current; this.clock = clock; this.audits = audits;
        this.events = events; this.messages = messages; this.adoptions = adoptions; this.care = care;
    }
    @Transactional
    public ReturnCase request(long actor, long adoptionId, String reason, String requestId) {
        Adoption adoption = adoptionFacts().lock(adoptionId);
        if (adoption == null) adoption = adoptionRequired(adoptionId);
        if (adoption.endedAt() != null) throw new BusinessException(HttpStatus.CONFLICT, "ADOPTION_ENDED", "该领养关系已经结束，无法申请退养");
        if (adoption.userId() != actor) throw new BusinessException(HttpStatus.FORBIDDEN, "NOT_ADOPTER", "只有当前领养人可以申请退养");
        ReturnCase open = repo.openReturn(adoptionId);
        if (open != null) return open;
        long id = repo.insertReturn(adoptionId, reason);
        audits.append(new AuditWriter.Change(actor, "FOLLOWUP", "RETURN_CASE", id, "RETURN_REQUESTED", "NONE", "PENDING", reason, requestId));
        events.append("RETURN:" + id + ":REQUESTED", "RETURN_REQUESTED", "RETURN_CASE", id, Map.of(
            "returnId", Long.toString(id), "adoptionId", Long.toString(adoptionId), "applicantId", Long.toString(actor)));
        return repo.returnCase(id, false);
    }
    @Transactional
    public ReturnReceipt receive(long actor, long id, long receiverId, String basis, long expectedVersion, String requestId) {
        access.requireRole(actor, "ADOPTION_ADMIN");
        // 先锁接收人的资格行，再锁退养记录，避免与资格暂停、交接互相等待。
        access.lockActiveVolunteer(receiverId);
        ReturnCase currentCase = repo.returnCase(id, false);
        if (currentCase == null) throw new BusinessException(HttpStatus.NOT_FOUND, "RETURN_NOT_FOUND", "退养申请不存在");
        if (!currentCase.state().equals("PENDING")) throw new BusinessException(HttpStatus.CONFLICT, "RETURN_STATE", "该退养申请已经处理，请刷新查看");
        Versions.require(expectedVersion, currentCase.version());
        Adoption adoption = adoptionRequired(currentCase.adoptionId());
        careFacts().resumeCareAfterReturn(actor, adoption.animalId(), receiverId, id);
        // 与死亡结案一致，先锁动物，再锁退养记录并复核版本。
        currentCase = repo.returnCase(id, true);
        if (!currentCase.state().equals("PENDING")) throw new BusinessException(HttpStatus.CONFLICT, "RETURN_STATE", "该退养申请已经处理，请刷新查看");
        Versions.require(expectedVersion, currentCase.version());
        adoptionFacts().end(currentCase.adoptionId(), "RETURNED", id);
        Instant now = clock.instant();
        repo.receiveReturn(id, receiverId, now);
        var open = repo.openVisits(currentCase.adoptionId());
        for (Visit visit : open) repo.updateVisit(visit.id(), "CANCELLED", visit.overdue(), "退养接回", visit.supplementAt());
        String unresolvedVisits = open.isEmpty() ? "NONE" : "CANCELLED";
        audits.append(new AuditWriter.Change(actor, "FOLLOWUP", "RETURN_CASE", id, "RETURN_RECEIVED", "PENDING", "RECEIVED", basis, requestId));
        var event = events.append("RETURN:" + id + ":RECEIVED", "RETURN_RECEIVED", "RETURN_CASE", id, Map.of(
            "returnId", Long.toString(id), "adoptionId", Long.toString(currentCase.adoptionId()),
            "receiverId", Long.toString(receiverId)));
        messages.deliver(event.eventKey(), adoption.userId(), "退养已办理接回，领养关系于本次接回时结束");
        return new ReturnReceipt(id, currentCase.adoptionId(), receiverId, now, unresolvedVisits);
    }
    /** 撤销退养申请（SAR-SYS-0031「本人可撤销」）：接回之前由当前领养人办理，记录保留为撤销状态。 */
    @Transactional
    public ReturnCase withdraw(long actor, long id, String reason, long expectedVersion, String requestId) {
        ReturnCase currentCase = repo.returnCase(id, true);
        if (currentCase == null) throw new BusinessException(HttpStatus.NOT_FOUND, "RETURN_NOT_FOUND", "退养申请不存在");
        Adoption adoption = adoptionRequired(currentCase.adoptionId());
        if (adoption.userId() != actor) throw new BusinessException(HttpStatus.FORBIDDEN, "NOT_ADOPTER", "只有当前领养人可以撤销退养申请");
        if (!currentCase.state().equals("PENDING"))
            throw new BusinessException(HttpStatus.CONFLICT, "RETURN_STATE", "该退养申请已经处理，无法撤销");
        Versions.require(expectedVersion, currentCase.version());
        repo.cancelReturn(id);
        audits.append(new AuditWriter.Change(actor, "FOLLOWUP", "RETURN_CASE", id, "RETURN_WITHDRAWN", "PENDING", "CANCELLED", reason, requestId));
        events.append("RETURN:" + id + ":WITHDRAWN", "RETURN_WITHDRAWN", "RETURN_CASE", id, Map.of(
            "returnId", Long.toString(id), "adoptionId", Long.toString(currentCase.adoptionId())));
        return repo.returnCase(id, false);
    }
    public Page<ReturnCase> list(long actor, String state, int page, int size) {
        var roles = current.load(actor).roles();
        List<Long> scope = null;
        if (!roles.contains("ADOPTION_ADMIN") && !roles.contains("SYSTEM_ADMIN")) {
            scope = adoptionIdsOf(actor);
            if (scope.isEmpty()) return new Page<>(List.of(), 0, page, size);
        }
        return new Page<>(repo.returns(scope, state, (page - 1) * size, size), repo.countReturns(scope, state), page, size);
    }
    /** 幂等重放时复查：申请人必须仍是当前领养人。 */
    public void assertCanRequest(long actor, long adoptionId) {
        Adoption adoption = adoptionRequired(adoptionId);
        if (adoption.endedAt() != null) throw new BusinessException(HttpStatus.CONFLICT, "ADOPTION_ENDED", "该领养关系已经结束");
        if (adoption.userId() != actor) throw new BusinessException(HttpStatus.FORBIDDEN, "NOT_ADOPTER", "只有当前领养人可以申请退养");
    }
    /** 幂等重放时复查：接回只属于领养管理员。 */
    public void assertCanReceive(long actor) { access.requireRole(actor, "ADOPTION_ADMIN"); }
    /** 幂等重放时复查：撤销只属于当前领养人，且申请仍待处理。 */
    public void assertCanWithdraw(long actor, long id) {
        ReturnCase currentCase = repo.returnCase(id, false);
        if (currentCase == null) throw new BusinessException(HttpStatus.NOT_FOUND, "RETURN_NOT_FOUND", "退养申请不存在");
        Adoption adoption = adoptionRequired(currentCase.adoptionId());
        if (adoption.userId() != actor) throw new BusinessException(HttpStatus.FORBIDDEN, "NOT_ADOPTER", "只有当前领养人可以撤销退养申请");
    }
    /** 当前用户可见的待处理退养数，用于工作台摘要。 */
    public long countOpen(long actor) {
        var roles = current.load(actor).roles();
        if (roles.contains("ADOPTION_ADMIN") || roles.contains("SYSTEM_ADMIN")) return repo.countReturns(null, "PENDING");
        var ids = adoptionIdsOf(actor);
        return ids.isEmpty() ? 0 : repo.countReturns(ids, "PENDING");
    }
    /** 领养历史（SAR-SYS-0032）：非管理员看到的摘要隐去历任领养人身份。 */
    public Page<HistoryEntry> history(long actor, Long animalId, Long adoptionId, LocalDate from, LocalDate to, int page, int size) {
        var facts = adoptionFacts();
        Instant start = from == null ? null : from.atStartOfDay().toInstant(ZoneOffset.UTC);
        Instant end = to == null ? null : to.plusDays(1).atStartOfDay().toInstant(ZoneOffset.UTC);
        long animalFilter = animalId == null ? 0 : animalId;
        var items = facts.history(animalFilter, adoptionId, start, end, (page - 1) * size, size);
        var roles = current.load(actor).roles();
        boolean admin = roles.contains("ADOPTION_ADMIN");
        var visible = items.stream().map(value -> new HistoryEntry(value.id(), value.animalId(), value.animalName(),
            admin || value.userId() == actor ? value.adopterNickname() : null, value.effectiveAt(), value.endedAt(),
            admin || value.userId() == actor ? value.endReason() : null)).toList();
        return new Page<>(visible, facts.countHistory(animalFilter, adoptionId, start, end), page, size);
    }
    public ReturnCase find(long id) { return repo.returnCase(id, false); }
    public boolean mayRead(long actor, ReturnCase value) {
        if (value == null) return false;
        var roles = current.load(actor).roles();
        if (roles.contains("ADOPTION_ADMIN") || roles.contains("SYSTEM_ADMIN")) return true;
        Adoption adoption = adoptionOrNull(value.adoptionId());
        return adoption != null && adoption.userId() == actor;
    }
    /** 读路径先问每个已接入的实现，第一个找到的为准：测试替身与真实实现并存时不会取错。 */
    private Adoption adoptionOrNull(long adoptionId) {
        for (AdoptionFacts facts : adoptions) {
            Adoption adoption = facts.find(adoptionId);
            if (adoption != null) return adoption;
        }
        return null;
    }
    private Adoption adoptionRequired(long adoptionId) {
        Adoption adoption = adoptionOrNull(adoptionId);
        if (adoption == null) throw new BusinessException(HttpStatus.NOT_FOUND, "ADOPTION_NOT_FOUND", "领养关系不存在");
        return adoption;
    }
    private List<Long> adoptionIdsOf(long actor) {
        for (AdoptionFacts facts : adoptions) {
            List<Long> ids = facts.idsOf(actor);
            if (ids != null) return ids;
        }
        if (!adoptions.isEmpty()) return List.of();
        throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "ADOPTION_UNAVAILABLE", "领养模块尚未接入，暂不能办理退养");
    }
    private AdoptionFacts adoptionFacts() {
        if (adoptions.isEmpty()) throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "ADOPTION_UNAVAILABLE", "领养模块尚未接入，暂不能办理退养");
        return adoptions.get(0);
    }
    private AnimalCareFacts careFacts() {
        var provider = care.getIfAvailable();
        if (provider == null) throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "ANIMALCARE_UNAVAILABLE", "动物照护模块尚未接入，暂不能安排接回后的照护人");
        return provider;
    }
}
