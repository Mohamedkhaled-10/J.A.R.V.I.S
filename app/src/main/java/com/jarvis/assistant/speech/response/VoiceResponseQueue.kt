package com.jarvis.assistant.speech.response

/**
 * Deterministic priority queue enforcing:
 * USER_STOP (5) > EMERGENCY_SHUTDOWN (4) > GREETING (3) > COMMAND_RESPONSE (2) > PREVIEW (1).
 *
 * Prevents low-priority diagnostic previews from interrupting real greeting or command responses.
 */
class VoiceResponseQueue {
    private val lock = Any()
    private val pending = mutableListOf<VoiceOutputRequest>()

    fun enqueue(
        request: VoiceOutputRequest,
        activePriority: PlaybackPriority?,
    ): Boolean = synchronized(lock) {
        // Never allow a lower-priority request to displace an active higher-priority output.
        if (activePriority != null && request.priority.level < activePriority.level) {
            return false
        }
        // Clear lower-priority stale entries when a higher-priority request arrives.
        pending.removeAll { it.priority.level < request.priority.level }
        // Avoid duplicating identical queued greeting requests.
        if (request.isGreeting && pending.any { it.isGreeting }) {
            return false
        }
        pending.add(request)
        pending.sortByDescending { it.priority.level }
        true
    }

    fun pollNext(): VoiceOutputRequest? = synchronized(lock) {
        if (pending.isEmpty()) null else pending.removeAt(0)
    }

    fun removeByPriority(priority: PlaybackPriority): Int = synchronized(lock) {
        val before = pending.size
        pending.removeAll { it.priority == priority }
        before - pending.size
    }

    fun size(): Int = synchronized(lock) { pending.size }

    fun clear() = synchronized(lock) {
        pending.clear()
    }
}
