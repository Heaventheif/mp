package app.player.core.database

import androidx.room.withTransaction

interface DbTransactionRunner {

    suspend fun <R> withTransaction(block: suspend () -> R): R
}

class RoomTransactionRunner(private val db: AppDatabase) : DbTransactionRunner {

    override suspend fun <R> withTransaction(block: suspend () -> R): R =
        db.withTransaction { block() }
}
