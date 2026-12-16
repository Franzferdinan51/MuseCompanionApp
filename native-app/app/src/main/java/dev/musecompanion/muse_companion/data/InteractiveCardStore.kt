package dev.musecompanion.muse_companion.data

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** One button on an interactive choice card (port of CardButton). */
data class CardButton(val id: String, val label: String) {
    fun toJson(): JSONObject = JSONObject().put("id", id).put("label", label)
}

/** A card shown by the display.show_card command (port of ChoiceCard). */
data class ChoiceCard(
    val title: String,
    val text: String,
    val imageUrl: String,
    val buttons: List<CardButton>,
    val shownAtMs: Long,
    val ttlSeconds: Int,
) {
    fun toJson(): JSONObject = JSONObject()
        .put("title", title)
        .put("text", text)
        .put("image_url", imageUrl)
        .put("buttons", JSONArray().apply { buttons.forEach { put(it.toJson()) } })
        .put("shown_at_ms", shownAtMs)
        .put("ttl_s", ttlSeconds)

    val expired: Boolean
        get() = System.currentTimeMillis() > shownAtMs + ttlSeconds * 1000L
}

/** A recorded button tap (port of CardChoice). */
data class CardChoice(val cardTitle: String, val buttonId: String, val label: String, val atMs: Long) {
    fun toJson(): JSONObject = JSONObject()
        .put("card_title", cardTitle)
        .put("button_id", buttonId)
        .put("label", label)
        .put("at_ms", atMs)
}

/**
 * Port of ChoiceCardStore (choice_cards.dart): the interactive cards
 * the display.show_card command raises. One current card at a time;
 * taps are recorded as the last choice and surfaced to the UI, which
 * forwards the label to the agent as a chat message.
 */
class InteractiveCardStore {
    private val _current = MutableStateFlow<ChoiceCard?>(null)
    val current: StateFlow<ChoiceCard?> = _current.asStateFlow()

    @Volatile
    var lastChoice: CardChoice? = null
        private set

    /** Called when the user taps a button (UI forwards to chat). */
    var onChoice: ((CardChoice) -> Unit)? = null

    fun show(
        title: String,
        text: String,
        imageUrl: String,
        buttons: List<CardButton>,
        ttlSeconds: Int,
    ): ChoiceCard {
        val card = ChoiceCard(
            title = title,
            text = text,
            imageUrl = imageUrl,
            buttons = buttons,
            shownAtMs = System.currentTimeMillis(),
            ttlSeconds = ttlSeconds,
        )
        _current.value = card
        return card
    }

    fun tap(button: CardButton) {
        val card = _current.value ?: return
        val choice = CardChoice(card.title, button.id, button.label, System.currentTimeMillis())
        lastChoice = choice
        _current.value = null
        onChoice?.invoke(choice)
    }

    fun clear() {
        _current.value = null
    }

    fun status(): JSONObject = JSONObject()
        .put("card", _current.value?.takeIf { !it.expired }?.toJson() ?: JSONObject.NULL)
        .put("last_choice", lastChoice?.toJson() ?: JSONObject.NULL)
}
