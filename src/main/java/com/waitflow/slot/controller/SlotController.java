package com.waitflow.slot.controller;

import com.waitflow.slot.dto.SlotResponse;
import com.waitflow.slot.service.SlotService;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;

@RestController
@RequestMapping("/api/v1/slots")
public class SlotController {

    private final SlotService slotService;

    public SlotController(SlotService slotService) {
        this.slotService = slotService;
    }

    @GetMapping
    public ResponseEntity<List<SlotResponse>> getSlots() {
        return ResponseEntity.ok(slotService.getSlots());
    }

    @GetMapping("/{slotId}")
    public ResponseEntity<SlotResponse> getSlot(@PathVariable long slotId) {
        return ResponseEntity.ok(slotService.getSlot(slotId));
    }
}

