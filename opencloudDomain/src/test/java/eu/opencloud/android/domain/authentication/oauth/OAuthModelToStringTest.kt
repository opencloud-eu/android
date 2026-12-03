/**
 * openCloud Android client application
 *
 * Copyright (C) 2026 OpenCloud GmbH.
 *
 * This program is free software: you can redistribute it and/or modify
 * it under the terms of the GNU General Public License version 2,
 * as published by the Free Software Foundation.
 *
 * This program is distributed in the hope that it will be useful,
 * but WITHOUT ANY WARRANTY; without even the implied warranty of
 * MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
 * GNU General Public License for more details.
 *
 * You should have received a copy of the GNU General Public License
 * along with this program.  If not, see <http://www.gnu.org/licenses/>.
 */

package eu.opencloud.android.domain.authentication.oauth

import eu.opencloud.android.domain.authentication.oauth.model.ClientRegistrationInfo
import eu.opencloud.android.domain.authentication.oauth.model.TokenResponse
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OAuthModelToStringTest {

    @Test
    fun `token response toString does not contain tokens`() {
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
        assertTrue(text.contains("userId=demo"))
        assertTrue(text.contains("additionalParameters=[extra]"))
    }

    @Test
    fun `token response toString keeps missing tokens as null`() {
        val tokenResponse = TokenResponse(
            accessToken = "access-token-value",
            expiresIn = 3600,
            refreshToken = null,
            tokenType = "Bearer",
            userId = null,
            scope = null,
            additionalParameters = null,
        )

        val text = tokenResponse.toString()

        assertTrue(text.contains("refreshToken=null"))
        assertTrue(text.contains("idToken=null"))
    }

    @Test
    fun `client registration info toString does not contain the client secret`() {
        val clientRegistrationInfo = ClientRegistrationInfo(
            clientId = "client-id-value",
            clientSecret = "client-secret-value",
            clientIdIssuedAt = null,
            clientSecretExpiration = 0,
        )

        val text = clientRegistrationInfo.toString()

        assertFalse(text.contains("client-secret-value"))
        assertTrue(text.contains("clientId=client-id-value"))
    }
}
