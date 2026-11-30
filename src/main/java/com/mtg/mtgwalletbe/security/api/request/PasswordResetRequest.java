package com.mtg.mtgwalletbe.security.api.request;

import com.mtg.mtgwalletbe.api.request.PasswordByteLimit;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import static com.mtg.mtgwalletbe.security.service.TotpService.SECOND_FACTOR_REGULAR_EXPRESSION;
import static com.mtg.mtgwalletbe.entity.WalletUser.PASSWORD_REGULAR_EXPRESSION;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class PasswordResetRequest {
    @NotNull
    @Pattern(regexp = PASSWORD_REGULAR_EXPRESSION)
    @PasswordByteLimit
    private String password;
    @Pattern(regexp = SECOND_FACTOR_REGULAR_EXPRESSION)
    private String verificationCode; // needed when two-factor authentication is on
}
