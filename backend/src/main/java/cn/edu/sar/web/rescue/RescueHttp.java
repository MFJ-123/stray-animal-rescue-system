package cn.edu.sar.web.rescue;

import cn.edu.sar.common.web.AccessInterceptor;
import cn.edu.sar.common.web.RequestIdFilter;
import cn.edu.sar.domain.b.BCommands.Actor;
import cn.edu.sar.domain.b.BCommands.Change;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;

public final class RescueHttp {
    private RescueHttp() {}
    public static final String KEY = "[A-Za-z0-9_-]{8,64}";

    public static Actor actor(HttpServletRequest request) {
        return new Actor(AccessInterceptor.current(request).id(), RequestIdFilter.get(request));
    }

    public record Expected(@NotNull @PositiveOrZero Long expectedVersion) {}
    public record TaskChange(String taskId, String clueId, String ownerId, String state, long version,
                             String clueState, String progressId) {
        public TaskChange(Change c) {
            this(c.taskId(), c.clueId(), c.ownerId(), c.state(), c.version(), c.clueState(), c.recordId());
        }
    }
    public record ResultChange(String taskId, String state, long version, String resultId) {}
    public record AcceptanceChange(String taskId, String state, long version, String acceptanceId,
                                   String decision, String resultId, String reason) {}
    public record ParticipantChange(String participantId, String taskId, String state, long version) {
        public ParticipantChange(Change c) { this(c.participantId(), c.taskId(), c.state(), c.version()); }
    }
}
