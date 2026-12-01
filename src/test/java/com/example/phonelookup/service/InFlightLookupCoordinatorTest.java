package com.example.phonelookup.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import org.junit.jupiter.api.Test;

import com.example.phonelookup.exception.UpstreamProviderException;

class InFlightLookupCoordinatorTest {

    @Test
    void twoHundredConcurrentCallersForSameKeyRunLeaderWorkOnlyOnce() throws Exception {
        InFlightLookupCoordinator<String> coordinator = new InFlightLookupCoordinator<>();
        int callers = 200;
        AtomicInteger leaderRuns = new AtomicInteger(0);
        CountDownLatch leaderEntered = new CountDownLatch(1);
        CountDownLatch releaseLeader = new CountDownLatch(1);

        ExecutorService pool = Executors.newFixedThreadPool(callers);
        try {
            List<Future<String>> futures = new ArrayList<>();
            futures.add(pool.submit(() -> coordinator.execute(
                    "+919876543210",
                    () -> {
                        leaderRuns.incrementAndGet();
                        leaderEntered.countDown();
                        try {
                            releaseLeader.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        return "TWILIO";
                    },
                    shared -> "DATABASE",
                    5,
                    "phone")));

            assertThat(leaderEntered.await(5, TimeUnit.SECONDS)).isTrue();

            for (int i = 1; i < callers; i++) {
                futures.add(pool.submit(() -> coordinator.execute(
                        "+919876543210",
                        () -> {
                            leaderRuns.incrementAndGet();
                            return "TWILIO";
                        },
                        shared -> "DATABASE",
                        5,
                        "phone")));
            }

            // Let follower threads attach to the in-flight CompletableFuture before releasing the leader.
            Thread.sleep(50);
            releaseLeader.countDown();

            int twilioSources = 0;
            int databaseSources = 0;
            for (Future<String> future : futures) {
                String source = future.get(5, TimeUnit.SECONDS);
                if ("TWILIO".equals(source)) {
                    twilioSources++;
                } else if ("DATABASE".equals(source)) {
                    databaseSources++;
                }
            }

            assertThat(leaderRuns.get()).isEqualTo(1);
            assertThat(twilioSources).isEqualTo(1);
            assertThat(databaseSources).isEqualTo(callers - 1);
            assertThat(coordinator.inFlightCount()).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void leaderExceptionPropagatesToFollowersAndCleansUpInFlightMap() throws Exception {
        InFlightLookupCoordinator<String> coordinator = new InFlightLookupCoordinator<>();
        CountDownLatch leaderEntered = new CountDownLatch(1);
        CountDownLatch releaseLeader = new CountDownLatch(1);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> leader = pool.submit(() -> coordinator.execute(
                    "user@gmail.com",
                    () -> {
                        leaderEntered.countDown();
                        try {
                            releaseLeader.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        throw new UpstreamProviderException("Email lookup API call failed");
                    },
                    shared -> shared,
                    5,
                    "email"));

            assertThat(leaderEntered.await(5, TimeUnit.SECONDS)).isTrue();

            Future<String> follower = pool.submit(() -> coordinator.execute(
                    "user@gmail.com",
                    () -> "EMAIL_API",
                    shared -> "DATABASE",
                    5,
                    "email"));

            Thread.sleep(30);
            releaseLeader.countDown();

            assertThatThrownBy(() -> leader.get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(UpstreamProviderException.class);
            assertThatThrownBy(() -> follower.get(5, TimeUnit.SECONDS))
                    .hasCauseInstanceOf(UpstreamProviderException.class);
            assertThat(coordinator.inFlightCount()).isZero();
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void differentKeysRunInParallelWithoutBlockingEachOther() throws Exception {
        InFlightLookupCoordinator<String> coordinator = new InFlightLookupCoordinator<>();
        CountDownLatch firstBlocked = new CountDownLatch(1);
        CountDownLatch releaseFirst = new CountDownLatch(1);

        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            Future<String> first = pool.submit(() -> coordinator.execute(
                    "+919876543210",
                    () -> {
                        firstBlocked.countDown();
                        try {
                            releaseFirst.await(5, TimeUnit.SECONDS);
                        } catch (InterruptedException ex) {
                            Thread.currentThread().interrupt();
                        }
                        return "FIRST";
                    },
                    s -> s,
                    5,
                    "phone"));

            assertThat(firstBlocked.await(5, TimeUnit.SECONDS)).isTrue();

            String second = coordinator.execute(
                    "+919111111111",
                    () -> "SECOND",
                    s -> s,
                    5,
                    "phone");

            assertThat(second).isEqualTo("SECOND");
            releaseFirst.countDown();
            assertThat(first.get(5, TimeUnit.SECONDS)).isEqualTo("FIRST");
            assertThat(coordinator.inFlightCount()).isZero();
        } finally {
            pool.shutdownNow();
        }
    }
}
