package com.nexachat.admin.service;

import com.nexachat.admin.dto.AdminMeResponse;
import com.nexachat.common.dto.JwtPrincipal;
import com.nexachat.common.error.ApiErrorCode;
import com.nexachat.common.error.ApiException;
import com.nexachat.user.repository.UserRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
/** Service backing the admin session bootstrap endpoint. */
@Service
public class AdminMeService {

    private final UserRepository userRepository;

    public AdminMeService(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    @Transactional(readOnly = true)
    public AdminMeResponse resolveCurrentStaff(JwtPrincipal principal, String roleName) {
        return userRepository.findById(principal.userId())
                .map(user -> new AdminMeResponse(user.getId(), roleName, user.getDisplayName()))
                .orElseThrow(() -> ApiException.of(ApiErrorCode.USER_NOT_FOUND, "User not found"));
    }
}
