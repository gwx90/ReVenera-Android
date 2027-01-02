package com.github.gwx90.revenera.feature.sources.ui

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.github.gwx90.revenera.core.jsengine.ComicSource
import com.github.gwx90.revenera.core.jsengine.ComicSourceManager
import com.github.gwx90.revenera.core.jsengine.JsValues
import com.github.gwx90.revenera.core.model.FollowSourceRegistration
import com.github.gwx90.revenera.core.network.RoomCookieJar
import com.github.gwx90.revenera.feature.sources.data.SourceCatalogRepository
import com.github.gwx90.revenera.feature.sources.data.reportFollowEvent
import com.github.gwx90.revenera.feature.sources.domain.CallbackSetting
import com.github.gwx90.revenera.feature.sources.domain.SourceAccountConfig
import com.github.gwx90.revenera.feature.sources.domain.SourceSettingSpec
import com.github.gwx90.revenera.feature.sources.domain.accountConfig
import com.github.gwx90.revenera.feature.sources.domain.completeWebViewLogin
import com.github.gwx90.revenera.feature.sources.domain.initialValue
import com.github.gwx90.revenera.feature.sources.domain.loginOutcome
import com.github.gwx90.revenera.feature.sources.domain.persistSetting
import com.github.gwx90.revenera.feature.sources.domain.reLoginOutcome
import com.github.gwx90.revenera.feature.sources.domain.settingsSpecs
import com.github.gwx90.revenera.feature.sources.domain.storedSettings
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SourceDetailUiState(
    val name: String = "",
    val key: String = "",
    val version: String = "",
    val scriptDigest: String = "",
    val sourceUrl: String = "",
    val specs: List<SourceSettingSpec> = emptyList(),
    val values: Map<String, Any?> = emptyMap(),
    val account: SourceAccountConfig? = null,
    val loggedIn: Boolean = false,
    val loading: Boolean = true,
    val missing: Boolean = false,
    val busy: Boolean = false,
    val message: String? = null,
    val editing: Boolean = false,
    val script: String = "",
    val scriptError: String? = null,
    val runningCallback: String? = null,
    val deleted: Boolean = false,
)

