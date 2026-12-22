@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalSharedTransitionApi::class)

package dev.flak.ai.ui.images

import android.content.Context
import android.net.Uri
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.staggeredgrid.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.*
import androidx.compose.material.icons.outlined.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import dev.flak.ai.R
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import coil.compose.AsyncImage
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import dev.flak.ai.data.*
import dev.flak.ai.domain.*
import dev.flak.ai.ui.components.*
import dev.flak.ai.ui.theme.LocalMotion
import dev.flak.ai.ui.theme.LocalThemeVisualColors
import dev.flak.ai.ui.theme.themedIcon
import java.io.File
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.json.JSONArray
import org.json.JSONObject

@HiltViewModel
class ImagesViewModel
@Inject
constructor(
    private val dao: LumaDao,
    private val drafts: ImageDraftStore,
    private val models: ModelRepository,
    private val service: ImageService,
    private val prefs: Preferences,
    private val notices: Notices,
    private val session: Session,
    private val visual: dev.flak.ai.domain.visual.VisualEngine,
    @ApplicationContext private val context: Context,
    private val creator: ConversationCreator,
    private val studio: StudioGenerations,
) : ViewModel() {
    val images = dao.images().stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())
    fun conversationImagePaths(conversationId: String): Flow<List<String>> =
        dao.messages(conversationId).map(::viewerPaths)
    val draft = drafts.state.stateIn(viewModelScope, SharingStarted.Eagerly, ImageDraft())
    val model =
        combine(models.catalog, prefs.values) { catalog, s ->
            val mode = ImageRoutingMode.effective(null, null, s)
            val chatModel = s[ModelSlot.TEXT.key]?.let { ref -> catalog.find { it.ref == ref } }
            when (mode) {
                ImageRoutingMode.PRIMARY_MODEL -> chatModel?.takeIf {
                    dev.flak.ai.domain.context.ModelResolver.imageCapability(it.info, mode) ==
                        dev.flak.ai.domain.context.ModelResolver.ImageAvailability.AVAILABLE
                } ?: s[ModelSlot.IMAGE.key]?.let { ref -> catalog.find { it.ref == ref } }
                ImageRoutingMode.SEPARATE_GENERATOR -> s[ModelSlot.IMAGE.key]?.let { ref -> catalog.find { it.ref == ref } }
                ImageRoutingMode.NONE -> null
            }
        }
            .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), null)
    val raw = prefs.values.map { it["imageRaw"] ?: "{}" }.stateIn(viewModelScope, SharingStarted.Eagerly, "{}")
    val generating: StateFlow<Int> = studio.generating
    val photoModuleEnabled = prefs.values.map { dev.flak.ai.data.MediaModule.PHOTO.enabled(it) }
        .stateIn(viewModelScope, SharingStarted.Eagerly, true)
    val error: StateFlow<NormalizedError?> = studio.error

    fun prompt(value: String) = viewModelScope.launch { drafts.update { it.copy(prompt = value) } }

    fun param(name: String, value: Any?) =
        viewModelScope.launch {
            drafts.update { d ->
                val o = JSONObject(d.parameters.ifBlank { "{}" })
                if (value == null || value == "") o.remove(name) else o.put(name, value)
                d.copy(parameters = o.toString())
            }
        }

    fun raw(value: String) = viewModelScope.launch { prefs.set("imageRaw", value) }

    fun removeReference(r: Pair<String, String>) = viewModelScope.launch { drafts.update { it.copy(references = it.references - r) } }

    fun addReference(uri: Uri) =
        viewModelScope.launch {
            try {
                val (name, value) =
                    withContext(Dispatchers.IO) {
                        val mime = context.contentResolver.getType(uri) ?: "image/png"
                        require(mime.startsWith("image/")) { dev.flak.ai.data.AppLanguageSettings.text(context, R.string.images_reference_must_be_image) }
                        val bytes = context.contentResolver.openInputStream(uri)!!.use { it.readBounded(MAX_ATTACHMENT_FILE_BYTES) }
                        val file = File(context.filesDir, "media/${uid()}.${mime.substringAfter('/')}").apply {
                            parentFile!!.mkdirs()
                            writeBytes(bytes)
                        }
                        (uri.lastPathSegment?.substringAfterLast('/') ?: "reference") to "$mime|${file.absolutePath}"
                    }
                drafts.update { it.copy(references = it.references + (name to value)) }
            } catch (e: Exception) {
                if (e is CancellationException) throw e
                notices.post(e.normalized().message)
            }
        }

    fun useAsReference(image: GeneratedImage) =
        viewModelScope.launch {
            drafts.update { it.copy(prompt = image.prompt, references = it.references + ("${File(image.path).name}" to "${image.mime}|${image.path}")) }
        }

    fun editPrompt(image: GeneratedImage) =
        viewModelScope.launch {
            val carried = JSONObject(image.parameters.ifBlank { "{}" })
            val parameters = model.value?.info?.let { dev.flak.ai.domain.visual.ImageParams.supportedBy(it, carried) } ?: carried
            drafts.update { it.copy(prompt = image.prompt, parameters = parameters.toString()) }
        }

    init {
        // A newly selected model keeps only the draft parameters it supports (see ImageParams.supportedBy).
        viewModelScope.launch {
            model.filterNotNull().map { it.ref to it.info }.distinctUntilChangedBy { it.first }.collect { (_, info) ->
                drafts.update { d ->
                    val current = JSONObject(d.parameters.ifBlank { "{}" })
                    val kept = dev.flak.ai.domain.visual.ImageParams.supportedBy(info, current)
                    if (kept.length() == current.length()) d else d.copy(parameters = kept.toString())
                }
            }
        }
    }

    /** Runs in [StudioGenerations], so it finishes after this screen closes (SCR-02). */
    fun generate(prompt: String = draft.value.prompt, parameters: String = draft.value.parameters, references: List<Pair<String, String>> = draft.value.references) {
        if (!photoModuleEnabled.value) return
        studio.start(prompt, parameters, references, raw.value) { model.value?.providerName.orEmpty() }
    }

    // Only the reference labels are stored with a picture, not the files, so "again" sends none.
    fun regenerate(image: GeneratedImage) = generate(image.prompt, image.parameters, emptyList())

    fun cancel() = studio.cancel()

    fun delete(image: GeneratedImage) =
        viewModelScope.launch {
            dao.delete(image)
            withContext(Dispatchers.IO) { File(image.path).delete() }
        }

    /** Adds an image to the current conversation's draft; the chat picks it up when opened. */
    fun sendToChat(image: GeneratedImage) =
        viewModelScope.launch {
            // The shared chat creation (temporary chat, chosen settings, an owner chat being made) and one
            // transaction for the draft: an attachment the chat or the Library added meanwhile stays.
            val id = runCatching { creator.ensure().conversation.id }.getOrElse { notices.post(it.message.orEmpty()); return@launch }
            var notice: String? = null
            dao.editDraftAttachments(id) { raw ->
                val arr = JSONArray(raw)
                val value = "${image.mime}|${image.path}"
                val alreadyPresent = (0 until arr.length()).any { i ->
                    val item = arr.opt(i)
                    (item as? JSONObject)?.optString("value") == value || item == value
                }
                when {
                    alreadyPresent -> {
                        notice = dev.flak.ai.data.AppLanguageSettings.text(context, R.string.images_draft_already_attached)
                        null
                    }
                    arr.length() >= dev.flak.ai.ui.chat.ChatViewModel.MAX_IMAGES -> {
                        notice = dev.flak.ai.data.AppLanguageSettings.text(
                            context,
                            R.string.images_draft_limit_reached,
                            dev.flak.ai.ui.chat.ChatViewModel.MAX_IMAGES,
                        )
                        null
                    }
                    else -> arr.put(JSONObject().put("name", File(image.path).name).put("value", value)).toString()
                }
            }
            notice?.let { notices.post(it) }
        }

    /** Saves a copy into Pictures/FlaK via MediaStore (no storage permission needed). */
    fun notify(text: String) = viewModelScope.launch { notices.post(text) }

    fun saveToGallery(image: GeneratedImage) = save(image.path, image.mime)

    /** Original bytes → MediaStore; the snackbar appears only after the item is finalized. */
    fun save(path: String, mime: String? = null): Unit {
        viewModelScope.launch {
            runCatching { dev.flak.ai.ui.components.saveImageToGallery(context, File(path), mime) }
                .onFailure { e -> if (e is CancellationException) throw e else if (e !is dev.flak.ai.domain.privacy.ExportDeclined) notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.images_save_failed, e.message ?: e.javaClass.simpleName), dev.flak.ai.data.AppLanguageSettings.text(context, R.string.image_retry)) { save(path, mime) } }
        }
    }

    /** Follow-ups in the current chat ("зміни фон", "ще таке") will refer to this image. */
    fun useInChat(value: String) =
        viewModelScope.launch {
            val id = session.current.value ?: return@launch
            visual.selectReferent(id, value)
            notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.images_active_for_edits))
        }

    /** Resolves stored MIME off the main thread and activates the image for follow-up edits in chat. */
    fun usePathInChat(path: String, declaredMime: String? = null) =
        viewModelScope.launch {
            val mime = declaredMime?.takeIf { it.isNotBlank() } ?: withContext(Dispatchers.IO) {
                dev.flak.ai.ui.components.sniffImageMime(File(path))
            }
            val id = session.current.value ?: return@launch
            visual.selectReferent(id, "$mime|$path")
            notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.images_active_for_edits))
        }

    fun copyPrompt(prompt: String) {
        dev.flak.ai.ui.components.copyToClipboard(context, prompt, "prompt")
        notices.post(dev.flak.ai.data.AppLanguageSettings.text(context, R.string.images_prompt_copied))
    }
}

