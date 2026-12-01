package com.kinetic.model.resource.client;

import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class StartupMemorySamplerTest {
    @Test
    void samplingIsOptInAndStopsWhenClosed() throws Exception {
        var previous = System.getProperty("kinetic.debug.startupMemory");
        try {
            System.clearProperty("kinetic.debug.startupMemory");
            var disabled = StartupMemorySampler.start();
            assertFalse(disabled.isEnabled());
            disabled.close();

            System.setProperty("kinetic.debug.startupMemory", "true");
            var enabled = StartupMemorySampler.start();
            assertTrue(enabled.isEnabled());
            TimeUnit.MILLISECONDS.sleep(50);
            enabled.close();
            assertTrue(enabled.awaitTermination(1, TimeUnit.SECONDS),
                    "sampling thread should stop when closed");
        } finally {
            if (previous == null) {
                System.clearProperty("kinetic.debug.startupMemory");
            } else {
                System.setProperty("kinetic.debug.startupMemory", previous);
            }
        }
    }
}
