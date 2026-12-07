package com.intuition.szfiles.core.friends

import com.intuition.szfiles.core.vfs.VPath
import kotlinx.coroutines.flow.StateFlow

/**
 * Shenzhen Friends for other modules (e.g. the agents' `send_to_friend` tool). `:friends` sets [instance] when it
 * starts; it stays null in a build without Friends.
 */
interface FriendsApi {
    /** Who can receive files: the person's own devices first (the "You" row), then friends, as the Friends list sorts them. */
    val recipients: StateFlow<List<FriendsRecipient>>

    /**
     * Sends [files] (local files or folders; a folder goes as a .zip) to [recipientId] (a [FriendsRecipient.id]).
     * Returns once Friends has queued them, with the transfer ids. Throws [FriendsException] when Friends refuses.
     */
    suspend fun send(recipientId: String, files: List<VPath>): List<String>

    companion object {
        @Volatile
        var instance: FriendsApi? = null
    }
}

data class FriendsRecipient(
    /** The Friends conversation id. */
    val id: String,
    /** "You" for the person's own devices, else the friend's name. */
    val name: String,
    val ownDevices: Boolean,
    /** Connected now (nearby or online); files to someone else wait until they are. */
    val reachable: Boolean,
)

/** Friends refused a request; [code] is the protocol's error code (e.g. "friend_offline"). */
class FriendsException(val code: String, message: String? = null) : Exception(message ?: code)