@Composable
fun ImagesRoute(
    onBack: () -> Unit,
    pickModel: () -> Unit,
    open: (String) -> Unit,
    toChat: () -> Unit,
    vm: ImagesViewModel = hiltViewModel(),
) {
    val images by vm.images.collectAsStateWithLifecycle()
    val draft by vm.draft.collectAsStateWithLifecycle()
    val model by vm.model.collectAsStateWithLifecycle()
    val generating by vm.generating.collectAsStateWithLifecycle()
    val photoEnabled by vm.photoModuleEnabled.collectAsStateWithLifecycle()
    val error by vm.error.collectAsStateWithLifecycle()
    val raw by vm.raw.collectAsStateWithLifecycle()
    var paramsSheet by remember { mutableStateOf(false) }
    val refPicker = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { it?.let(vm::addReference) }
    val info = model?.info
    val refLimit = (info?.param("input_references") as? ParamSpec.Range)?.max?.toInt() ?: if (info?.capabilities?.vision == true) 4 else 0
    var modelDetails by remember { mutableStateOf(false) }
    val identity = model?.let { dev.flak.ai.ui.models.ModelIdentity.of(it) }
    if (modelDetails && identity != null) dev.flak.ai.ui.models.ModelIdentitySheet(identity) { modelDetails = false }
    Scaffold(
        topBar = {
            // The model is named under the title (the same pattern as Deep Research), where it has
            // the bar's width instead of a capped chip; a tap shows its full identity.
            ScreenTopBar(
                stringResource(R.string.shell_images),
                onBack,
                subtitle = identity?.let { stringResource(R.string.images_model_named, it.title) } ?: stringResource(R.string.images_no_model),
                onSubtitleClick = if (identity != null) ({ modelDetails = true }) else pickModel,
                subtitleClickLabel = if (identity != null) stringResource(R.string.chat_model_details) else stringResource(R.string.image_pick_model),
                actions = {
                    AssistChip(onClick = pickModel, label = { Text(if (identity != null) stringResource(R.string.image_model) else stringResource(R.string.image_pick_model)) }, trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, null) })
                    Spacer(Modifier.width(8.dp))
                },
            )
        },
        contentWindowInsets = WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top),
    ) { padding ->
        Column(Modifier.padding(padding).fillMaxSize().consumeWindowInsets(padding).imePadding()) {
            Box(Modifier.weight(1f)) {
                if (images.isEmpty() && generating == 0)
                    EmptyState(stringResource(R.string.images_studio_title), stringResource(R.string.images_studio_body), Modifier.align(Alignment.Center))
                LazyVerticalStaggeredGrid(
                    StaggeredGridCells.Adaptive(160.dp),
                    contentPadding = PaddingValues(12.dp),
                    verticalItemSpacing = 8.dp,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    error?.let { e ->
                        item(key = "error", span = StaggeredGridItemSpan.FullLine) {
                            dev.flak.ai.ui.chat.ErrorCard(e, "", onRetry = { vm.generate() })
                        }
                    }
                    if (generating > 0)
                        items(generating, key = { "pending$it" }) { GeneratingTile(aspect(draft.parameters)) }
                    items(images, key = { it.id }) { image ->
                        AsyncImage(
                                File(image.path),
                                image.prompt,
                                Modifier.fillMaxWidth()
                                    .aspectRatio(if (image.width > 0 && image.height > 0) image.width.toFloat() / image.height else 1f)
                                    .clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row))
                                    .clickable(onClickLabel = stringResource(R.string.image_open)) { open(image.id) },
                                contentScale = ContentScale.Fit,
                            )
                    }
                }
            }
            ImageComposer(
                draft,
                info,
                generating > 0,
                photoEnabled,
                refLimit,
                onPrompt = vm::prompt,
                onParam = vm::param,
                onGenerate = { text -> vm.generate(prompt = text) },
                onCancel = vm::cancel,
                onAddReference = { refPicker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) },
                onRemoveReference = vm::removeReference,
                onParams = { paramsSheet = true },
                onPickModel = pickModel,
            )
        }
    }
    if (paramsSheet) ImageParamsSheet(info, draft.parameters, raw, vm::param, vm::raw) { paramsSheet = false }
}

