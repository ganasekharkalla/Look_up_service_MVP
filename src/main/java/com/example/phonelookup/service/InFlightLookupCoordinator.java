package com.example.phonelookup.service;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Supplier;
import java.util.function.UnaryOperator;

import com.example.phonelookup.exception.UpstreamProviderException;

/**
 * Shares one in-flight lookup across concurrent callers on the same JVM instance.
 *
 * <p>The first thread for a key becomes the leader and runs {@code leaderWork} (which still uses
 * the MongoDB claim from 1.1.0 to coordinate across multiple app instances). Any concurrent
 * threads for the same key on this instance wait on the leader's {@link CompletableFuture} in
 * memory — performing zero extra MongoDB reads and zero polling sleeps — and wake up the instant
 * the leader finishes.
 */
public class InFlightLookupCoordinator<R> {

    private final ConcurrentHashMap<String, CompletableFuture<R>> inFlight = new ConcurrentHashMap<>();

    public R execute(
            String key,
            Supplier<R> leaderWork,
            UnaryOperator<R> followerMapper,
            int timeoutSeconds,
            String label) {

        CompletableFuture<R> ownFuture = new CompletableFuture<>();
        CompletableFuture<R> existing = inFlight.putIfAbsent(key, ownFuture);

        if (existing == null) {
            try {
                R result = leaderWork.get();
                ownFuture.complete(result);
                return result;
            } catch (RuntimeException | Error ex) {
                ownFuture.completeExceptionally(ex);
                throw ex;
            } finally {
                inFlight.remove(key, ownFuture);
            }
        }

        try {
            R shared = existing.get(Math.max(1, timeoutSeconds), TimeUnit.SECONDS);
            return followerMapper.apply(shared);
        } catch (ExecutionException ex) {
            Throwable cause = ex.getCause();
            if (cause instanceof RuntimeException runtimeEx) {
                throw runtimeEx;
            }
            if (cause instanceof Error error) {
                throw error;
            }
            throw new UpstreamProviderException("Failed waiting for " + label + " lookup: " + key, cause);
        } catch (TimeoutException ex) {
            throw new UpstreamProviderException("Timed out waiting for " + label + " lookup: " + key, ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new UpstreamProviderException("Interrupted while waiting for " + label + " lookup", ex);
        }
    }

    int inFlightCount() {
        return inFlight.size();
    }
}
