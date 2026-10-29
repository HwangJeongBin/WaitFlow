package com.waitflow.waitlist.service;

import com.waitflow.slot.domain.Slot;
import com.waitflow.slot.repository.SlotRepository;
import com.waitflow.user.domain.User;
import com.waitflow.user.repository.UserRepository;
import com.waitflow.waitlist.domain.Waitlist;
import com.waitflow.waitlist.dto.AdminWaitlistResponse;
import com.waitflow.waitlist.repository.WaitlistRepository;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AdminWaitlistService {

    private final WaitlistRepository waitlistRepository;
    private final UserRepository userRepository;
    private final SlotRepository slotRepository;
    private final WaitlistService waitlistService;

    public AdminWaitlistService(
        WaitlistRepository waitlistRepository,
        UserRepository userRepository,
        SlotRepository slotRepository,
        WaitlistService waitlistService
    ) {
        this.waitlistRepository = waitlistRepository;
        this.userRepository = userRepository;
        this.slotRepository = slotRepository;
        this.waitlistService = waitlistService;
    }

    @Transactional(readOnly = true)
    public List<AdminWaitlistResponse> getRecentWaitlists() {
        List<Waitlist> waitlists = waitlistRepository.findFirst100ByOrderByCreatedAtDesc();
        Map<Long, User> usersById = userRepository.findAllById(
            waitlists.stream().map(Waitlist::getUserId).distinct().toList()
        ).stream().collect(Collectors.toMap(User::getId, Function.identity()));
        List<Long> slotIds = waitlists.stream()
            .flatMap(waitlist -> Stream.of(waitlist.getSlotId(), waitlist.getMatchedSlotId()))
            .filter(Objects::nonNull)
            .distinct()
            .toList();
        Map<Long, Slot> slotsById = slotRepository.findAllById(slotIds)
            .stream()
            .collect(Collectors.toMap(Slot::getId, Function.identity()));

        return waitlists.stream()
            .map(waitlist -> AdminWaitlistResponse.from(
                waitlist,
                usersById.get(waitlist.getUserId()),
                slotsById.get(waitlist.getSlotId()),
                slotsById.get(waitlist.getMatchedSlotId())
            ))
            .toList();
    }

    public void cancel(long waitlistId) {
        waitlistService.cancel(waitlistId);
    }
}
