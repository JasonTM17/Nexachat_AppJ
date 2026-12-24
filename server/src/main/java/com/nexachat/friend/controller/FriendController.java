package com.nexachat.friend.controller;

import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.friend.dto.FriendOverview;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import java.util.UUID;
import com.nexachat.friend.service.FriendService;
@RestController
@RequestMapping("/api/v1/friends")
public class FriendController {
    private final FriendService friends;

    public FriendController(FriendService friends) {
        this.friends = friends;
    }

    @GetMapping("/active")
    public FriendService.ActiveFriends active(@AuthenticationPrincipal JwtPrincipal principal) {
        return friends.active(actor(principal));
    }

    @GetMapping("/overview")
    public FriendOverview overview(@AuthenticationPrincipal JwtPrincipal principal) {
        return friends.overview(actor(principal));
    }

    @PostMapping("/{userId}/request")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void request(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID userId) {
        friends.request(actor(principal), userId);
    }

    @PostMapping("/{userId}/accept")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void accept(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID userId) {
        friends.accept(actor(principal), userId);
    }

    @PostMapping("/{userId}/decline")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void decline(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID userId) {
        friends.decline(actor(principal), userId);
    }

    @PostMapping("/{userId}/cancel")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void cancel(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID userId) {
        friends.cancel(actor(principal), userId);
    }

    @PostMapping("/{userId}/hide")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void hide(@AuthenticationPrincipal JwtPrincipal principal, @PathVariable UUID userId) {
        friends.hide(actor(principal), userId);
    }

    private static UUID actor(JwtPrincipal principal) {
        if (principal == null) throw ApiException.of(ApiErrorCode.UNAUTHORIZED);
        return principal.userId();
    }
}
