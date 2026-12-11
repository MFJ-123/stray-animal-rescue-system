package cn.edu.sar.domain.animalcare;

import cn.edu.sar.domain.followup.AnimalCareFacts;
import cn.edu.sar.common.api.BusinessException;
import cn.edu.sar.common.api.Versions;
import cn.edu.sar.common.command.IdempotencyService;
import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.common.security.ObjectAuthorization;
import cn.edu.sar.domain.access.AccessModels.Account;
import cn.edu.sar.domain.access.AccessService;
import cn.edu.sar.domain.animalcare.AnimalCarePorts.AdoptionModulePort;
import cn.edu.sar.domain.animalcare.AnimalCarePorts.FollowUpModulePort;
import cn.edu.sar.domain.animalcare.AnimalCarePorts.TaskModulePort;
import cn.edu.sar.domain.animalcare.AnimalModels.*;
import cn.edu.sar.domain.operations.AuditWriter;
import cn.edu.sar.domain.operations.OutboxService;
import cn.edu.sar.persistence.animalcare.AnimalRepository;
import cn.edu.sar.persistence.animalcare.AttachmentRepository;
import java.time.*;
import java.util.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** C4 动物档案与照护。所有写入在同一事务内完成业务、审计与待投递事件。 */
@Service
public class AnimalCareService implements AnimalCareFacts {
    private static final ZoneId ZONE = ZoneId.of("Asia/Shanghai");
    private static final Set<String> STATES = Set.of("CARE", "AVAILABLE", "RESERVED", "ADOPTED", "PAUSED", "ARCHIVED");
    private final AnimalRepository animals;
    private final AttachmentRepository attachments;
    private final AttachmentService files;
    private final ObjectAuthorization objects;
    private final IdempotencyService commands;
    private final AuditWriter audits;
    private final OutboxService events;
    private final AccessService access;
    private final CurrentAccess current;
    private final TaskModulePort tasks;
    private final AdoptionModulePort adoption;
    private final FollowUpModulePort followUp;
    private final Clock clock;
    public AnimalCareService(AnimalRepository animals, AttachmentRepository attachments, AttachmentService files,
                             ObjectAuthorization objects, IdempotencyService commands, AuditWriter audits,
                             OutboxService events, AccessService access, CurrentAccess current,
                             Optional<TaskModulePort> tasks, Optional<AdoptionModulePort> adoption,
                             Optional<FollowUpModulePort> followUp, Clock clock) {
        this.animals = animals; this.attachments = attachments; this.files = files; this.objects = objects;
        this.commands = commands; this.audits = audits; this.events = events; this.access = access;
        this.current = current;
        this.tasks = tasks.orElseGet(AnimalCarePorts::unavailableTasks);
        this.adoption = adoption.orElseGet(AnimalCarePorts::unavailableAdoption);
        this.followUp = followUp.orElseGet(AnimalCarePorts::unavailableFollowUp);
        this.clock = clock;
    }

    public record CreateResult(String animalId, String code, String state, long version, String taskId) {
        public CreateResult(String animalId, String code, String state, long version) {
            this(animalId, code, state, version, null);
        }
    }
    public record LinkResult(String animalId, String taskId) {}
    public record CareLogResult(String logId, String createdAt) {}
    public record TransferResult(String transferId, String state, long version, String fromConfirmedAt,
                                 String toConfirmedAt, String keeperId, String blocker) {}
    public record PublicationResult(long termsVersion, String state, long version) {}
    public record PublicationChangeResult(String state, boolean releasedReservation, long version) {}
    public record DeathReportResult(String reportId, String conclusion, long version) {}
    public record DeathReviewResult(boolean deathConfirmed, List<Blocker> blockers, long version) {}
    public record ArchiveResult(String state, String archivedAt, String reason) {}
    public record PhotoResult(List<Attachment> photos) {}

    public List<AnimalType> types() { return animals.types(); }

    public List<KeeperOption> eligibleKeepers(long actor) {
        access.requireRole(actor, "RESCUE_ADMIN");
        return animals.eligibleKeepers();
    }

    // ---------- 0019 动物档案建立 ----------
    public CreateResult create(long actor, Long typeId, String name, String sex, LocalDate birthDate,
                               String ageEstimate, String traits, String source, Long taskId, Long keeperId,
                               List<String> attachmentIds, String requestKey) {
        return create(actor, typeId, name, sex, birthDate, ageEstimate, traits, source, taskId, keeperId,
            attachmentIds, null, requestKey);
    }

    public CreateResult create(long actor, Long typeId, String name, String sex, LocalDate birthDate,
                               String ageEstimate, String traits, String source, Long taskId, Long keeperId,
                               List<String> attachmentIds, String region, String requestKey) {
        List<Long> photos = files.parseIds(attachmentIds);
        String cleanRegion = optional(region, 32, "公开区域");
        var payload = new LinkedHashMap<String, Object>();
        payload.put("typeId", typeId); payload.put("name", name == null ? "" : name); payload.put("sex", sex);
        payload.put("birthDate", birthDate == null ? "" : birthDate.toString());
        payload.put("ageEstimate", ageEstimate == null ? "" : ageEstimate);
        payload.put("traits", traits == null ? "" : traits);
        payload.put("source", source); payload.put("taskId", taskId); payload.put("keeperId", keeperId);
        payload.put("attachmentIds", attachmentIds);
        if (!cleanRegion.isBlank()) payload.put("region", cleanRegion);
        return commands.execute(actor, "ANIMAL.CREATE.V1", requestKey, payload, CreateResult.class,
            () -> access.requireRole(actor, "RESCUE_ADMIN"),
            () -> doCreate(actor, typeId, name, sex, birthDate, ageEstimate, traits, source, taskId, keeperId, photos, cleanRegion));
    }

