package com.mtg.mtgwalletbe.security.api.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

/** The browser that reset the password is trusted, so the owner gets in even while the login is being locked. */
@Data
@AllArgsConstructor
@NoArgsConstructor
public class PasswordResetResponse {
    private String username; // the browser keeps device tokens per username, and the reset link doesn't tell it
    @ToString.Exclude
    private String deviceToken;
}
