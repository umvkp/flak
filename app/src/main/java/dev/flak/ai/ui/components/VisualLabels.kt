package dev.flak.ai.ui.components

import androidx.annotation.StringRes
import dev.flak.ai.R
import dev.flak.ai.data.ImageRoutingMode
import dev.flak.ai.domain.visual.AdaptationMode
import dev.flak.ai.domain.visual.FidelityMode

/** Localized names of the image settings; the enums keep their names for logs and stored values. */
@StringRes fun AdaptationMode.titleRes(): Int = when (this) {
    AdaptationMode.INHERIT_GLOBAL -> R.string.adaptation_inherit
    AdaptationMode.OFF -> R.string.adaptation_off
    AdaptationMode.SAFE -> R.string.adaptation_safe
    AdaptationMode.ENHANCED -> R.string.adaptation_enhanced
}

@StringRes fun AdaptationMode.hintRes(): Int = when (this) {
    AdaptationMode.INHERIT_GLOBAL -> R.string.adaptation_inherit_hint
    AdaptationMode.OFF -> R.string.adaptation_off_hint
    AdaptationMode.SAFE -> R.string.adaptation_safe_hint
    AdaptationMode.ENHANCED -> R.string.adaptation_enhanced_hint
}

@StringRes fun FidelityMode.titleRes(): Int = when (this) {
    FidelityMode.STRICT -> R.string.fidelity_strict
    FidelityMode.BALANCED -> R.string.fidelity_balanced
    FidelityMode.CREATIVE -> R.string.fidelity_creative
}

@StringRes fun FidelityMode.hintRes(): Int = when (this) {
    FidelityMode.STRICT -> R.string.fidelity_strict_hint
    FidelityMode.BALANCED -> R.string.fidelity_balanced_hint
    FidelityMode.CREATIVE -> R.string.fidelity_creative_hint
}

@StringRes fun dev.flak.ai.data.ModelSlot.labelRes(): Int = when (this) {
    dev.flak.ai.data.ModelSlot.TEXT -> R.string.model_slot_text
    dev.flak.ai.data.ModelSlot.IMAGE -> R.string.model_filter_image
    dev.flak.ai.data.ModelSlot.VIDEO -> R.string.model_filter_video
    dev.flak.ai.data.ModelSlot.RESEARCH -> R.string.project_research
    dev.flak.ai.data.ModelSlot.PHOTO_BRIEF -> R.string.model_slot_photo_brief
    dev.flak.ai.data.ModelSlot.PHOTO_CHECK -> R.string.model_slot_photo_check
    dev.flak.ai.data.ModelSlot.EMBEDDING -> R.string.model_slot_embeddings
}

@StringRes fun dev.flak.ai.data.MediaModule.labelRes(): Int = when (this) {
    dev.flak.ai.data.MediaModule.AUDIO -> R.string.model_filter_audio
    dev.flak.ai.data.MediaModule.PHOTO -> R.string.media_module_photo
    dev.flak.ai.data.MediaModule.VIDEO -> R.string.model_filter_video
}

@StringRes fun dev.flak.ai.domain.Support.labelRes(): Int = when (this) {
    dev.flak.ai.domain.Support.SUPPORTED -> R.string.support_supported
    dev.flak.ai.domain.Support.UNSUPPORTED -> R.string.support_unsupported
    dev.flak.ai.domain.Support.UNKNOWN -> R.string.agent_run_unknown
}

@StringRes fun dev.flak.ai.domain.Capability.labelRes(): Int = when (this) {
    dev.flak.ai.domain.Capability.TEXT -> R.string.model_slot_text
    dev.flak.ai.domain.Capability.IMAGE_INPUT -> R.string.model_capability_vision
    dev.flak.ai.domain.Capability.IMAGE_GENERATION -> R.string.model_capability_image_generation
    dev.flak.ai.domain.Capability.IMAGE_EDITING -> R.string.capability_image_editing
    dev.flak.ai.domain.Capability.FILES -> R.string.model_capability_files
    dev.flak.ai.domain.Capability.TOOLS -> R.string.model_capability_tools
    dev.flak.ai.domain.Capability.REASONING -> R.string.model_capability_reasoning
    dev.flak.ai.domain.Capability.AUDIO_INPUT -> R.string.capability_audio_input
    dev.flak.ai.domain.Capability.AUDIO_OUTPUT -> R.string.capability_audio_output
    dev.flak.ai.domain.Capability.REALTIME_VOICE -> R.string.capability_realtime_voice
    dev.flak.ai.domain.Capability.VIDEO_INPUT -> R.string.capability_video_input
    dev.flak.ai.domain.Capability.VIDEO_GENERATION -> R.string.model_capability_video_generation
}

