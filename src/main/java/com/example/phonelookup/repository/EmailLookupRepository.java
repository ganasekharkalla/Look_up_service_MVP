package com.example.phonelookup.repository;

import java.util.Optional;

import org.springframework.data.mongodb.repository.MongoRepository;

import com.example.phonelookup.model.EmailLookupDocument;

public interface EmailLookupRepository extends MongoRepository<EmailLookupDocument, String> {

    Optional<EmailLookupDocument> findByEmail(String email);
}
