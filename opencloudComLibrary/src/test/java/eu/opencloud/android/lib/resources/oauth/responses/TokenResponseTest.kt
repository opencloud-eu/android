/* openCloud Android Library is available under MIT license
 *
 *   Copyright (C) 2026 OpenCloud GmbH.
 *
 *   Permission is hereby granted, free of charge, to any person obtaining a copy
 *   of this software and associated documentation files (the "Software"), to deal
 *   in the Software without restriction, including without limitation the rights
 *   to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 *   copies of the Software, and to permit persons to whom the Software is
 *   furnished to do so, subject to the following conditions:
 *
 *   The above copyright notice and this permission notice shall be included in
 *   all copies or substantial portions of the Software.
 *
 *   THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND,
 *   EXPRESS OR IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF
 *   MERCHANTABILITY, FITNESS FOR A PARTICULAR PURPOSE AND
 *   NONINFRINGEMENT. IN NO EVENT SHALL THE AUTHORS OR COPYRIGHT HOLDERS
 *   BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER LIABILITY, WHETHER IN AN
 *   ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM, OUT OF OR IN
 *   CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN
 *   THE SOFTWARE.
 */

package eu.opencloud.android.lib.resources.oauth.responses

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TokenResponseTest {

    @Test
    fun toString_doesNotContainTokens() {
        val tokenResponse = TokenResponse(
            accessToken = "access-token-value",
            expiresIn = 3600,
            refreshToken = "refresh-token-value",
            tokenType = "Bearer",
            userId = "demo",
            scope = "openid",
            idToken = "id-token-value",
            additionalParameters = mapOf("extra" to "extra-value"),
        )

        val text = tokenResponse.toString()

        listOf("access-token-value", "refresh-token-value", "id-token-value", "extra-value").forEach {
            assertFalse("$it is in $text", text.contains(it))
        }
        assertTrue(text.contains("expiresIn=3600"))
        assertTrue(text.contains("tokenType=Bearer"))
        assertTrue(text.contains("additionalParameters=[extra]"))
    }
}
