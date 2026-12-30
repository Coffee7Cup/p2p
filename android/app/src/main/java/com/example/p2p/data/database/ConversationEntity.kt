package com.example.p2p.data.database

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "conversations")
data class ConversationEntity(
    @PrimaryKey val id: String,
    val onionAddress: String?,
    val displayName: String,
    val isAnonymous: Boolean,
    val anonIndex: Int? = null,
    val lastMessage: String? = null,
    val lastMessageTimestamp: Long = 0L,
    val unreadCount: Int = 0
)