@HiltViewModel
class SourceDetailViewModel @Inject constructor(
    private val manager: ComicSourceManager,
    private val cookieJar: RoomCookieJar,
    private val repository: SourceCatalogRepository,
    private val registration: FollowSourceRegistration = FollowSourceRegistration.None,
) : ViewModel() {
    private val _state = MutableStateFlow(SourceDetailUiState())
    val state: StateFlow<SourceDetailUiState> = _state.asStateFlow()

    fun open(key: String) {
        viewModelScope.launch {
            manager.initialize()
            load(key)
        }
    }

    fun setSetting(spec: SourceSettingSpec, value: Any?) = act {
        val source = requireSource()
        source.persistSetting(spec.key, value)
        loadValues(source)
    }

    fun runCallback(spec: CallbackSetting) {
        if (_state.value.runningCallback != null) return
        _state.update { it.copy(runningCallback = spec.key) }
        viewModelScope.launch {
            var result: Any? = null
            try {
                val source = requireSource()
                result = spec.callback.invoke()
                loadValues(source)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                val reason = error.message?.removePrefix("Error: ") ?: spec.title
                val source = manager.find(_state.value.key)
                notify("执行失败：${source?.translate(reason) ?: reason}")
            } finally {
                withContext(NonCancellable) { JsValues.releaseAll(result) }
                _state.update { it.copy(runningCallback = null) }
            }
        }
    }

    fun login(account: String, password: String) = act {
        if (account.isBlank() || password.isBlank()) error("账号和密码不能为空")
        val source = requireSource()
        val outcome = source.loginOutcome(account.trim(), password)
        source.finishLogin(outcome.success, outcome.message?.let { source.translate(it) } ?: "登录成功")
    }

    fun loginWithCookies(cookies: List<String>) = act {
        val source = requireSource()
        val valid = source.validateCookies(cookies.map(String::trim))
        source.finishLogin(valid, if (valid) "登录成功" else "Cookie 无效")
    }

    /** Asks the source whether the page the WebView shows is already logged in. */
    suspend fun checkWebViewLogin(url: String, title: String): Boolean {
        val source = manager.find(_state.value.key)?.takeIf { it.scriptDigest == _state.value.scriptDigest } ?: return false
        return try {
            source.checkWebViewLoginStatus(url, title) == true
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
    }

    fun completeWebViewLogin(url: String, cookieHeader: String?, captureJson: String?) = act {
        val source = requireSource()
        val outcome = source.completeWebViewLogin(cookieJar, url, cookieHeader, captureJson)
        source.finishLogin(outcome.success, outcome.message?.let { source.translate(it) } ?: "登录成功")
    }

    fun reLogin() = act {
        val source = requireSource()
        val outcome = source.reLoginOutcome()
        source.finishLogin(outcome.success, outcome.message?.let { source.translate(it) } ?: "重新登录成功")
    }

    private suspend fun ComicSource.finishLogin(success: Boolean, message: String) {
        val synced = !success || reportFollowEvent { registration.onSourceAuthenticated(key) }
        currentCoroutineContext().ensureActive()
        notify(if (synced) message else "$message，追更未同步，请在追更设置中重试")
        loadAccount()
    }

    fun logout() = act {
        requireSource().logout()
        notify("已退出登录")
        loadAccount()
    }

    fun startEditing() {
        viewModelScope.launch {
            val source = manager.find(_state.value.key) ?: return@launch
            val script = runCatching { source.filePath.readText() }.getOrElse {
                notify("读取脚本失败：" + (it.message ?: ""))
                return@launch
            }
            _state.update { it.copy(editing = true, script = script, scriptError = null) }
        }
    }

    fun updateScript(text: String) = _state.update { it.copy(script = text, scriptError = null) }

    fun cancelEditing() = _state.update { it.copy(editing = false, scriptError = null) }

    /** Parses and swaps the edited script in place, which also hot reloads it. */
    fun saveScript() = act {
        val source = requireSource()
        try {
            manager.replace(source, _state.value.script)
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            _state.update { it.copy(scriptError = error.message?.let { "保存失败：$it" } ?: "保存失败") }
            return@act
        }
        _state.update { it.copy(editing = false) }
        load(source.key)
        notify("脚本已保存")
    }

    fun delete() = act {
        val result = repository.remove(_state.value.key)
        check(result.value) { "源不存在" }
        currentCoroutineContext().ensureActive()
        _state.update { it.copy(deleted = true, message = result.removalMessage().takeIf { result.warning != null }) }
    }

    fun consumeMessage() = _state.update { it.copy(message = null) }

    private suspend fun load(key: String) {
        val source = manager.find(key)
        if (source == null) {
            _state.update { it.copy(loading = false, missing = true) }
            return
        }
        _state.update {
            it.copy(
                name = source.translate(source.name),
                key = source.key,
                scriptDigest = source.scriptDigest,
                version = source.version,
                sourceUrl = source.url,
                loading = false,
                missing = false,
            )
        }
        loadValues(source)
        loadAccount()
    }

    private suspend fun loadValues(source: ComicSource) {
        val specs = source.settingsSpecs(source.configuredLanguage())
        val stored = source.storedSettings()
        _state.update {
            it.copy(
                specs = specs,
                values = specs.associate { spec -> spec.key to spec.initialValue(stored) },
            )
        }
    }

    private suspend fun loadAccount() {
        val source = manager.find(_state.value.key) ?: return
        val loggedIn = try {
            source.isLogged()
        } catch (error: CancellationException) {
            throw error
        } catch (_: Exception) {
            false
        }
        _state.update {
            it.copy(
                account = source.accountConfig(),
                loggedIn = loggedIn,
                version = source.version,
                name = source.translate(source.name),
            )
        }
    }

    private fun requireSource(): ComicSource {
        val state = _state.value
        val source = manager.find(state.key) ?: error("源不存在")
        check(source.scriptDigest == state.scriptDigest) { "漫画源已变更，请重新打开" }
        return source
    }

    private fun notify(text: String) = _state.update { it.copy(message = text) }

    private fun act(block: suspend () -> Unit) {
        viewModelScope.launch {
            _state.update { it.copy(busy = true) }
            try {
                block()
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                notify(error.message?.let { "操作失败：$it" } ?: "操作失败")
            } finally {
                _state.update { it.copy(busy = false) }
            }
        }
    }
}
