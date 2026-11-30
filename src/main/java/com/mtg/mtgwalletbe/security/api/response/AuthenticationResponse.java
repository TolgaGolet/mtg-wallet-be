package com.mtg.mtgwalletbe.security.api.response;

import com.fasterxml.jackson.annotation.JsonProperty;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.util.List;

@Data
@Builder
@AllArgsConstructor
@NoArgsConstructor
public class AuthenticationResponse {
    @JsonProperty("accessToken")
    private String accessToken;
    @JsonProperty("refreshToken")
    private String refreshToken;
    @JsonProperty("emailVerificationRequired")
    private boolean emailVerificationRequired;
    @JsonProperty("totpRequired")
    private boolean totpRequired;
    /** Only when a login made this browser a trusted device. */
    @JsonProperty("deviceToken")
    @ToString.Exclude
    private String deviceToken;
    /** Only right after enabling 2FA: the one time the codes are readable. */
    @JsonProperty("backupCodes")
    @ToString.Exclude
    private List<String> backupCodes;
}
