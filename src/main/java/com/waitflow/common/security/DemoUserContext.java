package com.waitflow.common.security;

import com.waitflow.common.exception.BusinessException;
import com.waitflow.common.exception.ErrorCode;
import com.waitflow.user.repository.UserRepository;
import org.springframework.stereotype.Component;

@Component
public class DemoUserContext {

    public static final String HEADER_NAME = "X-WaitFlow-User-Id";

    private final UserRepository userRepository;

    public DemoUserContext(UserRepository userRepository) {
        this.userRepository = userRepository;
    }

    public long requireUser(Long headerUserId) {
        if (headerUserId == null) {
            throw new BusinessException(ErrorCode.USER_CONTEXT_REQUIRED);
        }
        if (headerUserId <= 0 || !userRepository.existsById(headerUserId)) {
            throw new BusinessException(ErrorCode.USER_NOT_FOUND);
        }
        return headerUserId;
    }

    public long requireMatchingUser(Long headerUserId, long requestedUserId) {
        long actorUserId = requireUser(headerUserId);
        verifyOwnership(actorUserId, requestedUserId);
        return actorUserId;
    }

    public static void verifyOwnership(long actorUserId, long ownerUserId) {
        if (actorUserId != ownerUserId) {
            throw new BusinessException(ErrorCode.USER_CONTEXT_MISMATCH);
        }
    }
}
