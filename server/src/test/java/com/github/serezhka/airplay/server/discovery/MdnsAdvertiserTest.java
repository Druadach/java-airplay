package com.github.serezhka.airplay.server.discovery;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class MdnsAdvertiserTest {

    @Test
    void detectsSuspendAndLongPause() {
        assertFalse(MdnsAdvertiser.detectSleepResume(5_000, 5_000));
        assertFalse(MdnsAdvertiser.detectSleepResume(5_200, 5_000));
        assertTrue(MdnsAdvertiser.detectSleepResume(35_000, 5_000));
        assertTrue(MdnsAdvertiser.detectSleepResume(60_000, 60_000));
        assertTrue(MdnsAdvertiser.detectSleepResume(-40_000, 5_000));
    }
}