private fun aspect(parameters: String): Float =
    runCatching { JSONObject(parameters).optString("aspect_ratio") }.getOrNull()?.takeIf { it.contains(':') }?.let {
        val (w, h) = it.split(':').map { v -> v.toFloatOrNull() ?: 1f }
        (w / h).coerceIn(0.4f, 2.5f)
    } ?: 1f

@Composable
private fun GeneratingTile(ratio: Float) {
    Box(
        Modifier.fillMaxWidth().aspectRatio(ratio).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.row)),
        contentAlignment = Alignment.Center,
    ) {
        dev.flak.ai.ui.chat.GenerationFlow(dev.flak.ai.ui.chat.GenerationPhase.GENERATING, Modifier.fillMaxSize())
    }
}

@Composable
private fun ImageComposer(
    draft: ImageDraft,
    info: ModelInfo?,
    busy: Boolean,
    photoEnabled: Boolean,
    refLimit: Int,
    onPrompt: (String) -> Unit,
    onParam: (String, Any?) -> Unit,
    onGenerate: (String) -> Unit,
    onCancel: () -> Unit,
    onAddReference: () -> Unit,
    onRemoveReference: (Pair<String, String>) -> Unit,
    onParams: () -> Unit,
    onPickModel: () -> Unit,
) {
    val params = remember(draft.parameters) { runCatching { JSONObject(draft.parameters) }.getOrDefault(JSONObject()) }
    // Local text state avoids a DataStore round-trip per keystroke.
    var prompt by remember { mutableStateOf(draft.prompt) }
    // SCR-08 (audit 9.5.0): what this field saved itself is not taken back into it — a letter typed between the save and its return
    // was erased. Only a change from elsewhere («Як референс», «Редагувати опис») replaces the text.
    var lastSaved by remember { mutableStateOf(draft.prompt) }
    LaunchedEffect(draft.prompt) { if (draft.prompt != lastSaved && draft.prompt != prompt) { prompt = draft.prompt; lastSaved = draft.prompt } }
    LaunchedEffect(prompt) {
        delay(300)
        if (prompt != draft.prompt) { lastSaved = prompt; onPrompt(prompt) }
    }
    Surface(
        Modifier.fillMaxWidth().padding(horizontal = 12.dp).navigationBarsPadding().padding(bottom = 8.dp),
        shape = RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.sheet),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
    ) {
        Column(Modifier.padding(vertical = 8.dp)) {
            if (draft.references.isNotEmpty())
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(draft.references, key = { it.second }, contentType = { "reference" }) { r ->
                        Box {
                            AsyncImage(File(r.second.substringAfter('|')), r.first, Modifier.size(56.dp).clip(RoundedCornerShape(dev.flak.ai.ui.theme.LocalThemeShapes.current.chip)), contentScale = ContentScale.Crop)
                            IconButton(
                                onClick = { onRemoveReference(r) },
                                modifier = Modifier.align(Alignment.TopEnd).size(48.dp),
                            ) {
                                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopEnd) {
                                    Surface(shape = CircleShape, color = MaterialTheme.colorScheme.inverseSurface, modifier = Modifier.size(20.dp)) {
                                        Icon(Icons.Outlined.Close, stringResource(R.string.images_remove_reference), Modifier.padding(3.dp), tint = MaterialTheme.colorScheme.inverseOnSurface)
                                    }
                                }
                            }
                        }
                    }
                }
            Box(Modifier.padding(horizontal = 20.dp, vertical = 10.dp)) {
                val promptLabel = stringResource(R.string.images_prompt_field)
                if (prompt.isEmpty()) Text(stringResource(R.string.image_describe), color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyLarge)
                BasicTextField(prompt, { prompt = it }, Modifier.fillMaxWidth().heightIn(max = 160.dp).semantics { contentDescription = promptLabel }, textStyle = MaterialTheme.typography.bodyLarge.copy(color = MaterialTheme.colorScheme.onSurface), cursorBrush = SolidColor(MaterialTheme.colorScheme.primary), keyboardOptions = dev.flak.ai.ui.components.ChatTextKeyboardOptions)
            }
            Row(Modifier.padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                if (refLimit > 0) IconButton(onAddReference, enabled = draft.references.size < refLimit) { Icon(Icons.Outlined.AddPhotoAlternate, stringResource(R.string.images_add_reference)) }
                IconButton(onParams, enabled = info != null) { Icon(Icons.Outlined.Tune, stringResource(R.string.images_model_parameters)) }
                Row(Modifier.weight(1f).horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    if (info == null) AssistChip(onPickModel, { Text(stringResource(R.string.image_pick_model)) })
                    (info?.param("aspect_ratio") as? ParamSpec.Choice)?.let { spec -> QuickChoice(stringResource(R.string.image_format), spec, params.optString("aspect_ratio"), onParam) }
                    (info?.param("quality") as? ParamSpec.Choice)?.let { spec -> QuickChoice(stringResource(R.string.image_quality), spec, params.optString("quality"), onParam) }
                    (info?.param("resolution") as? ParamSpec.Choice)?.let { spec -> QuickChoice(stringResource(R.string.image_resolution), spec, params.optString("resolution"), onParam) }
                }
                if (busy) FilledTonalIconButton(onCancel, Modifier.padding(end = 4.dp)) { Icon(themedIcon("stop", Icons.Outlined.Stop), stringResource(R.string.research_stop)) }
                // SCR-08: the words in the field now, not the last saved draft.
                else FilledIconButton({ if (prompt != draft.prompt) { lastSaved = prompt; onPrompt(prompt) }; onGenerate(prompt) }, enabled = photoEnabled && prompt.isNotBlank() && info != null, modifier = Modifier.padding(end = 4.dp).size(48.dp)) { Icon(themedIcon("image", Icons.Outlined.AutoAwesome), stringResource(R.string.project_create)) }
            }
            if (!photoEnabled) Text(stringResource(R.string.image_module_disabled),
                Modifier.padding(horizontal = 20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun QuickChoice(label: String, spec: ParamSpec.Choice, value: String, onParam: (String, Any?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        FilterChip(value.isNotBlank(), { open = true }, label = { Text(value.ifBlank { label }) }, trailingIcon = { Icon(Icons.Outlined.ArrowDropDown, null, Modifier.size(18.dp)) })
        dev.flak.ai.ui.components.FlakDropdownMenu(open, { open = false }) {
            dev.flak.ai.ui.components.FlakMenuItem(stringResource(R.string.image_default), { onParam(spec.name, null); open = false })
            spec.values.forEach { v -> dev.flak.ai.ui.components.FlakMenuItem(v, { onParam(spec.name, v); open = false }, selected = v == value) }
        }
    }
}

/** Capability-driven controls: only parameters the model declares are shown. */
@Composable
fun ImageParamsSheet(info: ModelInfo?, parameters: String, raw: String, onParam: (String, Any?) -> Unit, onRaw: (String) -> Unit, dismiss: () -> Unit) {
    val values = remember(parameters) { runCatching { JSONObject(parameters) }.getOrDefault(JSONObject()) }
    FlakBottomSheet(dismiss) {
        Column(Modifier.padding(horizontal = 24.dp).padding(bottom = 32.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Text(stringResource(R.string.image_parameters_format, info?.name ?: ""), style = MaterialTheme.typography.titleLarge)
            val specs = info?.params.orEmpty().filter { it.name != "input_references" && it !is ParamSpec.Free }
            if (specs.isEmpty())
                Text(
                    if (info?.api == ModelApi.CHAT) stringResource(R.string.images_params_via_chat)
                    else stringResource(R.string.images_params_unknown),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            specs.forEach { spec ->
                val title = paramTitle(spec.name)
                when (spec) {
                    is ParamSpec.Choice ->
                        Column {
                            Text(title, style = MaterialTheme.typography.labelLarge)
                            Row(Modifier.horizontalScroll(rememberScrollState()).padding(top = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(!values.has(spec.name), { onParam(spec.name, null) }, label = { Text(stringResource(R.string.image_default)) })
                                spec.values.forEach { v -> FilterChip(values.optString(spec.name) == v, { onParam(spec.name, v) }, label = { Text(v) }) }
                            }
                        }
                    is ParamSpec.Range -> {
                        if (spec.max > spec.min) {
                            val current = if (values.has(spec.name)) values.optDouble(spec.name).toFloat() else spec.min.toFloat()
                            Column {
                                Row {
                                    Text(title, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                                    Text(if (values.has(spec.name)) (if (spec.integer) current.toInt().toString() else "%.2f".format(current)) else stringResource(R.string.image_default), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                }
                                Slider(
                                    current,
                                    { v -> onParam(spec.name, if (spec.integer) v.toInt() else v.toDouble()) },
                                    valueRange = spec.min.toFloat()..spec.max.toFloat(),
                                    steps = if (spec.integer) (spec.max - spec.min).toInt().coerceAtMost(100) - 1 else 0,
                                )
                            }
                        }
                    }
                    is ParamSpec.Toggle ->
                        if (spec.name == "seed") {
                            var text by remember { mutableStateOf(if (values.has("seed")) values.optLong("seed").toString() else "") }
                            OutlinedTextField(
                                text,
                                { v ->
                                    text = v.filter { it.isDigit() }.take(12)
                                    onParam("seed", text.toLongOrNull())
                                },
                                label = { Text(stringResource(R.string.image_seed_hint)) },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth(),
                            )
                        } else
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Text(title, Modifier.weight(1f))
                                Switch(values.optBoolean(spec.name), { onParam(spec.name, if (it) true else null) })
                            }
                    is ParamSpec.Free -> Unit
                }
            }
            var rawText by remember { mutableStateOf(raw) }
            val valid = remember(rawText) { runCatching { JSONObject(rawText.ifBlank { "{}" }) }.isSuccess }
            OutlinedTextField(
                rawText,
                { rawText = it },
                label = { Text(stringResource(R.string.image_raw_json)) },
                isError = !valid,
                supportingText = { Text(if (valid) stringResource(R.string.images_raw_merged) else stringResource(R.string.agent_ed_invalid_json)) },
                modifier = Modifier.fillMaxWidth(),
                minLines = 2,
            )
            Button({ onRaw(rawText.ifBlank { "{}" }); dismiss() }, enabled = valid, modifier = Modifier.align(Alignment.End)) { Text(stringResource(R.string.image_done)) }
        }
    }
}

/** A model parameter's name in the app's language; the provider's own name otherwise. */
@Composable
fun paramTitle(name: String) =
    when (name) {
        "aspect_ratio" -> stringResource(R.string.image_aspect_ratio)
        "quality" -> stringResource(R.string.image_quality)
        "resolution" -> stringResource(R.string.image_resolution)
        "size" -> stringResource(R.string.image_size)
        "n" -> stringResource(R.string.images_param_count)
        "seed" -> stringResource(R.string.image_seed)
        "background" -> stringResource(R.string.images_param_background)
        "output_format" -> stringResource(R.string.images_param_file_format)
        "output_compression" -> stringResource(R.string.images_param_compression)
        "style" -> stringResource(R.string.image_style)
        else -> name
    }

/** Full-screen viewer: pinch/double-tap zoom, swipe between images, actions, metadata. */
@Composable
fun ImageViewerRoute(
    id: String = "",
    path: String = "",
    conversationId: String = "",
    onBack: () -> Unit,
    toChat: () -> Unit = {},
    vm: ImagesViewModel = hiltViewModel(),
) {
    val images by vm.images.collectAsStateWithLifecycle()
    val context = LocalContext.current
    val viewer = LocalThemeVisualColors.current
    if (path.isNotBlank()) {
        val allowedRoots = remember(context) {
            listOf(context.filesDir, context.cacheDir).mapNotNull { runCatching { it.canonicalPath }.getOrNull() }
        }
        val safePath = remember(path, allowedRoots) {
            val canonical = runCatching { File(path).canonicalPath }.getOrNull()
            if (canonical != null && allowedRoots.any { root -> canonical == root || canonical.startsWith("$root${File.separator}") }) canonical else ""
        }
        val conversationPaths by remember(vm, conversationId) { if (conversationId.isBlank()) flowOf(emptyList()) else vm.conversationImagePaths(conversationId) }
            .collectAsStateWithLifecycle(initialValue = emptyList())
        // Chat image viewer: the original file, with its generation record when there is one.
        var chromeVisible by remember { mutableStateOf(true) }
        var details by remember { mutableStateOf(false) }
        val canonicalConversationPaths = remember(conversationPaths, allowedRoots) {
            conversationPaths.mapNotNull { candidate ->
                val canonical = runCatching { File(candidate).canonicalPath }.getOrNull()
                canonical?.takeIf { c -> allowedRoots.any { root -> c == root || c.startsWith("$root${File.separator}") } }
            }
        }
        // Keep one pager and one image hierarchy from first frame. The DB path list arrives
        // asynchronously; replacing a standalone image with a new pager caused a visible jump.
        val validPaths = remember(canonicalConversationPaths, safePath) {
            if (safePath.isNotBlank() && safePath in canonicalConversationPaths) canonicalConversationPaths
            else listOfNotNull(safePath.takeIf { it.isNotBlank() })
        }
        val pager = rememberPagerState { validPaths.size }
        var pageZoomed by remember { mutableStateOf(false) }
        LaunchedEffect(pager.currentPage) { pageZoomed = false }
        var initialAligned by remember(safePath, conversationId) { mutableStateOf(false) }
        LaunchedEffect(validPaths, safePath, initialAligned) {
            if (!initialAligned && safePath.isNotBlank()) {
                val selected = validPaths.indexOf(safePath)
                if (selected >= 0 && (safePath in canonicalConversationPaths || conversationId.isBlank())) {
                    if (pager.currentPage != selected) pager.scrollToPage(selected)
                    initialAligned = true
                }
            }
        }
        val shownPath = validPaths.getOrNull(pager.currentPage) ?: safePath
        val shownFileAvailable by produceState(true, shownPath) {
            value = withContext(Dispatchers.IO) { File(shownPath).isFile }
        }
        val record = images.find { it.path == shownPath }
        val motion = LocalMotion.current
        Box(Modifier.fillMaxSize().background(viewer.mediaBackground)) {
            HorizontalPager(pager, key = { validPaths.getOrNull(it)?.let { p -> "$it|$p" } ?: "removed|$it" }, modifier = Modifier.fillMaxSize().testTag("viewer-pager"), beyondViewportPageCount = 1, userScrollEnabled = !pageZoomed) { page ->
                val itemPath = validPaths.getOrNull(page) ?: return@HorizontalPager
                val generated = images.find { it.path == itemPath }
                ZoomableImage(
                    File(itemPath),
                    generated?.prompt ?: stringResource(R.string.chat_mode_image),
                    Modifier.fillMaxSize(),
                    enhanceDetail = generated?.model?.contains("seedream", ignoreCase = true) == true,
                    onTap = { chromeVisible = !chromeVisible },
                    onZoomChanged = { if (page == pager.currentPage) pageZoomed = it },
                )
            }
            AnimatedVisibility(chromeVisible, enter = fadeIn(motion.quick()), exit = fadeOut(motion.quick())) {
                Box(Modifier.fillMaxSize()) {
                    Row(Modifier.fillMaxWidth().background(viewer.mediaChrome).statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                        IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.image_back), tint = viewer.mediaText) }
                        Spacer(Modifier.weight(1f))
                        if (validPaths.isNotEmpty()) Text(stringResource(R.string.image_count_format, pager.currentPage + 1, validPaths.size), color = viewer.mediaText)
                        if (record != null) IconButton({ details = true }) { Icon(Icons.Outlined.Info, stringResource(R.string.image_details), tint = viewer.mediaText) }
                    }
                    ViewerBottomBar(prompt = record?.prompt) {
                        if (shownFileAvailable) {
                            ViewerAction(Icons.Outlined.Download, stringResource(R.string.image_save)) { vm.save(shownPath, record?.mime) }
                            ViewerAction(Icons.Outlined.Share, stringResource(R.string.image_share)) { dev.flak.ai.ui.components.shareImageFile(context, "${record?.mime ?: "image/png"}|$shownPath") }
                            ViewerAction(Icons.Outlined.AdsClick, stringResource(R.string.images_edit_this)) {
                                vm.usePathInChat(shownPath, record?.mime)
                                onBack()
                            }
                            if (record != null) ViewerAction(Icons.Outlined.ContentCopy, stringResource(R.string.images_copy_prompt)) { vm.copyPrompt(record.prompt) }
                        }
                    }
                }
            }
        }
        if (details && record != null) ImageDetailsSheet(record) { details = false }
        return
    }
    if (images.isEmpty()) return
    val start = images.indexOfFirst { it.id == id }.coerceAtLeast(0)
    val pager = rememberPagerState(start) { images.size }
    val image = images.getOrNull(pager.currentPage) ?: return
    var chrome by remember { mutableStateOf(true) }
    var pageZoomed by remember { mutableStateOf(false) }
    LaunchedEffect(pager.currentPage) { pageZoomed = false }
    var info by remember { mutableStateOf(false) }
    var delete by remember { mutableStateOf(false) }
    val motion = LocalMotion.current
    Box(Modifier.fillMaxSize().background(viewer.mediaBackground)) {
        HorizontalPager(pager, key = { images.getOrNull(it)?.id ?: "removed|$it" }, modifier = Modifier.fillMaxSize(), userScrollEnabled = !pageZoomed) { page ->
            val item = images.getOrNull(page) ?: return@HorizontalPager
            ZoomableImage(
                File(item.path),
                item.prompt,
                Modifier.fillMaxSize(),
                enhanceDetail = item.model.contains("seedream", ignoreCase = true),
                onTap = { chrome = !chrome },
                onZoomChanged = { if (page == pager.currentPage) pageZoomed = it },
            )
        }
        AnimatedVisibility(chrome, enter = fadeIn(motion.quick()), exit = fadeOut(motion.quick())) {
            Box(Modifier.fillMaxSize()) {
                Row(Modifier.fillMaxWidth().background(viewer.mediaChrome).statusBarsPadding().padding(4.dp), verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.image_back), tint = viewer.mediaText) }
                    Text("${pager.currentPage + 1} / ${images.size}", color = viewer.mediaText, modifier = Modifier.weight(1f))
                    IconButton({ info = true }) { Icon(Icons.Outlined.Info, stringResource(R.string.image_metadata), tint = viewer.mediaText) }
                    IconButton({ delete = true }) { Icon(Icons.Outlined.Delete, stringResource(R.string.image_delete), tint = viewer.mediaText) }
                }
                ViewerBottomBar(prompt = image.prompt) {
                    val shareScope = rememberCoroutineScope()
                    ViewerAction(Icons.Outlined.Download, stringResource(R.string.image_save)) { vm.saveToGallery(image) }
                    ViewerAction(Icons.Outlined.Share, stringResource(R.string.image_share)) {
                        shareScope.launch { dev.flak.ai.ui.components.shareFile(context, File(image.path), image.mime) }
                    }
                    ViewerAction(Icons.Outlined.Refresh, stringResource(R.string.images_again)) {
                        vm.regenerate(image)
                        onBack()
                    }
                    ViewerAction(Icons.Outlined.Edit, stringResource(R.string.images_edit_prompt)) {
                        vm.editPrompt(image)
                        onBack()
                    }
                    ViewerAction(Icons.Outlined.AddPhotoAlternate, stringResource(R.string.images_as_reference)) {
                        vm.useAsReference(image)
                        onBack()
                    }
                    ViewerAction(Icons.Outlined.Chat, stringResource(R.string.images_to_chat)) {
                        vm.sendToChat(image)
                        toChat()
                    }
                }
            }
        }
    }
    if (info) ImageDetailsSheet(image) { info = false }
    if (delete) ConfirmDialog(stringResource(R.string.image_confirm_delete), stringResource(R.string.images_delete_body), dismiss = { delete = false }) {
        vm.delete(image)
        if (images.size <= 1) onBack()
    }
}

