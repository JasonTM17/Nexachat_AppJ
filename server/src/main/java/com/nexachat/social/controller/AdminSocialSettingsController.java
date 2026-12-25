package com.nexachat.social.controller;

import com.nexachat.admin.support.AdminGuard;
import com.nexachat.admin.service.AdminStepUpService;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.config.support.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import com.nexachat.social.service.AppUpdateEmailAnnouncer;
import com.nexachat.social.service.SocialSettingsService;
/**
 * ADMIN-only control surface for the Social runtime switches and the live
 * announcement CMS. Unlike the moderation routes — which moderators share —
 * every route here, reads included, requires the ADMIN role because these
 * controls change what the whole user base sees. All mutations carry the
 * {@code expectedRevision} the caller loaded; a stale token answers
 * {@code 409 SOCIAL_SETTINGS_CONFLICT} without side effects, and every
 * successful change is audited in the same transaction.
 */
@RestController
@RequestMapping("/api/v1/admin/social/settings")
public class AdminSocialSettingsController {

    public record FlagsRequest(@NotNull Long expectedRevision,
                               @NotNull Boolean webEnabled,
                               @NotNull Boolean videoUploadsEnabled,
                               Boolean shortVideosVisible) {
    }

    public record DraftRequest(@NotNull Long expectedRevision,
                               @NotNull String titleVi,
                               @NotNull String bodyVi,
                               @NotNull String titleEn,
                               @NotNull String bodyEn) {
    }

    public record RevisionRequest(@NotNull Long expectedRevision,
                                  Boolean sendEmail,
                                  String emailCategory) {
        public RevisionRequest(Long expectedRevision) {
            this(expectedRevision, null, null);
        }
    }

    public record TestEmailRequest(String category, Boolean useDraft) {
    }

    public record ReleaseBroadcastRequest(Boolean force) {
    }

    private final SocialSettingsService settings;
    private final AppUpdateEmailAnnouncer emailAnnouncer;
    private final AdminStepUpService stepUpService;
    private final ClientIpResolver clientIpResolver;

    public AdminSocialSettingsController(SocialSettingsService settings,
                                         AppUpdateEmailAnnouncer emailAnnouncer,
                                         AdminStepUpService stepUpService,
                                         ClientIpResolver clientIpResolver) {
        this.settings = settings;
        this.emailAnnouncer = emailAnnouncer;
        this.stepUpService = stepUpService;
        this.clientIpResolver = clientIpResolver;
    }

    @GetMapping
    public SocialSettingsService.AdminState state() {
        AdminGuard.requireAdmin();
        return settings.adminState();
    }

    @PatchMapping("/flags")
    public SocialSettingsService.AdminState updateFlags(@Valid @RequestBody FlagsRequest body,
                                                        HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        // Non-sensitive precondition (stale revision 409) before the single-use
        // step-up token is redeemed; updateFlags re-checks under its UPDATE.
        settings.requireRevision(body.expectedRevision());
        stepUpService.require(request, actor, AdminStepUpService.PURPOSE_SOCIAL_SETTINGS);
        return settings.updateFlags(body.expectedRevision(), body.webEnabled(), body.videoUploadsEnabled(),
                body.shortVideosVisible(), actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @PutMapping("/announcement/draft")
    public SocialSettingsService.AdminState saveDraft(@Valid @RequestBody DraftRequest body,
                                                      HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        return settings.saveDraft(body.expectedRevision(), body.titleVi(), body.bodyVi(),
                body.titleEn(), body.bodyEn(), actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @PostMapping("/announcement/publish")
    public SocialSettingsService.AdminState publish(@Valid @RequestBody RevisionRequest body,
                                                    HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        // Stale revision (409), missing draft (400) and unsupported category
        // (400) are refused before the single-use step-up token is redeemed.
        settings.requirePublishable(body.expectedRevision(), body.emailCategory());
        stepUpService.require(request, actor, AdminStepUpService.PURPOSE_SOCIAL_SETTINGS);
        boolean sendEmail = !Boolean.FALSE.equals(body.sendEmail());
        return settings.publish(body.expectedRevision(), sendEmail, body.emailCategory(),
                actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @PostMapping("/announcement/unpublish")
    public SocialSettingsService.AdminState unpublish(@Valid @RequestBody RevisionRequest body,
                                                      HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        settings.requireRevision(body.expectedRevision());
        stepUpService.require(request, actor, AdminStepUpService.PURPOSE_SOCIAL_SETTINGS);
        return settings.unpublish(body.expectedRevision(), actor.userId(), AdminGuard.role(), clientIp(request));
    }

    @GetMapping("/email-broadcasts")
    public AppUpdateEmailAnnouncer.EmailBroadcastStatus emailBroadcasts(
            @RequestParam(name = "limit", defaultValue = "10") int limit) {
        AdminGuard.requireAdmin();
        return emailAnnouncer.broadcastStatus(limit);
    }

    @PostMapping("/email-broadcasts/test")
    public AppUpdateEmailAnnouncer.TestEmailResult sendTestEmail(
            @RequestBody(required = false) TestEmailRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        String category = body == null ? null : body.category();
        boolean useDraft = body != null && Boolean.TRUE.equals(body.useDraft());
        SocialSettingsService.Announcement draft = useDraft ? settings.adminState().draft() : null;
        return emailAnnouncer.sendTestEmail(
                actor.userId(), AdminGuard.role(), clientIp(request), category, useDraft, draft);
    }

    @PostMapping("/email-broadcasts/release")
    public ResponseEntity<AppUpdateEmailAnnouncer.ReleaseBroadcastResult> triggerReleaseBroadcast(
            @RequestBody(required = false) ReleaseBroadcastRequest body,
            HttpServletRequest request) {
        JwtPrincipal actor = AdminGuard.requireAdmin();
        // Unconfigured app update / unavailable mail (400) is refused before
        // the single-use step-up token is redeemed.
        emailAnnouncer.requireBroadcastReady();
        stepUpService.require(request, actor, AdminStepUpService.PURPOSE_SOCIAL_SETTINGS);
        boolean force = body != null && Boolean.TRUE.equals(body.force());
        AppUpdateEmailAnnouncer.ReleaseBroadcastResult result =
                emailAnnouncer.triggerReleaseBroadcast(actor.userId(), AdminGuard.role(), clientIp(request), force);
        HttpStatus status = result.accepted() ? HttpStatus.ACCEPTED : HttpStatus.OK;
        return ResponseEntity.status(status).body(result);
    }

    private String clientIp(HttpServletRequest request) {
        return clientIpResolver.rateLimitClientIp(request);
    }
}
