package com.example.phonelookup.controller;

import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import com.example.phonelookup.dto.EmailLookupRequest;
import com.example.phonelookup.dto.EmailLookupResponse;
import com.example.phonelookup.service.EmailLookupService;

import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;

@RestController
@RequestMapping("/api/v1/lookup")
@RequiredArgsConstructor
public class EmailLookupController {

    private final EmailLookupService emailLookupService;

    @PostMapping("/email")
    public ResponseEntity<EmailLookupResponse> lookupEmail(
            @Valid @RequestBody EmailLookupRequest request) {
        return ResponseEntity.ok(emailLookupService.lookup(request));
    }
}
