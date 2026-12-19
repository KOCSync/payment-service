package com.influencer.payment.api.web;

import com.influencer.payment.core.application.service.ViewCompensationService;
import com.influencer.payment.core.application.service.ViewCompensationService.SettlementStat;
import com.influencer.payment.core.domain.exception.OperationNotPermittedException;
import com.influencer.payment.core.domain.model.ViewCompensation;
import com.influencer.payment.core.domain.model.ViewCompensation.Agreement;
import com.influencer.payment.core.domain.model.ViewCompensation.HistoricalPost;
import com.influencer.payment.core.domain.model.ViewCompensation.Post;
import com.influencer.payment.core.domain.model.ViewCompensation.Snapshot;
import com.influencer.payment.core.domain.model.ViewCompensation.Status;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;
import java.util.UUID;

@RestController
@ConditionalOnProperty(prefix = "app.view-compensation", name = "enabled", havingValue = "true")
public class ViewCompensationController {
    private static final String INTERNAL = "/api/v1/internal/view-compensation";
    private static final String SECRET_HEADER = "X-Internal-Secret";
    private final ViewCompensationService service;
    private final byte[] secret;

    public ViewCompensationController(ViewCompensationService service, @Value("${app.internal.secret}") String secret) {
        this.service = service;
        this.secret = secret.getBytes(StandardCharsets.UTF_8);
    }

    @PostMapping(INTERNAL)
    public Result reserve(@RequestHeader(name = SECRET_HEADER, required = false) String callerSecret,
                          @Valid @RequestBody ReserveRequest request) {
        authorize(callerSecret);
        return Result.of(service.reserve(request.agreement(), request.history()));
    }

    @GetMapping(INTERNAL + "/{taskId}")
    public Result get(@RequestHeader(name = SECRET_HEADER, required = false) String callerSecret,
                      @PathVariable UUID taskId) {
        authorize(callerSecret);
        return Result.of(service.get(taskId));
    }

    @PostMapping(INTERNAL + "/stats/by-task")
    public List<SettlementStat> settledByTasks(@RequestHeader(name = SECRET_HEADER, required = false) String callerSecret,
                                               @Valid @RequestBody StatsRequest request) {
        authorize(callerSecret);
        return service.settledByTasks(request.taskIds());
    }

    @PostMapping(INTERNAL + "/{taskId}/complete")
    public Result complete(@RequestHeader(name = SECRET_HEADER, required = false) String callerSecret,
                           @PathVariable UUID taskId, @RequestBody Post confirmedPost) {
        authorize(callerSecret);
        return Result.of(service.complete(taskId, confirmedPost));
    }

    @PostMapping(INTERNAL + "/{taskId}/close-views")
    public Result closeViews(@RequestHeader(name = SECRET_HEADER, required = false) String callerSecret,
                             @PathVariable UUID taskId, @Valid @RequestBody CloseViewsRequest request) {
        authorize(callerSecret);
        return Result.of(service.closeViews(taskId, request.snapshots(), request.flagged()));
    }

    @PostMapping("/api/v1/view-compensation/{taskId}/decision")
    @PreAuthorize("hasRole('MODERATOR')")
    public Result decide(@PathVariable UUID taskId, @AuthenticationPrincipal Jwt jwt,
                         @Valid @RequestBody DecisionRequest request) {
        return Result.of(service.decide(taskId, UUID.fromString(jwt.getSubject()), request.valid()));
    }

    @ExceptionHandler(ViewCompensationService.NotFound.class)
    @ResponseStatus(HttpStatus.NOT_FOUND)
    void handleNotFound() {
    }

    private void authorize(String callerSecret) {
        if (secret.length == 0 || callerSecret == null
                || !MessageDigest.isEqual(secret, callerSecret.getBytes(StandardCharsets.UTF_8))) {
            throw new OperationNotPermittedException("Invalid internal secret");
        }
    }

    public record ReserveRequest(@NotNull Agreement agreement, List<@NotNull HistoricalPost> history) {
        public ReserveRequest {
            history = history == null ? List.of() : history;
        }
    }

    public record CloseViewsRequest(List<@NotNull Snapshot> snapshots, @NotNull Boolean flagged) {
        public CloseViewsRequest {
            snapshots = snapshots == null ? List.of() : snapshots;
        }
    }

    public record DecisionRequest(@NotNull Boolean valid) {}

    public record StatsRequest(@NotNull @Size(max = 1000) List<@NotNull UUID> taskIds) {}

    public record Result(Status status, ViewCompensation simulation) {
        private static Result of(ViewCompensation simulation) {
            return new Result(simulation.status(), simulation);
        }
    }
}
