package com.lenerd46.spotifyplus.theme;

import org.junit.Test;
import static org.junit.Assert.*;

public class FrostedBackdropCoverageTest {

    @Test
    public void decideDrawSkipsCoveredTargetsPreservesBuffersAndResamplesOnUncover() {
        FrostedBackdrop backdrop = new FrostedBackdrop();

        // Zero alpha short-circuits immediately.
        assertEquals(
                FrostedBackdrop.DrawAction.SKIP_ZERO_ALPHA,
                backdrop.decideDraw(0, false, true, true, 100, 100, true, true, false, true, true, 250, 1000L)
        );

        // Initial visible draw samples once.
        assertEquals(
                FrostedBackdrop.DrawAction.SAMPLE_AND_DRAW,
                backdrop.decideDraw(255, false, true, true, 100, 100, true, true, false, false, true, 250, 1000L)
        );
        backdrop.recordSampled(1000L);

        // Forced covered draws across 10s with periodic markDirty (simulating track changes)
        // must never sample and must keep shared buffers intact for visible sibling consumers.
        backdrop.markDirty();
        int visibleSamples = 0;
        for (int step = 0; step <= 40; step++) {
            long now = 1000L + step * 250L;
            if (step % 4 == 0) {
                backdrop.markDirty();
            }
            assertEquals(
                    FrostedBackdrop.DrawAction.FALLBACK_KEEP_BUFFERS,
                    backdrop.decideDraw(255, false, true, true, 100, 100, true, true, true, true, true, 250, now)
            );
            // Visible sibling consumer in the same window at t=5000ms samples immediately.
            if (now == 5000L) {
                assertEquals(
                        FrostedBackdrop.DrawAction.SAMPLE_AND_DRAW,
                        backdrop.decideDraw(255, false, true, true, 100, 100, true, true, false, true, true, 250, now)
                );
                backdrop.recordSampled(now);
                visibleSamples++;
            }
        }
        assertEquals(1, visibleSamples);

        // Uncovering after a dirty covered period immediately triggers a fresh sample.
        backdrop.markDirty();
        assertEquals(
                FrostedBackdrop.DrawAction.FALLBACK_KEEP_BUFFERS,
                backdrop.decideDraw(255, false, true, true, 100, 100, true, true, true, true, true, 250, 11100L)
        );
        assertEquals(
                FrostedBackdrop.DrawAction.SAMPLE_AND_DRAW,
                backdrop.decideDraw(255, false, true, true, 100, 100, true, true, false, true, true, 250, 11250L)
        );
        backdrop.recordSampled(11250L);

        // Partial sheet stays live: reuses cached frame inside interval and resamples once due.
        assertEquals(
                FrostedBackdrop.DrawAction.DRAW_CACHED,
                backdrop.decideDraw(255, false, true, true, 100, 100, true, true, false, true, true, 250, 11350L)
        );
        assertEquals(
                FrostedBackdrop.DrawAction.SAMPLE_AND_DRAW,
                backdrop.decideDraw(255, false, true, true, 100, 100, true, true, false, true, true, 250, 11500L)
        );

        // Loss of window focus or capture disabled releases buffers; missing targetShown keeps buffers.
        assertEquals(
                FrostedBackdrop.DrawAction.FALLBACK_RELEASE_BUFFERS,
                backdrop.decideDraw(255, false, true, true, 100, 100, false, true, false, true, true, 250, 11600L)
        );
        assertEquals(
                FrostedBackdrop.DrawAction.FALLBACK_RELEASE_BUFFERS,
                backdrop.decideDraw(255, false, false, true, 100, 100, true, true, false, true, true, 250, 11600L)
        );
        assertEquals(
                FrostedBackdrop.DrawAction.FALLBACK_KEEP_BUFFERS,
                backdrop.decideDraw(255, false, true, true, 100, 100, true, false, false, true, true, 250, 11600L)
        );
        assertEquals(
                FrostedBackdrop.DrawAction.FALLBACK_KEEP_BUFFERS,
                backdrop.decideDraw(255, true, true, true, 100, 100, true, true, false, true, true, 250, 11600L)
        );
    }
}
