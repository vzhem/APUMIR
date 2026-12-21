package com.vladimir.messenger.data.local.entity

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index

/** Durable per-member ban/unban watermark; keeps stale kicks from reviving a cleared ban. */
@Entity(
    tableName = "group_block_mutations",
    primaryKeys = ["groupId", "nodeId"],
    foreignKeys = [
        ForeignKey(
            entity = GroupEntity::class,
            parentColumns = ["id"],
            childColumns = ["groupId"],
            onDelete = ForeignKey.CASCADE,
        ),
    ],
    indices = [Index("groupId")],
)
data class GroupBlockMutationEntity(
    val groupId: String,
    val nodeId: String,
    val eventAtMs: Long,
    val actorId: String,
    val banned: Boolean,
)
