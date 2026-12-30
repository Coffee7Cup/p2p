package com.example.p2p.data.database

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "messages")
data class MessageEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val conversationId: String,
    val senderIdentity: String,
    val senderType: String,
    val recipient: String,
    val payload: String,
    val isOutgoing: Boolean,
    val timestamp: Long,
    val isEncrypted: Boolean = true,
    val isCompressed: Boolean = false
)
