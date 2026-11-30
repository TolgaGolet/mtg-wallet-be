package com.mtg.mtgwalletbe.security.api.response;

import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;
import lombok.ToString;

import java.util.List;

@Data
@AllArgsConstructor
@NoArgsConstructor
public class BackupCodesResponse {
    @ToString.Exclude
    private List<String> backupCodes;
}
