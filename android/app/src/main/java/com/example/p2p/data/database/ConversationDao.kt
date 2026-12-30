package com.example.p2p.data.database

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface ConversationDao {
    @Query("SELECT * FROM conversations ORDER BY lastMessageTimestamp DESC")
    fun getAllConversations(): Flow<List<ConversationEntity>>

    @Query("SELECT * FROM conversations WHERE id = :id LIMIT 1")
    suspend fun getConversationById(id: String): ConversationEntity?

    @Query("SELECT * FROM conversations WHERE id = :id LIMIT 1")
    fun getConversationFlowById(id: String): Flow<ConversationEntity?>

    @Query("SELECT * FROM conversations WHERE isAnonymous = 1 ORDER BY lastMessageTimestamp DESC LIMIT 1")
    suspend fun getLatestAnonymousConversation(): ConversationEntity?

    @Query("SELECT MAX(anonIndex) FROM conversations WHERE isAnonymous = 1")
    suspend fun getHighestAnonIndex(): Int?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertOrUpdate(conversation: ConversationEntity)

    @Query("UPDATE conversations SET lastMessage = :lastMessage, lastMessageTimestamp = :timestamp, unreadCount = unreadCount + :incrementUnread WHERE id = :id")
    suspend fun updateLastMessage(id: String, lastMessage: String, timestamp: Long, incrementUnread: Int = 0)

    @Query("UPDATE conversations SET unreadCount = 0 WHERE id = :id")
    suspend fun markAsRead(id: String)

    @Query("UPDATE conversations SET displayName = :displayName WHERE id = :id")
    suspend fun updateDisplayName(id: String, displayName: String)

    @Query("DELETE FROM conversations WHERE id = :id")
    suspend fun deleteConversation(id: String)
}