@StringRes fun dev.flak.ai.network.ConnectionStatus.labelRes(): Int = when (this) {
    dev.flak.ai.network.ConnectionStatus.Connected -> R.string.connection_connected
    dev.flak.ai.network.ConnectionStatus.InvalidKey -> R.string.connection_invalid_key
    dev.flak.ai.network.ConnectionStatus.NetworkError -> R.string.connection_network_error
    dev.flak.ai.network.ConnectionStatus.RateLimited -> R.string.connection_rate_limited
    dev.flak.ai.network.ConnectionStatus.Unsupported -> R.string.connection_unsupported
    dev.flak.ai.network.ConnectionStatus.Failed -> R.string.connection_failed
}

/** A model's availability in the app's language; a reason FlaK does not know is shown as the provider gave it. */
@androidx.compose.runtime.Composable
fun dev.flak.ai.domain.ModelAvailability.text(): String = when (this) {
    dev.flak.ai.domain.ModelAvailability.Unknown -> androidx.compose.ui.res.stringResource(R.string.availability_unknown)
    dev.flak.ai.domain.ModelAvailability.Checking -> androidx.compose.ui.res.stringResource(R.string.availability_checking)
    dev.flak.ai.domain.ModelAvailability.Available -> androidx.compose.ui.res.stringResource(R.string.availability_available)
    is dev.flak.ai.domain.ModelAvailability.Unavailable -> androidx.compose.ui.res.stringResource(R.string.availability_unavailable,
        dev.flak.ai.domain.AvailabilityReasons.res(reason)?.let { androidx.compose.ui.res.stringResource(it) } ?: reason)
}

@StringRes fun dev.flak.ai.data.ReferenceTag.labelRes(): Int = when (this) {
    dev.flak.ai.data.ReferenceTag.FACE -> R.string.ref_tag_face
    dev.flak.ai.data.ReferenceTag.BODY -> R.string.ref_tag_body
    dev.flak.ai.data.ReferenceTag.ANATOMY -> R.string.ref_tag_anatomy
    dev.flak.ai.data.ReferenceTag.HAIR -> R.string.ref_tag_hair
    dev.flak.ai.data.ReferenceTag.OUTFIT -> R.string.ref_tag_outfit
    dev.flak.ai.data.ReferenceTag.POSE -> R.string.ref_tag_pose
    dev.flak.ai.data.ReferenceTag.STYLE -> R.string.ref_tag_style
    dev.flak.ai.data.ReferenceTag.SCENE -> R.string.ref_tag_scene
    dev.flak.ai.data.ReferenceTag.OTHER -> R.string.ref_tag_other
}

/** The UI name of a file role; [dev.flak.ai.data.ContextFileRole.label] stays the section title in the model's context. */
@StringRes fun dev.flak.ai.data.ContextFileRole.labelRes(): Int = when (this) {
    dev.flak.ai.data.ContextFileRole.INSTRUCTIONS -> R.string.file_role_instructions
    dev.flak.ai.data.ContextFileRole.MEMORY_CANON -> R.string.file_role_canon
    dev.flak.ai.data.ContextFileRole.KNOWLEDGE_REFERENCE -> R.string.file_role_knowledge
}

