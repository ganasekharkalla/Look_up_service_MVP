package com.example.phonelookup.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Service;

import com.example.phonelookup.dto.PhoneLookupRequest;
import com.example.phonelookup.dto.PhoneLookupResponse;
import com.example.phonelookup.dto.TwilioLookupResult;
import com.example.phonelookup.exception.UpstreamProviderException;
import com.example.phonelookup.model.PhoneLookupDocument;
import com.example.phonelookup.repository.PhoneLookupRepository;

@Service
public class PhoneLookupService {

    private final PhoneSanitizerService phoneSanitizerService;
    private final PhoneLookupRepository phoneLookupRepository;
    private final TwilioProxyService twilioProxyService;
    private final MongoTemplate mongoTemplate;
    private final LookupClaimStore lookupClaimStore;
    private final InFlightLookupCoordinator<PhoneLookupResponse> inFlight = new InFlightLookupCoordinator<>();
    private final int freshnessDays;
    private final int claimSeconds;
    private final long claimPollMillis;

    public PhoneLookupService(
            PhoneSanitizerService phoneSanitizerService,
            PhoneLookupRepository phoneLookupRepository,
            TwilioProxyService twilioProxyService,
            MongoTemplate mongoTemplate,
            LookupClaimStore lookupClaimStore,
            @Value("${lookup.freshness-days}") int freshnessDays,
            @Value("${lookup.claim-seconds}") int claimSeconds,
            @Value("${lookup.claim-poll-millis}") long claimPollMillis) {
        this.phoneSanitizerService = phoneSanitizerService;
        this.phoneLookupRepository = phoneLookupRepository;
        this.twilioProxyService = twilioProxyService;
        this.mongoTemplate = mongoTemplate;
        this.lookupClaimStore = lookupClaimStore;
        this.freshnessDays = freshnessDays;
        this.claimSeconds = claimSeconds;
        this.claimPollMillis = claimPollMillis;
    }

    public PhoneLookupResponse lookup(PhoneLookupRequest request) {
        String e164 = phoneSanitizerService.sanitizeAndFormatE164(
                request.getPhoneNumber(),
                request.getDefaultRegion());

        return inFlight.execute(
                e164,
                () -> lookupAsLeader(e164),
                this::asDatabaseCopy,
                claimSeconds,
                "phone");
    }

    private PhoneLookupResponse lookupAsLeader(String e164) {
        Instant deadline = Instant.now().plusSeconds(claimSeconds);

        while (Instant.now().isBefore(deadline)) {
            PhoneLookupDocument existing = phoneLookupRepository.findByPhoneE164(e164).orElse(null);
            if (isReady(existing)) {
                return toResponse(existing, "DATABASE");
            }
            var claim = lookupClaimStore.tryClaimPhone(e164, freshnessDays, claimSeconds);
            if (claim.isPresent()) {
                try {
                    return fetchFromTwilioAndUpsert(e164);
                } catch (RuntimeException ex) {
                    lookupClaimStore.releasePhone(e164, claim.get());
                    throw ex;
                }
            }
            pause();
        }
        throw new UpstreamProviderException("Timed out waiting for phone lookup: " + e164);
    }

    private boolean isReady(PhoneLookupDocument document) {
        if (document == null || document.getValid() == null) {
            return false;
        }
        String status = document.getStatus();
        boolean finished = status == null || LookupStatus.COMPLETED.equals(status);
        return finished && isFresh(document);
    }

    private boolean isFresh(PhoneLookupDocument document) {
        Instant updatedAt = document.getUpdatedAt();
        if (updatedAt == null) {
            return false;
        }
        Instant threshold = Instant.now().minus(freshnessDays, ChronoUnit.DAYS);
        return !updatedAt.isBefore(threshold);
    }

    private PhoneLookupResponse fetchFromTwilioAndUpsert(String e164) {
        TwilioLookupResult twilioResult = twilioProxyService.fetchPhoneDetails(e164);
        Instant now = Instant.now();

        Query query = Query.query(Criteria.where("phoneE164").is(e164));
        Update update = new Update()
                .set("phoneE164", e164)
                .set("valid", twilioResult.getValid())
                .set("countryCode", twilioResult.getCountryCode())
                .set("callingCountryCode", twilioResult.getCallingCountryCode())
                .set("nationalFormat", twilioResult.getNationalFormat())
                .set("lineType", twilioResult.getLineType())
                .set("carrierName", twilioResult.getCarrierName())
                .set("rawTwilioPayload", twilioResult.getRawTwilioPayload())
                .set("status", LookupStatus.COMPLETED)
                .unset("claimedAt")
                .set("updatedAt", now)
                .setOnInsert("createdAt", now);

        mongoTemplate.upsert(query, update, PhoneLookupDocument.class);

        return PhoneLookupResponse.builder()
                .phoneE164(e164)
                .valid(twilioResult.getValid())
                .countryCode(twilioResult.getCountryCode())
                .callingCountryCode(twilioResult.getCallingCountryCode())
                .nationalFormat(twilioResult.getNationalFormat())
                .lineType(twilioResult.getLineType())
                .carrierName(twilioResult.getCarrierName())
                .source("TWILIO")
                .createdAt(now)
                .updatedAt(now)
                .build();
    }

    private void pause() {
        try {
            Thread.sleep(Math.max(1, claimPollMillis));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UpstreamProviderException("Interrupted while waiting for phone lookup", ex);
        }
    }

    private PhoneLookupResponse toResponse(PhoneLookupDocument document, String source) {
        return PhoneLookupResponse.builder()
                .phoneE164(document.getPhoneE164())
                .valid(document.getValid())
                .countryCode(document.getCountryCode())
                .callingCountryCode(document.getCallingCountryCode())
                .nationalFormat(document.getNationalFormat())
                .lineType(document.getLineType())
                .carrierName(document.getCarrierName())
                .source(source)
                .createdAt(document.getCreatedAt())
                .updatedAt(document.getUpdatedAt())
                .build();
    }

    private PhoneLookupResponse asDatabaseCopy(PhoneLookupResponse original) {
        return PhoneLookupResponse.builder()
                .phoneE164(original.getPhoneE164())
                .valid(original.getValid())
                .countryCode(original.getCountryCode())
                .callingCountryCode(original.getCallingCountryCode())
                .nationalFormat(original.getNationalFormat())
                .lineType(original.getLineType())
                .carrierName(original.getCarrierName())
                .source("DATABASE")
                .createdAt(original.getCreatedAt())
                .updatedAt(original.getUpdatedAt())
                .build();
    }
}
