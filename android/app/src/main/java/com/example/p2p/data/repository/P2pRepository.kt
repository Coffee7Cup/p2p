package com.example.p2p.data.repository

import android.content.Context
import com.example.p2p.buildOutgoingMessage
import com.example.p2p.data.database.AppDatabase
import com.example.p2p.data.database.ConversationEntity
import com.example.p2p.data.database.MessageEntity
import com.example.p2p.engine.EngineManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.backend.Message
import uniffi.backend.P2pException
import uniffi.backend.User

class P2pRepository private constructor(context: Context) {
    private val database = AppDatabase.getInstance(context)
    private val conversationDao = database.conversationDao()
    private val messageDao = database.messageDao()

    private var consumerJob: Job? = null
    @Volatile
    private var isConsumerRunning = false

    fun getAllConversations(): Flow<List<ConversationEntity>> {
        return conversationDao.getAllConversations()
    }

    fun getConversationById(conversationId: String): Flow<ConversationEntity?> {
        return conversationDao.getConversationFlowById(conversationId)
    }

    fun getMessagesForConversation(conversationId: String): Flow<List<MessageEntity>> {
        return messageDao.getMessagesForConversation(conversationId)
    }

    suspend fun markConversationAsRead(conversationId: String) = withContext(Dispatchers.IO) {
        conversationDao.markAsRead(conversationId)
    }

    suspend fun updateConversationDisplayName(conversationId: String, newName: String) = withContext(Dispatchers.IO) {
        val conv = conversationDao.getConversationById(conversationId) ?: return@withContext
        val trimmed = newName.trim()
        val resolvedName = if (trimmed.isNotEmpty()) {
            trimmed
        } else {
            conv.onionAddress ?: "Anonymous ${conv.anonIndex ?: 1}"
        }
        conversationDao.updateDisplayName(conversationId, resolvedName)
    }

    suspend fun deleteConversation(conversationId: String) = withContext(Dispatchers.IO) {
        messageDao.deleteMessagesForConversation(conversationId)
        conversationDao.deleteConversation(conversationId)
    }

    suspend fun createOrGetConversation(
        onionAddress: String,
        displayName: String? = null
    ): ConversationEntity = withContext(Dispatchers.IO) {
        val trimmedName = displayName?.trim()?.takeIf { it.isNotEmpty() }
        val existing = conversationDao.getConversationById(onionAddress)
        if (existing != null) {
            if (trimmedName != null && existing.displayName == existing.onionAddress) {
                conversationDao.updateDisplayName(onionAddress, trimmedName)
                return@withContext existing.copy(displayName = trimmedName)
            }
            return@withContext existing
        }

        val newConv = ConversationEntity(
            id = onionAddress,
            onionAddress = onionAddress,
            displayName = trimmedName ?: onionAddress,
            isAnonymous = false,
            anonIndex = null,
            lastMessage = null,
            lastMessageTimestamp = System.currentTimeMillis(),
            unreadCount = 0
        )
        conversationDao.insertOrUpdate(newConv)
        newConv
    }

    suspend fun sendMessage(
        conversationId: String,
        recipientOnion: String,
        text: String,
        sendAsKnown: Boolean
    ): Result<Unit> = withContext(Dispatchers.IO) {
        val myOnion = if (sendAsKnown) {
            EngineManager.getOrRefreshOnionAddress()?.trim()
        } else {
            null
        }

        if (sendAsKnown && myOnion.isNullOrEmpty()) {
            return@withContext Result.failure(
                IllegalStateException("Your onion address is not available yet. Start listening on Tor first.")
            )
        }

        val knownIdentity = if (sendAsKnown) myOnion else null

        val uniffiMessage = buildOutgoingMessage(
            text = text,
            knownIdentity = knownIdentity,
            isEncrypted = true,
            isCompressed = false
        )

        val sendResult = EngineManager.sendMessage(recipientOnion.trim(), uniffiMessage)
        if (sendResult.isFailure) {
            return@withContext sendResult
        }

        val timestamp = System.currentTimeMillis()
        val senderIdentity = if (sendAsKnown && myOnion != null) myOnion else "Anonymous"
        val senderType = if (sendAsKnown) "KNOWN" else "ANONYMOUS"

        val msgEntity = MessageEntity(
            conversationId = conversationId,
            senderIdentity = senderIdentity,
            senderType = senderType,
            recipient = recipientOnion,
            payload = text,
            isOutgoing = true,
            timestamp = timestamp,
            isEncrypted = true,
            isCompressed = false
        )

        messageDao.insertMessage(msgEntity)
        conversationDao.updateLastMessage(conversationId, text, timestamp, incrementUnread = 0)

        Result.success(Unit)
    }

