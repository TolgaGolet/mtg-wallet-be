package com.mtg.mtgwalletbe.security.api.request;

import lombok.ToString;
import com.mtg.mtgwalletbe.security.service.TrustedDeviceService;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import static com.mtg.mtgwalletbe.entity.WalletUser.*;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class AccountRecoveryInitRequest {
    @NotNull
    @Size(min = USERNAME_MIN_LENGTH, max = USERNAME_MAX_LENGTH)
    @Pattern(regexp = USERNAME_REGULAR_EXPRESSION)
    private String username;
    @NotNull
    @Pattern(regexp = PASSWORD_REGULAR_EXPRESSION)
    private String password;
    @Size(max = TrustedDeviceService.TOKEN_LENGTH)
    @ToString.Exclude
    private String deviceToken; // from an earlier login in this browser, see TrustedDevice
}
