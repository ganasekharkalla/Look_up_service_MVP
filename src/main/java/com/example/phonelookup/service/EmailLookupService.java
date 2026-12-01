package com.example.phonelookup.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import com.example.phonelookup.dto.EmailLookupRequest;
import com.example.phonelookup.dto.EmailLookupResponse;
import com.example.phonelookup.dto.EmailLookupResult;
import com.example.phonelookup.exception.UpstreamProviderException;
import com.example.phonelookup.model.EmailLookupDocument;
import com.example.phonelookup.repository.EmailLookupRepository;

@Service
public class EmailLookupService {

    private final EmailSanitizerService emailSanitizerService;
    private final EmailLookupRepository emailLookupRepository;
    private final EmailProxyService emailProxyService;
    private final MongoTemplate mongoTemplate;
    private final LookupClaimStore lookupClaimStore;
    private final InFlightLookupCoordinator<EmailLookupResponse> inFlight = new InFlightLookupCoordinator<>();
    private final int freshnessDays;
    private final int claimSeconds;
    private final long claimPollMillis;

    public EmailLookupService(
            EmailSanitizerService emailSanitizerService,
            EmailLookupRepository emailLookupRepository,
            EmailProxyService emailProxyService,
            MongoTemplate mongoTemplate,
            LookupClaimStore lookupClaimStore,
            @Value("${lookup.email-freshness-days}") int freshnessDays,
            @Value("${lookup.claim-seconds}") int claimSeconds,
            @Value("${lookup.claim-poll-millis}") long claimPollMillis) {
        this.emailSanitizerService = emailSanitizerService;
        this.emailLookupRepository = emailLookupRepository;
        this.emailProxyService = emailProxyService;
        this.mongoTemplate = mongoTemplate;
        this.lookupClaimStore = lookupClaimStore;
        this.freshnessDays = freshnessDays;
        this.claimSeconds = claimSeconds;
        this.claimPollMillis = claimPollMillis;
    }

    public EmailLookupResponse lookup(EmailLookupRequest request) {
        String email = emailSanitizerService.sanitize(request.getEmail());

        return inFlight.execute(
                email,
                () -> lookupAsLeader(email),
                this::asDatabaseCopy,
                claimSeconds,
                "email");
    }

    private EmailLookupResponse lookupAsLeader(String email) {
        Instant deadline = Instant.now().plusSeconds(claimSeconds);

        while (Instant.now().isBefore(deadline)) {
            EmailLookupDocument existing = emailLookupRepository.findByEmail(email).orElse(null);
            if (isReady(existing)) {
                return toResponse(existing, "DATABASE");
            }
            var claim = lookupClaimStore.tryClaimEmail(email, freshnessDays, claimSeconds);
            if (claim.isPresent()) {
                try {
                    return fetchFromProviderAndUpsert(email);
                } catch (RuntimeException ex) {
                    lookupClaimStore.releaseEmail(email, claim.get());
                    throw ex;
                }
            }
            pause();
        }
        throw new UpstreamProviderException("Timed out waiting for email lookup: " + email);
    }

    private boolean isReady(EmailLookupDocument document) {
        if (document == null || document.getValid() == null) {
            return false;
        }
        String status = document.getStatus();
        boolean finished = status == null || LookupStatus.COMPLETED.equals(status);
        return finished && isFresh(document);
    }

    private boolean isFresh(EmailLookupDocument document) {
        Instant updatedAt = document.getUpdatedAt();
        if (updatedAt == null) {
            return false;
        }
        Instant threshold = Instant.now().minus(freshnessDays, ChronoUnit.DAYS);
        return !updatedAt.isBefore(threshold);
    }

    private EmailLookupResponse fetchFromProviderAndUpsert(String email) {
        EmailLookupResult result = emailProxyService.fetchEmailDetails(email);
        Instant now = Instant.now();

        Query query = Query.query(Criteria.where("email").is(email));
        Update update = new Update()
                .set("email", email)
                .set("valid", result.getValid())
                .set("verdict", result.getVerdict())
                .set("localPart", result.getLocalPart())
                .set("domain", result.getDomain())
                .set("provider", result.getProvider())
                .set("freeProvider", result.getFreeProvider())
                .set("disposable", result.getDisposable())
                .set("roleAccount", result.getRoleAccount())
                .set("mxFound", result.getMxFound())
                .set("rawEmailPayload", result.getRawEmailPayload())
                .set("status", LookupStatus.COMPLETED)
                .unset("claimedAt")
                .set("updatedAt", now)
                .setOnInsert("createdAt", now);

        mongoTemplate.upsert(query, update, EmailLookupDocument.class);

        return EmailLookupResponse.builder()
                .email(email)
                .valid(result.getValid())
                .verdict(result.getVerdict())
                .localPart(result.getLocalPart())
                .domain(result.getDomain())
                .provider(result.getProvider())
                .freeProvider(result.getFreeProvider())
                .disposable(result.getDisposable())
                .roleAccount(result.getRoleAccount())
                .mxFound(result.getMxFound())
                .source("EMAIL_API")
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    private void pause() {
        try {
            Thread.sleep(Math.max(1, claimPollMillis));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UpstreamProviderException("Interrupted while waiting for email lookup", ex);
        }
    }

    private EmailLookupResponse toResponse(EmailLookupDocument document, String source) {
        return EmailLookupResponse.builder()
                .email(document.getEmail())
                .valid(document.getValid())
                .verdict(document.getVerdict())
                .localPart(document.getLocalPart())
                .domain(document.getDomain())
                .provider(document.getProvider())
                .freeProvider(document.getFreeProvider())
                .disposable(document.getDisposable())
                .roleAccount(document.getRoleAccount())
                .mxFound(document.getMxFound())
                .source(source)
                .createdAt(document.getCreatedAt())
                .updatedAt(document.getUpdatedAt())
                .build();
    }

    private EmailLookupResponse asDatabaseCopy(EmailLookupResponse original) {
        return EmailLookupResponse.builder()
                .email(original.getEmail())
                .valid(original.getValid())
                .verdict(original.getVerdict())
                .localPart(original.getLocalPart())
                .domain(original.getDomain())
                .provider(original.getProvider())
                .freeProvider(original.getFreeProvider())
                .disposable(original.getDisposable())
                .roleAccount(original.getRoleAccount())
                .mxFound(original.getMxFound())
                .source("DATABASE")
                .createdAt(original.getCreatedAt())
                .updatedAt(original.getUpdatedAt())
                .build();
    }
}
