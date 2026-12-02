package com.twilio.lookup.email.persistence;

import com.twilio.lookup.email.domain.EmailLookup;
import org.springframework.data.mongodb.repository.MongoRepository;

/** Access to {@code email_lookups}. The id is the normalized email address. */
public interface EmailLookupRepository extends MongoRepository<EmailLookup, String> {
}
