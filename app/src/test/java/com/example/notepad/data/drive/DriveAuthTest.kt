package com.example.notepad.data.drive

import com.google.android.gms.common.api.CommonStatusCodes
import com.google.api.client.http.GenericUrl
import com.google.api.client.http.HttpResponseException
import com.google.api.client.http.LowLevelHttpRequest
import com.google.api.client.http.LowLevelHttpResponse
import com.google.api.client.testing.http.MockHttpTransport
import com.google.api.client.testing.http.MockLowLevelHttpRequest
import com.google.api.client.testing.http.MockLowLevelHttpResponse
import com.google.api.services.drive.DriveScopes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

/** The parts of [DriveAuth] that decide something, without Google Play services: which answers
 *  count as access, which failures need the user, and what happens to a rejected token. */
class DriveAuthTest {

    @Test
    fun usableToken_onlyWithDriveAccessAndNothingLeftForTheUserToDo() {
        val drive = listOf(DriveScopes.DRIVE_APPDATA)
        assertEquals("t", DriveAuth.usableToken(hasResolution = false, "t", drive))
        assertEquals("t", DriveAuth.usableToken(hasResolution = false, "t", emptyList()))
        assertNull(DriveAuth.usableToken(hasResolution = true, "t", drive))
        assertNull(DriveAuth.usableToken(hasResolution = false, null, drive))
        assertNull(DriveAuth.usableToken(hasResolution = false, "t", listOf("openid")))
    }

    @Test
    fun needsUser_forAccountProblems_notForTransientOnes() {
        assertTrue(DriveAuth.needsUser(CommonStatusCodes.SIGN_IN_REQUIRED))
        assertTrue(DriveAuth.needsUser(CommonStatusCodes.INVALID_ACCOUNT))
        assertTrue(DriveAuth.needsUser(CommonStatusCodes.RESOLUTION_REQUIRED))
        assertFalse(DriveAuth.needsUser(CommonStatusCodes.NETWORK_ERROR))
        assertFalse(DriveAuth.needsUser(CommonStatusCodes.INTERNAL_ERROR))
        assertFalse(DriveAuth.needsUser(CommonStatusCodes.TIMEOUT))
    }

    /** Answers 401 to every token not in [accepted], and records the ones it was sent. */
    private class FakeDrive(private val accepted: Set<String>, private val rejectWith: Int = 401) : MockHttpTransport() {
        val seen = mutableListOf<String>()

        override fun buildRequest(method: String, url: String): LowLevelHttpRequest = object : MockLowLevelHttpRequest(url) {
            override fun execute(): LowLevelHttpResponse {
                val token = getFirstHeaderValue("Authorization").removePrefix("Bearer ")
                seen += token
                return MockLowLevelHttpResponse().setStatusCode(if (token in accepted) 200 else rejectWith)
            }
        }
    }

    private fun get(drive: FakeDrive, initializer: DriveTokenInitializer) =
        drive.createRequestFactory(initializer).buildGetRequest(GenericUrl("https://drive.test/")).execute()

    @Test
    fun rejectedToken_isDroppedAndTheRequestRepeatedWithANewOne() {
        val tokens = ArrayDeque(listOf("old", "new"))
        val drive = FakeDrive(setOf("new"))

        val response = get(drive, DriveTokenInitializer({ tokens.first() }, { tokens.remove(it) }))

        assertEquals(200, response.statusCode)
        assertEquals(listOf("old", "new"), drive.seen)
    }

    @Test
    fun tokenRejectedTwice_failsInsteadOfLooping() {
        val drive = FakeDrive(emptySet())

        assertThrows(HttpResponseException::class.java) { get(drive, DriveTokenInitializer({ "bad" }, {})) }

        assertEquals(2, drive.seen.size)
    }

    @Test
    fun otherErrors_keepTheToken() {
        val discarded = mutableListOf<String>()
        val drive = FakeDrive(emptySet(), rejectWith = 403)

        assertThrows(HttpResponseException::class.java) { get(drive, DriveTokenInitializer({ "t" }, { discarded += it })) }

        assertEquals(1, drive.seen.size)
        assertTrue(discarded.isEmpty())
    }

    @Test
    fun authorizationNeededAfterA401_reachesTheCaller() {
        var withdrawn = false
        val initializer = DriveTokenInitializer(
            { if (withdrawn) throw DriveAuthorizationRequiredException() else "old" },
            { withdrawn = true }
        )

        assertThrows(DriveAuthorizationRequiredException::class.java) { get(FakeDrive(emptySet()), initializer) }
    }
}
