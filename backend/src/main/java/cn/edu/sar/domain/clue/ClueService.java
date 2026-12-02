package cn.edu.sar.domain.clue;

import cn.edu.sar.common.command.IdempotencyService;
import cn.edu.sar.common.security.CurrentAccess;
import cn.edu.sar.common.security.ObjectAuthorization;
import cn.edu.sar.domain.b.BCommands;
import cn.edu.sar.domain.b.BCommands.Actor;
import cn.edu.sar.domain.b.CRescueDependencies;
import cn.edu.sar.domain.b.CRescuePort;
import cn.edu.sar.persistence.clue.ClueFollowRepository;
import cn.edu.sar.persistence.clue.ClueFollowRepository.Key;
import cn.edu.sar.persistence.clue.ClueRepository;
import cn.edu.sar.persistence.clue.ClueRepository.*;
import cn.edu.sar.persistence.clue.ClueReviewRepository;
import java.time.Clock;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import static cn.edu.sar.domain.b.BCommands.*;

@Service
@Transactional(isolation = Isolation.READ_COMMITTED)
public class ClueService {
    public enum Decision { VERIFIED, NEEDS_INFO, REJECTED }
    public enum Priority { NORMAL, HIGH }
    public enum Outcome { RESCUED, NOT_FOUND, OTHER }
    public record Report(Details details, List<Long> attachments) {}
    public record ReviewInput(Decision decision, String reason, String summary, Set<String> publicFields, Priority priority) {}
    public record FollowResult(String clueId, boolean following, String publicSummary) {}
    public record PublicPage(List<Map<String, Object>> items, long total, int page, int pageSize) {}
    public record History(String reviewId, String action, String reason, Instant createdAt, String relatedTaskId) {}
    public record CandidateView(String clueId, String typeId, String region, Instant foundAt, State state, long version) {}
    public record ClueDetail(Map<String, Object> clue, List<History> history) {}
    public record Summary(String clueId, String typeId, String region, State state, long version, Instant updatedAt) {}
    public record InternalPage(List<Summary> items, long total, int page, int pageSize) {}

    private static final Set<String> PUBLIC_FIELDS = Set.of("clueId", "typeId", "typeName", "region", "state",
        "publishedAt", "updatedAt", "publicSummary");
    private final ClueRepository clues;
    private final ClueReviewRepository reviews;
    private final ClueFollowRepository follows;
    private final ClueWorkflowOperations operations;
    private final BCommands commands;
    private final CurrentAccess access;
    private final ObjectAuthorization authorization;
    private final IdempotencyService receipts;
    private final CRescueDependencies dependencies;
    private final Clock clock;

    public ClueService(ClueRepository clues, ClueReviewRepository reviews, ClueFollowRepository follows,
                       ClueWorkflowOperations operations, BCommands commands, CurrentAccess access,
                       ObjectAuthorization authorization, IdempotencyService receipts, CRescueDependencies dependencies,
                       Clock clock) {
        this.clues = clues;
        this.reviews = reviews;
        this.follows = follows;
        this.operations = operations;
        this.commands = commands;
        this.access = access;
        this.authorization = authorization;
        this.receipts = receipts;
        this.dependencies = dependencies;
        this.clock = clock;
    }

    public Change report(Actor actor, String key, Report body) {
        commands.prelock(actor);
        return receipts.execute(actor.id(), "B.CLUE.REPORT.V1", key, body, Change.class,
            () -> access.load(actor.id()), () -> {
                Instant now = clock.instant();
                if (body.details().foundAt().isAfter(now.plusSeconds(300))) throw invalid("发现时间超出允许范围");
                var c = dependencies.require();
                c.requireAnimalType(actor.id(), body.details().typeId());
                long clueId = clues.insert(actor.id(), body.details(), now);
                long history = reviews.append(clueId, actor.id(), "CLUE_SUBMITTED", "", now, null, null);
                c.bindAttachments(actor.id(), "CLUE_REVIEW", history, body.attachments());
                commands.fact(actor, "CLUE", clueId, "CLUE_SUBMITTED", "", State.PENDING_REVIEW.name(), 0, history, null);
                return new Change(id(clueId), null, null, State.PENDING_REVIEW.name(), 0, null, id(history), null, null, null);
            });
    }

