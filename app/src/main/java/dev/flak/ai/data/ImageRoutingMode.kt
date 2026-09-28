package dev.flak.ai.data

/** Execution policy, not a second copy of the conversational model selection. */
enum class ImageRoutingMode {
    PRIMARY_MODEL,
    SEPARATE_GENERATOR,
    NONE;

    val label: String get() = when (this) {
        PRIMARY_MODEL -> "Основна модель"
        SEPARATE_GENERATOR -> "Окремий генератор"
        NONE -> "Вимкнено"
    }

    companion object {
        const val KEY = "imageRoutingMode"

        fun parse(value: String?): ImageRoutingMode? = entries.firstOrNull { it.name == value }

        /** Legacy image selections were deliberate. Keep them active until the user changes mode. */
        fun effective(chat: ChatConfig?, legacyOwnerModel: String?, settings: Map<String, String>): ImageRoutingMode =
            parse(chat?.imageRoutingMode)
                ?: if (!chat?.imageModel.isNullOrBlank()) SEPARATE_GENERATOR
                else parse(settings[KEY])
                    ?: if (!legacyOwnerModel.isNullOrBlank() || !settings[ModelSlot.IMAGE.key].isNullOrBlank()) SEPARATE_GENERATOR
                    else PRIMARY_MODEL
    }
}
