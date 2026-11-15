package com.waitflow.common.security;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import org.springframework.stereotype.Component;
import org.springframework.security.core.Authentication;

@Component
public class DemoUserContext {

    public long requireUser(Authentication authentication) {
        if (authentication == null
            || !(authentication.getPrincipal() instanceof DemoUserPrincipal principal)) {
            throw new BusinessException(ErrorCode.USER_CONTEXT_REQUIRED);
        }
        return principal.userId();
    }

    public long requireMatchingUser(Authentication authentication, long requestedUserId) {
        long actorUserId = requireUser(authentication);
        verifyOwnership(actorUserId, requestedUserId);
        return actorUserId;
    }

    public static void verifyOwnership(long actorUserId, long ownerUserId) {
        if (actorUserId != ownerUserId) {
            throw new BusinessException(ErrorCode.USER_CONTEXT_MISMATCH);
        }
    }
}
