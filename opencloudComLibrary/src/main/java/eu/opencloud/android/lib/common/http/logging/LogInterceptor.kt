/* openCloud Android Library is available under MIT license
 *   Copyright (C) 2023 ownCloud GmbH.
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
 *
 */
package eu.opencloud.android.lib.common.http.logging

import eu.opencloud.android.lib.common.http.HttpConstants.AUTHORIZATION_HEADER
import eu.opencloud.android.lib.common.http.HttpConstants.CONTENT_TYPE_WWW_FORM
import eu.opencloud.android.lib.common.http.HttpConstants.COOKIE_HEADER
import eu.opencloud.android.lib.common.http.HttpConstants.OC_X_REQUEST_ID
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import okhttp3.Headers
import okhttp3.Interceptor
import okhttp3.MediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.Response
import okio.Buffer
import timber.log.Timber
import java.nio.charset.Charset
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit

class LogInterceptor : Interceptor {

    override fun intercept(chain: Interceptor.Chain): Response {

        if (!httpLogsEnabled) {
            return chain.proceed(chain.request())
        }

        val request = chain.request()

        val moshi = Moshi.Builder()
            .add(KotlinJsonAdapterFactory())
            .build()

        val response = chain.proceed(request)
        logRequest(moshi, request)

        return response.also {
            logResponse(moshi, it, request)
        }
    }

