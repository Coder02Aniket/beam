package com.anike.beam.transfer;

import com.anike.beam.security.AuthDevice;
import java.util.List;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/inbox")
public class InboxController {

    private final TransferService transferService;

    public InboxController(TransferService transferService) {
        this.transferService = transferService;
    }

    @GetMapping
    public List<InboxItemDto> inbox(@AuthenticationPrincipal AuthDevice me) {
        return transferService.inbox(me.deviceId());
    }
}
