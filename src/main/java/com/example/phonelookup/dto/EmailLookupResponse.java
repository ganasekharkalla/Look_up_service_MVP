package com.example.phonelookup.dto;

import java.time.Instant;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EmailLookupResponse {

    private String email;
    private Boolean valid;
    private String verdict;
    private String localPart;
    private String domain;
    private String provider;
    private Boolean freeProvider;
    private Boolean disposable;
    private Boolean roleAccount;
    private Boolean mxFound;
    private String source;
    private Instant createdAt;
    private Instant updatedAt;
}
