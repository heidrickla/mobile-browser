package dev.lewis.mobilebrowser

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.lewis.mobilebrowser.engine.BrowserEngine
import dev.lewis.mobilebrowser.engine.JsPolicy
import dev.lewis.mobilebrowser.engine.Origin
import dev.lewis.mobilebrowser.engine.SitePolicyStore
import dev.lewis.mobilebrowser.reader.ReaderRenderer
import dev.lewis.mobilebrowser.reader.ReaderState
import dev.lewis.mobilebrowser.reader.ReaderTheme
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

class BrowserViewModel(app: Application) : AndroidViewModel(app) {

    val engine = BrowserEngine(app)
    private val store = SitePolicyStore(app)

    private val _readerTheme = MutableStateFlow(ReaderTheme())
    val readerTheme: StateFlow<ReaderTheme> = _readerTheme.asStateFlow()

    /** Policy in effect for whatever origin is on screen. */
    val currentPolicy: StateFlow<JsPolicy> =
        combine(engine.activeOrigin, store.policies) { origin, policies ->
            origin?.let { policies[it] } ?: JsPolicy.DEFAULT
        }.stateIn(viewModelScope, SharingStarted.Eagerly, JsPolicy.DEFAULT)

    init {
        // Keep the engine's synchronous snapshot current — onLoadRequest runs on
        // the UI thread and can't suspend to read DataStore.
        viewModelScope.launch {
            store.policies.collect { engine.policies = it }
        }

        engine.onArticleExtracted = { article ->
            val html = ReaderRenderer.render(article, _readerTheme.value)
            engine.showReaderDocument(html, article)
        }
    }

    fun navigate(input: String) = engine.load(input)

    fun setPolicy(policy: JsPolicy) {
        val origin: Origin = engine.activeOrigin.value ?: return
        viewModelScope.launch {
            store.set(origin, policy)
            // DataStore emission races the reload, so push the value directly.
            engine.policies = engine.policies + (origin to policy)
            engine.reapplyPolicyAndReload()
        }
    }

    fun toggleReader() {
        when (engine.readerState.value) {
            is ReaderState.Active -> engine.exitReader()
            else -> engine.requestReaderExtraction()
        }
    }

    fun adjustReaderFont(delta: Float) {
        val next = (_readerTheme.value.fontScale + delta).coerceIn(0.7f, 1.8f)
        _readerTheme.value = _readerTheme.value.copy(fontScale = next)
        rerenderIfReading()
    }

    fun toggleReaderSerif() {
        _readerTheme.value = _readerTheme.value.copy(serif = !_readerTheme.value.serif)
        rerenderIfReading()
    }

    private fun rerenderIfReading() {
        val state = engine.readerState.value as? ReaderState.Active ?: return
        engine.showReaderDocument(
            ReaderRenderer.render(state.article, _readerTheme.value),
            state.article,
        )
    }

    override fun onCleared() {
        engine.close()
        super.onCleared()
    }
}