    @Synchronized
    fun startMessageConsumer(scope: CoroutineScope) {
        if (isConsumerRunning) return
        isConsumerRunning = true

        consumerJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                if (!EngineManager.isEngineStarted.value || !EngineManager.isListening.value) {
                    delay(1000)
                    continue
                }

                try {
                    val incoming = EngineManager.receiveNextMessage()
                    processIncomingMessage(incoming)
                } catch (e: P2pException.EngineShuttingDown) {
                    delay(1000)
                } catch (e: P2pException.ChannelClosed) {
                    delay(1000)
                } catch (e: P2pException.TorNotConnected) {
                    delay(1000)
                } catch (e: Throwable) {
                    delay(1000)
                }
            }
            isConsumerRunning = false
        }
    }

    @Synchronized
    fun stopMessageConsumer() {
        consumerJob?.cancel()
        consumerJob = null
        isConsumerRunning = false
    }

    private suspend fun processIncomingMessage(msg: Message) = withContext(Dispatchers.IO) {
        when (msg) {
            is Message.MessageV1 -> {
                val v1 = msg.message
                val payloadText = String(v1.payload, Charsets.UTF_8)
                val timestamp = System.currentTimeMillis()

                val (convId, senderId, senderType) = when (val user = v1.identity) {
                    is User.Known -> {
                        val onion = user.identity
                        createOrGetConversation(onion)
                        Triple(onion, onion, "KNOWN")
                    }
                    User.Anonymous -> {
                        val anonConv = getOrCreateAnonymousConversation()
                        Triple(anonConv.id, "Anonymous", "ANONYMOUS")
                    }
                }

                val msgEntity = MessageEntity(
                    conversationId = convId,
                    senderIdentity = senderId,
                    senderType = senderType,
                    recipient = EngineManager.onionAddress.value ?: "Self",
                    payload = payloadText,
                    isOutgoing = false,
                    timestamp = timestamp,
                    isEncrypted = v1.isEncrypted,
                    isCompressed = v1.isCompressed
                )

                messageDao.insertMessage(msgEntity)
                conversationDao.updateLastMessage(convId, payloadText, timestamp, incrementUnread = 1)
            }
        }
    }

    private suspend fun getOrCreateAnonymousConversation(): ConversationEntity {
        val existingAnon = conversationDao.getLatestAnonymousConversation()
        if (existingAnon != null) {
            return existingAnon
        }

        val highestIndex = conversationDao.getHighestAnonIndex() ?: 0
        val nextIndex = highestIndex + 1
        val anonId = "anon-$nextIndex"

        val anonConv = ConversationEntity(
            id = anonId,
            onionAddress = null,
            displayName = "Anonymous $nextIndex",
            isAnonymous = true,
            anonIndex = nextIndex,
            lastMessage = null,
            lastMessageTimestamp = System.currentTimeMillis(),
            unreadCount = 0
        )
        conversationDao.insertOrUpdate(anonConv)
        return anonConv
    }

    companion object {
        @Volatile
        private var INSTANCE: P2pRepository? = null

        fun getInstance(context: Context): P2pRepository {
            return INSTANCE ?: synchronized(this) {
                val instance = P2pRepository(context.applicationContext)
                INSTANCE = instance
                instance
            }
        }
    }
}
