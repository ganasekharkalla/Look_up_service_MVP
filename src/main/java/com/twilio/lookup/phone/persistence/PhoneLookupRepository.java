package com.twilio.lookup.phone.persistence;

import com.twilio.lookup.phone.domain.PhoneLookup;
import org.springframework.data.mongodb.repository.MongoRepository;

/** Access to {@code phone_lookups}. The id is the E.164 number. */
public interface PhoneLookupRepository extends MongoRepository<PhoneLookup, String> {
}
