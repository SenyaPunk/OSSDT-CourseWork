// SPDX-License-Identifier: Apache-2.0
package ru.senyapunk.devsyncmessenger

import androidx.lifecycle.SavedStateHandle
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import ru.senyapunk.devsyncmessenger.data.DemoData
import ru.senyapunk.devsyncmessenger.domain.*
import ru.senyapunk.devsyncmessenger.domain.model.*
import ru.senyapunk.devsyncmessenger.presentation.*

@OptIn(ExperimentalCoroutinesApi::class)
class WorkspaceViewModelTest {
    private val dispatcher = StandardTestDispatcher()

    @Before
    fun before() {
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun after() {
        Dispatchers.resetMain()
    }

    @Test
    fun navigationAndSearchSurviveReconstruction() =
        runTest(dispatcher) {
            val handle = SavedStateHandle()
            val model = WorkspaceViewModel(Fake(), MemoryPreferences(), handle)
            model.open(WorkspaceScreen.PROFILE)
            model.open(WorkspaceScreen.SEARCH)
            model.search("cache", "code")
            advanceUntilIdle()
            val restored =
                WorkspaceViewModel(
                    Fake(),
                    MemoryPreferences(),
                    SavedStateHandle(handle.keys().associateWith { handle.get<Any>(it) }),
                )
            advanceUntilIdle()
            assertEquals(WorkspaceScreen.SEARCH, restored.state.value.screen)
            assertEquals("cache", restored.state.value.query)
            assertEquals("code", restored.state.value.filter)
            restored.back()
            assertEquals(WorkspaceScreen.PROFILE, restored.state.value.screen)
            restored.back()
            assertNull(restored.state.value.screen)
        }

    @Test
    fun staleSearchCannotReplaceCurrentQueryOrPreferences() =
        runTest(dispatcher) {
            val delayed = CompletableDeferred<List<Message>>()
            val fake =
                Fake().apply {
                    searchBlock = { query ->
                        if (query == "old") withContext(NonCancellable) { delayed.await() }
                        else listOf(DemoData.messages.first().copy(id = query))
                    }
                }
            val model = WorkspaceViewModel(fake, MemoryPreferences(), SavedStateHandle())
            model.open(WorkspaceScreen.SEARCH)
            model.search("old")
            advanceTimeBy(251)
            runCurrent()
            model.search("new")
            advanceTimeBy(251)
            runCurrent()
            model.setCompact(true)
            delayed.complete(listOf(DemoData.messages.last()))
            advanceUntilIdle()
            assertEquals("new", model.state.value.results.single().id)
            assertTrue(model.state.value.preferences.compact)
        }

    @Test
    fun pendingReadCannotUndoAnEditedPreference() =
        runTest(dispatcher) {
            val pending = CompletableDeferred<List<Message>>()
            val fake = Fake().apply { searchBlock = { pending.await() } }
            val model = WorkspaceViewModel(fake, MemoryPreferences(), SavedStateHandle())
            model.open(WorkspaceScreen.SEARCH)
            model.search("cache")
            advanceTimeBy(251)
            runCurrent()
            model.setNotifications(false)
            pending.complete(listOf(DemoData.messages.first()))
            advanceUntilIdle()
            assertFalse(model.state.value.preferences.notifications)
            assertEquals(1, model.state.value.results.size)
        }

    @Test
    fun profileValidationAndPersistenceAreSeparateFromServerIdentity() =
        runTest(dispatcher) {
            val preferences = MemoryPreferences()
            val model = WorkspaceViewModel(Fake(), preferences, SavedStateHandle())
            model.open(WorkspaceScreen.PROFILE)
            model.open(WorkspaceScreen.EDIT_PROFILE)
            model.saveProfile("A", "bad handle", "Online")
            assertEquals(WorkspaceScreen.EDIT_PROFILE, model.state.value.screen)
            model.saveProfile("  Test User ", "@test_user", "Away")
            assertEquals("Test User", preferences.value.name)
            assertEquals("test_user", preferences.value.handle)
            assertEquals(WorkspaceScreen.PROFILE, model.state.value.screen)
            model.setCompact(true)
            assertTrue(
                WorkspaceViewModel(Fake(), preferences, SavedStateHandle())
                    .state
                    .value
                    .preferences
                    .compact
            )
        }

    @Test
    fun formsValidateWithoutSavingSecretsOrCreatingFakeSessions() =
        runTest(dispatcher) {
            val handle = SavedStateHandle()
            val model = WorkspaceViewModel(Fake(), MemoryPreferences(), handle)
            model.open(WorkspaceScreen.CREATE_ACCOUNT)
            model.registerPreview("Test User", "invalid", "password1", "password1")
            assertEquals(WorkspaceScreen.CREATE_ACCOUNT, model.state.value.screen)
            model.registerPreview("Test User", "user@example.com", "password1", "password1")
            assertEquals(WorkspaceScreen.VERIFY_EMAIL, model.state.value.screen)
            assertTrue(handle.keys().none { handle.get<Any>(it).toString().contains("password1") })
            model.signIn("user@example.com", "password1")
            assertTrue(model.state.value.notice!!.contains("No session was created"))
            model.resetPassword("user@example.com")
            assertTrue(model.state.value.notice!!.contains("No reset email"))
        }

    @Test
    fun mutationsBlockDuplicateActionsAndKeepFailureVisible() =
        runTest(dispatcher) {
            val pending = CompletableDeferred<Channel>()
            val fake = Fake().apply { directBlock = { pending.await() } }
            val model = WorkspaceViewModel(fake, MemoryPreferences(), SavedStateHandle())
            model.open(WorkspaceScreen.CHATS)
            runCurrent()
            model.openDirect("arjun")
            runCurrent()
            model.openDirect("arjun")
            model.back()
            model.open(WorkspaceScreen.PROFILE)
            assertEquals(WorkspaceScreen.CHATS, model.state.value.screen)
            assertEquals(1, fake.directCalls)
            pending.completeExceptionally(IOException("offline"))
            advanceUntilIdle()
            assertFalse(model.state.value.mutating)
            assertNotNull(model.state.value.error)
            assertNull(model.state.value.pendingChannel)
        }

    @Test
    fun failedReadsDoNotInventResultsAndInputLimitsAreEnforced() =
        runTest(dispatcher) {
            val fake = Fake().apply { searchBlock = { throw IOException("offline") } }
            val model = WorkspaceViewModel(fake, MemoryPreferences(), SavedStateHandle())
            model.open(WorkspaceScreen.SEARCH)
            model.search("cache")
            advanceUntilIdle()
            assertNotNull(model.state.value.error)
            assertTrue(model.state.value.results.isEmpty())
            model.search("x".repeat(201))
            assertEquals("cache", model.state.value.query)
            model.search(filter = "unknown")
            assertEquals("all", model.state.value.filter)
            model.search("")
            advanceUntilIdle()
            assertFalse(model.state.value.loading)
        }

    private class MemoryPreferences : PreferencesStore {
        var value = LocalPreferences()

        override fun read() = value

        override fun write(value: LocalPreferences) {
            this.value = value
        }
    }

    private class Fake : WorkspaceRepository {
        var searchBlock: suspend (String) -> List<Message> = { emptyList() }
        var directBlock: suspend () -> Channel = {
            DemoData.channels.first().copy(id = "dm-arjun", direct = true)
        }
        var directCalls = 0

        override suspend fun search(query: String, filter: String) = searchBlock(query)

        override suspend fun activity() = DemoData.messages

        override suspend fun integrations() = emptyList<Integration>()

        override suspend fun addIntegration(name: String, channelId: String, provider: String) =
            Integration("id", name, channelId, "unconfigured")

        override suspend fun removeIntegration(id: String) {}

        override suspend fun openDirect(person: String): Channel {
            directCalls++
            return directBlock()
        }
    }
}
