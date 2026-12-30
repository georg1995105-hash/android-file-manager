package io.personal.filemanager.data.transfer

import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test
import java.io.FileNotFoundException
import java.io.IOException
import javax.net.ssl.SSLHandshakeException

@OptIn(ExperimentalCoroutinesApi::class)
class TransferNetworkRetryTest {
    @Test fun transientLossRecoversWithBackoffInSameJob() = runTest {
        var attempts = 0
        val waits = mutableListOf<Long>()
        retryTransferNetwork({ true }, { _, wait -> waits += wait }) {
            if (++attempts < 3) throw IOException("offline")
        }
        assertEquals(3, attempts)
        assertEquals(listOf(1000L, 2000L), waits)
        assertEquals(3000L, currentTime)
    }

    @Test fun tlsTransportResetCanReconnectButPeerVerificationCannot() {
        assertTrue(retryableTransferNetworkFailure(javax.net.ssl.SSLException("Connection reset by peer")))
        assertFalse(retryableTransferNetworkFailure(javax.net.ssl.SSLPeerUnverifiedException("wrong peer")))
        assertFalse(retryableTransferNetworkFailure(IOException("wrapped", java.security.cert.CertificateException("expired"))))
    }

    @Test fun rejectionUncertainCommitAndCertificateFailureAreTerminal() = runTest {
        val failures = listOf(
            DeliveryUncertainException(),
            TransferSessionExpiredException(),
            SSLHandshakeException("pin rejected"),
            FileNotFoundException("source vanished"),
            IOException("wrapped", TransferAuthorizationRequiredException()),
            IOException("wrapped", DeliveryUncertainException()),
            IOException("wrapped", TransferHttpException(403, "denied")),
        )
        for (error in failures) {
            var attempts = 0
            try {
                retryTransferNetwork({ true }, { _, _ -> fail("terminal retry") }) {
                    attempts++
                    throw error
                }
                fail("must preserve terminal exception")
            } catch (actual: IOException) {
                assertSame(error, actual)
            }
            assertEquals(1, attempts)
        }
        assertEquals(0L, currentTime)
    }

    @Test fun pauseOrReplacedQueueDuringBackoffPreventsPayload() = runTest {
        var allowed = true
        var attempts = 0
        val transfer = launch {
            retryTransferNetwork({ allowed }, { _, _ -> }) {
                attempts++
                throw IOException("offline")
            }
        }
        runCurrent()
        allowed = false
        advanceUntilIdle()
        transfer.join()
        assertEquals(1, attempts)
    }

    @Test fun cancelledSessionCannotWakeAndRetry() = runTest {
        var attempts = 0
        val transfer = launch {
            retryTransferNetwork({ true }, { _, _ -> }) {
                attempts++
                throw IOException("offline")
            }
        }
        runCurrent()
        transfer.cancelAndJoin()
        advanceUntilIdle()
        assertEquals(1, attempts)
        assertTrue(transfer.isCancelled)
    }

    @Test fun ineligibleQueueDoesNotRetryEvenTransportFailure() = runTest {
        var attempts = 0
        val error = IOException("offline")
        try {
            retryTransferNetwork({ false }, { _, _ -> fail("ineligible retry") }) {
                attempts++
                throw error
            }
            fail("must report original failure")
        } catch (actual: IOException) {
            assertSame(error, actual)
        }
        assertEquals(1, attempts)
        assertEquals(0L, currentTime)
    }
}
