package com.mtg.mtgwalletbe.api;

import static com.mtg.mtgwalletbe.security.SecurityParams.bearerToken;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.http.HttpHeaders;
import io.swagger.v3.oas.annotations.Parameter;
import org.springframework.web.bind.annotation.PathVariable;
import java.util.List;
import com.mtg.mtgwalletbe.service.dto.TrustedDeviceDto;
import com.mtg.mtgwalletbe.api.request.DeleteAccountRequest;
import com.mtg.mtgwalletbe.api.request.UpdateSettingsRequest;
import com.mtg.mtgwalletbe.exception.MtgWalletGenericException;
import com.mtg.mtgwalletbe.service.SettingsService;
import com.mtg.mtgwalletbe.service.dto.SettingsDto;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.validation.annotation.Validated;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/settings")
@RequiredArgsConstructor
public class SettingsApi {
    private final SettingsService settingsService;

    @GetMapping
    public ResponseEntity<SettingsDto> getUserSettings() {
        return ResponseEntity.ok(settingsService.getUserSettings());
    }

    @PostMapping("/update")
    public ResponseEntity<SettingsDto> updateSettings(@RequestBody @Validated UpdateSettingsRequest request)
            throws MtgWalletGenericException {
        return ResponseEntity.ok(settingsService.updateSettings(request));
    }

    // The access token's session tells which device is the current one
    @GetMapping("/trusted-devices")
    public ResponseEntity<List<TrustedDeviceDto>> getTrustedDevices(
            @Parameter(hidden = true) @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        return ResponseEntity.ok(settingsService.getTrustedDevices(bearerToken(authorization)));
    }

    @DeleteMapping("/trusted-devices/{id}")
    public ResponseEntity<Void> removeTrustedDevice(@PathVariable Long id) throws MtgWalletGenericException {
        settingsService.removeTrustedDevice(id);
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/trusted-devices/remove-others")
    public ResponseEntity<Void> removeOtherTrustedDevices(
            @Parameter(hidden = true) @RequestHeader(value = HttpHeaders.AUTHORIZATION, required = false) String authorization) {
        settingsService.removeOtherTrustedDevices(bearerToken(authorization));
        return ResponseEntity.noContent().build();
    }

    @DeleteMapping("/account")
    public ResponseEntity<Void> deleteAccount(@RequestBody @Validated DeleteAccountRequest request) throws MtgWalletGenericException {
        settingsService.deleteAccount(request);
        return ResponseEntity.noContent().build();
    }
}
