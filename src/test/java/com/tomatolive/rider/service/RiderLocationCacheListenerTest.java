package com.tomatolive.rider.service;

import com.tomatolive.tracking.event.RiderLocationUpdatedEvent;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.lang.reflect.Method;
import java.time.Instant;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;

@ExtendWith(MockitoExtension.class)
class RiderLocationCacheListenerTest {

    private static final Instant UPDATED_AT = Instant.parse("2026-12-25T10:15:30Z");

    @Mock
    private RiderLocationStore locationStore;

    private RiderLocationCacheListener listener;

    @BeforeEach
    void setUp() {
        listener = new RiderLocationCacheListener(locationStore);
    }

    @Test
    void listenerRunsOnlyAfterTheDatabaseTransactionCommits() throws Exception {
        Method method = RiderLocationCacheListener.class.getMethod(
                "onRiderLocationUpdated",
                RiderLocationUpdatedEvent.class
        );

        TransactionalEventListener annotation =
                method.getAnnotation(TransactionalEventListener.class);

        assertNotNull(annotation);
        assertEquals(TransactionPhase.AFTER_COMMIT, annotation.phase());
    }

    @Test
    void onRiderLocationUpdatedWritesCommittedCoordinatesToRedis() {
        RiderLocationUpdatedEvent event =
                new RiderLocationUpdatedEvent(42L, 28.6139, 77.2090, UPDATED_AT);

        listener.onRiderLocationUpdated(event);

        verify(locationStore).saveLocation(42L, 28.6139, 77.2090, UPDATED_AT);
    }

    @Test
    void onRiderLocationUpdatedDoesNotPropagateRedisFailureAfterDatabaseCommit() {
        RiderLocationUpdatedEvent event =
                new RiderLocationUpdatedEvent(42L, 28.6139, 77.2090, UPDATED_AT);

        doThrow(new IllegalStateException("Redis unavailable"))
                .when(locationStore)
                .saveLocation(42L, 28.6139, 77.2090, UPDATED_AT);

        assertDoesNotThrow(() -> listener.onRiderLocationUpdated(event));

        verify(locationStore).saveLocation(42L, 28.6139, 77.2090, UPDATED_AT);
    }
}