    private fun logRequest(moshi: Moshi, request: Request) {
        val requestJsonAdapter = moshi.adapter(LogRequest::class.java)
        val requestId = request.headers[OC_X_REQUEST_ID] ?: ""
        Timber.d(
            "REQUEST $requestId ${
                requestJsonAdapter.toJson(
                    LogRequest(
                        Request(
                            body = getRequestBodyString(request.body),
                            headers = logHeaders(request.headers),
                            info = RequestInfo(
                                id = requestId,
                                method = request.method,
                                url = request.url.toString(),
                            )
                        )
                    )
                )
            }"
        )
    }

    private fun logHeaders(headers: Headers): Map<String, String> {
        val auxHeaders = headers.toMap().toMutableMap()
        if (auxHeaders.contains(AUTHORIZATION_HEADER)) {
            val authHeaderList = auxHeaders[AUTHORIZATION_HEADER]!!.split(" ")
            val authType = authHeaderList[0]
            val authInfo = if (redactSecrets) REDACTED else authHeaderList[1]
            auxHeaders[AUTHORIZATION_HEADER] = "$authType $authInfo"
        }
        return if (redactSecrets) {
            auxHeaders.mapValues { (name, value) -> if (name.isCookieHeader()) REDACTED else value }
        } else {
            auxHeaders
        }
    }

    // HTTP/2 header names are lowercase
    private fun String.isCookieHeader(): Boolean =
        COOKIE_HEADERS.any { it.equals(this, ignoreCase = true) }

    private fun getRequestBodyString(requestBodyParam: RequestBody?): String? {
        requestBodyParam?.let { requestBody ->
            if (requestBody.isOneShot()) {
                return "One shot body --   Omitted"
            }

            if (requestBody.isDuplex()) {
                return "Duplex body -- Omitted"
            }

            val buffer = Buffer()
            requestBody.writeTo(buffer)

            val contentType = requestBody.contentType()
            val charset: Charset = contentType?.charset(StandardCharsets.UTF_8) ?: StandardCharsets.UTF_8
            if (contentType.isLoggable()) {
                return redactBodyIfNeeded(buffer.readString(charset), contentType)
            } else if (requestBody.contentLength() > 0) {
                return "$BINARY_OMITTED ${requestBody.contentLength()} $BYTES"
            }
        }
        return null
    }

    private fun logResponse(moshi: Moshi, response: Response, request: Request) {
        val responseJsonAdapter = moshi.adapter(LogResponse::class.java)
        val contentType = response.body?.contentType()
        val charset: Charset = contentType?.charset(StandardCharsets.UTF_8) ?: StandardCharsets.UTF_8
        val source = response.body?.source()
        source?.request(LIMIT_BODY_LOG)
        val buffer = source?.buffer
        val rawResponseBody = buffer?.clone()?.readString(charset)
        val bodyLength = rawResponseBody?.toByteArray(charset)?.size ?: 0
        val responseBody = getResponseBodyString(contentType, bodyLength, rawResponseBody ?: "")
        val duration = response.receivedResponseAtMillis - response.sentRequestAtMillis
        val requestId = request.headers[OC_X_REQUEST_ID] ?: ""
        Timber.d(
            "RESPONSE $requestId ${
                responseJsonAdapter.toJson(
                    LogResponse(
                        Response(
                            headers = logHeaders(response.headers),
                            body = responseBody?.let { Body(data = responseBody, length = bodyLength) },
                            info = ResponseInfo(
                                id = requestId,
                                method = request.method,
                                reply = Reply(
                                    cached = response.cacheResponse != null,
                                    duration = duration,
                                    durationString = getDurationString(duration),
                                    status = response.code,
                                    version = response.protocol.toString(),
                                ),
                                url = request.url.toString(),
                            )
                        )
                    )
                )
            }"
        )
    }

    private fun getResponseBodyString(contentType: MediaType?, contentLength: Int, responseBody: String): String? =
        if (contentType?.isLoggable() == true) {
            redactBodyIfNeeded(responseBody, contentType)
        } else if (contentLength > 0) {
            "$BINARY_OMITTED $contentLength $BYTES"
        } else {
            null
        }

    private fun getDurationString(millis: Long): String {
        var auxMillis = millis
        val hours = TimeUnit.MILLISECONDS.toHours(millis)
        auxMillis -= TimeUnit.HOURS.toMillis(hours)
        val minutes = TimeUnit.MILLISECONDS.toMinutes(auxMillis)
        auxMillis -= TimeUnit.MINUTES.toMillis(minutes)
        val seconds = TimeUnit.MILLISECONDS.toSeconds(auxMillis)
        auxMillis -= TimeUnit.SECONDS.toMillis(seconds)
        return String.format(DURATION_FORMAT, hours, minutes, seconds, auxMillis)
    }

    private fun redactBodyIfNeeded(body: String, contentType: MediaType?): String =
        if (redactSecrets) redactBody(body, contentType) else body

    companion object {
        var httpLogsEnabled: Boolean = false

        /**
         * Hides the credentials (authorization header, cookies, OAuth tokens, client secrets and link passwords)
         * in the HTTP logs
         */
        var redactSecrets: Boolean = true

        private const val LIMIT_BODY_LOG: Long = 1000000
        private const val BINARY_OMITTED = "<-- Body end for response -- Binary -- Omitted:"
        private const val BYTES = "bytes -->"
        private const val REDACTED = "[redacted]"
        private const val SET_COOKIE_HEADER = "Set-Cookie"
        private val COOKIE_HEADERS = listOf(COOKIE_HEADER, SET_COOKIE_HEADER)

        /** Token and client registration responses, link passwords */
        private val SECRET_JSON_FIELDS_REGEX = Regex(
            "(\"(?:access_token|refresh_token|id_token|client_secret|password)\"\\s*:\\s*)\"(?:[^\"\\\\]|\\\\.)*\""
        )

        /** Token requests and link shares. The authorization code and the PKCE verifier are only sent here */
        private val SECRET_FORM_FIELDS_REGEX = Regex(
            "((?:^|&)(?:access_token|refresh_token|id_token|client_secret|code|code_verifier|password)=)[^&]*"
        )

        internal fun redactBody(body: String, contentType: MediaType?): String =
            if (contentType?.toString()?.contains(CONTENT_TYPE_WWW_FORM) == true) {
                body.replace(SECRET_FORM_FIELDS_REGEX, "$1$REDACTED")
            } else {
                body.replace(SECRET_JSON_FIELDS_REGEX, "$1\"$REDACTED\"")
            }
    }
}
