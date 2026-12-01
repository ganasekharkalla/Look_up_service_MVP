package com.example.phonelookup.service;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;
import org.springframework.stereotype.Component;

import com.example.phonelookup.model.EmailLookupDocument;
import com.example.phonelookup.model.PhoneLookupDocument;

@Component
public class LookupClaimStore {

    private final MongoTemplate mongoTemplate;

    public LookupClaimStore(MongoTemplate mongoTemplate) {
        this.mongoTemplate = mongoTemplate;
    }

    public Optional<Instant> tryClaimPhone(String phoneE164, int freshnessDays, int claimSeconds) {
        return tryClaim(phoneE164, freshnessDays, claimSeconds, true);
    }

    public Optional<Instant> tryClaimEmail(String email, int freshnessDays, int claimSeconds) {
        return tryClaim(email, freshnessDays, claimSeconds, false);
    }

    public void releasePhone(String phoneE164, Instant claimedAt) {
        release("phoneE164", phoneE164, claimedAt, PhoneLookupDocument.class);
    }

    public void releaseEmail(String email, Instant claimedAt) {
        release("email", email, claimedAt, EmailLookupDocument.class);
    }

    private Optional<Instant> tryClaim(String key, int freshnessDays, int claimSeconds, boolean phone) {
        Instant claimedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        Instant freshThreshold = Instant.now().minus(freshnessDays, ChronoUnit.DAYS);
        Instant liveSince = Instant.now().minusSeconds(claimSeconds);
        try {
            if (phone) {
                mongoTemplate.insert(PhoneLookupDocument.builder()
                        .phoneE164(key)
                        .status(LookupStatus.IN_PROGRESS)
                        .claimedAt(claimedAt)
                        .createdAt(claimedAt)
                        .build());
            } else {
                mongoTemplate.insert(EmailLookupDocument.builder()
                        .email(key)
                        .status(LookupStatus.IN_PROGRESS)
                        .claimedAt(claimedAt)
                        .createdAt(claimedAt)
                        .build());
            }
            return Optional.of(claimedAt);
        } catch (DuplicateKeyException ex) {
            String keyField = phone ? "phoneE164" : "email";
            Class<?> type = phone ? PhoneLookupDocument.class : EmailLookupDocument.class;
            Object updated = mongoTemplate.findAndModify(
                    claimableQuery(keyField, key, freshThreshold, liveSince),
                    new Update().set("status", LookupStatus.IN_PROGRESS).set("claimedAt", claimedAt),
                    type);
            return updated == null ? Optional.empty() : Optional.of(claimedAt);
        }
    }

    private void release(String keyField, String key, Instant claimedAt, Class<?> type) {
        Query query = Query.query(Criteria.where(keyField).is(key)
                .and("status").is(LookupStatus.IN_PROGRESS)
                .and("claimedAt").is(claimedAt));
        Object document = mongoTemplate.findOne(query, type);
        if (document == null) {
            return;
        }
        if (hasSavedResult(document)) {
            mongoTemplate.updateFirst(query, new Update().unset("status").unset("claimedAt"), type);
        } else {
            mongoTemplate.remove(query, type);
        }
    }

    private boolean hasSavedResult(Object document) {
        if (document instanceof PhoneLookupDocument phone) {
            return phone.getValid() != null;
        }
        if (document instanceof EmailLookupDocument email) {
            return email.getValid() != null;
        }
        return false;
    }

    private Query claimableQuery(String keyField, String key, Instant freshThreshold, Instant liveSince) {
        Criteria freshFinished = new Criteria().andOperator(
                Criteria.where("status").ne(LookupStatus.IN_PROGRESS),
                Criteria.where("valid").ne(null),
                Criteria.where("updatedAt").gte(freshThreshold));
        Criteria liveClaim = new Criteria().andOperator(
                Criteria.where("status").is(LookupStatus.IN_PROGRESS),
                Criteria.where("claimedAt").gte(liveSince));
        return Query.query(new Criteria().andOperator(
                Criteria.where(keyField).is(key),
                new Criteria().norOperator(freshFinished, liveClaim)));
    }
}
