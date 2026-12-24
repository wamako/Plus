package com.lenerd46.spotifyplus.api2;

import org.junit.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.Assert.*;

public class DiagnosticDigestTest {
    @Test public void redactsCredentialsAccountsAndEmailAddresses() {
        String result = DiagnosticDigest.redact(
                "Authorization: Bearer abc.def access_token=xyz cookie=\"session-secret\" account_id=user-123 contact=a@example.com spotify:user:abcdef");

        assertFalse(result.contains("abc.def"));
        assertFalse(result.contains("xyz"));
        assertFalse(result.contains("session-secret"));
        assertFalse(result.contains("user-123"));
        assertFalse(result.contains("a@example.com"));
        assertFalse(result.contains("spotify:user:abcdef"));
        assertTrue(result.contains("[REDACTED]"));
        assertTrue(result.contains("[REDACTED_EMAIL]"));
    }

    @Test public void redactsGeniusTokenPatternsInLogsJsonAndUrls() {
        String result = DiagnosticDigest.redact(
                "genius_client_access_token=g_tok_111 genius_token=\"g_tok_222\" {\"geniusToken\":\"g_tok_333\",\"accessToken\":\"g_tok_444\"} https://api.genius.com/search?q=humble&access_token=g_tok_555&text_format=plain Authorization: Bearer g_tok_666");

        assertFalse(result, result.contains("g_tok_111"));
        assertFalse(result, result.contains("g_tok_222"));
        assertFalse(result, result.contains("g_tok_333"));
        assertFalse(result, result.contains("g_tok_444"));
        assertFalse(result, result.contains("g_tok_555"));
        assertFalse(result, result.contains("g_tok_666"));
        assertTrue(result, result.contains("text_format=plain"));
        assertTrue(result, result.contains("[REDACTED]"));
    }

    @Test public void collapsesRepeatsAndDropsRoutinePollingButKeepsFailures() {
        String result = DiagnosticDigest.digest(List.of(
                "state/queue polling every 15 seconds",
                "state/queue polling every 15 seconds",
                "Optional hook ready",
                "Optional hook ready",
                "queue state polling failed: timeout"), 4096);

        assertFalse(result.contains("every 15 seconds"));
        assertTrue(result.contains("Optional hook ready (×2)"));
        assertTrue(result.contains("polling failed"));
    }

    @Test public void keepsFailureLinesWhenOlderRoutineLinesAreTrimmed() {
        String failure = "Beautiful Lyrics failed: DexKit returned no matching method";
        String result = DiagnosticDigest.digest(List.of("startup details ".repeat(20), failure), 100);

        assertTrue(result, result.contains("Beautiful Lyrics failed"));
        assertTrue(result, result.getBytes(StandardCharsets.UTF_8).length <= 100);
    }

    @Test public void enforcesExactUtf8BoundWithoutSplittingSurrogatePairs() {
        String result = DiagnosticDigest.digest(List.of("😀".repeat(100), "Playback hook failed: unavailable"), 96);
        byte[] bytes = result.getBytes(StandardCharsets.UTF_8);

        assertTrue(bytes.length <= 96);
        assertTrue(result.contains("Playback hook failed"));
        assertFalse(result.length() > 0 && Character.isHighSurrogate(result.charAt(result.length() - 1)));
    }

    @Test public void malformedInputAndTinyBoundsRemainSafe() {
        assertEquals("", DiagnosticDigest.digest(null, 0));
        assertTrue(DiagnosticDigest.digest(List.of("😀😀"), 1).getBytes(StandardCharsets.UTF_8).length <= 1);
        assertThrows(IllegalArgumentException.class, () -> DiagnosticDigest.digest(List.of("line"), -1));
    }
}