    @Transactional
    protected CreateResult doCreate(long actor, Long typeId, String name, String sex, LocalDate birthDate,
                                    String ageEstimate, String traits, String source, Long taskId, Long keeperId,
                                    List<Long> photos, String region) {
        access.requireRole(actor, "RESCUE_ADMIN");
        if (typeId == null || animals.type(typeId) == null) throw invalid("请选择有效的动物类型");
        if (photos.size() < 1 || photos.size() > AttachmentService.MAX_PHOTOS) throw invalid("建档需要 1 至 6 张照片");
        if (taskId != null && !tasks.available()) throw moduleUnavailable("救助任务");
        String cleanName = optional(name, 80, "档案称呼");
        if (cleanName.isBlank()) cleanName = "待命名";
        String cleanSource = text(source, 2, 200, "来源");
        String cleanTraits = text(traits, 2, 500, "外观与观察");
        String cleanAge = optional(ageEstimate, 80, "估计年龄");
        String cleanSex = sex == null || sex.isBlank() ? "UNKNOWN" : sex;
        if (!Set.of("MALE", "FEMALE", "UNKNOWN").contains(cleanSex)) throw invalid("性别只能填写公、母或未知");
        if (birthDate != null && birthDate.isAfter(LocalDate.now(clock.withZone(ZONE)))) throw invalid("出生日期不能晚于今天");
        if (keeperId == null) throw invalid("请指定当前照护责任人");
        requireKeeper(keeperId);
        Instant now = clock.instant();
        long id = animals.insertAnimal(typeId, keeperId, cleanName, cleanSex, birthDate, cleanAge, cleanTraits, cleanSource, now);
        if (!region.isBlank()) animals.setPublicRegion(id, region);
        files.bind(actor, photos, "ANIMAL", id);
        long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "ANIMAL", id, "ANIMAL_CREATED",
            "", "CARE", "救助管理员建立动物档案", requestId()));
        events.append("ANIMAL:" + id + ":CREATED:V1", "ANIMAL_CREATED", "ANIMAL", id,
            Map.of("actorId", Long.toString(actor), "animalId", Long.toString(id), "auditId", Long.toString(audit), "status", "CARE"));
        if (taskId != null) {
            tasks.link(taskId, id);
            long linkAudit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "ANIMAL", id,
                "ANIMAL_TASK_LINKED", "", "TASK:" + taskId, "建档时关联救助任务", requestId()));
            events.append("ANIMAL:" + id + ":TASK_LINKED:T" + taskId, "ANIMAL_TASK_LINKED", "ANIMAL", id,
                Map.of("actorId", Long.toString(actor), "animalId", Long.toString(id),
                    "taskId", Long.toString(taskId), "auditId", Long.toString(linkAudit)));
        }
        return new CreateResult(Long.toString(id), AnimalRepository.code(id), "CARE", 0,
            taskId == null ? null : Long.toString(taskId));
    }

    public LinkResult linkTask(long actor, long taskId, long animalId, long expectedVersion, String requestKey) {
        return commands.execute(actor, "ANIMAL.LINK_TASK.V1", requestKey,
            Map.of("taskId", taskId, "animalId", animalId, "expectedVersion", expectedVersion), LinkResult.class,
            () -> access.requireRole(actor, "RESCUE_ADMIN"),
            () -> {
                access.requireRole(actor, "RESCUE_ADMIN");
                if (!tasks.available()) throw moduleUnavailable("救助任务");
                Animal animal = locked(animalId);
                if (animal.state().equals("ARCHIVED")) throw conflict("ANIMAL_ARCHIVED", "已归档动物不能再关联任务");
                if (animal.deathConfirmed()) throw conflict("ANIMAL_DEATH_CONFIRMED", "已确认死亡的动物不能再关联任务");
                Versions.require(expectedVersion, animal.version());
                tasks.link(taskId, animalId);
                long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "ANIMAL", animalId,
                    "ANIMAL_TASK_LINKED", "", "TASK:" + taskId, "关联救助任务", requestId()));
                events.append("ANIMAL:" + animalId + ":TASK_LINKED:T" + taskId, "ANIMAL_TASK_LINKED", "ANIMAL", animalId,
                    Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId),
                        "taskId", Long.toString(taskId), "auditId", Long.toString(audit)));
                return new LinkResult(Long.toString(animalId), Long.toString(taskId));
            });
    }

    // ---------- 0020 照护与就诊记录 ----------
    public CareLogResult addCareLog(long actor, long animalId, LocalDate date, String kind, String detail,
                                    String source, String replacesId, List<String> attachmentIds, String requestKey) {
        List<Long> ids = files.parseIds(attachmentIds);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("animalId", animalId); payload.put("date", date.toString()); payload.put("kind", kind);
        payload.put("detail", detail); payload.put("source", source == null ? "" : source);
        payload.put("replacesId", replacesId == null ? "" : replacesId); payload.put("attachmentIds", attachmentIds);
        return commands.execute(actor, "ANIMAL.CARE_LOG.V1", requestKey, payload, CareLogResult.class,
            () -> objects.require(actor, "ANIMAL", Long.toString(animalId), "CARE"),
            () -> doAddCareLog(actor, animalId, date, kind, detail, source, replacesId, ids));
    }

    @Transactional
    protected CareLogResult doAddCareLog(long actor, long animalId, LocalDate date, String kind, String detail,
                                         String source, String replacesId, List<Long> ids) {
        objects.require(actor, "ANIMAL", Long.toString(animalId), "CARE");
        Animal animal = locked(animalId);
        if (animal.deathConfirmed()) throw conflict("ANIMAL_DEATH_CONFIRMED", "动物已确认死亡，不能再追加照护记录");
        if (animal.state().equals("ARCHIVED")) throw conflict("ANIMAL_ARCHIVED", "已归档动物不能再追加记录");
        if (date == null || date.isAfter(LocalDate.now(clock.withZone(ZONE)))) throw invalid("记录日期不能晚于今天");
        if (date.isBefore(LocalDate.of(2000, 1, 1))) throw invalid("记录日期过早，请核对");
        if (!Set.of("CARE", "VISIT").contains(kind)) throw invalid("记录类型只能是照护观察或就诊摘要");
        String cleanDetail = text(detail, 5, 500, "记录内容");
        String cleanSource = optional(source, 500, "资料来源");
        if (kind.equals("VISIT") && cleanSource.length() < 2) throw invalid("就诊摘要必须注明资料来源");
        if (ids.size() > AttachmentService.MAX_PHOTOS) throw invalid("最多附加 6 张图片");
        Long replaced = null;
        if (replacesId != null && !replacesId.isBlank()) {
            long id;
            try { id = Long.parseLong(replacesId); } catch (NumberFormatException invalid) { throw invalid("被更正记录编号不正确"); }
            CareLog original = animals.careLog(id, true);
            if (original == null || !original.animalId().equals(Long.toString(animalId))) throw invalid("被更正记录不属于该动物");
            replaced = id;
        }
        Instant now = clock.instant();
        long id = animals.insertCareLog(animalId, actor, date.toString(), kind, cleanDetail, cleanSource, replaced, now);
        if (!ids.isEmpty()) files.bind(actor, ids, "CARE_LOG", id);
        long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "CARE_LOG", id, "CARE_LOG_ADDED",
            "", kind, kind.equals("VISIT") ? "追加既有就诊凭据摘要" : "追加照护观察", requestId()));
        events.append("CARE_LOG:" + id + ":ADDED:V1", "CARE_LOG_ADDED", "CARE_LOG", id,
            Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId), "auditId", Long.toString(audit)));
        return new CareLogResult(Long.toString(id), iso(now));
    }

    // ---------- 0021 照护交接 ----------
    public TransferResult createTransfer(long actor, long animalId, Long toId, String requestKey) {
        if (toId == null) throw invalid("请选择接收照护人");
        return commands.execute(actor, "CARE_TRANSFER.CREATE.V1", requestKey,
            Map.of("animalId", animalId, "toId", toId), TransferResult.class,
            () -> access.requireRole(actor, "RESCUE_ADMIN"),
            () -> {
                access.requireRole(actor, "RESCUE_ADMIN");
                if (toId == null) throw invalid("请选择接收照护人");
                requireKeeper(toId);
                Animal animal = locked(animalId);
                if (animal.deathConfirmed()) throw conflict("ANIMAL_DEATH_CONFIRMED", "动物已确认死亡，不能发起照护交接");
                if (animal.state().equals("ADOPTED") || animal.state().equals("ARCHIVED"))
                    throw conflict("ANIMAL_STATE_INVALID", "已领养或已归档动物不能发起照护交接");
                if (animal.state().equals("RESERVED")) throw conflict("ANIMAL_RESERVED", "动物处于预留状态，请先由领养模块处理预留");
                if (animal.keeperId() == null) throw conflict("KEEPER_MISSING", "当前没有照护责任人");
                if (animal.keeperId().equals(toId)) throw invalid("接收人不能与当前照护人相同");
                if (animals.openTransfer(animalId).isPresent()) throw conflict("TRANSFER_EXISTS", "该动物已有未完成的照护交接");
                Instant now = clock.instant();
                long id = animals.insertTransfer(animalId, animal.keeperId(), toId, now);
                long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "CARE_TRANSFER", id, "CARE_TRANSFER_CREATED",
                    "", "PENDING:FROM " + animal.keeperId() + ":TO " + toId, "救助管理员发起照护交接", requestId()));
                events.append("CARE_TRANSFER:" + id + ":CREATED:V1", "CARE_TRANSFER_CREATED", "CARE_TRANSFER", id,
                    Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId),
                        "fromId", Long.toString(animal.keeperId()), "toId", Long.toString(toId),
                        "auditId", Long.toString(audit), "status", "PENDING"));
                return view(animals.transfer(id, false), null);
            });
    }

    public TransferResult confirmTransfer(long actor, long transferId, long expectedVersion, String requestKey) {
        return commands.execute(actor, "CARE_TRANSFER.CONFIRM.V1", requestKey,
            Map.of("transferId", transferId, "expectedVersion", expectedVersion), TransferResult.class,
            () -> requireTransferParty(actor, transferId),
            () -> doConfirm(actor, transferId, expectedVersion));
    }

    @Transactional
    protected TransferResult doConfirm(long actor, long transferId, long expectedVersion) {
        CareTransfer snapshot = animals.transfer(transferId, false);
        if (snapshot == null) throw new BusinessException(HttpStatus.NOT_FOUND, "TRANSFER_NOT_FOUND", "照护交接单不存在");
        boolean fromActor = snapshot.fromId().equals(Long.toString(actor));
        boolean toActor = snapshot.toId().equals(Long.toString(actor));
        if (!fromActor && !toActor) throw new BusinessException(HttpStatus.FORBIDDEN, "OBJECT_FORBIDDEN", "只有交接双方可以确认");
        // 接收人资格在锁动物之前核对，避免持锁等待账户行。
        boolean completes = (snapshot.fromAt() != null || fromActor) && (snapshot.toAt() != null || toActor);
        if (completes) requireKeeper(Long.parseLong(snapshot.toId()));
        // 先锁动物再锁交接单，与发起交接保持同一加锁顺序，避免互相等待。
        Animal animal = locked(Long.parseLong(snapshot.animalId()));
        CareTransfer transfer = animals.transfer(transferId, true);
        if (!transfer.state().equals("PENDING")) throw conflict("TRANSFER_CLOSED", "该交接单已结束");
        boolean from = transfer.fromId().equals(Long.toString(actor));
        boolean to = transfer.toId().equals(Long.toString(actor));
        if (!from && !to) throw new BusinessException(HttpStatus.FORBIDDEN, "OBJECT_FORBIDDEN", "只有交接双方可以确认");
        Versions.require(expectedVersion, transfer.version());
        if (animal.deathConfirmed()) throw conflict("ANIMAL_DEATH_CONFIRMED", "动物已确认死亡，不能完成照护交接");
        Instant now = clock.instant();
        boolean alreadyFrom = transfer.fromAt() != null;
        boolean alreadyTo = transfer.toAt() != null;
        if (from && !alreadyFrom) { animals.confirmFrom(transferId, now); alreadyFrom = true; }
        if (to && !alreadyTo) { animals.confirmTo(transferId, now); alreadyTo = true; }
        if (alreadyFrom && alreadyTo) {
            animals.finishTransfer(transferId, now);
            animals.updateKeeper(animal.id(), Long.parseLong(transfer.toId()), now);
            CareTransfer done = animals.transfer(transferId, false);
            long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "CARE_TRANSFER", transferId,
                "CARE_TRANSFER_CONFIRMED", "PENDING", "CONFIRMED", "双方确认，更新当前照护人", requestId()));
            events.append("CARE_TRANSFER:" + transferId + ":CONFIRMED:V" + done.version(), "CARE_TRANSFER_CONFIRMED",
                "CARE_TRANSFER", transferId, Map.of("actorId", Long.toString(actor), "animalId", transfer.animalId(),
                    "fromId", transfer.fromId(), "toId", transfer.toId(), "auditId", Long.toString(audit), "status", "CONFIRMED"));
            return view(done, null);
        }
        CareTransfer current = animals.transfer(transferId, false);
        audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "CARE_TRANSFER", transferId, "CARE_TRANSFER_SIGNED",
            "PENDING", "PENDING", "单方确认，责任不变", requestId()));
        return view(current, "尚需另一方确认，当前照护人不变");
    }

    public TransferResult cancelTransfer(long actor, long transferId, String reason, long expectedVersion, String requestKey) {
        var payload = Map.of("transferId", transferId, "reason", reason == null ? "" : reason,
            "expectedVersion", expectedVersion);
        return commands.execute(actor, "CARE_TRANSFER.CANCEL.V1", requestKey, payload, TransferResult.class,
            () -> access.requireRole(actor, "RESCUE_ADMIN"),
            () -> doCancel(actor, transferId, reason, expectedVersion));
    }

    @Transactional
    protected TransferResult doCancel(long actor, long transferId, String reason, long expectedVersion) {
        access.requireRole(actor, "RESCUE_ADMIN");
        CareTransfer snapshot = animals.transfer(transferId, false);
        if (snapshot == null) throw new BusinessException(HttpStatus.NOT_FOUND, "TRANSFER_NOT_FOUND", "照护交接单不存在");
        // 与发起、确认保持同一加锁顺序：先动物，后交接单。
        locked(Long.parseLong(snapshot.animalId()));
        CareTransfer transfer = animals.transfer(transferId, true);
        if (!transfer.state().equals("PENDING")) throw conflict("TRANSFER_CLOSED", "该交接单已结束，不能取消");
        Versions.require(expectedVersion, transfer.version());
        String cleanReason = text(reason, 2, 200, "取消原因");
        Instant now = clock.instant();
        animals.cancelTransfer(transferId, cleanReason, now);
        long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "CARE_TRANSFER", transferId,
            "CARE_TRANSFER_CANCELLED", "PENDING", "CANCELLED", cleanReason, requestId()));
        events.append("CARE_TRANSFER:" + transferId + ":CANCELLED:V" + (transfer.version() + 1),
            "CARE_TRANSFER_CANCELLED", "CARE_TRANSFER", transferId,
            Map.of("actorId", Long.toString(actor), "animalId", transfer.animalId(),
                "fromId", transfer.fromId(), "toId", transfer.toId(),
                "auditId", Long.toString(audit), "status", "CANCELLED"));
        return view(animals.transfer(transferId, false), "交接已取消，当前照护人不变");
    }

    // ---------- 0022 领养信息发布 ----------
    public PublicationResult publish(long actor, long animalId, String terms, String traits, String careNotes,
                                     List<String> publicPhotoIds, long expectedVersion, String requestKey) {
        List<Long> photos = files.parseIds(publicPhotoIds);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("animalId", animalId); payload.put("terms", terms); payload.put("traits", traits);
        payload.put("careNotes", careNotes); payload.put("publicPhotoIds", publicPhotoIds);
        payload.put("expectedVersion", expectedVersion);
        return commands.execute(actor, "ANIMAL.PUBLISH.V1", requestKey, payload, PublicationResult.class,
            () -> objects.require(actor, "ANIMAL", Long.toString(animalId), "PUBLISH"),
            () -> doPublish(actor, animalId, terms, traits, careNotes, photos, expectedVersion));
    }

    @Transactional
    protected PublicationResult doPublish(long actor, long animalId, String terms, String traits, String careNotes,
                                          List<Long> photos, long expectedVersion) {
        objects.require(actor, "ANIMAL", Long.toString(animalId), "PUBLISH");
        Animal animal = locked(animalId);
        if (animal.deathConfirmed()) throw conflict("ANIMAL_DEATH_CONFIRMED", "动物已确认死亡，不能发布或恢复");
        if (!Set.of("CARE", "PAUSED").contains(animal.state())) throw conflict("ANIMAL_STATE_INVALID", "只有照护中或暂停发布的动物可以发布");
        Versions.require(expectedVersion, animal.version());
        if (photos.size() < 1 || photos.size() > AttachmentService.MAX_PHOTOS) throw invalid("公开发布需要 1 至 6 张照片");
        String cleanTerms = text(terms, 20, 2000, "领养条件");
        String cleanTraits = text(traits, 5, 500, "性格观察");
        String cleanCare = text(careNotes, 5, 500, "照护说明");
        for (long photo : photos) {
            Attachment attachment = attachments.find(photo, true);
            if (attachment == null || !"ANIMAL".equals(attachment.objectType())
                || !Long.toString(animalId).equals(attachment.objectId()))
                throw invalid("公开照片必须是本动物已上传的图片");
            if (!AttachmentService.IMAGE_TYPES.contains(attachment.mediaType())) throw invalid("公开照片只接受 JPEG 或 PNG");
            files.createPublicCopy(photo);
        }
        Instant now = clock.instant();
        long revision = animals.nextRevision(animalId);
        animals.insertPublication(animalId, revision, cleanTerms, cleanTraits, cleanCare,
            photos.stream().map(String::valueOf).toList(), actor, now);
        animals.updateState(animalId, "AVAILABLE", now);
        long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "ANIMAL", animalId, "ANIMAL_PUBLISHED",
            animal.state(), "AVAILABLE:R" + revision, "领养管理员发布领养信息", requestId()));
        events.append("ANIMAL:" + animalId + ":PUBLISHED:R" + revision, "ANIMAL_PUBLISHED", "ANIMAL", animalId,
            Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId), "version", Long.toString(revision),
                "auditId", Long.toString(audit), "status", "AVAILABLE"));
        return new PublicationResult(revision, "AVAILABLE", animal.version() + 1);
    }

    // ---------- 0023 暂停与恢复展示 ----------
    public PublicationChangeResult changePublication(long actor, long animalId, String action, String reason,
                                                     long expectedVersion, String requestKey) {
        String cleanAction = action == null ? "" : action.toUpperCase(Locale.ROOT);
        var payload = Map.of("animalId", animalId, "action", cleanAction, "reason", reason == null ? "" : reason,
            "expectedVersion", expectedVersion);
        return commands.execute(actor, "ANIMAL.PUBLICATION.V1", requestKey, payload, PublicationChangeResult.class,
            () -> objects.require(actor, "ANIMAL", Long.toString(animalId), "PUBLISH"),
            () -> doChangePublication(actor, animalId, cleanAction, reason, expectedVersion));
    }

    @Transactional
    protected PublicationChangeResult doChangePublication(long actor, long animalId, String action, String reason, long expectedVersion) {
        objects.require(actor, "ANIMAL", Long.toString(animalId), "PUBLISH");
        Animal animal = locked(animalId);
        if (animal.deathConfirmed()) throw conflict("ANIMAL_DEATH_CONFIRMED", "动物已确认死亡，不能发布或恢复");
        Versions.require(expectedVersion, animal.version());
        String beforeState = animal.state();
        String cleanReason = text(reason, 5, 200, "操作原因");
        boolean released = false;
        if (action.equals("PAUSE")) {
            if (animal.state().equals("RESERVED")) {
                adoption.releaseReservation(animalId, cleanReason);
                released = true;
                animal = locked(animalId);
            }
            if (!animal.state().equals("AVAILABLE")) throw conflict("ANIMAL_STATE_INVALID", "只有可申请状态的动物可以直接暂停展示");
            animals.updateState(animalId, "PAUSED", clock.instant());
        } else if (action.equals("RESUME")) {
            if (!animal.state().equals("PAUSED")) throw conflict("ANIMAL_STATE_INVALID", "只有暂停发布的动物可以恢复");
            if (animals.publication(animalId) == null) throw conflict("PUBLICATION_MISSING", "缺少领养条件版本，不能恢复展示");
            animals.updateState(animalId, "AVAILABLE", clock.instant());
        } else {
            throw invalid("操作只能是暂停或恢复");
        }
        long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "ANIMAL", animalId,
            action.equals("PAUSE") ? "ANIMAL_PUBLICATION_PAUSED" : "ANIMAL_PUBLICATION_RESUMED",
            beforeState, action.equals("PAUSE") ? "PAUSED" : "AVAILABLE", cleanReason, requestId()));
        events.append("ANIMAL:" + animalId + ":PUBLICATION:" + action + ":V" + (animal.version() + 1),
            "ANIMAL_PUBLICATION_CHANGED", "ANIMAL", animalId,
            Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId), "auditId", Long.toString(audit),
                "status", action.equals("PAUSE") ? "PAUSED" : "AVAILABLE"));
        Animal latest = animals.find(animalId, false);
        return new PublicationChangeResult(latest.state(), released, latest.version());
    }
    // ---------- 0024 死亡核实与归档 ----------
    public DeathReportResult reportDeath(long actor, long animalId, Instant occurredAt, String fact,
                                         List<String> attachmentIds, String requestKey) {
        List<Long> ids = files.parseIds(attachmentIds);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("animalId", animalId);
        payload.put("occurredAt", occurredAt == null ? "" : occurredAt.toString());
        payload.put("fact", fact); payload.put("attachmentIds", attachmentIds);
        return commands.execute(actor, "ANIMAL.DEATH_REPORT.V1", requestKey, payload, DeathReportResult.class,
            () -> objects.require(actor, "ANIMAL", Long.toString(animalId), "DEATH_REPORT"),
            () -> doReportDeath(actor, animalId, occurredAt, fact, ids));
    }

    @Transactional
    protected DeathReportResult doReportDeath(long actor, long animalId, Instant occurredAt, String fact, List<Long> ids) {
        objects.require(actor, "ANIMAL", Long.toString(animalId), "DEATH_REPORT");
        Animal animal = locked(animalId);
        if (animal.deathConfirmed()) throw conflict("ANIMAL_DEATH_CONFIRMED", "该动物已确认死亡");
        if (animal.state().equals("ARCHIVED")) throw conflict("ANIMAL_ARCHIVED", "已归档动物不能再报告死亡");
        if (occurredAt == null || occurredAt.isAfter(clock.instant().plusSeconds(300))) throw invalid("死亡发生时间不能晚于当前时间");
        String cleanFact = text(fact, 10, 500, "事实说明");
        if (ids.size() > 4) throw invalid("死亡报告最多附加 4 个依据附件");
        Instant now = clock.instant();
        long id = animals.insertDeathReport(animalId, actor, occurredAt, cleanFact, now);
        if (!ids.isEmpty()) files.bind(actor, ids, "DEATH_REPORT", id);
        animals.markDeathPending(animalId, true, now);
        long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "DEATH_REPORT", id, "DEATH_REPORTED",
            "", "PENDING", "登记死亡报告，等待核实", requestId()));
        events.append("DEATH_REPORT:" + id + ":REPORTED:V1", "ANIMAL_DEATH_REPORTED", "DEATH_REPORT", id,
            Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId), "reportId", Long.toString(id),
                "auditId", Long.toString(audit), "status", "PENDING"));
        return new DeathReportResult(Long.toString(id), "PENDING", animal.version());
    }

    public DeathReviewResult reviewDeath(long actor, long animalId, Long reportId, String decision, String basis,
                                         List<String> attachmentIds, long expectedVersion, String requestKey) {
        List<Long> ids = files.parseIds(attachmentIds);
        var payload = new LinkedHashMap<String, Object>();
        payload.put("animalId", animalId); payload.put("reportId", reportId); payload.put("decision", decision);
        payload.put("basis", basis); payload.put("attachmentIds", attachmentIds); payload.put("expectedVersion", expectedVersion);
        return commands.execute(actor, "ANIMAL.DEATH_REVIEW.V1", requestKey, payload, DeathReviewResult.class,
            () -> objects.require(actor, "ANIMAL", Long.toString(animalId), "DEATH_REVIEW"),
            () -> doReviewDeath(actor, animalId, reportId, decision, basis, ids, expectedVersion));
    }

    @Transactional
    protected DeathReviewResult doReviewDeath(long actor, long animalId, Long reportId, String decision, String basis,
                                              List<Long> ids, long expectedVersion) {
        objects.require(actor, "ANIMAL", Long.toString(animalId), "DEATH_REVIEW");
        Animal animal = locked(animalId);
        Versions.require(expectedVersion, animal.version());
        if (reportId == null) throw invalid("请选择要核实的死亡报告");
        DeathReport report = animals.deathReport(reportId, true);
        if (report == null || !report.animalId().equals(Long.toString(animalId))) throw invalid("死亡报告不属于该动物");
        if (!report.conclusion().equals("PENDING")) throw conflict("DEATH_REPORT_REVIEWED", "该报告已核实");
        String cleanBasis = text(basis, 10, 500, "核实依据");
        boolean confirmed = "CONFIRMED".equals(decision);
        if (!confirmed && !"REJECTED".equals(decision)) throw invalid("核实结论只能为成立或不成立");
        Instant now = clock.instant();
        animals.reviewDeath(reportId, confirmed ? "CONFIRMED" : "REJECTED", cleanBasis, actor, now);
        if (ids.size() > 4) throw invalid("核实最多附加 4 个依据附件");
        if (!ids.isEmpty()) files.bind(actor, ids, "DEATH_REPORT", reportId);
        if (!confirmed) {
            if (animals.openDeathReports(animalId) == 0) animals.markDeathPending(animalId, false, now);
            long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "DEATH_REPORT", reportId,
                "DEATH_REVIEW_REJECTED", "PENDING", "REJECTED", "死亡报告核实不成立", requestId()));
            events.append("DEATH_REPORT:" + reportId + ":REJECTED:V1", "ANIMAL_DEATH_REJECTED", "DEATH_REPORT", reportId,
                Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId), "auditId", Long.toString(audit),
                    "decision", "REJECTED"));
            return new DeathReviewResult(false, List.of(), animal.version());
        }
        animals.confirmDeath(animalId, now);
        cancelOpenTransferOnDeath(actor, animalId, now);
        List<Blocker> blockers = new ArrayList<>();
        if (animal.state().equals("ADOPTED")) {
            if (adoption.available()) {
                adoption.endAdoptionOnDeath(animalId, "DEATH_CONFIRMED");
            } else blockers.add(new Blocker("MODULE", "ADOPTION", "领养模块尚未接入，无法结束当前领养"));
        }
        blockers.addAll(blockers(animalId));
        long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "ANIMAL", animalId,
            "ANIMAL_DEATH_CONFIRMED", animal.state(), "DEATH_CONFIRMED", cleanBasis, requestId()));
        events.append("ANIMAL:" + animalId + ":DEATH_CONFIRMED:V1", "ANIMAL_DEATH_CONFIRMED", "ANIMAL", animalId,
            Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId), "reportId", Long.toString(reportId),
                "auditId", Long.toString(audit), "decision", "CONFIRMED"));
        Animal latest = animals.find(animalId, false);
        return new DeathReviewResult(true, List.copyOf(blockers), latest.version());
    }

    public ArchiveResult archive(long actor, long animalId, String reason, long expectedVersion, String requestKey) {
        return commands.execute(actor, "ANIMAL.ARCHIVE.V1", requestKey,
            Map.of("animalId", animalId, "reason", reason == null ? "" : reason, "expectedVersion", expectedVersion),
            ArchiveResult.class,
            () -> objects.require(actor, "ANIMAL", Long.toString(animalId), "ARCHIVE"),
            () -> doArchive(actor, animalId, reason, expectedVersion));
    }

    @Transactional
    protected ArchiveResult doArchive(long actor, long animalId, String reason, long expectedVersion) {
        objects.require(actor, "ANIMAL", Long.toString(animalId), "ARCHIVE");
        Animal snapshot = found(animalId);
        if (snapshot.state().equals("ARCHIVED")) throw conflict("ANIMAL_ARCHIVED", "该动物已经归档");
        Versions.require(expectedVersion, snapshot.version());
        String cleanReason = text(reason, 5, 200, "归档原因");
        // 先在不持锁的情况下汇总跨模块未结业务，避免长时间持有动物行锁。
        List<Blocker> blockers = blockers(animalId);
        if (!blockers.isEmpty()) throw new BusinessException(HttpStatus.CONFLICT, "ARCHIVE_BLOCKED",
            "仍有未结业务，暂不能归档", Map.of("blockers", blockers));
        Animal animal = locked(animalId);
        Versions.require(expectedVersion, animal.version());
        if (animal.state().equals("ARCHIVED")) throw conflict("ANIMAL_ARCHIVED", "该动物已经归档");
        if (animal.deathPending()) throw conflict("DEATH_REVIEW_PENDING", "存在待核实的死亡报告，不能归档");
        if (!animal.deathConfirmed()) {
            if (animal.state().equals("ADOPTED")) throw conflict("ANIMAL_ADOPTED", "已领养动物不按一般归档处理");
            if (animal.state().equals("AVAILABLE") || animal.state().equals("RESERVED"))
                throw conflict("PUBLICATION_ACTIVE", "请先暂停领养展示并解除预留，再办理归档");
            if (!animal.state().equals("CARE") && !animal.state().equals("PAUSED"))
                throw conflict("ANIMAL_STATE_INVALID", "当前状态不能归档");
        }
        Instant now = clock.instant();
        animals.archive(animalId, cleanReason, now);
        long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "ANIMAL", animalId, "ANIMAL_ARCHIVED",
            animal.state(), animal.deathConfirmed() ? "ARCHIVED:DEATH" : "ARCHIVED", cleanReason, requestId()));
        events.append("ANIMAL:" + animalId + ":ARCHIVED:V1", "ANIMAL_ARCHIVED", "ANIMAL", animalId,
            Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId), "auditId", Long.toString(audit),
                "reasonCode", animal.deathConfirmed() ? "DEATH" : "TRANSFER_OUT", "status", "ARCHIVED"));
        return new ArchiveResult("ARCHIVED", iso(now), cleanReason);
    }

    // ---------- 查询 ----------
    public Map<String, Object> detail(long actor, long animalId) {
        Animal animal = found(animalId);
        return objects.project(actor, "ANIMAL", Long.toString(animalId), dto(animal));
    }

    public Map<String, Object> publicDetail(long animalId) {
        Animal animal = found(animalId);
        return objects.projectPublic("ANIMAL", Long.toString(animalId), dto(animal));
    }

    public Page<Map<String, Object>> list(long actor, String state, Long typeId, String keyword, int page, int size,
                                          boolean includeArchived) {
        var roles = current.load(actor).roles();
        boolean fullList = roles.contains("RESCUE_ADMIN") || roles.contains("ADOPTION_ADMIN");
        Long keeper = fullList ? null : Long.valueOf(actor);
        return page(state, typeId, keyword, keeper, page, size, includeArchived);
    }

    public Page<Map<String, Object>> publicList(Long typeId, String keyword, int page, int size) {
        return publicList(typeId, keyword, null, null, "PUBLISHED", page, size);
    }

    public Page<Map<String, Object>> publicList(Long typeId, String keyword, String region, String state, String sort,
                                                int page, int size) {
        if (typeId != null && animals.type(typeId) == null) throw invalid("动物类型不存在");
        String clean = keyword == null ? "" : keyword.strip();
        int safeSize = Math.min(Math.max(size, 1), 50), safePage = Math.max(page, 1);
        String cleanRegion = optional(region, 32, "公开区域");
        var items = animals.publicList(typeId, clean, cleanRegion, state, sort, (safePage - 1) * safeSize, safeSize)
            .stream().map(this::publicSummary).toList();
        long total = animals.publicCount(typeId, clean, cleanRegion, state);
        return new Page<>(items, total, safePage, safeSize);
    }

    private Page<Map<String, Object>> page(String state, Long typeId, String keyword, Long keeper, int page, int size,
                                           boolean includeArchived) {
        String cleanState = state == null ? "" : state.strip().toUpperCase(Locale.ROOT);
        if (!cleanState.isEmpty() && !STATES.contains(cleanState)) throw invalid("状态筛选值不正确");
        String cleanKeyword = keyword == null ? "" : keyword.strip();
        int safeSize = Math.min(Math.max(size, 1), 50), safePage = Math.max(page, 1);
        var rows = animals.list(cleanState.isEmpty() ? null : cleanState, typeId, cleanKeyword, keeper,
            (safePage - 1) * safeSize, safeSize, includeArchived);
        long total = animals.count(cleanState.isEmpty() ? null : cleanState, typeId, cleanKeyword, keeper, includeArchived);
        return new Page<>(rows.stream().map(this::summary).toList(), total, safePage, safeSize);
    }

    public List<CareLog> careLogs(long actor, long animalId) {
        objects.require(actor, "ANIMAL", Long.toString(animalId), "READ");
        return animals.careLogs(animalId);
    }

    public List<CareTransfer> myPendingTransfers(long actor) {
        return animals.pendingTransfersFor(actor);
    }

    public List<CareTransfer> transfers(long actor, long animalId) {
        objects.require(actor, "ANIMAL", Long.toString(animalId), "READ");
        Instant now = clock.instant();
        return animals.transfers(animalId).stream().map(item -> new CareTransfer(item.id(), item.animalId(), item.fromId(),
            item.fromName(), item.toId(), item.toName(), item.state(), item.fromAt(), item.toAt(), item.reason(), item.version(),
            item.createdAt(), item.state().equals("PENDING") && item.createdAt().isBefore(now.minusSeconds(48 * 3600)))).toList();
    }

    public List<DeathReport> deathReports(long actor, long animalId) {
        objects.require(actor, "ANIMAL", Long.toString(animalId), "READ");
        return animals.deathReports(animalId);
    }

    public List<Attachment> photos(long actor, long animalId) {
        objects.require(actor, "ANIMAL", Long.toString(animalId), "READ");
        return attachments.byObject("ANIMAL", animalId);
    }

    /** 归档前展示未结业务；与归档使用同一套判定，避免前后不一致。 */
    public List<Blocker> blockersOf(long actor, long animalId) {
        objects.require(actor, "ANIMAL", Long.toString(animalId), "ARCHIVE");
        found(animalId);
        return List.copyOf(blockers(animalId));
    }

    public PhotoResult addPhotos(long actor, long animalId, List<String> photoIds, String requestKey) {
        List<Long> ids = files.parseIds(photoIds);
        return commands.execute(actor, "ANIMAL.ADD_PHOTOS.V1", requestKey,
            Map.of("animalId", animalId, "photoIds", photoIds), PhotoResult.class,
            () -> objects.require(actor, "ANIMAL", Long.toString(animalId), "MANAGE"),
            () -> {
                objects.require(actor, "ANIMAL", Long.toString(animalId), "MANAGE");
                Animal animal = locked(animalId);
                if (animal.state().equals("ARCHIVED")) throw conflict("ANIMAL_ARCHIVED", "已归档动物不能再补充照片");
                int existing = attachments.byObject("ANIMAL", animalId).size();
                if (ids.isEmpty() || existing + ids.size() > AttachmentService.MAX_PHOTOS) throw invalid("照片总数不能超过 6 张");
                files.bind(actor, ids, "ANIMAL", animalId);
                return new PhotoResult(attachments.byObject("ANIMAL", animalId));
            });
    }

    // ---------- 跨模块服务 ----------
    /**
     * D 在提交申请、审核通过、交接确认前调用。只读校验，不开启事务、不锁行。
     * 预留在谁名下由 D 结合自己的申请记录判断，这里只判断动物本身是否可领养。
     */
    public void requireAdoptable(long animalId) {
        Animal animal = found(animalId);
        if (animal.deathConfirmed()) throw conflict("ANIMAL_DEATH_CONFIRMED", "动物已确认死亡，不能领养");
        // 审核通过、交接确认时动物已是 RESERVED；预留在谁名下由 D 结合申请记录判断。
        if (!Set.of("AVAILABLE", "RESERVED").contains(animal.state()))
            throw conflict("ANIMAL_NOT_ADOPTABLE", "动物当前不在可领养状态");
        boolean pendingTransfer = animals.transfers(animalId).stream()
            .anyMatch(item -> item.state().equals("PENDING"));
        if (pendingTransfer) throw conflict("CARE_TRANSFER_OPEN", "存在未完成的照护交接");
        if (animals.publication(animalId) == null)
            throw conflict("PUBLICATION_MISSING", "动物尚未发布领养条件");
    }

    public Publication latestPublication(long animalId) {
        return animals.publication(animalId);
    }

    /** D 读取当前领养条件版本。只读，不加锁；没有有效发布版本时视为不可交接。 */
    public long currentConditionVersion(long animalId) {
        Animal animal = found(animalId);
        if (animal.deathConfirmed()) throw conflict("ANIMAL_DEATH_CONFIRMED", "动物已确认死亡，不能领养");
        if (!Set.of("AVAILABLE", "RESERVED").contains(animal.state()))
            throw conflict("ANIMAL_NOT_ADOPTABLE", "动物当前不在可领养状态");
        Publication publication = animals.publication(animalId);
        if (publication == null) throw conflict("PUBLICATION_MISSING", "动物尚未发布领养条件");
        return publication.revision();
    }

    public HandoverCheck checkHandover(long animalId, Long termsVersion) {
        Animal animal = locked(animalId);
        if (animal.deathConfirmed()) return new HandoverCheck(Long.toString(animalId), animal.state(), animal.version(),
            "DEATH_CONFIRMED", true, true);
        Optional<CareTransfer> open = animals.transfers(animalId).stream()
            .filter(item -> item.state().equals("PENDING")).findFirst();
        String state = animal.state();
        if (!state.equals("AVAILABLE") && !state.equals("RESERVED")) return new HandoverCheck(Long.toString(animalId),
            state, animal.version(), "STATE_" + state, true, false);
        if (open.isPresent()) return new HandoverCheck(Long.toString(animalId), state, animal.version(),
            open.get().id(), true, false);
        Publication publication = animals.publication(animalId);
        if (publication == null) return new HandoverCheck(Long.toString(animalId), state, animal.version(),
            "PUBLICATION_MISSING", true, false);
        if (termsVersion != null && termsVersion != publication.revision()) return new HandoverCheck(Long.toString(animalId),
            state, animal.version(), "TERMS_CHANGED", true, false);
        return new HandoverCheck(Long.toString(animalId), state, animal.version(), null, false, false);
    }

    /** D 在预留生效时调用：动物进入已预留。 */
    @Transactional
    public void reserve(long actor, long animalId, long expectedVersion) {
        Animal animal = locked(animalId);
        Versions.require(expectedVersion, animal.version());
        if (animal.deathConfirmed()) throw conflict("ANIMAL_DEATH_CONFIRMED", "动物已确认死亡");
        if (!animal.state().equals("AVAILABLE")) throw conflict("ANIMAL_STATE_INVALID", "当前动物不可申请");
        animals.updateState(animalId, "RESERVED", clock.instant());
        long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "ANIMAL", animalId, "ANIMAL_RESERVED",
            "AVAILABLE", "RESERVED", "领养审核通过，写入预留", requestId()));
        events.append("ANIMAL:" + animalId + ":RESERVED:V" + (animal.version() + 1), "ANIMAL_RESERVED", "ANIMAL", animalId,
            Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId), "auditId", Long.toString(audit), "status", "RESERVED"));
    }

    /** D 释放预留（到期、撤回或暂停发布）时调用：动物回到可申请。 */
    @Transactional
    public void releaseReservation(long actor, long animalId, String reason) {
        Animal animal = locked(animalId);
        if (!animal.state().equals("RESERVED")) throw conflict("ANIMAL_STATE_INVALID", "当前动物没有有效预留");
        String clean = optional(reason, 200, "释放原因");
        animals.updateState(animalId, animal.deathConfirmed() ? "PAUSED" : "AVAILABLE", clock.instant());
        long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "ANIMAL", animalId, "ANIMAL_RESERVATION_RELEASED",
            "RESERVED", animal.deathConfirmed() ? "PAUSED" : "AVAILABLE", clean, requestId()));
        events.append("ANIMAL:" + animalId + ":RESERVATION_RELEASED:V" + (animal.version() + 1), "ANIMAL_RESERVATION_RELEASED",
            "ANIMAL", animalId, Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId),
                "auditId", Long.toString(audit), "reasonCode", "RESERVATION_RELEASED"));
    }

    /**
     * 交接前的当前照护人；完成后 keeper 会变成领养人，所以调用方必须先取再调 finishCareForAdoption。
     * 只读，不锁行，也不做资格校验。
     */
    public long caretakerOf(long animalId) {
        Animal animal = animals.find(animalId, false);
        if (animal == null) throw new BusinessException(HttpStatus.NOT_FOUND, "ANIMAL_NOT_FOUND", "动物档案不存在");
        return animal.keeperId() == null ? 0 : animal.keeperId();
    }

    /** D 完成领养交接时调用：先锁动物行，再把责任转给领养人。 */
    @Transactional
    public void finishCareForAdoption(long actor, long animalId, long adopterId, long adoptionId) {
        Animal animal = locked(animalId);
        // 这里只读校验领养人资格，避免在持有动物行锁时再去等 account 行锁。
        requireKeeperReadOnly(adopterId);
        if (animal.deathConfirmed()) throw conflict("ANIMAL_DEATH_CONFIRMED", "动物已确认死亡");
        if (!animal.state().equals("RESERVED")) throw conflict("ANIMAL_STATE_INVALID", "只有已预留动物可以完成领养");
        Instant now = clock.instant();
        animals.updateKeeper(animalId, adopterId, now);
        animals.updateState(animalId, "ADOPTED", now);
        long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "ANIMAL", animalId, "ANIMAL_ADOPTED",
            "RESERVED", "ADOPTED", "领养交接完成，责任转给领养人", requestId()));
        events.append("ANIMAL:" + animalId + ":ADOPTED:A" + adoptionId, "ANIMAL_ADOPTED", "ANIMAL", animalId,
            Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId), "adoptionId", Long.toString(adoptionId),
                "auditId", Long.toString(audit), "status", "ADOPTED"));
    }

    /** E 实际接回退养动物时调用：恢复照护中并指定新照护人。 */
    @Override
    @Transactional
    public void resumeCareAfterReturn(long actor, long animalId, long keeperId, long returnId) {
        requireKeeper(keeperId);
        Animal animal = locked(animalId);
        if (animal.deathConfirmed()) throw conflict("ANIMAL_DEATH_CONFIRMED", "动物已确认死亡");
        if (!animal.state().equals("ADOPTED")) throw conflict("ANIMAL_STATE_INVALID", "当前动物不在领养中");
        Instant now = clock.instant();
        animals.updateKeeper(animalId, keeperId, now);
        animals.updateState(animalId, "CARE", now);
        long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "ANIMAL", animalId, "ANIMAL_RETURNED",
            "ADOPTED", "CARE", "退养实际接回，恢复照护", requestId()));
        events.append("ANIMAL:" + animalId + ":RETURNED:R" + returnId, "ANIMAL_RETURNED", "ANIMAL", animalId,
            Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId), "returnId", Long.toString(returnId),
                "auditId", Long.toString(audit), "status", "CARE"));
    }

    /** 资格暂停前的照护责任查询。 */
    public List<Long> openAnimalsOf(long keeperId) { return animals.animalsKeptBy(keeperId); }

    // ---------- 内部工具 ----------
    private List<Blocker> blockers(long animalId) {
        var list = new ArrayList<Blocker>();
        animals.transfers(animalId).stream().filter(item -> item.state().equals("PENDING")).findFirst()
            .ifPresent(item -> list.add(new Blocker("CARE_TRANSFER", item.id(), "存在未完成的照护交接")));
        if (tasks.available()) list.addAll(tasks.openBlockers(animalId));
        else list.add(new Blocker("MODULE", "RESCUE", "救助任务模块尚未接入，无法确认任务已结清"));
        if (adoption.available()) list.addAll(adoption.openBlockers(animalId));
        else list.add(new Blocker("MODULE", "ADOPTION", "领养申请模块尚未接入，无法确认申请与领养已结清"));
        if (followUp.available()) list.addAll(followUp.openBlockers(animalId));
        else list.add(new Blocker("MODULE", "FOLLOWUP", "退养回访模块尚未接入，无法确认回访已结清"));
        return list;
    }
    private void cancelOpenTransferOnDeath(long actor, long animalId, Instant now) {
        animals.openTransfer(animalId).ifPresent(transfer -> {
            long transferId = Long.parseLong(transfer.id());
            animals.cancelTransfer(transferId, "死亡核实", now);
            long audit = audits.append(new AuditWriter.Change(actor, "ANIMALCARE", "CARE_TRANSFER", transferId,
                "CARE_TRANSFER_CANCELLED", "PENDING", "CANCELLED", "死亡核实后关闭待确认照护交接", requestId()));
            events.append("CARE_TRANSFER:" + transferId + ":CANCELLED:V" + (transfer.version() + 1),
                "CARE_TRANSFER_CANCELLED", "CARE_TRANSFER", transferId,
                Map.of("actorId", Long.toString(actor), "animalId", Long.toString(animalId),
                    "fromId", transfer.fromId(), "toId", transfer.toId(),
                    "auditId", Long.toString(audit), "status", "CANCELLED"));
        });
    }

    private void requireTransferParty(long actor, long transferId) {
        CareTransfer transfer = animals.transfer(transferId, false);
        if (transfer == null) throw new BusinessException(HttpStatus.NOT_FOUND, "TRANSFER_NOT_FOUND", "照护交接单不存在");
        if (!transfer.fromId().equals(Long.toString(actor)) && !transfer.toId().equals(Long.toString(actor)))
            throw new BusinessException(HttpStatus.FORBIDDEN, "OBJECT_FORBIDDEN", "只有交接双方可以确认");
    }
    private void requireKeeper(long userId) {
        requireKeeper(userId, true);
    }
    private void requireKeeperReadOnly(long userId) {
        requireKeeper(userId, false);
    }
    private void requireKeeper(long userId, boolean lock) {
        Account account = access.requireAccount(userId, lock);
        boolean volunteer = account.active() && account.volunteerState().equals("ACTIVE");
        boolean admin = current.load(userId).roles().contains("RESCUE_ADMIN");
        if (!volunteer && !admin) throw conflict("KEEPER_INELIGIBLE", "照护人必须是有效志愿者或救助管理员");
    }
    private Animal found(long animalId) {
        Animal animal = animals.find(animalId, false);
        if (animal == null) throw new BusinessException(HttpStatus.NOT_FOUND, "ANIMAL_NOT_FOUND", "动物档案不存在");
        return animal;
    }
    private Animal locked(long animalId) {
        Animal animal = animals.find(animalId, true);
        if (animal == null) throw new BusinessException(HttpStatus.NOT_FOUND, "ANIMAL_NOT_FOUND", "动物档案不存在");
        return animal;
    }
    private Map<String, Object> summary(Animal animal) {
        var map = new LinkedHashMap<String, Object>();
        map.put("id", Long.toString(animal.id()));
        map.put("code", animal.code());
        map.put("name", animal.name());
        map.put("typeName", animal.typeName());
        map.put("sex", animal.sex());
        map.put("ageEstimate", animal.ageEstimate());
        map.put("state", animal.state());
        map.put("keeperName", animal.keeperName());
        map.put("deathConfirmed", animal.deathConfirmed());
        map.put("version", animal.version());
        map.put("updatedAt", iso(animal.updatedAt()));
        return map;
    }
    private Map<String, Object> publicSummary(Animal animal) {
        var map = new LinkedHashMap<String, Object>();
        map.put("id", Long.toString(animal.id()));
        map.put("code", animal.code());
        map.put("name", animal.name());
        map.put("typeName", animal.typeName());
        map.put("sex", animal.sex());
        map.put("ageEstimate", animal.ageEstimate());
        map.put("state", animal.state());
        Publication publication = animals.publication(animal.id());
        map.put("publicTraits", publication == null ? "" : publication.traits());
        map.put("termsVersion", publication == null ? 0 : publication.revision());
        map.put("publicPhotoIds", publication == null ? List.of() : publication.publicPhotoIds());
        return map;
    }
    private Map<String, Object> dto(Animal animal) {
        var map = new LinkedHashMap<String, Object>();
        map.put("id", Long.toString(animal.id()));
        map.put("code", animal.code());
        map.put("name", animal.name());
        map.put("typeId", Long.toString(animal.typeId()));
        map.put("typeCode", animal.typeCode());
        map.put("typeName", animal.typeName());
        map.put("keeperId", animal.keeperId() == null ? "" : Long.toString(animal.keeperId()));
        map.put("keeperName", animal.keeperName() == null ? "" : animal.keeperName());
        map.put("sex", animal.sex());
        map.put("birthDate", animal.birthDate() == null ? "" : animal.birthDate());
        map.put("ageEstimate", animal.ageEstimate());
        map.put("traits", animal.traits());
        map.put("source", animal.source());
        map.put("state", animal.state());
        map.put("deathPending", animal.deathPending());
        map.put("deathConfirmed", animal.deathConfirmed());
        map.put("version", animal.version());
        map.put("createdAt", iso(animal.createdAt()));
        map.put("updatedAt", iso(animal.updatedAt()));
        map.put("archivedAt", animal.archivedAt() == null ? "" : iso(animal.archivedAt()));
        map.put("archiveReason", animal.archiveReason() == null ? "" : animal.archiveReason());
        Publication publication = animals.publication(animal.id());
        map.put("termsVersion", publication == null ? 0 : publication.revision());
        map.put("terms", publication == null ? "" : publication.terms());
        map.put("publicTraits", publication == null ? "" : publication.traits());
        map.put("careNotes", publication == null ? "" : publication.careNotes());
        map.put("publicPhotoIds", publication == null ? List.of() : publication.publicPhotoIds());
        map.put("publishedAt", publication == null ? "" : iso(publication.publishedAt()));
        map.put("photoIds", attachments.byObject("ANIMAL", animal.id()).stream().map(a -> a.id()).toList());
        return map;
    }
    private TransferResult view(CareTransfer transfer, String blocker) {
        if (transfer == null) return null;
        Animal animal = animals.find(Long.parseLong(transfer.animalId()), false);
        return new TransferResult(transfer.id(), transfer.state(), transfer.version(),
            iso(transfer.fromAt()), iso(transfer.toAt()),
            animal == null || animal.keeperId() == null ? "" : Long.toString(animal.keeperId()), blocker);
    }
    private String text(String value, int min, int max, String label) {
        String clean = value == null ? "" : value.strip();
        if (clean.length() < min || clean.length() > max) throw invalid(label + "应为 " + min + " 至 " + max + " 字");
        return clean;
    }
    private String optional(String value, int max, String label) {
        String clean = value == null ? "" : value.strip();
        if (clean.length() > max) throw invalid(label + "最多 " + max + " 字");
        return clean;
    }
    private String iso(Instant value) { return value == null ? null : value.atZone(ZONE).toOffsetDateTime().toString(); }
    private String requestId() {
        var attributes = org.springframework.web.context.request.RequestContextHolder.getRequestAttributes();
        if (attributes instanceof org.springframework.web.context.request.ServletRequestAttributes servlet)
            return cn.edu.sar.common.web.RequestIdFilter.get(servlet.getRequest());
        return "system";
    }
    private BusinessException invalid(String message) { return new BusinessException(HttpStatus.BAD_REQUEST, "INVALID_ARGUMENT", message); }
    private BusinessException conflict(String code, String message) { return new BusinessException(HttpStatus.CONFLICT, code, message); }
    private BusinessException moduleUnavailable(String module) {
        return new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "MODULE_UNAVAILABLE", module + "模块尚未接入，不能确认该步骤");
    }
}
