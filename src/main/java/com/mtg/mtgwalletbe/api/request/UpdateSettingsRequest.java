package com.mtg.mtgwalletbe.api.request;

import static com.mtg.mtgwalletbe.security.service.TotpService.SECOND_FACTOR_REGULAR_EXPRESSION;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import lombok.Builder;
import lombok.AllArgsConstructor;
import lombok.NoArgsConstructor;
import lombok.Data;

import static com.mtg.mtgwalletbe.entity.WalletUser.*;

@Data
@Builder
@NoArgsConstructor // Jackson 3 needs it to deserialize request bodies
@AllArgsConstructor
public class UpdateSettingsRequest {
    // Null: unchanged. So a page that still shows an old address doesn't ask to change it back
    @Size(min = EMAIL_MIN_LENGTH, max = EMAIL_MAX_LENGTH)
    @Pattern(regexp = EMAIL_REGULAR_EXPRESSION)
    private String email;
    @NotNull
    @Size(min = NAME_MIN_LENGTH, max = NAME_MAX_LENGTH)
    private String name;
    @NotNull
    @Size(max = SURNAME_MAX_LENGTH)
    private String surname;
    // Needed only when the email changes: the password, and a second factor when 2FA is on
    @Pattern(regexp = PASSWORD_REGULAR_EXPRESSION)
    private String currentPassword;
    @Pattern(regexp = SECOND_FACTOR_REGULAR_EXPRESSION)
    private String verificationCode;
}
