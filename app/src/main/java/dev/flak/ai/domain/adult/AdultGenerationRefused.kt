package dev.flak.ai.domain.adult

/** Sexual or nude content where a minor may be involved: refused by FlaK itself, before any provider call. */
class AdultGenerationRefused : dev.flak.ai.domain.ApiFailure(
    // Its own kind: shown as FlaK's check, never as a provider's content policy (RC10 showed it as
    // «Provider content policy», and a character photo then even tried a moderation correction).
    "LocalSafetyRefusal",
    "FlaK did not send this request to any provider: sexual or nude content where a minor may be involved.",
    provider = "FlaK",
)
