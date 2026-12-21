package com.calmed.calmedtics.auth

import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialProviderConfigurationException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.gms.common.ConnectionResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.fail

class GooglePlayServicesGateTest {
    @Test
    fun clientFailuresDoNotStartProviderCheck() {
        for ((code, expected) in listOf(
            ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED to GoogleSignInIssue.UPDATE,
            ConnectionResult.SERVICE_DISABLED to GoogleSignInIssue.ENABLE,
            ConnectionResult.SERVICE_MISSING to GoogleSignInIssue.INSTALL,
            ConnectionResult.SERVICE_UPDATING to GoogleSignInIssue.UPDATING,
            ConnectionResult.SERVICE_INVALID to GoogleSignInIssue.INVALID,
            ConnectionResult.INTERNAL_ERROR to GoogleSignInIssue.FAILED
        )) {
            assertEquals(expected, resolvePlayServices({ code }) { fail("Unexpected check") })
        }
    }

    @Test
    fun oldProviderBlocksBothSignInFlows() {
        val issue = resolvePlayServices({ ConnectionResult.SUCCESS }) { minimum ->
            assertEquals(230815045, minimum)
            ConnectionResult.SERVICE_VERSION_UPDATE_REQUIRED
        }
        expectIssue(GoogleSignInIssue.UPDATE, { issue }, { fail("Unexpected account picker") })
    }

    @Test
    fun compatibleDeviceReturnsTokenOnce() {
        val token = runBlocking {
            requestGoogleToken(
                { resolvePlayServices({ ConnectionResult.SUCCESS }) { ConnectionResult.SUCCESS } },
                { "token" }, { fail("Unexpected retry") }, { fail("Unexpected dialog") }
            )
        }
        assertEquals("token", token)
    }

    @Test
    fun noReturningAccountOffersInteractiveSignIn() {
        val token = runBlocking {
            requestGoogleToken({ null }, { throw NoCredentialException() },
                { "interactive" }, { fail("Unexpected dialog") })
        }
        assertEquals("interactive", token)
    }

    @Test
    fun noAccountAfterBothAttemptsShowsMessage() {
        expectIssue(GoogleSignInIssue.NO_ACCOUNT, { null },
            { throw NoCredentialException() }, { throw NoCredentialException() })
    }

    @Test
    fun userCancellationDoesNotRetryOrShowError() {
        assertFailsWith<GoogleSignInHandled> {
            runBlocking {
                requestGoogleToken({ null }, { throw GetCredentialCancellationException() },
                    { fail("Unexpected retry") }, { fail("Unexpected dialog") })
            }
        }
    }

    @Test
    fun coroutineCancellationPropagates() {
        assertFailsWith<CancellationException> {
            runBlocking {
                requestGoogleToken({ null }, { throw CancellationException("Stopped") },
                    { fail("Unexpected retry") }, { fail("Unexpected dialog") })
            }
        }
    }

    @Test
    fun rechecksServicesWhenProviderFails() {
        var checks = 0
        expectIssue(GoogleSignInIssue.UPDATE, { if (++checks == 1) null else GoogleSignInIssue.UPDATE },
            { throw GetCredentialProviderConfigurationException() })
        assertEquals(2, checks)
    }

    @Test
    fun providerFailureDoesNotAssumeOutdatedServices() {
        expectIssue(GoogleSignInIssue.PROVIDER, { null },
            { throw GetCredentialProviderConfigurationException() })
    }

    @Test
    fun unexpectedErrorAndEmptyTokenAreVisible() {
        expectIssue(GoogleSignInIssue.FAILED, { null }, { error("Unexpected response") })
        expectIssue(GoogleSignInIssue.FAILED, { null }, { " " })
    }

    private fun expectIssue(
        expected: GoogleSignInIssue,
        check: () -> GoogleSignInIssue?,
        returning: suspend () -> String,
        interactive: suspend () -> String = { fail("Unexpected retry") }
    ) {
        val shown = mutableListOf<GoogleSignInIssue>()
        assertFailsWith<GoogleSignInHandled> {
            runBlocking {
                requestGoogleToken(check, returning, interactive) { shown.add(it) }
            }
        }
        assertEquals(listOf(expected), shown)
    }
}