    public Change supplement(Actor actor, long clueId, long expected, String detail, List<Long> attachments) {
        commands.prelock(actor);
        var clue = operations.lock(clueId);
        authorization.require(actor.id(), "CLUE", id(clueId), "REPORTER");
        version(expected, clue.version(), clue.state());
        boolean resubmit = clue.state() == State.PENDING_REVIEW || clue.state() == State.NEEDS_INFO;
        if (!resubmit && clue.state() != State.VERIFIED && clue.state() != State.PROCESSING) {
            throw wrongState(clue.state(), clue.version());
        }
        var target = resubmit ? State.PENDING_REVIEW : clue.state();
        String action = resubmit ? "CLUE_RESUBMITTED" : "CLUE_SUPPLEMENTED";
        Instant now = clock.instant();
        long v = clues.updateState(clueId, expected, clue.state(),
            new StateChange(target, clue.masterId(), clue.outcome(), clue.publicSummary(), clue.priority(),
                clue.publishedAt(), clue.closedAt()), now);
        long history = reviews.append(clueId, actor.id(), action, content(detail, 1, 500), now, null, null);
        if (!attachments.isEmpty()) dependencies.require().bindAttachments(actor.id(), "CLUE_REVIEW", history, attachments);
        commands.fact(actor, "CLUE", clueId, action, clue.state().name(), target.name(), v, history, null);
        return new Change(id(clueId), null, null, target.name(), v, null, id(history), null, null, null);
    }

    public Change review(Actor actor, long clueId, long expected, ReviewInput input) {
        commands.prelock(actor);
        var clue = operations.lock(clueId);
        authorization.require(actor.id(), "CLUE", id(clueId), "ADMIN");
        version(expected, clue.version(), clue.state());
        if (clue.state() != State.PENDING_REVIEW) throw wrongState(clue.state(), clue.version());
        var fields = input.publicFields() == null ? Set.<String>of() : input.publicFields();
        if (!PUBLIC_FIELDS.containsAll(fields)) throw invalid("publicFields 包含不允许公开的字段");
        boolean publish = !fields.isEmpty();
        if (publish && (!fields.contains("publicSummary") || input.decision() != Decision.VERIFIED)) {
            throw invalid("仅核实通过时可批准公开摘要");
        }
        String summary = publish ? content(input.summary(), 1, 500) : null;
        if (summary != null && (summary.contains(clue.detailLocation()) || summary.contains(clue.description()))) {
            throw invalid("公开摘要须去除精确地点和上报原文");
        }
        String reason = content(input.reason(), input.decision() == Decision.VERIFIED ? 0 : 10, 500);
        var state = State.valueOf(input.decision().name());
        Instant now = clock.instant();
        long v = clues.updateState(clueId, expected, clue.state(),
            new StateChange(state, null, null, summary, input.priority() == null ? clue.priority() : input.priority().name(),
                publish ? now : null, null), now);
        long history = reviews.append(clueId, actor.id(), "CLUE_REVIEWED", reason == null ? "" : reason, now, null, null);
        commands.fact(actor, "CLUE", clueId, "CLUE_REVIEWED", clue.state().name(), state.name(), v, history, null);
        return new Change(id(clueId), null, null, state.name(), v, null, id(history), null, null, null);
    }

    public FollowResult follow(Actor actor, long clueId, String key) {
        commands.prelock(actor);
        return receipts.execute(actor.id(), "B.CLUE.FOLLOW.V1", key, Map.of("clueId", id(clueId)), FollowResult.class,
            () -> {
                operations.lock(clueId);
                authorization.require(actor.id(), "CLUE", id(clueId), "FOLLOW");
            }, () -> {
                var relation = new Key(clueId, actor.id());
                if (follows.lock(relation).isEmpty()) {
                    follows.insert(relation, clock.instant());
                    commands.audit(actor, "CLUE", clueId, "CLUE_FOLLOWED", "", "FOLLOWING");
                }
                return new FollowResult(id(clueId), true, clues.findPublic(clueId).orElseThrow().publicSummary());
            });
    }

    public FollowResult unfollow(Actor actor, long clueId) {
        commands.prelock(actor);
        operations.lock(clueId);
        var relation = new Key(clueId, actor.id());
        if (follows.lock(relation).isPresent()) {
            follows.delete(relation);
            commands.audit(actor, "CLUE", clueId, "CLUE_UNFOLLOWED", "FOLLOWING", "");
        } else {
            authorization.require(actor.id(), "CLUE", id(clueId), "FOLLOW");
        }
        return new FollowResult(id(clueId), false, null);
    }

