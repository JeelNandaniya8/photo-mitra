package org.jeelunbound.photofriends.finder

internal enum class FinderTab { ALL, SELECTED, UNCERTAIN, PERSON }

/** One choice per original, even when a group photo appears under several people. */
internal class FinderReview {
    private val results = ArrayList<FinderHit>()
    private val shown = ArrayList<FinderHit>()
    private val choices = linkedSetOf<FinderHit>()
    val hits: List<FinderHit> get() = results
    val visible: List<FinderHit> get() = shown
    val selected: Set<FinderHit> get() = choices
    var tab = FinderTab.ALL
        private set
    private var person: String? = null
    var selectedHere = 0
        private set
    val outsideView: Int get() = choices.size - selectedHere
    private var remainingConfirmed = 0
    val canSelectConfirmed: Boolean get() = remainingConfirmed > 0

    private fun include(hit: FinderHit): Boolean = when (tab) {
        FinderTab.ALL -> true
        FinderTab.SELECTED -> hit in choices
        FinderTab.UNCERTAIN -> hit.uncertain
        FinderTab.PERSON -> person in hit.people
    }

    // Progressive search only visits the new batch. Incoming hits never change existing choices.
    fun append(batch: List<FinderHit>) {
        results.addAll(batch)
        for (hit in batch) {
            if (!include(hit)) continue
            shown.add(hit)
            if (hit in choices) selectedHere++ else if (!hit.uncertain) remainingConfirmed++
        }
    }

    fun show(next: FinderTab, personId: String? = null) {
        require((next == FinderTab.PERSON) == (personId != null))
        tab = next
        person = personId
        shown.clear()
        if (tab == FinderTab.SELECTED) shown.addAll(choices)
        else results.filterTo(shown, ::include)
        recount()
    }

    fun setChecked(hit: FinderHit, checked: Boolean) {
        if (checked == (hit in choices) || hit !in shown) return
        if (checked) {
            choices.add(hit)
            selectedHere++
            if (!hit.uncertain) remainingConfirmed--
        } else {
            choices.remove(hit)
            selectedHere--
            if (tab == FinderTab.SELECTED) shown.remove(hit)
            else if (!hit.uncertain) remainingConfirmed++
        }
    }

    fun selectConfirmed() {
        shown.filterNotTo(choices) { it.uncertain }
        recount()
    }

    fun clearShown() {
        if (tab == FinderTab.ALL || tab == FinderTab.SELECTED) choices.clear()
        else shown.forEach { choices.remove(it) }
        if (tab == FinderTab.SELECTED) shown.clear()
        recount()
    }

    private fun recount() {
        selectedHere = 0
        remainingConfirmed = 0
        for (hit in shown) {
            if (hit in choices) selectedHere++ else if (!hit.uncertain) remainingConfirmed++
        }
    }

    fun clear() {
        choices.clear()
        results.clear()
        show(FinderTab.ALL)
    }
}