@Composable
private fun ImageDetailsSheet(image: GeneratedImage, dismiss: () -> Unit) {
    FlakBottomSheet(dismiss) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(horizontal = 24.dp).padding(bottom = 32.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.image_metadata), style = MaterialTheme.typography.titleLarge)
            val meta = runCatching { JSONObject(image.metadata) }.getOrDefault(JSONObject())
            val dateFormat = remember { java.text.DateFormat.getDateTimeInstance() }
            listOf(
                    stringResource(R.string.image_model) to image.model,
                    stringResource(R.string.image_provider) to meta.optString("provider"),
                    stringResource(R.string.image_size) to if (image.width > 0) "${image.width}×${image.height}" else "",
                    stringResource(R.string.image_type) to image.mime,
                    stringResource(R.string.agent_parameters) to image.parameters.takeIf { it != "{}" }.orEmpty(),
                    stringResource(R.string.images_references) to JSONArray(image.references.ifBlank { "[]" }).strings().joinToString(),
                    stringResource(R.string.images_duration) to meta.optLong("latencyMs").takeIf { it > 0 }?.let { stringResource(R.string.images_ms, it) }.orEmpty(),
                    stringResource(R.string.images_cost) to (meta.opt("cost")?.toString()?.let { "$$it" } ?: ""),
                    stringResource(R.string.images_tokens) to (meta.opt("total_tokens")?.toString() ?: ""),
                    stringResource(R.string.image_created) to dateFormat.format(java.util.Date(image.created)),
                )
                .filter { it.second.isNotBlank() }
                .forEach { (k, v) ->
                    Row {
                        Text(k, Modifier.width(110.dp), color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(v)
                    }
                }
            Text(stringResource(R.string.images_prompt), style = MaterialTheme.typography.titleSmall)
            SelectionContainerText(image.prompt)
        }
    }
}