/** The message details' name of a [dev.flak.ai.domain.RequestTrace] stage. */
@StringRes fun requestStageRes(stage: String): Int? = when (stage) {
    dev.flak.ai.domain.RequestTrace.CREATED -> R.string.trace_created
    dev.flak.ai.domain.RequestTrace.CONTEXT_READY -> R.string.trace_context
    dev.flak.ai.domain.RequestTrace.STARTED -> R.string.trace_request
    dev.flak.ai.domain.RequestTrace.CONNECTED -> R.string.trace_connected
    dev.flak.ai.domain.RequestTrace.SENT -> R.string.trace_sent
    dev.flak.ai.domain.RequestTrace.HEADERS -> R.string.trace_headers
    dev.flak.ai.domain.RequestTrace.FIRST_CHUNK -> R.string.trace_first_chunk
    dev.flak.ai.domain.RequestTrace.FIRST_REASONING -> R.string.trace_reasoning
    dev.flak.ai.domain.RequestTrace.FIRST_TEXT -> R.string.trace_first_text
    dev.flak.ai.domain.RequestTrace.STREAM_END -> R.string.trace_stream_end
    dev.flak.ai.domain.RequestTrace.FIRST_SHOWN -> R.string.trace_shown
    dev.flak.ai.domain.RequestTrace.FINISHED -> R.string.trace_finished
    else -> null
}

/** The UI title of an error kind; [dev.flak.ai.domain.ErrorKind.title] stays the stored, compared value. */
@StringRes fun dev.flak.ai.domain.ErrorKind.titleRes(): Int = when (this) {
    dev.flak.ai.domain.ErrorKind.NetworkError -> R.string.err_kind_network
    dev.flak.ai.domain.ErrorKind.Timeout -> R.string.err_kind_timeout
    dev.flak.ai.domain.ErrorKind.Unauthorized -> R.string.err_kind_unauthorized
    dev.flak.ai.domain.ErrorKind.RateLimited -> R.string.err_kind_rate_limited
    dev.flak.ai.domain.ErrorKind.ProviderError -> R.string.err_kind_provider
    dev.flak.ai.domain.ErrorKind.InvalidRequest -> R.string.err_kind_invalid_request
    dev.flak.ai.domain.ErrorKind.ContextLengthExceeded -> R.string.err_kind_context_length
    dev.flak.ai.domain.ErrorKind.PromptTooLong -> R.string.err_kind_prompt_too_long
    dev.flak.ai.domain.ErrorKind.UnsupportedFeature -> R.string.err_kind_unsupported
    dev.flak.ai.domain.ErrorKind.ServerError -> R.string.err_kind_server
    dev.flak.ai.domain.ErrorKind.Cancelled -> R.string.err_kind_cancelled
    dev.flak.ai.domain.ErrorKind.Interrupted -> R.string.err_kind_interrupted
    dev.flak.ai.domain.ErrorKind.RecoveryRequired -> R.string.err_kind_recovery
    dev.flak.ai.domain.ErrorKind.EmptyResponse -> R.string.err_kind_empty
    dev.flak.ai.domain.ErrorKind.PhotoPolicyHold -> R.string.err_kind_photo_policy
    dev.flak.ai.domain.ErrorKind.ReferenceTransportFailed -> R.string.err_kind_reference_transport
    dev.flak.ai.domain.ErrorKind.ReferenceUnsupported -> R.string.err_kind_reference_unsupported
    dev.flak.ai.domain.ErrorKind.ReferentNotFound -> R.string.err_kind_referent_not_found
    dev.flak.ai.domain.ErrorKind.AmbiguousReferent -> R.string.err_kind_ambiguous
    dev.flak.ai.domain.ErrorKind.ImageDecodeFailed -> R.string.err_kind_decode
    dev.flak.ai.domain.ErrorKind.ImageSerializationFailed -> R.string.err_kind_serialize
    dev.flak.ai.domain.ErrorKind.InternalError -> R.string.err_kind_internal
    dev.flak.ai.domain.ErrorKind.LocalSafetyRefusal -> R.string.err_kind_local_refusal
    dev.flak.ai.domain.ErrorKind.MetadataNotRemoved -> R.string.err_kind_metadata
    dev.flak.ai.domain.ErrorKind.RefusedRequestUnchanged -> R.string.err_kind_refused_unchanged
    dev.flak.ai.domain.ErrorKind.PromptPreview -> R.string.err_kind_prompt_preview
    dev.flak.ai.domain.ErrorKind.Unknown -> R.string.err_kind_unknown
}

