package dev.flak.ai.ui.agents

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.R
import dev.flak.ai.data.AppLanguageSettings
import dev.flak.ai.data.Conversation
import dev.flak.ai.data.Notices
import dev.flak.ai.data.Session
import dev.flak.ai.domain.agent.AgentWorkspace
import dev.flak.ai.domain.agent.AgentWorkspace.Part
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** What the agent chat's menu offers for its workspace (docs/AGENT_SYSTEM_PLAN.md №6). */
enum class WorkspaceAction { COPY_CONTEXT, COPY_WORK, COPY_RESULT, EXPORT_RESULT, EXPORT_ALL }

/** Copies, shares and exports an agent chat's workspace; imports a workspace ZIP into a new chat. */
@HiltViewModel
class AgentWorkspaceViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val workspace: AgentWorkspace,
    private val notices: Notices,
    private val session: Session,
) : ViewModel() {
    private fun text(id: Int, vararg args: Any) = AppLanguageSettings.text(context, id, *args)

    private fun guarded(block: suspend () -> Unit) = viewModelScope.launch {
        try { block() } catch (e: CancellationException) { throw e } catch (e: Exception) { notices.error(text(R.string.agent_ws_failed, e.message ?: e.javaClass.simpleName)) }
    }

    /** Copy actions and the RESULT.md share; EXPORT_ALL goes through [exportAll] with a chosen file. */
    fun run(conversationId: String, action: WorkspaceAction) = guarded {
        val snap = workspace.build(conversationId)
        when (action) {
            WorkspaceAction.COPY_CONTEXT -> copy(snap.markdown(Part.CONTEXT), Part.CONTEXT)
            WorkspaceAction.COPY_WORK -> copy(snap.markdown(Part.WORK_LOG) + "\n\n" + snap.markdown(Part.AGENT_WORK), Part.WORK_LOG)
            WorkspaceAction.COPY_RESULT -> copy(snap.markdown(Part.RESULT), Part.RESULT)
            WorkspaceAction.EXPORT_RESULT -> dev.flak.ai.ui.components.shareText(context, snap.markdown(Part.RESULT), Part.RESULT.fileName) { notices.error(it) }
            WorkspaceAction.EXPORT_ALL -> Unit
        }
    }

    private suspend fun copy(markdown: String, part: Part) = withContext(Dispatchers.Main) {
        (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager).setPrimaryClip(ClipData.newPlainText(part.fileName, markdown))
        notices.post(text(R.string.agent_ws_copied, part.fileName))
    }

    fun exportAll(conversationId: String, target: Uri) = guarded {
        val snap = workspace.build(conversationId)
        withContext(Dispatchers.IO) {
            context.contentResolver.openOutputStream(target)?.use { workspace.writeZip(snap, it) } ?: error(text(R.string.agent_ws_no_file))
        }
        notices.post(text(R.string.agent_ws_exported))
    }

    /** A workspace ZIP into a new chat, which is opened. */
    fun import(source: Uri, opened: (Conversation) -> Unit) = guarded {
        val chat = withContext(Dispatchers.IO) { context.contentResolver.openInputStream(source)?.use { workspace.import(it) } } ?: error(text(R.string.agent_ws_no_file))
        session.open(chat.id)
        notices.post(text(R.string.agent_ws_imported, chat.title))
        withContext(Dispatchers.Main) { opened(chat) }
    }

    companion object {
        /** A file name for the ZIP: the chat title, safe for any file system. */
        fun zipName(title: String) = title.replace(Regex("[^\\p{L}\\p{N}._ -]"), "").trim().take(60).ifBlank { "workspace" } + ".zip"
    }
}
