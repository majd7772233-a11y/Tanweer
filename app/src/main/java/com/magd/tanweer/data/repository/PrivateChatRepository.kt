package com.magd.tanweer.data.repository

import androidx.room.withTransaction
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okio.Buffer
import okio.BufferedSink
import okio.ForwardingSink
import okio.buffer
import com.magd.tanweer.data.local.CachedPrivateConversationEntity
import com.magd.tanweer.data.local.CachedPrivateMessageEntity
import com.magd.tanweer.data.local.CachedPrivateAttachmentOutboxEntity
import com.magd.tanweer.data.local.TanweerDatabase
import com.magd.tanweer.data.remote.NetworkModule
import com.magd.tanweer.data.remote.PrivateChatContact
import com.magd.tanweer.data.remote.PrivateChatMessageItem
import com.magd.tanweer.data.remote.PrivateChatSearchResult
import com.magd.tanweer.data.remote.PrivateConversationItem
import com.magd.tanweer.data.remote.CreatePrivateConversationRequest
import com.magd.tanweer.data.remote.ReportPrivateMessageRequest
import com.magd.tanweer.data.remote.SendPrivateMessageRequest
import com.magd.tanweer.data.remote.UpdatePrivateConversationSettingsRequest
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import java.util.UUID

private class ProgressRequestBody(
    private val delegate: RequestBody,
    private val onProgress: (uploadedBytes: Long, totalBytes: Long) -> Unit
) : RequestBody() {
    override fun contentType() = delegate.contentType()

    override fun contentLength(): Long = delegate.contentLength()

    override fun writeTo(sink: BufferedSink) {
        val totalBytes = contentLength()
        var uploadedBytes = 0L
        val countingSink = object : ForwardingSink(sink) {
            override fun write(source: Buffer, byteCount: Long) {
                super.write(source, byteCount)
                uploadedBytes += byteCount
                onProgress(uploadedBytes, totalBytes)
            }
        }
        val bufferedSink = countingSink.buffer()
        delegate.writeTo(bufferedSink)
        bufferedSink.flush()
    }
}