@Composable
private fun SelectionContainerText(text: String) {
    androidx.compose.foundation.text.selection.SelectionContainer { Text(text) }
}

@Composable
internal fun BoxScope.ViewerBottomBar(prompt: String?, actions: @Composable RowScope.() -> Unit) {
    val viewer = LocalThemeVisualColors.current
    val cleanedPrompt = prompt?.trim().orEmpty()
    Column(
        Modifier
            .align(Alignment.BottomCenter)
            .fillMaxWidth()
            .navigationBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (cleanedPrompt.isNotEmpty()) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = viewer.mediaChrome,
                border = BorderStroke(0.5.dp, viewer.mediaText.copy(alpha = 0.14f)),
                modifier = Modifier.widthIn(max = 520.dp),
            ) {
                Box(Modifier.background(viewer.mediaText.copy(alpha = 0.06f)).padding(horizontal = 12.dp, vertical = 7.dp)) {
                    Text(cleanedPrompt, color = viewer.mediaText, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        Surface(
            shape = CircleShape,
            color = viewer.mediaChrome,
            border = BorderStroke(0.5.dp, viewer.mediaText.copy(alpha = 0.18f)),
            modifier = Modifier.testTag("viewer-bottom-bar"),
        ) {
            Row(
                Modifier
                    .background(viewer.mediaText.copy(alpha = 0.08f))
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 6.dp, vertical = 3.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                content = actions,
            )
        }
    }
}

@Composable
internal fun ViewerAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    val viewer = LocalThemeVisualColors.current
    Row(
        Modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 5.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, null, tint = viewer.mediaText, modifier = Modifier.size(16.dp))
        Spacer(Modifier.width(5.dp))
        Text(label, color = viewer.mediaText, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
    }
}

/**
 * Decode size of the full-screen viewer. Fitted to the screen, Coil decodes a 3072×4096 photo with
 * inSampleSize 2 (1536×2048), and zoom used to magnify that half-size copy, so a zoomed 4K photo
 * looked softer than the file is. Once the user zooms, the original pixels are decoded instead,
 * bounded by [MAX_SIDE] so one bitmap stays drawable.
 */
internal object ViewerDecode {
    const val MAX_SIDE = 4096

    /** null: the screen-fitted size Coil resolves from the layout. */
    fun size(zoomed: Boolean): coil.size.Size? = if (zoomed) coil.size.Size(MAX_SIDE, MAX_SIDE) else null
}

internal data class ViewerTransformState(val scale: Float = 1f, val offsetX: Float = 0f, val offsetY: Float = 0f) {
    val isZoomed: Boolean get() = scale > 1.02f
}

internal object ViewerTransform {
    const val MIN_SCALE = 1f
    const val MAX_SCALE = 6f
    const val DOUBLE_TAP_SCALE = 2.5f

    /** Size of the image as laid out by ContentScale.Fit inside [containerW] x [containerH]. */
    fun fittedSize(containerW: Float, containerH: Float, intrinsicW: Float, intrinsicH: Float): Size {
        if (containerW <= 0f || containerH <= 0f) return Size.Zero
        if (intrinsicW <= 0f || intrinsicH <= 0f) return Size(containerW, containerH)
        val ratio = minOf(containerW / intrinsicW, containerH / intrinsicH)
        return Size(intrinsicW * ratio, intrinsicH * ratio)
    }

    fun clampOffset(
        offsetX: Float,
        offsetY: Float,
        scale: Float,
        containerW: Float,
        containerH: Float,
        intrinsicW: Float = 0f,
        intrinsicH: Float = 0f,
    ): Offset {
        if (scale <= 1.001f || containerW <= 0f || containerH <= 0f) return Offset.Zero
        val fitted = fittedSize(containerW, containerH, intrinsicW, intrinsicH)
        val maxX = ((fitted.width * scale - containerW) / 2f).coerceAtLeast(0f)
        val maxY = ((fitted.height * scale - containerH) / 2f).coerceAtLeast(0f)
        return Offset(offsetX.coerceIn(-maxX, maxX), offsetY.coerceIn(-maxY, maxY))
    }

    fun applyGesture(
        current: ViewerTransformState,
        zoomChange: Float,
        pan: Offset,
        containerW: Float,
        containerH: Float,
        intrinsicW: Float = 0f,
        intrinsicH: Float = 0f,
    ): ViewerTransformState {
        val newScale = (current.scale * zoomChange).coerceIn(MIN_SCALE, MAX_SCALE)
        if (newScale <= 1.001f) return ViewerTransformState()
        val factor = newScale / current.scale.coerceAtLeast(1f)
        val clamped = clampOffset(
            current.offsetX * factor + pan.x,
            current.offsetY * factor + pan.y,
            newScale,
            containerW,
            containerH,
            intrinsicW,
            intrinsicH,
        )
        return ViewerTransformState(newScale, clamped.x, clamped.y)
    }

    fun applyDoubleTap(
        current: ViewerTransformState,
        tap: Offset,
        containerW: Float,
        containerH: Float,
        intrinsicW: Float = 0f,
        intrinsicH: Float = 0f,
    ): ViewerTransformState {
        if (current.scale > 1.05f) return ViewerTransformState()
        // Use the file dimensions, not the screen-sized preview. Preserve an actual zoom for small files.
        val target = if (containerW > 0 && containerH > 0 && intrinsicW > 0 && intrinsicH > 0) {
            maxOf(intrinsicW / containerW, intrinsicH / containerH)
                .takeIf { it > 1.05f }?.coerceAtMost(MAX_SCALE) ?: DOUBLE_TAP_SCALE
        } else DOUBLE_TAP_SCALE
        val centerX = containerW / 2f
        val centerY = containerH / 2f
        val rawX = (centerX - tap.x) * (target - 1f)
        val rawY = (centerY - tap.y) * (target - 1f)
        val clamped = clampOffset(rawX, rawY, target, containerW, containerH, intrinsicW, intrinsicH)
        return ViewerTransformState(target, clamped.x, clamped.y)
    }
}

@Composable
fun ZoomableImage(
    file: File,
    description: String,
    modifier: Modifier = Modifier,
    onTap: () -> Unit = {},
    onZoomChanged: (Boolean) -> Unit = {},
    enhanceDetail: Boolean = false,
) {
    val sourceSize by produceState<IntSize?>(null, file) {
        value = withContext(Dispatchers.IO) {
            if (!file.isFile) return@withContext IntSize(-1, -1)
            val bounds = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
            android.graphics.BitmapFactory.decodeFile(file.path, bounds)
            IntSize(bounds.outWidth.coerceAtLeast(0), bounds.outHeight.coerceAtLeast(0))
        }
    }
    if (sourceSize?.width == -1) {
        Box(modifier, contentAlignment = Alignment.Center) {
            Text(stringResource(R.string.images_unavailable), color = LocalThemeVisualColors.current.mediaText)
        }
        return
    }
    var state by remember(file) { mutableStateOf(ViewerTransformState()) }
    var animateTransform by remember(file) { mutableStateOf(false) }
    var containerSize by remember(file) { mutableStateOf(IntSize.Zero) }
    var intrinsicSize by remember(file) { mutableStateOf(Size.Unspecified) }
    // Sticky: zooming out again keeps the original pixels instead of decoding the file twice more.
    var zoomed by remember(file) { mutableStateOf(false) }
    var fittedKey by remember(file) { mutableStateOf<coil.memory.MemoryCache.Key?>(null) }
    LaunchedEffect(state.isZoomed) { onZoomChanged(state.isZoomed) }
    val context = LocalContext.current
    val request = remember(file, zoomed, enhanceDetail) {
        coil.request.ImageRequest.Builder(context).data(file).apply {
            // The screen-fitted copy stays on screen while the original decodes.
            ViewerDecode.size(zoomed)?.let {
                size(it).precision(coil.size.Precision.INEXACT).allowRgb565(false)
                    .placeholderMemoryCacheKey(fittedKey)
                if (enhanceDetail) allowHardware(false).transformations(ZoomDetail)
            }
        }.build()
    }
    val motion = LocalMotion.current
    val animatedScale by animateFloatAsState(state.scale, if (animateTransform) motion.spring() else snap(), label = "zoom-scale")
    val animatedX by animateFloatAsState(state.offsetX, if (animateTransform) motion.spring() else snap(), label = "zoom-x")
    val animatedY by animateFloatAsState(state.offsetY, if (animateTransform) motion.spring() else snap(), label = "zoom-y")
    val transformable = rememberTransformableState { zoom, pan, _ ->
        animateTransform = false
        val next = ViewerTransform.applyGesture(
            state,
            zoom,
            pan,
            containerSize.width.toFloat(),
            containerSize.height.toFloat(),
            if (intrinsicSize != Size.Unspecified) intrinsicSize.width else 0f,
            if (intrinsicSize != Size.Unspecified) intrinsicSize.height else 0f,
        )
        if (next.isZoomed) zoomed = true
        state = next
    }
    AsyncImage(
        request,
        description,
        modifier
            .testTag("zoomable-image")
            .onSizeChanged { containerSize = it }
            .pointerInput(file) {
                detectTapGestures(
                    onTap = { onTap() },
                    onDoubleTap = { tap ->
                        animateTransform = true
                        // A rotated JPEG may have its stored dimensions reversed.
                        val source = sourceSize
                        val native = if (source != null && source.width > 0 && source.height > 0) {
                            val swap = intrinsicSize != Size.Unspecified &&
                                (intrinsicSize.width > intrinsicSize.height) != (source.width > source.height)
                            if (swap) Size(source.height.toFloat(), source.width.toFloat())
                            else Size(source.width.toFloat(), source.height.toFloat())
                        } else intrinsicSize
                        val next = ViewerTransform.applyDoubleTap(
                            state,
                            tap,
                            containerSize.width.toFloat(),
                            containerSize.height.toFloat(),
                            if (native != Size.Unspecified) native.width else 0f,
                            if (native != Size.Unspecified) native.height else 0f,
                        )
                        if (next.isZoomed) zoomed = true
                        state = next
                    },
                )
            }
            .transformable(transformable, canPan = { state.isZoomed })
            .graphicsLayer {
                scaleX = animatedScale
                scaleY = animatedScale
                translationX = animatedX
                translationY = animatedY
            },
        contentScale = ContentScale.Fit,
        onSuccess = {
            if (!zoomed) fittedKey = it.result.memoryCacheKey
            val d = it.result.drawable
            if (d.intrinsicWidth > 0 && d.intrinsicHeight > 0) {
                intrinsicSize = Size(d.intrinsicWidth.toFloat(), d.intrinsicHeight.toFloat())
            }
        },
    )
}

/**
 * The pictures the chat's viewer pages through: every picture the chat itself shows, in order. Chosen before by a reply's
 * status «Completed», which left out a reply whose fourth picture failed (25.10 20:19, three pictures marked Failed by
 * 8.1.3): its pictures opened one by one and never paged (VIEW-01).
 */
internal fun viewerPaths(messages: List<dev.flak.ai.data.Message>): List<String> =
    messages.filter { it.role == "user" || it.role == "assistant" }.flatMap { message ->
        runCatching { JSONArray(message.images) }.getOrNull()?.let { array ->
            (0 until array.length()).mapNotNull { index -> array.optString(index).substringAfter('|').takeIf { it.isNotBlank() } }
        }.orEmpty()
    }
