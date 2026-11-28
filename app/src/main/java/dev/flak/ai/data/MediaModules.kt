package dev.flak.ai.data

/** Persisted application-wide capability gates. Missing values keep existing installs enabled. */
enum class MediaModule(val key: String, val label: String) {
    AUDIO("moduleAudio", "Аудіо"),
    PHOTO("modulePhoto", "Фото"),
    VIDEO("moduleVideo", "Відео");

    fun enabled(values: Map<String, String>): Boolean = values[key] != "false"
}

class MediaModuleDisabled(val module: MediaModule) : IllegalStateException("Модуль ${module.label} вимкнено в налаштуваннях.")
