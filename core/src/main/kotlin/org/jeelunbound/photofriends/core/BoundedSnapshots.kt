package org.jeelunbound.photofriends.core

/** Bounds the copy as well as the initial size check when mutable inputs cross a worker boundary. */
internal fun <T> boundedSnapshot(source: List<T>, limit: Int): List<T> {
    require(limit in 0 until Int.MAX_VALUE)
    require(source.size in 0..limit) { "Batch too large" }
    val snapshot = source.asSequence().take(limit + 1).toList()
    require(snapshot.size <= limit) { "Batch changed beyond its limit" }
    return snapshot
}
