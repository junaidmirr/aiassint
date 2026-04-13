package com.judev.fipperai

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.Query
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.tasks.await
import java.util.UUID

class FirebaseManager {
    private val auth = FirebaseAuth.getInstance()
    private val db = FirebaseFirestore.getInstance()

    fun getUserId(): String? = auth.currentUser?.uid

    suspend fun createUserDocument(uid: String, username: String) {
        val docRef = db.collection("users").document(uid)
        val snapshot = docRef.get().await()
        
        if (!snapshot.exists()) {
            val userMap = hashMapOf(
                "uid" to uid,
                "username" to username,
                "balance" to 100
            )
            docRef.set(userMap).await()
        }
    }

    fun getUserBalance(): Flow<Int> = callbackFlow {
        val uid = auth.currentUser?.uid
        if (uid == null) {
            trySend(0)
            return@callbackFlow
        }

        val listener = db.collection("users").document(uid)
            .addSnapshotListener { snapshot, error ->
                if (error != null) return@addSnapshotListener
                val balance = snapshot?.getLong("balance")?.toInt() ?: 0
                trySend(balance)
            }
        
        awaitClose { listener.remove() }
    }

    suspend fun createNewSession(): String? {
        val uid = auth.currentUser?.uid ?: return null
        val sessionId = UUID.randomUUID().toString()
        val userRef = db.collection("users").document(uid)
        
        return try {
            db.runTransaction { transaction ->
                val snapshot = transaction.get(userRef)
                val currentBalance = snapshot.getLong("balance") ?: 0
                
                if (currentBalance >= 20) {
                    transaction.update(userRef, "balance", currentBalance - 20)
                    
                    val sessionData = hashMapOf(
                        "sessionId" to sessionId,
                        "startTime" to System.currentTimeMillis(),
                        "lastSyncTime" to System.currentTimeMillis(),
                        "totalUsageMinutes" to 0
                    )
                    
                    transaction.set(
                        userRef.collection("sessions").document(sessionId),
                        sessionData
                    )
                    sessionId
                } else {
                    null
                }
            }.await()
        } catch (e: Exception) {
            null
        }
    }

    suspend fun saveHistoryToCloud(sessionId: String, prompt: String, response: String) {
        val uid = auth.currentUser?.uid ?: return
        val historyMap = hashMapOf(
            "prompt" to prompt,
            "response" to response,
            "timestamp" to System.currentTimeMillis()
        )
        db.collection("users").document(uid)
            .collection("sessions").document(sessionId)
            .collection("history").add(historyMap).await()
    }

    suspend fun getHistoryFromCloud(sessionId: String): List<HistoryItem> {
        val uid = auth.currentUser?.uid ?: return emptyList()
        return try {
            val snapshot = db.collection("users").document(uid)
                .collection("sessions").document(sessionId)
                .collection("history")
                .orderBy("timestamp", Query.Direction.ASCENDING)
                .get().await()
            
            snapshot.documents.map { doc ->
                HistoryItem(
                    sessionId = sessionId,
                    prompt = doc.getString("prompt") ?: "",
                    response = doc.getString("response") ?: "",
                    timestamp = doc.getLong("timestamp") ?: 0L
                )
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    suspend fun deleteSessionFromCloud(sessionId: String) {
        val uid = auth.currentUser?.uid ?: return
        val userRef = db.collection("users").document(uid)
        val sessionRef = userRef.collection("sessions").document(sessionId)
        
        // Firestore doesn't delete subcollections automatically. 
        // For a full delete, we'd need to loop through history docs.
        try {
            val historySnapshot = sessionRef.collection("history").get().await()
            historySnapshot.documents.forEach { it.reference.delete() }
            sessionRef.delete().await()
        } catch (e: Exception) {
            e.printStackTrace()
        }
    }

    suspend fun syncSessionTime(sessionId: String, elapsedMinutes: Int): Boolean {
        val uid = auth.currentUser?.uid ?: return false
        val userRef = db.collection("users").document(uid)
        val sessionRef = userRef.collection("sessions").document(sessionId)
        
        return try {
            db.runTransaction { transaction ->
                val userSnapshot = transaction.get(userRef)
                val sessionSnapshot = transaction.get(sessionRef)
                
                val currentBalance = userSnapshot.getLong("balance") ?: 0
                val totalMinutes = sessionSnapshot.getLong("totalUsageMinutes") ?: 0
                
                val newTotalMinutes = totalMinutes + elapsedMinutes
                val extraCreditsToDeduct = (newTotalMinutes / 30).toInt() * 20 - (totalMinutes / 30).toInt() * 20

                if (currentBalance >= extraCreditsToDeduct) {
                    transaction.update(userRef, "balance", currentBalance - extraCreditsToDeduct)
                    transaction.update(sessionRef, "totalUsageMinutes", newTotalMinutes)
                    transaction.update(sessionRef, "lastSyncTime", System.currentTimeMillis())
                    true
                } else {
                    false 
                }
            }.await() as Boolean
        } catch (e: Exception) {
            false
        }
    }
}