/** The UI name of a device-action group; [dev.flak.ai.domain.android.ActionGroup.label] stays in the model's tool results. */
@StringRes fun dev.flak.ai.domain.android.ActionGroup.labelRes(): Int = when (this) {
    dev.flak.ai.domain.android.ActionGroup.ALARMS -> R.string.act_group_alarms
    dev.flak.ai.domain.android.ActionGroup.TIMERS -> R.string.act_group_timers
    dev.flak.ai.domain.android.ActionGroup.PHONE -> R.string.act_group_phone
    dev.flak.ai.domain.android.ActionGroup.CONTACTS -> R.string.act_group_contacts
    dev.flak.ai.domain.android.ActionGroup.MESSAGING -> R.string.act_group_messaging
    dev.flak.ai.domain.android.ActionGroup.CALENDAR -> R.string.act_group_calendar
    dev.flak.ai.domain.android.ActionGroup.CAMERA -> R.string.act_group_camera
    dev.flak.ai.domain.android.ActionGroup.SCREEN -> R.string.act_group_screen
    dev.flak.ai.domain.android.ActionGroup.FILES -> R.string.act_group_files
    dev.flak.ai.domain.android.ActionGroup.MAPS -> R.string.act_group_maps
    dev.flak.ai.domain.android.ActionGroup.APPS -> R.string.act_group_apps
    dev.flak.ai.domain.android.ActionGroup.WEB -> R.string.act_group_web
    dev.flak.ai.domain.android.ActionGroup.SETTINGS -> R.string.act_group_settings
    dev.flak.ai.domain.android.ActionGroup.CLIPBOARD -> R.string.act_group_clipboard
    dev.flak.ai.domain.android.ActionGroup.NOTIFICATIONS -> R.string.act_group_notifications
}

/** A chat's title as shown: the untitled sentinel reads «New chat» in the app's language. */
@androidx.compose.runtime.Composable
fun shownChatTitle(title: String): String =
    if (dev.flak.ai.data.ConversationTitle.isUntitled(title)) androidx.compose.ui.res.stringResource(R.string.shell_new_chat) else title

@StringRes fun ImageRoutingMode.labelRes(): Int = when (this) {
    ImageRoutingMode.PRIMARY_MODEL -> R.string.image_routing_primary
    ImageRoutingMode.SEPARATE_GENERATOR -> R.string.image_routing_separate
    ImageRoutingMode.NONE -> R.string.image_routing_none
}

/** A memory record's kinds and certainties with their names in the app's language (stored values stay as they are). */
val memoryTypeLabels: List<Pair<String, Int>> = listOf("LONG_TERM" to R.string.e9_character_mem_fact, "PREFERENCE" to R.string.e9_character_mem_preference,
    "RELATIONSHIP" to R.string.e9_character_relationships, "EVENT" to R.string.e9_character_mem_event, "USER_DEFINED" to R.string.e9_character_mem_from_you,
    "OTHER" to R.string.e9_character_mem_other)

val memoryCertaintyLabels: List<Pair<String, Int>> = listOf("CONFIRMED" to R.string.e9_character_cert_confirmed, "USER_DEFINED" to R.string.e9_character_cert_user,
    "INFERENCE" to R.string.e9_character_cert_inference, "FICTIONAL" to R.string.e9_character_cert_fictional, "TEMPORARY" to R.string.e9_character_cert_temporary,
    "CLAIMED" to R.string.e9_character_cert_claimed)

@StringRes fun memoryTypeRes(type: String): Int? =
    if (type == "PERSONAL_FACT") R.string.e9_character_mem_fact
    else memoryTypeLabels.firstOrNull { it.first == type }?.second

@StringRes fun memoryCertaintyRes(certainty: String): Int? = memoryCertaintyLabels.firstOrNull { it.first == certainty }?.second
