package com.mtg.mtgwalletbe.security.api.request;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import static com.mtg.mtgwalletbe.entity.WalletUser.PASSWORD_REGULAR_EXPRESSION;
import static com.mtg.mtgwalletbe.security.service.TotpService.SECOND_FACTOR_REGULAR_EXPRESSION;

/** Password and second factor, for what a session alone must not do with 2FA: turn it off, replace the backup codes. */
@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class TotpReauthenticationRequest {
    @NotNull
    @Pattern(regexp = SECOND_FACTOR_REGULAR_EXPRESSION)
    private String code;
    @NotNull
    @Pattern(regexp = PASSWORD_REGULAR_EXPRESSION)
    private String password;
}
