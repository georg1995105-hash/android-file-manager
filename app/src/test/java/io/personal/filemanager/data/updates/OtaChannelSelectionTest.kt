package io.personal.filemanager.data.updates

import kotlinx.coroutines.CancellationException
import org.junit.Assert.*
import org.junit.Test

class OtaChannelSelectionTest {
    private val candidate = OtaRelease("0.13.15", 63, "https://github.com/example.apk", "0".repeat(64), 2048)

    @Test fun primaryAvailableDoesNotCallFallback() {
        assertSame(candidate, chooseOtaRelease({ candidate }) { error("fallback must not be queried") })
    }
    @Test fun authoritativeCurrentDoesNotCallFallback() {
        assertNull(chooseOtaRelease({ null }) { error("fallback must not be queried") })
    }
    @Test fun fallbackMayRecoverWithAnActualUpdate() {
        assertSame(candidate, chooseOtaRelease({ error("offline") }) { candidate })
    }
    @Test fun staleFallbackCannotMaskPrimaryFailure() {
        val failure = IllegalStateException("primary offline")
        try {
            chooseOtaRelease({ throw failure }) { null }
            fail("must report primary failure")
        } catch (e: IllegalStateException) {
            assertSame(failure, e.cause)
        }
    }
    @Test fun cancellationNeverFallsThroughToAnotherRequest() {
        val cancellation = CancellationException("user left the screen")
        try {
            chooseOtaRelease({ throw cancellation }) { error("fallback must not be queried") }
            fail("must propagate cancellation")
        } catch (e: CancellationException) {
            assertSame(cancellation, e)
        }
    }
}
