package com.tomatolive.tracking.service;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EtaCalculatorTest {

    private final EtaCalculator calculator = new EtaCalculator();

    @Test
    void distanceKm_samePointIsZero() {
        assertEquals(0.0, calculator.distanceKm(26.4499, 80.3319, 26.4499, 80.3319));
    }

    @Test
    void distanceKm_computesKanpurToLucknowAccurately() {
        double km = calculator.distanceKm(26.4499, 80.3319, 26.8467, 80.9462);
        assertTrue(km >= 74.0 && km <= 77.0, "Expected ~75.3 km, got " + km);
    }

    @Test
    void estimateMinutes_roundsUpAndHasMinimumOneMinute() {
        assertEquals(1, calculator.estimateMinutes(0.0));
        assertEquals(1, calculator.estimateMinutes(0.3));
        assertEquals(12, calculator.estimateMinutes(5.0)); // 5 km at 25 km/h = 12 min
        assertEquals(13, calculator.estimateMinutes(5.1));
    }

    @Test
    void estimateMinutes_rejectsNegativeOrNaN() {
        assertThrows(IllegalArgumentException.class, () -> calculator.estimateMinutes(-1.0));
        assertThrows(IllegalArgumentException.class, () -> calculator.estimateMinutes(Double.NaN));
    }
}
