/**
 * openCloud Android client application
 *
 * @author Bartek Przybylski
 * @author David A. Velasco
 * @author masensio
 * @author David González Verdugo
 * @author Christian Schabesberger
 * @author Shashvat Kedia
 * @author Abel García de Prada
 * @author Juan Carlos Garrote Gascón
 * @author Jorge Aguado Recio
 *
 * Copyright (C) 2012  Bartek Przybylski
 * Copyright (C) 2024 ownCloud GmbH.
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

package eu.opencloud.android.presentation.authentication

import android.accounts.Account
import android.accounts.AccountAuthenticatorResponse
import android.accounts.AccountManager
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.security.KeyChain
import android.view.KeyEvent
import android.view.View
import android.view.View.INVISIBLE
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import android.widget.PopupMenu
import androidx.appcompat.app.AppCompatActivity
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import androidx.core.view.isVisible
import androidx.core.view.updatePadding
import androidx.core.widget.doAfterTextChanged
import eu.opencloud.android.BuildConfig
import eu.opencloud.android.MainApp.Companion.accountType
import eu.opencloud.android.R
import eu.opencloud.android.data.ClientManager
import eu.opencloud.android.data.authentication.KEY_OIDC_ISSUER
import eu.opencloud.android.data.authentication.KEY_PREFERRED_USERNAME
import eu.opencloud.android.data.authentication.KEY_USER_ID
import eu.opencloud.android.databinding.AccountSetupBinding
import eu.opencloud.android.domain.authentication.oauth.model.ClientRegistrationInfo
import eu.opencloud.android.domain.authentication.oauth.model.ResponseType
import eu.opencloud.android.domain.authentication.oauth.model.TokenRequest
import eu.opencloud.android.domain.authentication.oauth.model.TokenResponse
import eu.opencloud.android.domain.exceptions.ForbiddenException
import eu.opencloud.android.domain.exceptions.NoNetworkConnectionException
import eu.opencloud.android.domain.exceptions.OpencloudVersionNotSupportedException
import eu.opencloud.android.domain.exceptions.SSLErrorCode
import eu.opencloud.android.domain.exceptions.SSLErrorException
import eu.opencloud.android.domain.exceptions.ServerNotReachableException
import eu.opencloud.android.domain.exceptions.SpecificForbiddenException
import eu.opencloud.android.domain.exceptions.UnauthorizedException
import eu.opencloud.android.domain.exceptions.UnhandledHttpCodeException
import eu.opencloud.android.domain.server.model.ServerInfo
import eu.opencloud.android.domain.utils.Event
import eu.opencloud.android.extensions.checkPasscodeEnforced
import eu.opencloud.android.extensions.goToUrl
import eu.opencloud.android.extensions.manageOptionLockSelected
import eu.opencloud.android.extensions.parseError
import eu.opencloud.android.extensions.showErrorInToast
import eu.opencloud.android.extensions.SNACKBAR_DURATION_ERROR_MS
import eu.opencloud.android.extensions.showMessageInSnackbar
import eu.opencloud.android.lib.common.accounts.AccountTypeUtils
import eu.opencloud.android.lib.common.accounts.AccountUtils
import eu.opencloud.android.lib.common.http.HttpConstants
import eu.opencloud.android.lib.common.network.CertificateCombinedException
import eu.opencloud.android.presentation.authentication.AccountUtils.getAccounts
import eu.opencloud.android.presentation.authentication.AccountUtils.getUsernameOfAccount
import eu.opencloud.android.presentation.authentication.oauth.OAuthUtils
import eu.opencloud.android.presentation.common.UIResult
import eu.opencloud.android.presentation.documentsprovider.DocumentsProviderUtils.notifyDocumentsProviderRoots
import eu.opencloud.android.presentation.security.LockType
import eu.opencloud.android.presentation.security.SecurityEnforced
import eu.opencloud.android.presentation.settings.SettingsActivity
import eu.opencloud.android.providers.ContextProvider
import eu.opencloud.android.providers.MdmProvider
import eu.opencloud.android.ui.activity.FileDisplayActivity
import eu.opencloud.android.ui.activity.enableEdgeToEdgePostSetContentView
import eu.opencloud.android.ui.activity.enableEdgeToEdgePreSetContentView
import eu.opencloud.android.ui.dialog.SslUntrustedCertDialog
import eu.opencloud.android.utils.CONFIGURATION_OAUTH2_OPEN_ID_SCOPE
import eu.opencloud.android.utils.CONFIGURATION_SEND_LOGIN_HINT_AND_USER
import eu.opencloud.android.utils.CONFIGURATION_SERVER_URL
import eu.opencloud.android.utils.CONFIGURATION_SERVER_URL_INPUT_VISIBILITY
import eu.opencloud.android.utils.NO_MDM_RESTRICTION_YET
import eu.opencloud.android.utils.PreferenceUtils
import org.koin.android.ext.android.inject
import org.koin.androidx.viewmodel.ext.android.viewModel
import timber.log.Timber
import java.io.File

private const val KEY_SERVER_BASE_URL = "KEY_SERVER_BASE_URL"
private const val KEY_OIDC_SUPPORTED = "KEY_OIDC_SUPPORTED"
private const val KEY_CODE_VERIFIER = "KEY_CODE_VERIFIER"
private const val KEY_CODE_CHALLENGE = "KEY_CODE_CHALLENGE"
private const val KEY_OIDC_STATE = "KEY_OIDC_STATE"
private const val KEY_AUTHORIZATION_REQUEST_LAUNCHED = "KEY_AUTHORIZATION_REQUEST_LAUNCHED"
private const val KEY_AUTH_SERVER_BASE_URL = "KEY_AUTH_SERVER_BASE_URL"
private const val KEY_AUTH_OIDC_SUPPORTED = "KEY_AUTH_OIDC_SUPPORTED"
private const val KEY_AUTH_LOGIN_ACTION = "KEY_AUTH_LOGIN_ACTION"
private const val KEY_AUTH_USER_ACCOUNT = "KEY_AUTH_USER_ACCOUNT"
private const val KEY_AUTH_MTLS_CERT_ALIAS = "KEY_AUTH_MTLS_CERT_ALIAS"
private const val KEY_AUTH_MTLS_CERT_ALIAS_CHANGED = "KEY_AUTH_MTLS_CERT_ALIAS_CHANGED"

// KeyChain.choosePrivateKeyAlias: -1 means no port constraint on the host hint.
private const val KEYCHAIN_NO_PORT = -1

// PopupMenu item ids for the wizard "Connection…" menu.
private const val MENU_SET_CERT = 1
private const val MENU_CLEAR_CERT = 2

// nginx answers a missing or invalid client certificate with 400, or with its own 495/496 when it is
// configured to surface them. Apache, IIS and Cloudflare answer 403, handled through ForbiddenException.
private const val HTTP_NGINX_SSL_CERTIFICATE_ERROR = 495
private const val HTTP_NGINX_SSL_CERTIFICATE_REQUIRED = 496
private val CLIENT_CERT_REJECTION_HTTP_CODES = setOf(
    HttpConstants.HTTP_BAD_REQUEST,
    HTTP_NGINX_SSL_CERTIFICATE_ERROR,
    HTTP_NGINX_SSL_CERTIFICATE_REQUIRED,
)

class LoginActivity : AppCompatActivity(), SslUntrustedCertDialog.OnSslUntrustedCertListener, SecurityEnforced {

    private val authenticationViewModel by viewModel<AuthenticationViewModel>()
    private val contextProvider by inject<ContextProvider>()
    private val mdmProvider by inject<MdmProvider>()
    private val clientManager by inject<ClientManager>()

    // Alias (from the Android KeyChain) of the client certificate to present for mTLS during login.
    private var clientCertAlias: String? = null

    /** True once the user picked or removed a certificate on this screen, so null means "removed". */
    private var clientCertAliasChangedByUser = false

    private var loginAction: Byte = ACTION_CREATE
    private var authTokenType: String? = null
    private var userAccount: Account? = null
    private var username: String? = null
    private lateinit var serverBaseUrl: String

    private var oidcSupported = false
    private var preferredUsername: String? = null

    private lateinit var binding: AccountSetupBinding

    // For handling AbstractAccountAuthenticator responses
    private var accountAuthenticatorResponse: AccountAuthenticatorResponse? = null
    private var resultBundle: Bundle? = null
    private var pendingAuthorizationIntent: Intent? = null

    /**
     * True once the browser has been opened for the current attempt. Kept across recreation so a
     * replayed serverInfo result cannot launch a second authorization request: the activity is not
     * configChanges-proof and its ViewModel re-delivers the last result to every new instance.
     */
    private var authorizationRequestLaunched = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Timber.d("onCreate called with intent data: ${intent.data.withoutQuery()}, isTaskRoot: $isTaskRoot")

        if (handleOAuthRedirectOnCreate()) return

        checkPasscodeEnforced(this)

        // Protection against screen recording
        if (!BuildConfig.DEBUG) {
            window.addFlags(FLAG_SECURE)
        } // else, let it go, or taking screenshots & testing will not be possible

        // Get values from intent
        handleDeepLink()
        loginAction = intent.getByteExtra(EXTRA_ACTION, ACTION_CREATE)
        authTokenType = intent.getStringExtra(KEY_AUTH_TOKEN_TYPE)
        userAccount = intent.getParcelableExtra(EXTRA_ACCOUNT)

        // The OAuth redirect intent comes from the browser and carries no extras, so loginAction and
        // userAccount read above are wrong on the instance that handles it: they default to "create a
        // new account". Restore the persisted auth state here, before anything downstream reads them,
        // in particular restoreClientCertAlias() — otherwise the mTLS certificate bound to the account
        // is never loaded and the /status.php request below goes out without a client certificate.
        val isOAuthRedirect = isOAuthRedirectIntent(intent)
        if (isOAuthRedirect && savedInstanceState == null) {
            restoreAuthState()
        }

        // Get values from savedInstanceState
        if (savedInstanceState == null && authTokenType == null && userAccount != null && !isOAuthRedirect) {
            authenticationViewModel.supportsOAuth2((userAccount as Account).name)
        } else if (savedInstanceState != null) {
            authTokenType = savedInstanceState.getString(KEY_AUTH_TOKEN_TYPE)
            savedInstanceState.getString(KEY_SERVER_BASE_URL)?.let { serverBaseUrl = it }
            oidcSupported = savedInstanceState.getBoolean(KEY_OIDC_SUPPORTED)
            savedInstanceState.getString(KEY_CODE_VERIFIER)?.let { authenticationViewModel.codeVerifier = it }
            savedInstanceState.getString(KEY_CODE_CHALLENGE)?.let { authenticationViewModel.codeChallenge = it }
            savedInstanceState.getString(KEY_OIDC_STATE)?.let { authenticationViewModel.oidcState = it }
            authorizationRequestLaunched = savedInstanceState.getBoolean(KEY_AUTHORIZATION_REQUEST_LAUNCHED)
        }

        // edge-to-edge
        enableEdgeToEdgePreSetContentView(true)

        // UI initialization
        binding = AccountSetupBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // edge-to-edge
        enableEdgeToEdgePostSetContentView { inset ->
            binding.root.updatePadding(top = inset.top, bottom = inset.bottom)
        }

        if (loginAction != ACTION_CREATE) {
            binding.accountUsername.isEnabled = false
            binding.accountUsername.isFocusable = false
            userAccount?.let { account ->
                // Prefer preferred_username from id_token (stored in AccountManager) for login_hint,
                // fall back to the account name part (which may be a UUID)
                username = AccountManager.get(this).getUserData(account, KEY_PREFERRED_USERNAME)
                    ?: getUsernameOfAccount(account.name)
            }
        }

        if (savedInstanceState == null) {
            if (isOAuthRedirect) {
                // serverBaseUrl already came from the restored auth state. Deliberately skip
                // getBaseUrl(): its observer calls checkOcServer(), which would race with the
                // redirect handling at the end of onCreate. Fill the url field so the screen stays
                // usable if the flow below fails.
                if (::serverBaseUrl.isInitialized) {
                    binding.hostUrlInput.setText(serverBaseUrl)
                }
            } else if (userAccount != null) {
                authenticationViewModel.getBaseUrl((userAccount as Account).name)
            } else {
                serverBaseUrl = getString(R.string.server_url).trim()
            }

            userAccount?.let {
                AccountUtils.getUsernameForAccount(it)?.let { username ->
                    binding.accountUsername.setText(username)
                }
            }
        } else {
            // Restore UI state
            if (::serverBaseUrl.isInitialized && serverBaseUrl.isNotEmpty()) {
                binding.hostUrlInput.setText(serverBaseUrl)

                if (authTokenType == BASIC_TOKEN_TYPE) {
                    showOrHideBasicAuthFields(shouldBeVisible = true)
                } else if (authTokenType == OAUTH_TOKEN_TYPE) {
                    showOrHideBasicAuthFields(shouldBeVisible = false)
                }
            }
        }

        binding.root.filterTouchesWhenObscured =
            PreferenceUtils.shouldDisallowTouchesWithOtherVisibleWindows(this@LoginActivity)

        restoreClientCertAlias(savedInstanceState)

        initBrandableOptionsUI()

        binding.thumbnail.setOnClickListener { userRequestedServerCheck() }

        binding.embeddedCheckServerButton.setOnClickListener { userRequestedServerCheck() }

        setupHostUrlEnterAction()

        binding.connectionOptionsButton.setOnClickListener { showConnectionMenu(it) }

        binding.loginButton.setOnClickListener {
            if (AccountTypeUtils.getAuthTokenTypeAccessToken(accountType) != authTokenType) { // Basic
                authenticationViewModel.loginBasic(
                    binding.accountUsername.text.toString().trim(),
                    binding.accountPassword.text.toString(),
                    if (loginAction != ACTION_CREATE) userAccount?.name else null
                )
            }
        }

        binding.settingsLink.setOnClickListener {
            val settingsIntent = Intent(this, SettingsActivity::class.java)
            startActivity(settingsIntent)
        }

        accountAuthenticatorResponse = intent.getParcelableExtra(AccountManager.KEY_ACCOUNT_AUTHENTICATOR_RESPONSE)
        accountAuthenticatorResponse?.onRequestContinued()

        initLiveDataObservers()

        if (isOAuthRedirect) {
            processOAuthRedirect()
        }
    }

    /**
     * Processes the OAuth redirect intent once the UI and the observers are in place: exchanges the
     * authorization code, or re-fetches the server info first when the process was killed while the
     * browser was in front.
     *
     * Note: pendingAuthorizationIntent is processed in checkServerType() after getServerInfo()
     * completes (process death recovery flow).
     */
    private fun processOAuthRedirect() {
        val haveServerBaseUrl = ::serverBaseUrl.isInitialized && serverBaseUrl.isNotEmpty()
        if (!haveServerBaseUrl) {
            // No persisted auth state, so there is no server to exchange the code against.
            // Fail visibly instead of crashing later on an uninitialized serverBaseUrl.
            Timber.e("OAuth redirect received but no server base url was persisted")
            clearAuthState()
            binding.serverStatusText.run {
                text = getString(R.string.auth_oauth_error)
                setCompoundDrawablesWithIntrinsicBounds(R.drawable.common_error, 0, 0, 0)
                isVisible = true
            }
        } else if (authenticationViewModel.serverInfo.value?.peekContent()?.getStoredData() == null) {
            // Process death: serverInfo is gone. Re-fetch it before processing the OAuth response.
            // Store the intent as pending — getServerInfoIsSuccess will process it via checkServerType bypass.
            pendingAuthorizationIntent = intent
            authenticationViewModel.getServerInfo(serverBaseUrl)
        } else {
            handleGetAuthorizationCodeResponse(intent)
        }
    }

    /**
     * Restores the mTLS client certificate alias: from saved state on recreate, from the existing
     * account on re-login, or none on a fresh login. Keeps [clientManager]'s transient alias in sync
     * so the login connection (server check + login) presents the right certificate before the
     * account exists.
     */
    private fun restoreClientCertAlias(savedInstanceState: Bundle?) {
        clientCertAliasChangedByUser =
            savedInstanceState?.getBoolean(KEY_AUTH_MTLS_CERT_ALIAS_CHANGED) ?: false
        clientCertAlias = if (savedInstanceState != null) {
            savedInstanceState.getString(KEY_AUTH_MTLS_CERT_ALIAS)
        } else {
            // Keyed on userAccount rather than loginAction: on the OAuth redirect leg the account is
            // recovered from the persisted auth state, and keying on loginAction there used to drop
            // the certificate. A fresh login has no account and correctly resolves to null.
            userAccount?.let {
                AccountManager.get(this).getUserData(it, AccountUtils.Constants.KEY_MTLS_CERT_ALIAS)
            }
        }
        clientManager.loginClientCertAlias = clientCertAlias
        updateClientCertStatus()
    }

    /** An OAuth redirect is an intent whose data carries either an authorization code or an error. */
    private fun isOAuthRedirectIntent(intent: Intent): Boolean =
        intent.data != null &&
                (intent.data?.getQueryParameter("code") != null || intent.data?.getQueryParameter("error") != null)

    /**
     * If this onCreate is an OAuth redirect, either forward it to the existing instance
     * (when not task root) or let it proceed. Otherwise, track this instance so the
     * redirect instance can finish it later (see [launchFileDisplayActivity]).
     * @return true if onCreate should return early (redirect was forwarded).
     */
    private fun handleOAuthRedirectOnCreate(): Boolean {
        val hasOAuthData = isOAuthRedirectIntent(intent)

        if (hasOAuthData) {
            Timber.d("OAuth redirect detected with code or error parameter")
            if (!isTaskRoot) {
                Timber.d("Not task root, forwarding OAuth redirect to existing LoginActivity instance")
                val newIntent = Intent(this, LoginActivity::class.java)
                newIntent.data = intent.data
                newIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                startActivity(newIntent)
                finish()
                return true
            }
        } else {
            // Not an OAuth redirect — track this instance so the redirect instance
            // can finish it later (see companion object and launchFileDisplayActivity).
            orphanedInstance = java.lang.ref.WeakReference(this)
        }
        return false
    }

    private fun handleDeepLink() {
        if (intent.data != null && intent.data?.getQueryParameter("code") == null && intent.data?.getQueryParameter("error") == null) {
            authenticationViewModel.launchedFromDeepLink = true
            if (getAccounts(baseContext).isNotEmpty()) {
                launchFileDisplayActivity()
            } else {
                showMessageInSnackbar(
                    message = baseContext.getString(R.string.uploader_wrn_no_account_title),
                    duration = SNACKBAR_DURATION_ERROR_MS
                )
            }
        }
    }

    private fun launchFileDisplayActivity() {
        // Finish the orphaned LoginActivity in the main task (if any).
        // During re-auth, startActivityForResult forces the first instance into the main
        // task. This second instance (OAuth redirect) runs in its own task and can't reach
        // the first via task flags, so we finish it directly via the static reference.
        var mainTaskId = -1
        orphanedInstance?.get()?.let { other ->
            if (other !== this) {
                Timber.d("Finishing orphaned LoginActivity in main task")
                mainTaskId = other.taskId
                other.finish()
            }
        }
        orphanedInstance = null

        if (mainTaskId != -1) {
            // The main task already has FileDisplayActivity. Bring it to the foreground
            // and finish this instance. Just calling finish() would leave the browser on top.
            val am = getSystemService(android.content.Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            am.moveTaskToFront(mainTaskId, 0)
            finish()
            return
        }

        val newIntent = Intent(this, FileDisplayActivity::class.java)
        if (authenticationViewModel.launchedFromDeepLink) {
            newIntent.data = intent.data
        }
        newIntent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        startActivity(newIntent)
        finish()
    }

    private fun initLiveDataObservers() {
        // LiveData observers
        authenticationViewModel.legacyWebfingerHost.observe(this) { event ->
            when (val uiResult = event.peekContent()) {
                is UIResult.Loading -> getLegacyWebfingerIsLoading()
                is UIResult.Success -> getLegacyWebfingerIsSuccess(uiResult)
                is UIResult.Error -> getLegacyWebfingerIsError(uiResult)
            }
        }

        authenticationViewModel.serverInfo.observe(this) { event ->
            when (val uiResult = event.peekContent()) {
                is UIResult.Loading -> getServerInfoIsLoading()
                is UIResult.Success -> getServerInfoIsSuccess(uiResult)
                is UIResult.Error -> getServerInfoIsError(uiResult)
            }
        }

        authenticationViewModel.loginResult.observe(this) { event ->
            when (val uiResult = event.peekContent()) {
                is UIResult.Loading -> loginIsLoading()
                is UIResult.Success -> loginIsSuccess(uiResult)
                is UIResult.Error -> loginIsError(uiResult)
            }
        }

        authenticationViewModel.accountDiscovery.observe(this) {
            if (it.peekContent() is UIResult.Success) {
                notifyDocumentsProviderRoots(applicationContext)
                if (authenticationViewModel.launchedFromDeepLink ||
                    (isTaskRoot && accountAuthenticatorResponse == null)
                ) {
                    launchFileDisplayActivity()
                } else {
                    finish()
                }
            } else {
                binding.authStatusText.run {
                    text = context.getString(R.string.login_account_preparing)
                    isVisible = true
                    setCompoundDrawablesWithIntrinsicBounds(R.drawable.progress_small, 0, 0, 0)
                }
            }
        }

        authenticationViewModel.supportsOAuth2.observe(this) { event ->
            when (val uiResult = event.peekContent()) {
                is UIResult.Loading -> {}
                is UIResult.Success -> updateAuthTokenTypeAndInstructions(uiResult)
                is UIResult.Error -> showErrorInToast(
                    genericErrorMessageId = R.string.supports_oauth2_error,
                    throwable = uiResult.error
                )
            }
        }

        // Registered once, and with EventObserver so the result is consumed: a re-delivered or
        // doubly-observed token response would otherwise start a second parallel login.
        authenticationViewModel.requestToken.observe(this, Event.EventObserver { uiResult ->
            onRequestTokenResult(uiResult)
        })

        authenticationViewModel.baseUrl.observe(this) { event ->
            when (val uiResult = event.peekContent()) {
                is UIResult.Loading -> {}
                is UIResult.Success -> updateBaseUrlAndHostInput(uiResult)
                is UIResult.Error -> showErrorInToast(
                    genericErrorMessageId = R.string.get_base_url_error,
                    throwable = uiResult.error
                )
            }
        }
    }

    private fun getLegacyWebfingerIsLoading() {
        binding.webfingerStatusText.run {
            text = getString(R.string.auth_testing_connection)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.progress_small, 0, 0, 0)
            isVisible = true
        }
    }

    private fun getLegacyWebfingerIsSuccess(uiResult: UIResult.Success<String>) {
        val serverUrl = uiResult.data ?: return
        username = binding.webfingerUsername.text.toString()
        binding.webfingerLayout.isVisible = false
        binding.mainLoginLayout.isVisible = true
        binding.hostUrlInput.setText(serverUrl)
        checkOcServer()
    }

    private fun getLegacyWebfingerIsError(uiResult: UIResult.Error<String>) {
        if (uiResult.error is NoNetworkConnectionException) {
            binding.webfingerStatusText.run {
                text = getString(R.string.error_no_network_connection)
                setCompoundDrawablesWithIntrinsicBounds(R.drawable.no_network, 0, 0, 0)
            }
        } else {
            binding.webfingerStatusText.run {
                text = uiResult.getThrowableOrNull()?.parseError("", resources, true)
                setCompoundDrawablesWithIntrinsicBounds(R.drawable.common_error, 0, 0, 0)
            }
        }
        binding.webfingerStatusText.isVisible = true
    }

    // ENTER (hardware key) and the soft-keyboard action (Go / Done checkmark) run the ">" check.
    private fun setupHostUrlEnterAction() {
        binding.hostUrlInput.setOnEditorActionListener { _, actionId, event ->
            val imeActionTriggered = actionId == EditorInfo.IME_ACTION_GO ||
                    actionId == EditorInfo.IME_ACTION_DONE ||
                    actionId == EditorInfo.IME_ACTION_SEND
            val hardwareEnterPressed =
                event?.keyCode == KeyEvent.KEYCODE_ENTER && event.action == KeyEvent.ACTION_DOWN
            if (imeActionTriggered || hardwareEnterPressed) {
                userRequestedServerCheck()
                true
            } else {
                false
            }
        }
    }

    /**
     * A server check the user actually asked for, which starts a new attempt and so may open the
     * browser again. Kept apart from [checkOcServer] because that one is also reached from replayed
     * LiveData observers after the activity is recreated, where re-opening the browser is the bug.
     */
    private fun userRequestedServerCheck() {
        authorizationRequestLaunched = false
        checkOcServer()
    }

    private fun checkOcServer() {
        val uri = binding.hostUrlInput.text.toString().trim()
        if (uri.isNotEmpty()) {
            authenticationViewModel.getServerInfo(serverUrl = uri, loginAction == ACTION_CREATE)
        } else {
            binding.serverStatusText.run {
                text = getString(R.string.auth_can_not_auth_against_server).also { Timber.d(it) }
                isVisible = true
            }
        }
    }

    private fun getServerInfoIsSuccess(uiResult: UIResult.Success<ServerInfo>) {
        updateCenteredRefreshButtonVisibility(shouldBeVisible = false)
        uiResult.data?.run {
            val serverInfo = this
            serverBaseUrl = baseUrl
            binding.hostUrlInput.run {
                setText(baseUrl)
                doAfterTextChanged {
                    //If user modifies url, reset fields and force him to check url again
                    if (authenticationViewModel.serverInfo.value == null || baseUrl != binding.hostUrlInput.text.toString()) {
                        showOrHideBasicAuthFields(shouldBeVisible = false)
                        binding.loginButton.isVisible = false
                        binding.serverStatusText.run {
                            text = ""
                            visibility = INVISIBLE
                        }
                    }
                }
            }

            binding.serverStatusText.run {
                if (isSecureConnection) {
                    text = getString(R.string.auth_secure_connection)
                    setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_lock, 0, 0, 0)
                    checkServerType(serverInfo)
                } else {
                    text = getString(R.string.auth_connection_established)
                    setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_lock_open, 0, 0, 0)
                    val builder = AlertDialog.Builder(context)
                    builder.apply {
                        setTitle(context.getString(R.string.insecure_http_url_title_dialog))
                        setMessage(context.getString(R.string.insecure_http_url_message_dialog))
                        setPositiveButton(R.string.insecure_http_url_continue_button) { dialog, which ->
                            checkServerType(serverInfo)
                        }
                        setNegativeButton(android.R.string.cancel) { dialog, which ->
                            showOrHideBasicAuthFields(shouldBeVisible = false)
                        }
                        setCancelable(false)
                        show()
                    }
                }
                isVisible = true
            }
        }
    }

    private fun checkServerType(serverInfo: ServerInfo) {
        // If we have a pending OAuth response (process death recovery), process it now
        // that serverInfo has been re-fetched, instead of starting a new auth flow.
        pendingAuthorizationIntent?.let { pendingIntent ->
            pendingAuthorizationIntent = null
            authTokenType = OAUTH_TOKEN_TYPE
            if (serverInfo is ServerInfo.OIDCServer) {
                oidcSupported = true
            }
            handleGetAuthorizationCodeResponse(pendingIntent)
            return
        }

        when (serverInfo) {
            is ServerInfo.BasicServer -> {
                authTokenType = BASIC_TOKEN_TYPE
                oidcSupported = false
                showOrHideBasicAuthFields(shouldBeVisible = true)
                binding.accountUsername.doAfterTextChanged { updateLoginButtonVisibility() }
                binding.accountPassword.doAfterTextChanged { updateLoginButtonVisibility() }
            }

            is ServerInfo.OAuth2Server -> {
                showOrHideBasicAuthFields(shouldBeVisible = false)
                authTokenType = OAUTH_TOKEN_TYPE
                oidcSupported = false

                val oauth2authorizationEndpoint =
                    Uri.parse("$serverBaseUrl${File.separator}${getString(R.string.oauth2_url_endpoint_auth)}")
                performGetAuthorizationCodeRequest(oauth2authorizationEndpoint)
            }

            is ServerInfo.OIDCServer -> {
                showOrHideBasicAuthFields(shouldBeVisible = false)
                authTokenType = OAUTH_TOKEN_TYPE
                oidcSupported = true
                val webFingerClientId = serverInfo.webFingerClientId
                val webFingerScopes = serverInfo.webFingerScopes
                if (webFingerClientId != null) {
                    performGetAuthorizationCodeRequest(
                        authorizationEndpoint = serverInfo.oidcServerConfiguration.authorizationEndpoint.toUri(),
                        clientId = webFingerClientId,
                        webFingerScopes = webFingerScopes,
                    )
                } else {
                    val registrationEndpoint = serverInfo.oidcServerConfiguration.registrationEndpoint
                    if (registrationEndpoint != null) {
                        registerClient(
                            authorizationEndpoint = serverInfo.oidcServerConfiguration.authorizationEndpoint.toUri(),
                            registrationEndpoint = registrationEndpoint,
                            webFingerScopes = webFingerScopes,
                        )
                    } else {
                        performGetAuthorizationCodeRequest(
                            authorizationEndpoint = serverInfo.oidcServerConfiguration.authorizationEndpoint.toUri(),
                            webFingerScopes = webFingerScopes,
                        )
                    }
                }
            }

            else -> {
                binding.serverStatusText.run {
                    text = getString(R.string.auth_unsupported_auth_method)
                    setCompoundDrawablesWithIntrinsicBounds(R.drawable.common_error, 0, 0, 0)
                    isVisible = true
                }
            }
        }
    }

    private fun getServerInfoIsLoading() {
        binding.serverStatusText.run {
            text = getString(R.string.auth_testing_connection)
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.progress_small, 0, 0, 0)
            isVisible = true
        }
    }

    private fun getServerInfoIsError(uiResult: UIResult.Error<ServerInfo>) {
        updateCenteredRefreshButtonVisibility(shouldBeVisible = true)

        // Failing here on the OAuth return leg strands the flow. The authorization code is single-use
        // and short-lived, so it is already dead: drop it instead of letting checkServerType() replay
        // it on the next attempt (which would fail with a misleading authorization error), and drop
        // the persisted auth state so a retry starts a clean browser round trip.
        if (pendingAuthorizationIntent != null) {
            Timber.w("Server check failed while handling the OAuth redirect; discarding the authorization code")
            pendingAuthorizationIntent = null
            clearAuthState()
        }
        // Keep the screen recoverable: the redirect instance may have an empty url field.
        if (binding.hostUrlInput.text.isNullOrBlank() && ::serverBaseUrl.isInitialized && serverBaseUrl.isNotEmpty()) {
            binding.hostUrlInput.setText(serverBaseUrl)
        }

        when {
            uiResult.error is CertificateCombinedException ->
                showUntrustedCertDialog(uiResult.error)

            uiResult.error is OpencloudVersionNotSupportedException -> binding.serverStatusText.run {
                text = getString(R.string.server_not_supported)
                setCompoundDrawablesWithIntrinsicBounds(R.drawable.common_error, 0, 0, 0)
            }

            uiResult.error is NoNetworkConnectionException -> binding.serverStatusText.run {
                text = getString(R.string.error_no_network_connection)
                setCompoundDrawablesWithIntrinsicBounds(R.drawable.no_network, 0, 0, 0)
            }

            uiResult.error is SSLErrorException && uiResult.error.code == SSLErrorCode.NOT_HTTP_ALLOWED -> binding.serverStatusText.run {
                text = getString(R.string.ssl_connection_not_secure)
                setCompoundDrawablesWithIntrinsicBounds(R.drawable.common_error, 0, 0, 0)
            }

            isPossibleClientCertRejection(uiResult.error) -> binding.serverStatusText.run {
                text = getString(R.string.auth_forbidden_check_client_cert)
                setCompoundDrawablesWithIntrinsicBounds(R.drawable.common_error, 0, 0, 0)
            }

            else -> binding.serverStatusText.run {
                text = uiResult.error?.parseError("", resources, true)
                setCompoundDrawablesWithIntrinsicBounds(R.drawable.common_error, 0, 0, 0)
            }
        }
        binding.serverStatusText.isVisible = true
        showOrHideBasicAuthFields(shouldBeVisible = false)
    }

    /**
     * A server behind mTLS turns down a request without an accepted client certificate in several ways:
     * Apache, IIS and Cloudflare answer 403, nginx answers 400 (or 495/496). During login none of these
     * means anything else in practice, so point at the certificate rather than at a generic HTTP error.
     */
    private fun isPossibleClientCertRejection(error: Throwable?): Boolean = when (error) {
        is ForbiddenException, is SpecificForbiddenException -> true
        is UnhandledHttpCodeException -> error.httpCode in CLIENT_CERT_REJECTION_HTTP_CODES
        else -> false
    }

    private fun loginIsSuccess(uiResult: UIResult.Success<String>) {
        binding.authStatusText.run {
            isVisible = false
            text = ""
        }

        // Return result to account authenticator, multiaccount does not work without this
        val accountName = uiResult.data!!
        val intent = Intent()
        intent.putExtra(AccountManager.KEY_ACCOUNT_NAME, accountName)
        intent.putExtra(AccountManager.KEY_ACCOUNT_TYPE, contextProvider.getString(R.string.account_type))
        resultBundle = intent.extras
        setResult(Activity.RESULT_OK, intent)

        val account = Account(accountName, contextProvider.getString(R.string.account_type))
        val am = AccountManager.get(this)

        // Store preferred_username from id_token for login_hint on re-login
        preferredUsername?.let { am.setUserData(account, KEY_PREFERRED_USERNAME, it) }

        // Store OIDC issuer from webfinger so AccountAuthenticator can do OIDC discovery
        // against the correct IDP (not the cloud server which may proxy stale config)
        val serverInfo = authenticationViewModel.serverInfo.value?.peekContent()?.getStoredData()
        if (serverInfo is ServerInfo.OIDCServer) {
            am.setUserData(account, KEY_OIDC_ISSUER, serverInfo.oidcServerConfiguration.issuer)
        }

        // Persist the mTLS client certificate chosen during login to the account, then clear the
        // login-time transient so it does not leak into later anonymous clients. Only write when this
        // screen actually holds a certificate or the user explicitly changed it: a re-login instance
        // that failed to resolve the account's alias must not silently wipe it, which would break
        // every subsequent connection and leave reinstalling as the only way out.
        if (clientCertAlias != null || clientCertAliasChangedByUser || loginAction == ACTION_CREATE) {
            am.setUserData(account, AccountUtils.Constants.KEY_MTLS_CERT_ALIAS, clientCertAlias?.takeIf { it.isNotBlank() })
        }
        clientManager.loginClientCertAlias = null

        authenticationViewModel.discoverAccount(accountName = accountName, discoveryNeeded = loginAction == ACTION_CREATE)
        clearAuthState()
    }

    private fun loginIsLoading() {
        binding.authStatusText.run {
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.progress_small, 0, 0, 0)
            isVisible = true
            text = getString(R.string.auth_trying_to_login)
        }
    }

    private fun loginIsError(uiResult: UIResult.Error<String>) {
        when (uiResult.error) {
            is NoNetworkConnectionException, is ServerNotReachableException -> {
                binding.serverStatusText.run {
                    text = getString(R.string.error_no_network_connection)
                    setCompoundDrawablesWithIntrinsicBounds(R.drawable.no_network, 0, 0, 0)
                }
                showOrHideBasicAuthFields(shouldBeVisible = false)
            }

            else -> {
                binding.serverStatusText.isVisible = false
                binding.authStatusText.run {
                    text = uiResult.error?.parseError("", resources, true)
                    isVisible = true
                    setCompoundDrawablesWithIntrinsicBounds(R.drawable.common_error, 0, 0, 0)
                }
            }
        }
        clearAuthState()
    }

    /**
     * Register client if possible.
     */
    private fun registerClient(
        authorizationEndpoint: Uri,
        registrationEndpoint: String,
        webFingerScopes: List<String>? = null,
    ) {
        authenticationViewModel.registerClient(registrationEndpoint)
        authenticationViewModel.registerClient.observe(this) {
            when (val uiResult = it.peekContent()) {
                is UIResult.Loading -> {}
                is UIResult.Success -> {
                    Timber.d("Client registered: ${it.peekContent().getStoredData()}")
                    uiResult.data?.let { clientRegistrationInfo ->
                        performGetAuthorizationCodeRequest(
                            authorizationEndpoint = authorizationEndpoint,
                            clientId = clientRegistrationInfo.clientId,
                            webFingerScopes = webFingerScopes,
                        )
                    }
                }

                is UIResult.Error -> {
                    Timber.e(uiResult.error, "Client registration failed.")
                    performGetAuthorizationCodeRequest(authorizationEndpoint, webFingerScopes = webFingerScopes)
                }
            }
        }
    }

    /**
     * Whether the login browser tab should be ephemeral (no cookies shared with the normal browser).
     *
     * - Only account on the device (or none yet): shared session, so an existing IDP session
     *   (SSO, MFA already done) can be reused, both when adding it and when re-logging in later.
     * - Other accounts exist: ephemeral, because a shared session could silently hand back an account
     *   that is already signed in there - when adding another account, or re-logging in one of several.
     *
     * Browsers without ephemeral support (e.g. Chrome < 136, Firefox) ignore this and open a normal tab.
     */
    private fun shouldUseEphemeralBrowserSession(): Boolean {
        val accountsOnDevice = getAccounts(this).toList()

        val isReLogin = loginAction != ACTION_CREATE
        val otherAccounts = if (isReLogin) {
            // The account being re-logged-in is already on the device, it doesn't count as another one
            accountsOnDevice.filter { it.name != userAccount?.name }
        } else {
            accountsOnDevice
        }

        return otherAccounts.isNotEmpty()
    }

    private fun performGetAuthorizationCodeRequest(
        authorizationEndpoint: Uri,
        clientId: String = getString(R.string.oauth2_client_id),
        webFingerScopes: List<String>? = null,
    ) {
        if (authorizationRequestLaunched) {
            Timber.d("Authorization request already launched for this attempt, not opening the browser again")
            return
        }
        Timber.d("A browser should be opened now to authenticate this user.")

        val customTabsBuilder: CustomTabsIntent.Builder = CustomTabsIntent.Builder()
        val ephemeral = shouldUseEphemeralBrowserSession()
        Timber.d("Custom Tab: requesting ephemeral browsing=$ephemeral")
        customTabsBuilder.setEphemeralBrowsingEnabled(ephemeral)
        val customTabsIntent: CustomTabsIntent = customTabsBuilder.build()

        // Add flags to improve compatibility with Firefox and other browsers
        // FLAG_ACTIVITY_NEW_TASK ensures the browser opens in a separate task,
        // which helps Firefox properly handle the OAuth redirect back to the app
        customTabsIntent.intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        val scope = if (!oidcSupported) {
            ""
        } else if (webFingerScopes != null) {
            webFingerScopes.joinToString(" ")
        } else {
            mdmProvider.getBrandingString(CONFIGURATION_OAUTH2_OPEN_ID_SCOPE, R.string.oauth2_openid_scope)
        }

        val authorizationEndpointUri = OAuthUtils.buildAuthorizationRequest(
            authorizationEndpoint = authorizationEndpoint,
            redirectUri = OAuthUtils.buildRedirectUri(applicationContext).toString(),
            clientId = clientId,
            responseType = ResponseType.CODE.string,
            scope = scope,
            prompt = if (oidcSupported) OAuthUtils.getPrompt(loginAction, mdmProvider) else "",
            codeChallenge = authenticationViewModel.codeChallenge,
            state = authenticationViewModel.oidcState,
            username = username,
            sendLoginHintAndUser = mdmProvider.getBrandingBoolean(mdmKey = CONFIGURATION_SEND_LOGIN_HINT_AND_USER,
                booleanKey = R.bool.send_login_hint_and_user),
        )
                Timber.d("A browser should be opened now to authenticate this user is $authorizationEndpointUri ")


        try {
            saveAuthState()
            customTabsIntent.launchUrl(
                this,
                authorizationEndpointUri
            )
            authorizationRequestLaunched = true
        } catch (e: ActivityNotFoundException) {
            binding.serverStatusText.visibility = INVISIBLE
            showMessageInSnackbar(message = this.getString(R.string.file_list_no_app_for_perform_action))
            Timber.e("No Activity found to handle Intent")
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Timber.d("onNewIntent received with data: ${intent.data.withoutQuery()}")
        if (!::binding.isInitialized) {
            Timber.w("onNewIntent received before binding initialized, ignoring OAuth response")
            return
        }
        setIntent(intent)
        handleGetAuthorizationCodeResponse(intent)
    }

    private fun handleGetAuthorizationCodeResponse(intent: Intent) {
        authorizationRequestLaunched = false
        val authorizationCode = intent.data?.getQueryParameter("code")
        val state = intent.data?.getQueryParameter("state")

        if (state != authenticationViewModel.oidcState) {
            Timber.e("OAuth: state mismatch (expected=${authenticationViewModel.oidcState}, got=$state). Finishing.")
            showMessageInSnackbar(message = getString(R.string.auth_oauth_error), duration = SNACKBAR_DURATION_ERROR_MS)
            finish()
        } else {
            if (authorizationCode != null) {
                Timber.d("Authorization code received. Let's exchange it for access token")
                exchangeAuthorizationCodeForTokens(authorizationCode)
            } else {
                val authorizationError = intent.data?.getQueryParameter("error")
                val authorizationErrorDescription = intent.data?.getQueryParameter("error_description")

                Timber.e("OAuth request to get authorization code failed. Error: [$authorizationError]." +
                        " Error description: [$authorizationErrorDescription]")
                val authorizationException =
                    if (authorizationError == "access_denied") UnauthorizedException() else Throwable("An unknown authorization error has " +
                            "occurred")
                updateOAuthStatusIconAndText(authorizationException)
            }
        }
    }

    /**
     * OAuth step 2: Exchange the received authorization code for access and refresh tokens
     */
    private fun exchangeAuthorizationCodeForTokens(authorizationCode: String) {
        binding.serverStatusText.text = getString(R.string.auth_getting_authorization)

        val clientRegistrationInfo = authenticationViewModel.registerClient.value?.peekContent()?.getStoredData()

        // Use oidc discovery one, or build an oauth endpoint using serverBaseUrl + Setup string.
        val tokenEndPoint: String

        // Determine clientId and clientSecret
        val (clientId, clientSecret) = if (clientRegistrationInfo?.clientId != null && clientRegistrationInfo.clientSecret != null) {
            Pair(clientRegistrationInfo.clientId, clientRegistrationInfo.clientSecret as String)
        } else {
            // May be overridden below by serverInfo.webFingerClientId if available
            Pair(getString(R.string.oauth2_client_id), getString(R.string.oauth2_client_secret))
        }

        var clientIdForRequest: String? = null
        var clientSecretForRequest: String? = null
        var clientAuth: String

        val serverInfo = authenticationViewModel.serverInfo.value?.peekContent()?.getStoredData()
        if (serverInfo is ServerInfo.OIDCServer) {
            tokenEndPoint = serverInfo.oidcServerConfiguration.tokenEndpoint

            // Use webfinger-provided clientId if available, otherwise keep registration/default
            val effectiveClientId = serverInfo.webFingerClientId ?: clientId

            // RFC 7636: Public clients (token_endpoint_auth_method: none) must not send Authorization header
            if (serverInfo.oidcServerConfiguration.isTokenEndpointAuthMethodNone()) {
                clientAuth = ""
                clientIdForRequest = effectiveClientId
            } else if (serverInfo.oidcServerConfiguration.isTokenEndpointAuthMethodSupportedClientSecretPost()) {
                // For client_secret_post, credentials go in body, not Authorization header
                clientAuth = ""
                clientIdForRequest = effectiveClientId
                clientSecretForRequest = clientSecret
            } else {
                // For other methods (e.g., client_secret_basic), use Basic auth header
                clientAuth = OAuthUtils.getClientAuth(clientSecret, effectiveClientId)
            }
        } else {
            tokenEndPoint = "$serverBaseUrl${File.separator}${contextProvider.getString(R.string.oauth2_url_endpoint_access)}"
            clientAuth = OAuthUtils.getClientAuth(clientSecret, clientId)
        }

        val scope = resources.getString(R.string.oauth2_openid_scope)

        val requestToken = TokenRequest.AccessToken(
            baseUrl = serverBaseUrl,
            tokenEndpoint = tokenEndPoint,
            clientAuth = clientAuth,
            scope = scope,
            clientId = clientIdForRequest,
            clientSecret = clientSecretForRequest,
            authorizationCode = authorizationCode,
            redirectUri = OAuthUtils.buildRedirectUri(applicationContext).toString(),
            codeVerifier = authenticationViewModel.codeVerifier
        )

        authenticationViewModel.requestToken(requestToken)
    }

    /**
     * Handles the result of the token request. Registered once in [initLiveDataObservers].
     */
    private fun onRequestTokenResult(uiResult: UIResult<TokenResponse>) {
        val clientRegistrationInfo = authenticationViewModel.registerClient.value?.peekContent()?.getStoredData()
        val serverInfo = authenticationViewModel.serverInfo.value?.peekContent()?.getStoredData()

        when (uiResult) {
            is UIResult.Loading -> {}
            is UIResult.Success -> {
                Timber.d("Tokens received, trying to login, creating account and adding it to account manager")
                val tokenResponse = uiResult.data ?: return

                // Extract preferred_username from id_token for login_hint on re-login
                preferredUsername = extractPreferredUsernameFromIdToken(tokenResponse.idToken)
                Timber.d("Preferred username from id_token: $preferredUsername")

                // When webfinger provides a client_id without dynamic registration,
                // store it so AccountAuthenticator can use it for token refresh
                val effectiveClientRegistrationInfo = clientRegistrationInfo
                    ?: (serverInfo as? ServerInfo.OIDCServer)?.webFingerClientId?.let { wfClientId ->
                        ClientRegistrationInfo(
                            clientId = wfClientId,
                            clientSecret = null,
                            clientIdIssuedAt = null,
                            clientSecretExpiration = 0,
                        )
                    }

                // Scope priority: webfinger scopes > MDM/string-resource > token response
                val webFingerScopes = if (serverInfo is ServerInfo.OIDCServer) {
                    serverInfo.webFingerScopes
                } else {
                    null
                }
                val effectiveScope = if (!oidcSupported) {
                    tokenResponse.scope
                } else if (webFingerScopes != null) {
                    webFingerScopes.joinToString(" ")
                } else {
                    mdmProvider.getBrandingString(CONFIGURATION_OAUTH2_OPEN_ID_SCOPE, R.string.oauth2_openid_scope)
                }

                authenticationViewModel.loginOAuth(
                    serverBaseUrl = serverBaseUrl,
                    username = tokenResponse.additionalParameters?.get(KEY_USER_ID).orEmpty(),
                    authTokenType = OAUTH_TOKEN_TYPE,
                    accessToken = tokenResponse.accessToken,
                    refreshToken = tokenResponse.refreshToken.orEmpty(),
                    scope = effectiveScope,
                    updateAccountWithUsername = if (loginAction != ACTION_CREATE) userAccount?.name else null,
                    clientRegistrationInfo = effectiveClientRegistrationInfo
                )
            }

            is UIResult.Error -> {
                Timber.e(uiResult.error, "OAuth request to exchange authorization code for tokens failed")
                updateOAuthStatusIconAndText(uiResult.error)
            }
        }
    }

    private fun updateAuthTokenTypeAndInstructions(uiResult: UIResult<Boolean?>) {
        val supportsOAuth2 = uiResult.getStoredData()
        authTokenType = if (supportsOAuth2 != null && supportsOAuth2) OAUTH_TOKEN_TYPE else BASIC_TOKEN_TYPE

        binding.instructionsMessage.run {
            if (loginAction == ACTION_UPDATE_EXPIRED_TOKEN) {
                text =
                    if (AccountTypeUtils.getAuthTokenTypeAccessToken(accountType) == authTokenType) {
                        getString(R.string.auth_expired_oauth_token_toast)
                    } else {
                        getString(R.string.auth_expired_basic_auth_toast)
                    }
                isVisible = true
            } else {
                isVisible = false
            }
        }
    }

    private fun updateBaseUrlAndHostInput(uiResult: UIResult<String>) {
        uiResult.getStoredData()?.let { serverUrl ->
            serverBaseUrl = serverUrl

            binding.hostUrlInput.run {
                setText(serverBaseUrl)
                isEnabled = false
                isFocusable = false
            }

            if (loginAction != ACTION_CREATE && serverBaseUrl.isNotEmpty()) {
                checkOcServer()
            }
        }
    }

    /**
     * Show untrusted cert dialog
     */
    private fun showUntrustedCertDialog(certificateCombinedException: CertificateCombinedException) { // Show a dialog with the certificate info
        val dialog = SslUntrustedCertDialog.newInstanceForFullSslError(certificateCombinedException)
        val fm = supportFragmentManager
        val ft = fm.beginTransaction()
        ft.addToBackStack(null)
        dialog.show(ft, UNTRUSTED_CERT_DIALOG_TAG)
    }

    override fun onSavedCertificate() {
        Timber.d("Server certificate is trusted")
        userRequestedServerCheck()
    }

    override fun onCancelCertificate() {
        Timber.d("Server certificate is not trusted")
        binding.serverStatusText.run {
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_warning, 0, 0, 0)
            text = getString(R.string.ssl_certificate_not_trusted)
        }
    }

    override fun onFailedSavingCertificate() {
        Timber.d("Server certificate could not be saved")
        binding.serverStatusText.run {
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.ic_warning, 0, 0, 0)
            text = getString(R.string.ssl_validator_not_saved)
        }
    }

    /* Show or hide Basic Auth fields and reset its values */
    private fun showOrHideBasicAuthFields(shouldBeVisible: Boolean) {
        binding.accountUsernameContainer.run {
            isVisible = shouldBeVisible
            isFocusable = shouldBeVisible
            isEnabled = shouldBeVisible
            if (shouldBeVisible) requestFocus()
        }
        binding.accountPasswordContainer.run {
            isVisible = shouldBeVisible
            isFocusable = shouldBeVisible
            isEnabled = shouldBeVisible
        }

        if (!shouldBeVisible) {
            binding.accountUsername.setText("")
            binding.accountPassword.setText("")
        }

        binding.authStatusText.run {
            isVisible = false
            text = ""
        }
        binding.loginButton.isVisible = false
    }

    private fun updateCenteredRefreshButtonVisibility(shouldBeVisible: Boolean) {
        if (!contextProvider.getBoolean(R.bool.show_server_url_input)) {
            binding.centeredRefreshButton.isVisible = shouldBeVisible
        }
    }

    private fun initBrandableOptionsUI() {
        val showInput = mdmProvider.getBrandingBoolean(mdmKey = CONFIGURATION_SERVER_URL_INPUT_VISIBILITY, booleanKey = R.bool.show_server_url_input)
        binding.hostUrlFrame.isVisible = showInput
        binding.centeredRefreshButton.isVisible = !showInput
        if (!showInput) {
            binding.centeredRefreshButton.setOnClickListener { userRequestedServerCheck() }
        }

        val url = mdmProvider.getBrandingString(mdmKey = CONFIGURATION_SERVER_URL, stringKey = R.string.server_url)
        if (url.isNotEmpty()) {
            binding.hostUrlInput.setText(url)
        }

        binding.loginLayout.run {
            if (contextProvider.getBoolean(R.bool.use_login_background_image)) {
                binding.loginBackgroundImage.isVisible = true
            } else {
                setBackgroundColor(resources.getColor(R.color.login_background_color))
            }
        }

        binding.welcomeLink.run {
            if (contextProvider.getBoolean(R.bool.show_welcome_link)) {
                isVisible = true
                text = contextProvider.getString(R.string.login_welcome_text).takeUnless { it.isBlank() }
                    ?: String.format(contextProvider.getString(R.string.auth_register), contextProvider.getString(R.string.app_name))
                setOnClickListener {
                    setResult(Activity.RESULT_CANCELED)
                    goToUrl(url = getString(R.string.welcome_link_url))
                }
            } else {
                isVisible = false
            }
        }

        val legacyWebfingerLookupServer = mdmProvider.getBrandingString(NO_MDM_RESTRICTION_YET, R.string.webfinger_lookup_server)
        val shouldShowLegacyWebfingerFlow = loginAction == ACTION_CREATE && legacyWebfingerLookupServer.isNotBlank()
        binding.webfingerLayout.isVisible = shouldShowLegacyWebfingerFlow
        binding.mainLoginLayout.isVisible = !shouldShowLegacyWebfingerFlow

        if (shouldShowLegacyWebfingerFlow) {
            binding.webfingerButton.setOnClickListener {
                val webfingerUsername = binding.webfingerUsername.text.toString()
                if (webfingerUsername.isNotEmpty()) {
                    authenticationViewModel.getLegacyWebfingerHost(
                        legacyWebfingerLookupServer,
                        webfingerUsername
                    )
                } else {
                    binding.webfingerStatusText.run {
                        text = getString(R.string.error_webfinger_username_empty).also { Timber.d(it) }
                        setCompoundDrawablesWithIntrinsicBounds(R.drawable.common_error, 0, 0, 0)
                        isVisible = true
                    }
                }
            }
        }
    }

    private fun updateOAuthStatusIconAndText(authorizationException: Throwable?) {
        if (!::binding.isInitialized) {
            Timber.w("updateOAuthStatusIconAndText called before binding initialized, ignoring")
            return
        }
        binding.serverStatusText.run {
            setCompoundDrawablesWithIntrinsicBounds(R.drawable.common_error, 0, 0, 0)
            text =
                if (authorizationException is UnauthorizedException) {
                    getString(R.string.auth_oauth_error_access_denied)
                } else {
                    getString(R.string.auth_oauth_error)
                }
        }
    }

    private fun updateLoginButtonVisibility() {
        binding.loginButton.run {
            isVisible = binding.accountUsername.text.toString().isNotBlank() && binding.accountPassword.text.toString().isNotBlank()
        }
    }

    /**
     * Opens the Android KeyChain picker so the user can choose a client certificate for mTLS,
     * defaulting to the currently selected alias. The chosen alias is applied to the login client
     * immediately so the next server check / login presents it.
     */
    private fun launchClientCertPicker() {
        KeyChain.choosePrivateKeyAlias(
            this,
            { alias -> runOnUiThread { onClientCertPicked(alias) } },
            null, null, null, KEYCHAIN_NO_PORT, clientCertAlias
        )
    }

    private fun onClientCertPicked(alias: String?) {
        // Null = user cancelled the picker; keep the current selection.
        if (alias == null) return
        clientCertAlias = alias
        clientCertAliasChangedByUser = true
        clientManager.loginClientCertAlias = alias
        updateClientCertStatus()
    }

    private fun updateClientCertStatus() {
        binding.mtlsStatusText.run {
            val alias = clientCertAlias
            if (alias.isNullOrBlank()) {
                isVisible = false
            } else {
                text = getString(R.string.auth_mtls_cert_selected, alias)
                isVisible = true
            }
        }
    }

    /**
     * Shows the "Connection…" popup with the client-certificate (mTLS) actions, mirroring the
     * per-account menu in ManageAccountsDialogFragment. "Remove" only appears once a certificate
     * is selected, so a fresh login shows just "Set client certificate".
     */
    private fun showConnectionMenu(anchor: View) {
        val hasCert = !clientCertAlias.isNullOrBlank()
        PopupMenu(this, anchor).apply {
            menu.add(0, MENU_SET_CERT, 0, getString(R.string.account_mtls_set_cert))
            if (hasCert) {
                menu.add(0, MENU_CLEAR_CERT, 1, getString(R.string.account_mtls_clear_cert))
            }
            setOnMenuItemClickListener { item ->
                when (item.itemId) {
                    MENU_SET_CERT -> {
                        launchClientCertPicker()
                        true
                    }
                    MENU_CLEAR_CERT -> {
                        clearClientCert()
                        true
                    }
                    else -> {
                        false
                    }
                }
            }
            show()
        }
    }

    private fun clearClientCert() {
        clientCertAlias = null
        clientCertAliasChangedByUser = true
        clientManager.loginClientCertAlias = null
        updateClientCertStatus()
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putString(KEY_AUTH_TOKEN_TYPE, authTokenType)
        if (::serverBaseUrl.isInitialized) {
            outState.putString(KEY_SERVER_BASE_URL, serverBaseUrl)
        }
        outState.putBoolean(KEY_OIDC_SUPPORTED, oidcSupported)
        outState.putString(KEY_CODE_VERIFIER, authenticationViewModel.codeVerifier)
        outState.putString(KEY_CODE_CHALLENGE, authenticationViewModel.codeChallenge)
        outState.putString(KEY_OIDC_STATE, authenticationViewModel.oidcState)
        outState.putBoolean(KEY_AUTHORIZATION_REQUEST_LAUNCHED, authorizationRequestLaunched)
        outState.putString(KEY_AUTH_MTLS_CERT_ALIAS, clientCertAlias)
        outState.putBoolean(KEY_AUTH_MTLS_CERT_ALIAS_CHANGED, clientCertAliasChangedByUser)
    }

    override fun finish() {
        if (accountAuthenticatorResponse != null) { // send the result bundle back if set, otherwise send an error.
            if (resultBundle != null) {
                accountAuthenticatorResponse?.onResult(resultBundle)
            } else {
                accountAuthenticatorResponse?.onError(
                    AccountManager.ERROR_CODE_CANCELED,
                    "canceled"
                )
            }
            accountAuthenticatorResponse = null
        }
        super.finish()
    }

    override fun optionLockSelected(type: LockType) {
        manageOptionLockSelected(type)
    }

    private fun saveAuthState() {
        val prefs = getSharedPreferences("auth_state", android.content.Context.MODE_PRIVATE)
        prefs.edit().apply {
            clear() // Remove stale state from any previous auth flow
            putString(KEY_CODE_VERIFIER, authenticationViewModel.codeVerifier)
            putString(KEY_CODE_CHALLENGE, authenticationViewModel.codeChallenge)
            putString(KEY_OIDC_STATE, authenticationViewModel.oidcState)
            if (::serverBaseUrl.isInitialized) {
                putString(KEY_AUTH_SERVER_BASE_URL, serverBaseUrl)
            }
            putBoolean(KEY_AUTH_OIDC_SUPPORTED, oidcSupported)
            // The browser is also opened for re-login (ACTION_UPDATE_TOKEN / ACTION_UPDATE_EXPIRED_TOKEN),
            // not just for new account creation. Persist these so the redirect back knows
            // whether to update an existing account or create a new one.
            putInt(KEY_AUTH_LOGIN_ACTION, loginAction.toInt())
            userAccount?.name?.let { putString(KEY_AUTH_USER_ACCOUNT, it) }
            apply()
        }
    }

    private fun restoreAuthState() {
        val prefs = getSharedPreferences("auth_state", android.content.Context.MODE_PRIVATE)
        prefs.getString(KEY_CODE_VERIFIER, null)?.let { authenticationViewModel.codeVerifier = it }
        prefs.getString(KEY_CODE_CHALLENGE, null)?.let { authenticationViewModel.codeChallenge = it }
        prefs.getString(KEY_OIDC_STATE, null)?.let { authenticationViewModel.oidcState = it }
        prefs.getString(KEY_AUTH_SERVER_BASE_URL, null)?.let { serverBaseUrl = it }
        oidcSupported = prefs.getBoolean(KEY_AUTH_OIDC_SUPPORTED, false)
        val savedLoginAction = prefs.getInt(KEY_AUTH_LOGIN_ACTION, -1)
        if (savedLoginAction != -1) {
            loginAction = savedLoginAction.toByte()
        }
        if (userAccount == null) {
            prefs.getString(KEY_AUTH_USER_ACCOUNT, null)?.let { accountName ->
                userAccount = Account(accountName, getString(R.string.account_type))
            }
        }
    }

    private fun clearAuthState() {
        val prefs = getSharedPreferences("auth_state", android.content.Context.MODE_PRIVATE)
        prefs.edit().clear().apply()
    }

    /**
     * The OAuth redirect carries the authorization code and state in its query, so log the URI without it.
     */
    private fun Uri?.withoutQuery(): Uri? = this?.buildUpon()?.clearQuery()?.build()

    /**
     * Extract preferred_username from an OIDC id_token JWT.
     * Fallback chain: preferred_username -> email -> sub
     */
    private fun extractPreferredUsernameFromIdToken(idToken: String?): String? {
        if (idToken == null) return null
        return try {
            val parts = idToken.split(".")
            if (parts.size != 3) return null
            val payload = String(android.util.Base64.decode(parts[1], android.util.Base64.URL_SAFE))
            val json = org.json.JSONObject(payload)
            json.optString("preferred_username").ifBlank { null }
                ?: json.optString("email").ifBlank { null }
                ?: json.optString("sub").ifBlank { null }
        } catch (e: Exception) {
            Timber.e(e, "Failed to extract preferred_username from id_token")
            null
        }
    }

    companion object {
        /**
         * During re-auth, startActivityForResult forces the first LoginActivity into the
         * main task (ignoring singleTask). The OAuth redirect then creates a second instance
         * in its own task. We track the first (orphaned) instance here so the second one
         * can explicitly finish() it after auth completes.
         */
        private var orphanedInstance: java.lang.ref.WeakReference<LoginActivity>? = null
    }
}