class PrivateChatRepository(
    private val db: TanweerDatabase,
    private val api: com.magd.tanweer.data.remote.TanweerApiService = NetworkModule.apiService
) {
    fun observeConversations(accountId: String, archived: Boolean = false): Flow<List<CachedPrivateConversationEntity>> =
        db.privateChatDao().observeConversations(accountId, if (archived) 1 else 0)

    fun observeMessages(accountId: String, conversationId: String): Flow<List<CachedPrivateMessageEntity>> =
        db.privateChatDao().observeMessages(accountId, conversationId)

    fun observePendingAttachments(
        accountId: String,
        conversationId: String
    ): Flow<List<CachedPrivateAttachmentOutboxEntity>> =
        db.privateChatDao().observePendingAttachments(accountId, conversationId)

    private suspend fun ownsCurrentSession(accountId: String): Boolean =
        accountId.isNotBlank() && db.userDao().getUserSync()?.id == accountId

    private fun PrivateConversationItem.toEntity(accountId: String) = CachedPrivateConversationEntity(
        accountId = accountId,
        id = id,
        peerUserId = peerUserId,
        peerName = peerName,
        lastMessage = lastMessage,
        lastMessageAt = lastMessageAt,
        unreadCount = unreadCount.coerceAtLeast(0),
        mutedUntil = mutedUntil,
        archivedAt = archivedAt,
        notificationsEnabled = notificationsEnabled,
        blockedByMe = blockedByMe,
        blockedByPeer = blockedByPeer,
        createdAt = createdAt ?: updatedAt ?: System.currentTimeMillis(),
        updatedAt = updatedAt ?: lastMessageAt ?: createdAt ?: System.currentTimeMillis()
    )

    private fun PrivateChatMessageItem.toEntity(accountId: String) = CachedPrivateMessageEntity(
        accountId = accountId,
        id = id,
        conversationId = conversationId,
        senderId = senderId,
        body = body,
        clientNonce = clientNonce,
        createdAt = createdAt,
        editedAt = editedAt,
        deletedAt = deletedAt,
        deliveredAt = deliveredAt,
        readAt = readAt,
        status = "SENT_TO_SERVER",
        attachmentId = attachmentId,
        attachmentFileName = attachmentFileName,
        attachmentMimeType = attachmentMimeType,
        attachmentFileSize = attachmentFileSize
    )

    suspend fun loadContacts(): List<PrivateChatContact> = withContext(Dispatchers.IO) {
        try {
            val user = db.userDao().getUserSync() ?: return@withContext emptyList()
            if (!ownsCurrentSession(user.id)) return@withContext emptyList()
            val response = api.getPrivateChatContacts()
            if (response.isSuccessful && response.body()?.success == true) {
                response.body()?.contacts.orEmpty()
            } else emptyList()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun refreshConversations(accountId: String, archived: Boolean = false): Boolean =
        withContext(Dispatchers.IO) {
            if (!ownsCurrentSession(accountId)) return@withContext false
            try {
                val response = api.getPrivateConversations(archived)
                val body = response.body()
                if (!response.isSuccessful || body?.success != true) return@withContext false
                val entities = body.conversations.map { it.toEntity(accountId) }
                db.withTransaction {
                    db.privateChatDao().upsertConversations(entities)
                }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

    suspend fun createConversation(accountId: String, targetUserId: String): String? =
        withContext(Dispatchers.IO) {
            if (!ownsCurrentSession(accountId) || targetUserId.isBlank() || targetUserId == accountId) {
                return@withContext null
            }
            try {
                val response = api.createPrivateConversation(CreatePrivateConversationRequest(targetUserId))
                val body = response.body()
                val id = body?.conversation?.id?.takeIf { body.success && it.isNotBlank() }
                if (response.isSuccessful && id != null) {
                    refreshConversations(accountId)
                    id
                } else null
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }

    suspend fun syncMessages(accountId: String, conversationId: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!ownsCurrentSession(accountId) || conversationId.isBlank()) return@withContext false
            try {
                val response = api.getPrivateMessages(conversationId)
                val body = response.body()
                if (!response.isSuccessful || body?.success != true) return@withContext false
                val messages = body.messages
                db.withTransaction {
                    messages.forEach { db.privateChatDao().deleteMessageByNonce(accountId, it.clientNonce) }
                    db.privateChatDao().upsertMessages(messages.map { it.toEntity(accountId) })
                }
                refreshConversations(accountId)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

    suspend fun sendMessage(accountId: String, conversationId: String, text: String): Boolean =
        withContext(Dispatchers.IO) {
            val cleanText = text.trim()
            val codePoints = cleanText.codePointCount(0, cleanText.length)
            if (!ownsCurrentSession(accountId) || conversationId.isBlank() ||
                cleanText.isEmpty() || cleanText.indexOf('\u0000') >= 0 || codePoints > 4000
            ) return@withContext false

            val nonce = UUID.randomUUID().toString()
            val localMessage = CachedPrivateMessageEntity(
                accountId = accountId,
                id = "local_$nonce",
                conversationId = conversationId,
                senderId = accountId,
                body = cleanText,
                clientNonce = nonce,
                createdAt = System.currentTimeMillis(),
                editedAt = null,
                deletedAt = null,
                deliveredAt = null,
                readAt = null,
                status = "SENDING"
            )
            db.privateChatDao().upsertMessage(localMessage)
            transmitPendingMessage(localMessage)
        }

    private suspend fun transmitPendingMessage(message: CachedPrivateMessageEntity): Boolean {
        val accountId = message.accountId
        if (!ownsCurrentSession(accountId)) return false
        db.privateChatDao().updateMessageStatus(accountId, message.clientNonce, "SENDING")
        return try {
            val response = api.sendPrivateMessage(
                message.conversationId,
                SendPrivateMessageRequest(message.body, message.clientNonce)
            )
            val body = response.body()
            val serverMessage = body?.message
            val confirmed = response.isSuccessful && body?.success == true && serverMessage != null &&
                serverMessage.id.isNotBlank() &&
                serverMessage.conversationId == message.conversationId &&
                serverMessage.senderId == accountId &&
                serverMessage.clientNonce == message.clientNonce &&
                serverMessage.body == message.body
            if (!confirmed) {
                db.privateChatDao().updateMessageStatus(accountId, message.clientNonce, "FAILED")
                false
            } else {
                db.withTransaction {
                    db.privateChatDao().deleteMessageByNonce(accountId, message.clientNonce)
                    db.privateChatDao().upsertMessage(serverMessage.toEntity(accountId))
                }
                refreshConversations(accountId)
                true
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            db.privateChatDao().updateMessageStatus(accountId, message.clientNonce, "FAILED")
            false
        }
    }

    suspend fun sendAttachment(
        accountId: String,
        conversationId: String,
        fileName: String,
        mimeType: String,
        bytes: ByteArray,
        onProgress: (Float) -> Unit = {}
    ): Boolean = withContext(Dispatchers.IO) {
        val supported = setOf("image/jpeg", "image/png", "image/webp", "image/gif", "application/pdf")
        if (!ownsCurrentSession(accountId) || conversationId.isBlank() ||
            bytes.isEmpty() || bytes.size > 1_800_000 || mimeType !in supported ||
            fileName.isBlank() || fileName.length > 120
        ) return@withContext false

        // Keep the binary and nonce locally before the first network request. Retries
        // must always reuse this nonce so an accepted upload with a lost response
        // cannot create a duplicate message.
        if (db.privateChatDao().countPendingAttachments(accountId) >= 3) return@withContext false
        val pending = CachedPrivateAttachmentOutboxEntity(
            accountId = accountId,
            clientNonce = UUID.randomUUID().toString(),
            conversationId = conversationId,
            fileName = fileName,
            mimeType = mimeType,
            bytes = bytes.copyOf(),
            createdAt = System.currentTimeMillis(),
            status = "PENDING"
        )
        db.privateChatDao().upsertPendingAttachment(pending)
        transmitPendingAttachment(pending, onProgress)
    }

    private suspend fun transmitPendingAttachment(
        pending: CachedPrivateAttachmentOutboxEntity,
        onProgress: (Float) -> Unit = {}
    ): Boolean {
        val accountId = pending.accountId
        val nonce = pending.clientNonce
        if (!ownsCurrentSession(accountId)) return false
        db.privateChatDao().updatePendingAttachmentStatus(accountId, nonce, "UPLOADING")
        return try {
            val rawFileBody = pending.bytes.toRequestBody(pending.mimeType.toMediaTypeOrNull())
            val fileBody = ProgressRequestBody(rawFileBody) { uploaded, total ->
                if (total > 0L) onProgress((uploaded.toFloat() / total.toFloat()).coerceIn(0f, 1f))
            }
            val part = MultipartBody.Part.createFormData("file", pending.fileName, fileBody)
            val response = api.uploadPrivateChatAttachment(
                pending.conversationId,
                part,
                nonce.toRequestBody("text/plain".toMediaTypeOrNull())
            )
            val body = response.body()
            val message = body?.message
            val confirmed = response.isSuccessful && body?.success == true && message != null &&
                message.id.isNotBlank() &&
                message.conversationId == pending.conversationId &&
                message.senderId == accountId &&
                message.clientNonce == nonce &&
                message.attachmentId?.isNotBlank() == true &&
                message.attachmentFileName == pending.fileName &&
                message.attachmentFileSize == pending.bytes.size.toLong() &&
                message.attachmentMimeType == pending.mimeType
            if (!confirmed) {
                db.privateChatDao().updatePendingAttachmentStatus(accountId, nonce, "FAILED")
                return false
            }
            db.withTransaction {
                db.privateChatDao().upsertMessage(message.toEntity(accountId))
                db.privateChatDao().deletePendingAttachment(accountId, nonce)
            }
            refreshConversations(accountId)
            true
        } catch (cancelled: CancellationException) {
            db.privateChatDao().updatePendingAttachmentStatus(accountId, nonce, "FAILED")
            throw cancelled
        } catch (_: Exception) {
            db.privateChatDao().updatePendingAttachmentStatus(accountId, nonce, "FAILED")
            false
        }
    }

    suspend fun retryPendingAttachments(
        accountId: String,
        conversationId: String,
        onProgress: (Float) -> Unit = {}
    ): Int = withContext(Dispatchers.IO) {
            if (!ownsCurrentSession(accountId) || conversationId.isBlank()) return@withContext 0
            var succeeded = 0
            db.privateChatDao().getPendingAttachments(accountId, conversationId).forEach { pending ->
                if (transmitPendingAttachment(pending, onProgress)) succeeded++
            }
            succeeded
        }

    suspend fun deleteAttachment(accountId: String, conversationId: String, attachmentId: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!ownsCurrentSession(accountId) || conversationId.isBlank() ||
                attachmentId.isBlank() || attachmentId.length > 128
            ) return@withContext false
            try {
                val response = api.deletePrivateChatAttachment(attachmentId)
                val body = response.body()
                if (!response.isSuccessful || body?.success != true || !body.deleted ||
                    body.messageId.isNullOrBlank()
                ) return@withContext false
                db.withTransaction {
                    db.privateChatDao().markAttachmentDeleted(
                        accountId,
                        conversationId,
                        body.messageId,
                        System.currentTimeMillis()
                    )
                }
                // Reconcile the tombstone with the server when online; the confirmed
                // remote deletion and local cache update remain successful if refresh fails.
                syncMessages(accountId, conversationId)
                refreshConversations(accountId)
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

    suspend fun downloadAttachment(accountId: String, attachmentId: String): ByteArray? =
        withContext(Dispatchers.IO) {
            if (!ownsCurrentSession(accountId) || attachmentId.isBlank() || attachmentId.length > 128) {
                return@withContext null
            }
            try {
                val response = api.downloadPrivateChatAttachment(attachmentId)
                if (!response.isSuccessful) return@withContext null
                val body = response.body() ?: return@withContext null
                val length = body.contentLength()
                if (length > 1_800_000L) return@withContext null
                body.use {
                    val bytes = it.bytes()
                    bytes.takeIf { data -> data.isNotEmpty() && data.size <= 1_800_000 }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                null
            }
        }

    suspend fun retryPendingMessages(accountId: String, conversationId: String): Int =
        withContext(Dispatchers.IO) {
            if (!ownsCurrentSession(accountId)) return@withContext 0
            var succeeded = 0
            db.privateChatDao().getPendingMessages(accountId, conversationId).forEach { pending ->
                if (transmitPendingMessage(pending)) succeeded++
            }
            succeeded
        }

    suspend fun searchMessages(accountId: String, query: String): List<PrivateChatSearchResult> =
        withContext(Dispatchers.IO) {
            val clean = query.trim()
            if (!ownsCurrentSession(accountId) || clean.codePointCount(0, clean.length) !in 2..80) {
                return@withContext emptyList()
            }
            try {
                val response = api.searchPrivateMessages(clean)
                if (response.isSuccessful && response.body()?.success == true) {
                    response.body()?.results.orEmpty()
                } else emptyList()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                emptyList()
            }
        }

    suspend fun markUnread(accountId: String, conversationId: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!ownsCurrentSession(accountId) || conversationId.isBlank()) return@withContext false
            try {
                val response = api.markPrivateConversationUnread(conversationId)
                val body = response.body()
                if (response.isSuccessful && body?.success == true && body.markedUnread) {
                    refreshConversations(accountId)
                    true
                } else false
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

    suspend fun markRead(accountId: String, conversationId: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!ownsCurrentSession(accountId) || conversationId.isBlank()) return@withContext false
            try {
                val response = api.markPrivateConversationRead(conversationId)
                val body = response.body()
                if (!response.isSuccessful || body?.success != true) return@withContext false
                val now = body.readAt ?: System.currentTimeMillis()
                db.withTransaction {
                    db.privateChatDao().markIncomingRead(accountId, conversationId, now)
                    db.privateChatDao().clearUnread(accountId, conversationId, now)
                }
                true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

    suspend fun updateSettings(
        accountId: String,
        conversationId: String,
        archived: Boolean? = null,
        notificationsEnabled: Boolean? = null,
        mutedUntil: Long? = null,
        clearMute: Boolean = false
    ): Boolean = withContext(Dispatchers.IO) {
        if (!ownsCurrentSession(accountId) || conversationId.isBlank()) return@withContext false
        if (archived == null && notificationsEnabled == null && mutedUntil == null && !clearMute) return@withContext false
        try {
            val response = api.updatePrivateConversationSettings(
                conversationId,
                UpdatePrivateConversationSettingsRequest(
                    mutedUntil = mutedUntil,
                    clearMute = true.takeIf { clearMute },
                    archived = archived,
                    notificationsEnabled = notificationsEnabled
                )
            )
            val settings = response.body()?.settings
            if (!response.isSuccessful || response.body()?.success != true || settings == null) {
                return@withContext false
            }
            // Persist server-authoritative preferences even when the conversation is archived.
            db.privateChatDao().updateSettings(
                accountId,
                conversationId,
                settings.mutedUntil,
                settings.archivedAt,
                if (settings.notificationsEnabled) 1 else 0,
                System.currentTimeMillis()
            )
            true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            false
        }
    }

    suspend fun blockUser(accountId: String, targetUserId: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!ownsCurrentSession(accountId) || targetUserId.isBlank() || targetUserId == accountId) {
                return@withContext false
            }
            try {
                val response = api.blockPrivateUser(targetUserId)
                response.isSuccessful && response.body()?.success == true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

    suspend fun unblockUser(accountId: String, targetUserId: String): Boolean =
        withContext(Dispatchers.IO) {
            if (!ownsCurrentSession(accountId) || targetUserId.isBlank() || targetUserId == accountId) {
                return@withContext false
            }
            try {
                val response = api.unblockPrivateUser(targetUserId)
                response.isSuccessful && response.body()?.success == true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }

    suspend fun reportMessage(accountId: String, messageId: String, reasonCode: String, details: String?): Boolean =
        withContext(Dispatchers.IO) {
            if (!ownsCurrentSession(accountId) || messageId.isBlank() ||
                reasonCode !in setOf("HARASSMENT", "BULLYING", "SPAM", "INAPPROPRIATE_CONTENT", "THREATS", "OTHER") ||
                details.orEmpty().codePointCount(0, details.orEmpty().length) > 500
            ) return@withContext false
            try {
                val response = api.reportPrivateMessage(messageId, ReportPrivateMessageRequest(reasonCode, details))
                response.isSuccessful && response.body()?.success == true
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }
}
