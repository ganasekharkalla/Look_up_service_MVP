package com.example.phonelookup.model;

import java.time.Instant;
import java.util.Map;

import org.springframework.data.annotation.Id;
import org.springframework.data.mongodb.core.index.Indexed;
import org.springframework.data.mongodb.core.mapping.Document;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
@Document(collection = "email_lookups")
public class EmailLookupDocument {

    @Id
    private String id;

    @Indexed(unique = true)
    private String email;

    private String status;
    private Instant claimedAt;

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
    private Instant createdAt;
    private Instant updatedAt;
}
