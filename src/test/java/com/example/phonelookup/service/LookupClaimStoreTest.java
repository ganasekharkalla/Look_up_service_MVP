package com.example.phonelookup.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.data.mongodb.core.query.Update;

import com.example.phonelookup.model.EmailLookupDocument;
import com.example.phonelookup.model.PhoneLookupDocument;

@ExtendWith(MockitoExtension.class)
class LookupClaimStoreTest {

    @Mock
    private MongoTemplate mongoTemplate;

    private LookupClaimStore lookupClaimStore;

    @BeforeEach
    void setUp() {
        lookupClaimStore = new LookupClaimStore(mongoTemplate);
    }

    @Test
    void firstPhoneInsertWinsTheClaim() {
        when(mongoTemplate.insert(any(PhoneLookupDocument.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(lookupClaimStore.tryClaimPhone("+919876543210", 90, 30)).isPresent();
        verify(mongoTemplate, never()).findAndModify(any(Query.class), any(Update.class), eq(PhoneLookupDocument.class));
    }

    @Test
    void duplicatePhoneTakesOverOnlyWhenTheRowIsClaimable() {
        when(mongoTemplate.insert(any(PhoneLookupDocument.class)))
                .thenThrow(new DuplicateKeyException("duplicate phone"));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), eq(PhoneLookupDocument.class)))
                .thenReturn(new PhoneLookupDocument());

        assertThat(lookupClaimStore.tryClaimPhone("+919876543210", 90, 30)).isPresent();
    }

    @Test
    void livePhoneClaimIsLeftAlone() {
        when(mongoTemplate.insert(any(PhoneLookupDocument.class)))
                .thenThrow(new DuplicateKeyException("duplicate phone"));
        when(mongoTemplate.findAndModify(any(Query.class), any(Update.class), eq(PhoneLookupDocument.class)))
                .thenReturn(null);

        assertThat(lookupClaimStore.tryClaimPhone("+919876543210", 90, 30)).isEmpty();
    }

    @Test
    void failedNewPhoneClaimDeletesThePlaceholder() {
        Instant claimedAt = Instant.parse("2026-11-27T00:00:00Z");
        when(mongoTemplate.findOne(any(Query.class), eq(PhoneLookupDocument.class)))
                .thenReturn(PhoneLookupDocument.builder()
                        .phoneE164("+919876543210")
                        .status(LookupStatus.IN_PROGRESS)
                        .claimedAt(claimedAt)
                        .build());

        lookupClaimStore.releasePhone("+919876543210", claimedAt);

        verify(mongoTemplate).remove(any(Query.class), eq(PhoneLookupDocument.class));
        verify(mongoTemplate, never()).updateFirst(any(Query.class), any(Update.class), eq(PhoneLookupDocument.class));
    }

    @Test
    void failedRefreshKeepsThePreviousPhoneResult() {
        Instant claimedAt = Instant.parse("2026-11-27T00:00:00Z");
        when(mongoTemplate.findOne(any(Query.class), eq(PhoneLookupDocument.class)))
                .thenReturn(PhoneLookupDocument.builder()
                        .phoneE164("+919876543210")
                        .status(LookupStatus.IN_PROGRESS)
                        .claimedAt(claimedAt)
                        .valid(true)
                        .carrierName("Airtel")
                        .build());

        lookupClaimStore.releasePhone("+919876543210", claimedAt);

        verify(mongoTemplate).updateFirst(any(Query.class), any(Update.class), eq(PhoneLookupDocument.class));
        verify(mongoTemplate, never()).remove(any(Query.class), eq(PhoneLookupDocument.class));
    }

    @Test
    void firstEmailInsertWinsTheClaim() {
        when(mongoTemplate.insert(any(EmailLookupDocument.class))).thenAnswer(invocation -> invocation.getArgument(0));

        assertThat(lookupClaimStore.tryClaimEmail("user@gmail.com", 60, 30)).isPresent();
    }
}