    @Transactional(readOnly = true)
    public PublicPage publicList(PublicFilter filter) {
        var page = clues.findPublic(filter);
        return new PublicPage(page.items().stream().map(this::publicView).toList(), page.total(), page.page(), page.pageSize());
    }

    @Transactional(readOnly = true)
    public Map<String, Object> publicDetail(long clueId) {
        return publicView(clues.findPublic(clueId).orElseThrow(() -> missing()));
    }

    private Map<String, Object> publicView(PublicClue row) {
        return authorization.projectPublic("CLUE", id(row.clueId()), Map.of("clueId", id(row.clueId()),
            "typeId", id(row.typeId()), "typeName", row.typeName(), "region", row.region(), "state", row.state().name(),
            "publicSummary", row.publicSummary(), "publishedAt", row.publishedAt().toString(),
            "updatedAt", row.updatedAt().toString()));
    }

    @Transactional(readOnly = true)
    public List<CandidateView> candidates(Actor actor, long clueId) {
        authorization.require(actor.id(), "CLUE", id(clueId), "ADMIN");
        return clues.findCandidates(operations.find(clueId), 50).stream()
            .map(c -> new CandidateView(id(c.clueId()), id(c.typeId()), c.region(), c.foundAt(), c.state(), c.version())).toList();
    }

    @Transactional(readOnly = true)
    public InternalPage listInternal(Actor actor, boolean reviewQueue, State state, int page, int pageSize) {
        if (reviewQueue) access.requireRole(actor.id(), "RESCUE_ADMIN");
        else access.load(actor.id());
        var result = clues.list(reviewQueue ? null : actor.id(),
            reviewQueue && state == null ? State.PENDING_REVIEW : state, page, pageSize);
        var summaries = result.items().stream().map(c -> {
            authorization.require(actor.id(), "CLUE", id(c.id()), reviewQueue ? "ADMIN" : "REPORTER");
            return new Summary(id(c.id()), id(c.typeId()), c.region(), c.state(), c.version(), c.updatedAt());
        }).toList();
        return new InternalPage(summaries, result.total(), page, pageSize);
    }

    @Transactional(readOnly = true)
    public ClueDetail detail(Actor actor, long clueId) {
        var c = operations.find(clueId);
        var dto = new LinkedHashMap<String, Object>();
        dto.put("clueId", id(c.id())); dto.put("typeId", id(c.typeId())); dto.put("region", c.region());
        dto.put("detailLocation", c.detailLocation()); dto.put("foundAt", c.foundAt().toString());
        dto.put("description", c.description()); dto.put("state", c.state().name()); dto.put("version", c.version());
        dto.put("masterId", id(c.masterId())); dto.put("outcome", c.outcome()); dto.put("priority", c.priority());
        dto.put("createdAt", c.createdAt().toString()); dto.put("updatedAt", c.updatedAt().toString());
        var projection = authorization.project(actor.id(), "CLUE", id(clueId), dto);
        boolean internal = projection.containsKey("description");
        if (projection.get("masterId") instanceof String master) {
            var target = operations.find(parseId(master));
            if (!internal || (target.reporterId() != actor.id()
                && !access.load(actor.id()).roles().contains("RESCUE_ADMIN") && clues.findPublic(target.id()).isEmpty())) {
                dto.remove("masterId");
                projection = authorization.project(actor.id(), "CLUE", id(clueId), dto);
            }
        }
        var history = internal ? reviews.findByClue(clueId).stream()
            .map(r -> new History(id(r.id()), r.action(), r.reason(), r.createdAt(), id(r.relatedTaskId()))).toList()
            : List.<History>of();
        return new ClueDetail(projection, history);
    }

    @Transactional(readOnly = true)
    public CRescuePort.Download download(Actor actor, long clueId, long reviewId, long attachmentId) {
        var permission = authorization.require(actor.id(), "CLUE", id(clueId), "DOWNLOAD");
        if (!permission.readableFields().contains("description")) throw forbidden();
        if (reviews.findByClue(clueId).stream().noneMatch(r -> r.id() == reviewId)) throw missing();
        return dependencies.require().authorizeDownload(actor.id(), "CLUE_REVIEW", reviewId, attachmentId);
    }
}
