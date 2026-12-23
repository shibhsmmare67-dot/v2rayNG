package com.livetranslator.app

/** Everything said since captions started, newest last. Main thread only. */
class Transcript(private val limit: Int = 500) {
    class Line internal constructor(val segment: Long) {
        var original = ""
            internal set
        var translation = ""
            internal set
        var isFinal = false
            internal set
        internal var heardRevision = 0
        internal var translatedRevision = 0
    }

    interface Listener {
        fun onAdded(index: Int)
        fun onChanged(index: Int)
        fun onFirstRemoved()
    }

    private val content = ArrayDeque<Line>()
    val lines: List<Line> get() = content
    var listener: Listener? = null

    /** Records what was recognised. Returns its revision, or null when it is outdated. */
    fun hear(segment: Long, text: String, isFinal: Boolean): Int? {
        var index = content.indexOfLast { it.segment == segment }
        if (index < 0) {
            if (content.isNotEmpty() && segment < content.last().segment) return null
            content.addLast(Line(segment))
            index = content.lastIndex
            content[index].original = text
            listener?.onAdded(index)
            if (content.size > limit) {
                content.removeFirst()
                listener?.onFirstRemoved()
                index--
            }
        }
        val line = content[index]
        if (line.isFinal) return null
        line.original = text
        line.isFinal = isFinal
        line.heardRevision++
        listener?.onChanged(index)
        return line.heardRevision
    }

    fun isFinal(segment: Long): Boolean = content.lastOrNull { it.segment == segment }?.isFinal ?: true

    /** Shows a finished translation unless a newer one is already there. */
    fun translate(segment: Long, revision: Int, text: String) = update(segment, revision) { text }

    /** Shows an unfinished translation, but never replaces longer text with its first few words. */
    fun progress(segment: Long, revision: Int, text: String) =
        update(segment, revision) { shown -> text.takeIf { it.length >= shown.length } }

    /** The sentences before [segment], oldest first. */
    fun before(segment: Long, count: Int): List<Exchange> =
        content.filter { it.segment < segment && it.isFinal }.takeLast(count).map { Exchange(it.original, it.translation) }

    private fun update(segment: Long, revision: Int, new: (String) -> String?) {
        val index = content.indexOfLast { it.segment == segment }
        if (index < 0) return
        val line = content[index]
        if (revision < line.translatedRevision) return
        val text = new(line.translation) ?: return
        line.translatedRevision = revision
        line.translation = text
        listener?.onChanged(index)
    }
}
