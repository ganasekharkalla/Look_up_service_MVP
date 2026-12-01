package com.example.phonelookup.dto;

import java.util.Map;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class EmailLookupResult {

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
    private Map<String, Object> rawEmailPayload;
}
