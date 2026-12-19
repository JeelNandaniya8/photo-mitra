package org.jeelunbound.photofriends.core

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.FilterOutputStream
import java.time.Instant

/** Versioned, bounded serialization. Encryption is the storage adapter's responsibility. */
object LedgerCodec {
    const val MAX_BYTES = 8 * 1024 * 1024
    private const val MAX_RECORDS = 50_000
    private const val MAGIC = 0x50464c31 // PFL1

    fun encode(snapshot: LedgerSnapshot): ByteArray {
        require(snapshot.entries.size <= MAX_RECORDS && snapshot.operations.size <= MAX_RECORDS)
        ShareLedger.restore(snapshot.ownerId, snapshot)
        val bytes = ByteArrayOutputStream()
        val bounded = object : FilterOutputStream(bytes) {
            private var count = 0
            override fun write(value: Int) {
                require(++count <= MAX_BYTES) { "Ledger exceeds storage limit" }
                out.write(value)
            }

            override fun write(buffer: ByteArray, offset: Int, length: Int) {
                require(length <= MAX_BYTES - count) { "Ledger exceeds storage limit" }
                count += length
                out.write(buffer, offset, length)
            }
        }
        DataOutputStream(bounded).use { output ->
            output.writeInt(MAGIC)
            output.writeUTF(snapshot.ownerId)
            output.writeInt(snapshot.operations.size)
            snapshot.operations.forEach { operation ->
                output.writeUTF(operation.id)
                output.writeUTF(operation.recipientId)
                output.writeInstant(operation.sharedAt)
                output.writeInt(operation.photos.size)
                operation.photos.forEach { output.writePhoto(it) }
            }
            output.writeInt(snapshot.entries.size)
            snapshot.entries.forEach { entry ->
                output.writeUTF(entry.recipientId)
                output.writePhoto(entry.photo)
                output.writeUTF(entry.operationId)
                output.writeInstant(entry.sharedAt)
            }
        }
        return bytes.toByteArray()
    }

    fun decode(expectedOwnerId: String, encoded: ByteArray): LedgerSnapshot {
        require(encoded.size <= MAX_BYTES) { "Ledger exceeds storage limit" }
        return DataInputStream(ByteArrayInputStream(encoded)).use { input ->
            require(input.readInt() == MAGIC) { "Unsupported ledger format" }
            val owner = input.readUTF()
            require(owner == expectedOwnerId) { "Ledger belongs to another account" }
            val operations = List(input.readCount(MAX_RECORDS)) {
                val id = input.readUTF()
                val recipient = input.readUTF()
                val time = input.readInstant()
                val photos = List(input.readCount(ShareLedger.MAX_BATCH_SIZE)) { input.readPhoto() }
                require(photos.distinct().size == photos.size) { "Duplicate photo in operation" }
                ShareOperation(id, recipient, photos.toSet(), time)
            }
            val entries = List(input.readCount(MAX_RECORDS)) {
                SharedEntry(input.readUTF(), input.readPhoto(), input.readUTF(), input.readInstant())
            }
            require(input.available() == 0) { "Unexpected trailing ledger data" }
            val snapshot = LedgerSnapshot(owner, entries, operations)
            ShareLedger.restore(expectedOwnerId, snapshot).snapshot(expectedOwnerId)
        }
    }

    private fun DataInputStream.readCount(maximum: Int): Int = readInt().also {
        require(it in 0..maximum) { "Invalid record count" }
    }

    private fun DataOutputStream.writePhoto(photo: PhotoRevision) {
        writeUTF(photo.mediaId)
        writeUTF(photo.revision)
    }

    private fun DataInputStream.readPhoto() = PhotoRevision(readUTF(), readUTF())

    private fun DataOutputStream.writeInstant(time: Instant) {
        writeLong(time.epochSecond)
        writeInt(time.nano)
    }

    private fun DataInputStream.readInstant(): Instant {
        val seconds = readLong()
        val nanos = readInt()
        require(nanos in 0..999_999_999) { "Invalid timestamp" }
        return Instant.ofEpochSecond(seconds, nanos.toLong())
    }
}
