package com.anike.beam.device;

import com.anike.beam.security.AuthDevice;
import com.anike.beam.security.ClientIpResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/devices")
public class DeviceController {

    private final DeviceService deviceService;
    private final ClientIpResolver clientIpResolver;

    public DeviceController(DeviceService deviceService, ClientIpResolver clientIpResolver) {
        this.deviceService = deviceService;
        this.clientIpResolver = clientIpResolver;
    }

    @PostMapping("/register")
    public ResponseEntity<RegisterResponse> register(
            @Valid @RequestBody(required = false) RegisterRequest request,
            HttpServletRequest httpRequest) {
        String ip = clientIpResolver.resolve(httpRequest);
        RegisterResponse response = deviceService.register(request == null ? null : request.name(), ip);
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @GetMapping
    public List<DeviceDto> list(@AuthenticationPrincipal AuthDevice me) {
        return deviceService.listDevices(me.deviceId());
    }

    @PatchMapping("/{id}")
    public DeviceDto rename(
            @AuthenticationPrincipal AuthDevice me,
            @PathVariable String id,
            @Valid @RequestBody RenameRequest request) {
        return deviceService.rename(me.deviceId(), id, request.name());
    }
}
