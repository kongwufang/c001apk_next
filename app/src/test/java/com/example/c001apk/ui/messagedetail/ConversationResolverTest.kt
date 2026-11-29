package com.example.c001apk.ui.messagedetail

import com.example.c001apk.logic.model.MessageResponse
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class ConversationResolverTest {
    private val owner = "owner"
    private val peer = "peer"
    private fun row(id: String, partner: String = "other", key: String? = "key-$id") =
        MessageResponse.Data(id = id, ukey = key, fromuid = owner, uid = partner)
    private fun page(rows: List<MessageResponse.Data>?, cursor: String? = null, size: Int? = null) =
        MessageResponse(1, 0, null, 0, rows, size, cursor)

    @Test fun findsExistingConversationOnPageTwoUsingLastId() = runBlocking {
        val calls = mutableListOf<Pair<Int, String?>>()
        val result = ConversationResolver.resolve(owner, peer) { number, cursor ->
            calls += number to cursor
            Result.success(if (number == 1) page(listOf(row("one")))
                else page(listOf(row("two", peer, "existing"))))
        }
        assertEquals(ConversationResolver.Resolution.Found("existing"), result)
        assertEquals(listOf(1 to null, 2 to "one"), calls)
    }

    @Test fun trueMissingRequiresTerminalEmptyPageEvenAfterShortPage() = runBlocking {
        var calls = 0
        val result = ConversationResolver.resolve(owner, peer) { _, _ ->
            calls++
            Result.success(if (calls == 1) page(listOf(row("one"))) else page(emptyList()))
        }
        assertSame(ConversationResolver.Resolution.Missing, result)
        assertEquals(2, calls)
    }

    @Test fun rawCursorSurvivesEmptyFilteredPage() = runBlocking {
        val calls = mutableListOf<Pair<Int, String?>>()
        val result = ConversationResolver.resolve(owner, peer) { number, cursor ->
            calls += number to cursor
            Result.success(if (number == 1) page(emptyList(), "raw", 20)
                else page(listOf(row("two", peer))))
        }
        assertEquals(ConversationResolver.Resolution.Found("key-two"), result)
        assertEquals(listOf(1 to null, 2 to "raw"), calls)
    }

    @Test fun doesNotImposeAnArbitrarySmallPageLimit() = runBlocking {
        val result = ConversationResolver.resolve(owner, peer) { number, _ ->
            Result.success(page(listOf(row("$number", if (number == 125) peer else "other"))))
        }
        assertEquals(ConversationResolver.Resolution.Found("key-125"), result)
    }

    @Test fun networkFailureAndThrownFailureAreNotMissing() = runBlocking {
        val cause = IllegalStateException("offline")
        val failed = ConversationResolver.resolve(owner, peer) { _, _ -> Result.failure(cause) }
        assertSame(cause, (failed as ConversationResolver.Resolution.Failure).cause)
        val thrown = ConversationResolver.resolve(owner, peer) { _, _ -> throw cause }
        assertSame(cause, (thrown as ConversationResolver.Resolution.Failure).cause)
    }

    @Test fun malformedAndRejectedEnvelopesAreFailures() = runBlocking {
        val responses = listOf(
            page(null),
            page(listOf(row("one", key = null))),
            page(listOf(row("", key = "key"))),
            page(emptyList(), size = 20),
            page(emptyList()).copy(status = -1),
            page(emptyList()).copy(status = 0),
            page(emptyList()).copy(error = 401),
            page(emptyList()).copy(message = "请登录"),
            page(emptyList()).copy(messageStatus = -1)
        )
        for (response in responses) {
            assertTrue(ConversationResolver.resolve(owner, peer) { _, _ ->
                Result.success(response)
            } is ConversationResolver.Resolution.Failure)
        }
    }

    @Test fun repeatedCursorFailsRatherThanLoopingOrDeclaringMissing() = runBlocking {
        var calls = 0
        val result = ConversationResolver.resolve(owner, peer) { number, _ ->
            calls++
            Result.success(page(listOf(row("$number")), "same"))
        }
        assertTrue(result is ConversationResolver.Resolution.Failure)
        assertEquals(2, calls)
    }

    @Test fun repeatedRowsFailEvenWhenServerChangesCursor() = runBlocking {
        var calls = 0
        val result = ConversationResolver.resolve(owner, peer) { number, _ ->
            calls++
            Result.success(page(listOf(row("same")), "cursor-$number"))
        }
        assertTrue(result is ConversationResolver.Resolution.Failure)
        assertEquals(2, calls)
    }

    @Test fun partnerIdentityIsExplicitAndWorksInBothDirections() {
        assertEquals(peer, ConversationResolver.partnerUid(row("1", peer), owner))
        assertEquals(peer, ConversationResolver.partnerUid(
            row("2").copy(fromuid = peer, uid = owner), owner))
        assertEquals(peer, ConversationResolver.partnerUid(
            row("3").copy(messageUid = peer, fromuid = "wrong", uid = owner), owner))
        assertEquals(peer, ConversationResolver.partnerUid(
            row("4", peer).copy(messageUid = owner), owner))
        assertEquals("", ConversationResolver.partnerUid(
            row("5").copy(messageUid = owner, fromuid = owner, uid = owner), owner))
    }

    @Test fun validMatchAfterUnrelatedMalformedRowStillResolves() = runBlocking {
        val result = ConversationResolver.resolve(owner, peer) { _, _ ->
            Result.success(page(listOf(MessageResponse.Data(), row("found", peer))))
        }
        assertEquals(ConversationResolver.Resolution.Found("key-found"), result)
    }

    @Test fun invalidIdentityDoesNotEvenFetch() = runBlocking {
        var calls = 0
        val result = ConversationResolver.resolve("", peer) { _, _ ->
            calls++
            Result.success(page(emptyList()))
        }
        assertTrue(result is ConversationResolver.Resolution.Failure)
        assertEquals(0, calls)
    }

    @Test(expected = CancellationException::class)
    fun cancellationIsNotTurnedIntoMissingOrFailure() = runBlocking<Unit> {
        ConversationResolver.resolve(owner, peer) { _, _ -> throw CancellationException("stale") }
    }
}
