package com.example.c001apk.ui.messagedetail

import com.example.c001apk.logic.model.MessageResponse
import kotlinx.coroutines.CancellationException

/** Read-only conversation lookup. Identity and transport are supplied by the caller. */
object ConversationResolver {
    sealed class Resolution {
        data class Found(val ukey: String) : Resolution()
        object Missing : Resolution()
        data class Failure(val cause: Throwable) : Resolution()
    }

    /** Same precedence as MessageKit, without reading the ambient account preferences. */
    fun partnerUid(row: MessageResponse.Data, ownerUid: String): String =
        row.messageUid?.takeIf { it.isNotBlank() && it != ownerUid }
            ?: listOf(row.fromuid, row.uid)
                .firstOrNull { !it.isNullOrBlank() && it != ownerUid }.orEmpty()

    /**
     * Only an explicit empty page proves absence. Short pages are not terminal.
     * Repeated cursors/rows and malformed envelopes are failures, never a new conversation.
     * There is deliberately no page limit: old conversations may be arbitrarily far back.
     */
    suspend fun resolve(
        ownerUid: String,
        peerUid: String,
        fetch: suspend (page: Int, lastItem: String?) -> Result<MessageResponse>
    ): Resolution {
        if (ownerUid.isBlank() || peerUid.isBlank())
            return failure("Missing account or peer UID")
        var page = 1
        var lastItem: String? = null
        val cursors = HashSet<String>()
        val seenRows = HashSet<List<String>>()
        while (true) {
            val result = try {
                fetch(page, lastItem)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                return Resolution.Failure(error)
            }
            result.exceptionOrNull()?.let {
                if (it is CancellationException) throw it
                return Resolution.Failure(it)
            }
            val response = result.getOrNull() ?: return failure("Missing conversation response")
            if (!response.message.isNullOrBlank() || (response.status ?: 1) != 1 ||
                (response.error ?: 0) != 0 || (response.messageStatus ?: 0) !in 0..1)
                return failure(response.message ?: "Conversation list rejected")
            val rows = response.data ?: return failure("Missing conversation list")
            val rawSize = response.rawPageSize ?: rows.size
            if (rawSize < 0 || rawSize < rows.size) return failure("Invalid conversation page size")
            if (rawSize == 0) return Resolution.Missing
            rows.firstOrNull { partnerUid(it, ownerUid) == peerUid && !it.ukey.isNullOrBlank() }
                ?.ukey?.let { return Resolution.Found(it) }
            var advanced = false
            for (row in rows) {
                val peer = partnerUid(row, ownerUid)
                val key = row.ukey?.takeIf { it.isNotBlank() }
                    ?: return failure("Malformed conversation row")
                if (peer.isBlank()) return failure("Malformed conversation row")
                // Stable identity rather than message content: a changing preview must not
                // turn the same repeated page into apparent pagination progress.
                if (seenRows.add(listOf(row.id.orEmpty(), key, peer))) advanced = true
            }
            if (rows.isNotEmpty() && !advanced) return failure("Repeated conversation rows")
            val cursor = response.rawLastItem?.takeIf { it.isNotBlank() }
                ?: rows.lastOrNull()?.id?.takeIf { it.isNotBlank() }
                ?: return failure("Missing conversation cursor")
            if (!cursors.add(cursor)) return failure("Repeated conversation cursor")
            lastItem = cursor
            if (page == Int.MAX_VALUE) return failure("Conversation page overflow")
            page++
        }
    }

    private fun failure(message: String) = Resolution.Failure(IllegalStateException(message))
}
