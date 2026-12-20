package com.example.c001apk.util.emoji

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure policy tests: no updater singleton, Android lifecycle, or real network needed. */
class EmojiPackDownloadPolicyTest {
    @Test fun automaticDownloadsStillRequireUnmeteredOrPreference() {
        val policy = EmojiPackDownloadPolicy()
        assertFalse(policy.canDownload(false, false, false))
        assertTrue(policy.canDownload(false, true, false))
        assertTrue(policy.canDownload(false, false, true))
    }

    @Test fun explicitAttemptBypassesBothGatesWithoutChangingDefaultPolicy() {
        val policy = EmojiPackDownloadPolicy()
        assertTrue(policy.request(jobActive = false, checking = false))
        val allowMetered = policy.takeAuthorization()
        assertTrue(allowMetered)
        // The captured authorization travels with this attempt through both network gates.
        assertTrue(policy.canDownload(allowMetered, false, false))
        assertTrue(policy.canDownload(allowMetered, false, false))
        assertFalse(policy.takeAuthorization())
        assertFalse(policy.canDownload(false, false, false))
    }

    @Test fun requestDuringCheckingJoinsAndAuthorizesThatCheck() {
        val policy = EmojiPackDownloadPolicy()
        assertFalse(policy.request(jobActive = true, checking = true))
        assertTrue(policy.takeAuthorization())
        assertFalse(policy.takeAuthorization())
    }

    @Test fun repeatedRequestsDuringCheckingDoNotQueueExtraAttempts() {
        val policy = EmojiPackDownloadPolicy()
        repeat(3) { assertFalse(policy.request(jobActive = true, checking = true)) }
        assertTrue(policy.takeAuthorization())
        assertFalse(policy.takeAuthorization())
    }

    @Test fun activeAutomaticDownloadIsNotReplacedOrGivenAFutureAuthorization() {
        val policy = EmojiPackDownloadPolicy()
        assertFalse(policy.request(jobActive = true, checking = false))
        assertFalse(policy.takeAuthorization())
        assertFalse(policy.canDownload(false, false, false))
    }

    @Test fun completedOrFailedAttemptRequiresAnotherExplicitRequest() {
        val policy = EmojiPackDownloadPolicy()
        assertTrue(policy.request(jobActive = false, checking = false))
        assertTrue(policy.takeAuthorization())
        policy.clearAuthorization()
        assertFalse(policy.takeAuthorization())
        assertFalse(policy.canDownload(false, false, false))
        // A pending release can be retried, but only another button request authorizes it.
        assertTrue(policy.request(jobActive = false, checking = false))
        assertTrue(policy.takeAuthorization())
    }

    @Test fun failedOrCancelledManifestCheckClearsUnconsumedAuthorization() {
        val policy = EmojiPackDownloadPolicy()
        assertFalse(policy.request(jobActive = true, checking = true))
        policy.clearAuthorization()
        assertFalse(policy.takeAuthorization())
        // A later automatic manifest check does not inherit the explicit request.
        assertFalse(policy.canDownload(false, false, false))
        assertTrue(policy.request(jobActive = false, checking = false))
        assertTrue(policy.takeAuthorization())
    }
}
