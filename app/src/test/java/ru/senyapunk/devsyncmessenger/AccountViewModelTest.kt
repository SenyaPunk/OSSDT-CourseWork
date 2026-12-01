// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import androidx.lifecycle.SavedStateHandle
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.junit.*
import org.junit.Assert.*
import ru.senyapunk.devsyncmessenger.domain.*
import ru.senyapunk.devsyncmessenger.domain.model.*
import ru.senyapunk.devsyncmessenger.presentation.*

@OptIn(ExperimentalCoroutinesApi::class)
class AccountViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun setup() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun after() {
        Dispatchers.resetMain()
    }

    private fun model(accounts: Accounts, handle: SavedStateHandle = SavedStateHandle()) =
        WorkspaceViewModel(
            object : WorkspaceRepository {
                override suspend fun search(query: String, filter: String) = emptyList<Message>()

                override suspend fun activity() = emptyList<Message>()

                override suspend fun integrations() = emptyList<Integration>()

                override suspend fun addIntegration(
                    name: String,
                    channelId: String,
                    provider: String,
                ) = Integration("id", name, channelId, "active")

                override suspend fun removeIntegration(id: String) {}

                override suspend fun openDirect(person: String) = error("unused")
            },
            object : PreferencesStore {
                private var value = LocalPreferences()

                override fun read() = value

                override fun write(value: LocalPreferences) {
                    this.value = value
                }
            },
            handle,
            accounts,
        )

    @Test
    fun signedOutGateDoesNotPermitOpeningPrivateRoutes() =
        runTest(dispatcher) {
            val accounts = Accounts()
            val model = model(accounts)
            runCurrent()
            assertEquals(WorkspaceScreen.WELCOME, model.state.value.screen)
            model.open(WorkspaceScreen.CHATS)
            assertEquals(WorkspaceScreen.WELCOME, model.state.value.screen)
            model.back()
            assertEquals(WorkspaceScreen.WELCOME, model.state.value.screen)
        }

    @Test
    fun actualRegistrationActivatesAccountWithoutPersistingPassword() =
        runTest(dispatcher) {
            val accounts = Accounts()
            val handle = SavedStateHandle()
            val model = model(accounts, handle)
            model.open(WorkspaceScreen.CREATE_ACCOUNT)
            model.registerPreview("New User", "user@example.test", "short", "short")
            runCurrent()
            assertNull(accounts.account.value)
            model.registerPreview(
                "New User",
                "user@example.test",
                "Real-password-2026",
                "Real-password-2026",
            )
            runCurrent()
            assertNotNull(model.state.value.account)
            assertEquals(WorkspaceScreen.VERIFY_EMAIL, model.state.value.screen)
            assertTrue(
                handle.keys().none { handle.get<Any>(it).toString().contains("Real-password-2026") }
            )
        }

    @Test
    fun accountChangeClearsPrivateResultsRoutesAndScopeWhilePreservingDevicePreferences() =
        runTest(dispatcher) {
            val accounts = Accounts()
            accounts.activate("one")
            val model = model(accounts)
            runCurrent()
            model.setCompact(true)
            model.open(WorkspaceScreen.SEARCH)
            model.search("private query")
            runCurrent()
            val old = model.state.value.scopeKey
            accounts.activate("two")
            runCurrent()
            assertNotEquals(old, model.state.value.scopeKey)
            assertEquals("", model.state.value.query)
            assertTrue(model.state.value.results.isEmpty())
            assertEquals(WorkspaceScreen.WORKSPACE_PICKER, model.state.value.screen)
            assertTrue(model.state.value.preferences.compact)
            model.signOut()
            runCurrent()
            assertNull(model.state.value.account)
            assertEquals(WorkspaceScreen.WELCOME, model.state.value.screen)
            model.back()
            assertEquals(WorkspaceScreen.WELCOME, model.state.value.screen)
        }

    @Test
    fun unverifiedAccountCannotBypassGateByBackCloseSelectionOrPrivateRoute() =
        runTest(dispatcher) {
            val accounts = Accounts()
            accounts.activate("pending", verified = false)
            val model =
                model(accounts, SavedStateHandle(mapOf("workspace.routes" to arrayListOf("CHATS"))))
            runCurrent()
            model.back()
            model.close()
            model.open(WorkspaceScreen.WORKSPACE_PICKER)
            model.selectWorkspace("team")
            assertEquals(WorkspaceScreen.VERIFY_EMAIL, model.state.value.screen)
            model.verifyEmail("123456")
            runCurrent()
            assertTrue(model.state.value.account!!.user.verified)
            assertEquals(WorkspaceScreen.WORKSPACE_PICKER, model.state.value.screen)
        }

    @Test
    fun unverifiedLoginReturnsToVerificationAndInvalidCodeDoesNotUnlockIt() =
        runTest(dispatcher) {
            val accounts = Accounts()
            val model = model(accounts)
            model.signIn("user@example.test", "Eight888")
            runCurrent()
            assertEquals(WorkspaceScreen.VERIFY_EMAIL, model.state.value.screen)
            model.verifyEmail("123")
            runCurrent()
            assertNotNull(model.state.value.verificationError)
            assertFalse(model.state.value.account!!.user.verified)
        }

    @Test
    fun registrationMailFailureKeepsAccountOnVerificationWithRetryAvailable() =
        runTest(dispatcher) {
            val accounts = Accounts().apply { mailFails = true }
            val model = model(accounts)
            model.registerPreview("New User", "user@example.test", "Eight888", "Eight888")
            runCurrent()
            assertNotNull(model.state.value.account)
            assertEquals(WorkspaceScreen.VERIFY_EMAIL, model.state.value.screen)
            assertFalse(model.state.value.verificationSent)
            assertNotNull(model.state.value.verificationError)
            accounts.mailFails = false
            model.requestVerification()
            runCurrent()
            assertTrue(model.state.value.verificationSent)
            assertNull(model.state.value.verificationError)
        }

    private class Accounts : AccountRepository {
        var mailFails = false
        private val mutable = MutableStateFlow<AccountSession?>(null)
        override val account = mutable.asStateFlow()

        fun activate(id: String, verified: Boolean = true) {
            mutable.value =
                AccountSession(
                    AccountUser(
                        id,
                        "New User",
                        "user@example.test",
                        "user_" + id,
                        "Online",
                        verified,
                    ),
                    listOf(TeamWorkspace("team", "Team", "admin", 1)),
                    "team",
                    id,
                )
        }

        override suspend fun register(name: String, email: String, password: String) {
            activate("registered", verified = false)
        }

        override suspend fun login(email: String, password: String) {
            activate("logged-in", verified = false)
        }

        override suspend fun refresh() {}

        override suspend fun logout(all: Boolean) {
            mutable.value = null
        }

        override fun forget() {
            mutable.value = null
        }

        override fun selectWorkspace(id: String) {}

        override suspend fun createWorkspace(name: String) {}

        override suspend fun joinWorkspace(code: String) {}

        override suspend fun invite() = InviteCode("code", 86400)

        override suspend fun members() = emptyList<WorkspaceMember>()

        override suspend fun setRole(userId: String, role: String) = emptyList<WorkspaceMember>()

        override suspend fun updateProfile(name: String, handle: String, status: String) {}

        override suspend fun sessions() = emptyList<DeviceSession>()

        override suspend fun revoke(id: String) {}

        override suspend fun requestVerification(): String {
            if (mailFails) throw java.io.IOException("Fixture mail failure")
            return "sent"
        }

        override suspend fun verify(code: String): String {
            val current = mutable.value!!
            mutable.value = current.copy(user = current.user.copy(verified = true))
            return "verified"
        }

        override suspend fun requestReset(email: String) = "sent"

        override suspend fun reset(code: String, password: String) = "changed"
    }
}
