# FlaK 10.1.0

> Your AI. Your rules. Your freedom.

### Character photos and realism

- **Natural candid poses.** Expanded the pose library with over 30 anatomically grounded postures using real weight shifts, subtle shoulder asymmetry, and functional hand anchors matched to place, mood, and framing.
- **Livelier expressions and skin.** Replaced glossy skin cues with unretouched natural tone variation, slightly off-center handheld framing, and live micro-expressions instead of frozen reference stares.
- **Lived-in clothing and limb checks.** Added real fabric creases and folds at joints for clothed shots, tightened checks for missing or abruptly vanishing limbs, and enabled one auto-retry for plastic skin, soft detail, or low scene scores.
- **Fixed arm, phone, and neck geometry.** Anchored the second arm even when the first holds an object, stripped unrequested phones from portrait frames, aligned the head on bent-forward rear shots, and preferred saved home outfits indoors.

### Characters and behavior

- **More playful spark, less lecturing.** Curbed preachy reactions and false conflict spirals on playful banter, caught repeated hobby loops, and answered pure photo critiques in words instead of sending unsolicited retakes.

# FlaK 10.0.0

> Your AI. Your rules. Your freedom.

### Characters and chat

- **More natural conversation without cliché props.** Stopped recurring filler props (tea, coffee, mugs, blankets), curbed sycophantic openers, and added associative topic matching in memory recall.
- **Cleaner character chat UI.** Replies show the character's name instead of the raw model ID, the composer reads "Message…", and empty-reply notices are phrased naturally.
- **Cleaner lines with natural asides.** Standalone stage directions and script dashes are stripped while keeping genuine emotional asides in parentheses.

### Interface and stability

- **Redesigned What's New dialog.** Added the app icon, structured item cards, clear section labels, and tidy collapsible cards for earlier releases.
- **Release polish for 10.0.0.** Switched to stable release mode (no debug logs in release builds), removed unused packaging metadata from the APK, and aligned notes across languages.

# FlaK 10.0.0 Beta 10

> Your AI. Your rules. Your freedom.

### Characters and chat

- **No parenthetical stage directions.** Standalone action lines in parentheses and orphaned dashes before replies are stripped in casual chat, and the voice prompt forbids them.
- **Empty reasoning auto-retry.** When a reasoning model finishes without visible text, the app retries once with reasoning disabled to recover the reply.

# FlaK 10.0.0 Beta 9

> Your AI. Your rules. Your freedom.

### Characters and photos

- **Proven skin and camera pair.** Refined the skin and camera phrasing — no synthetic sheen on nose and cheeks, with natural phone sensor grain.
- **Consistent rear framing.** Reference Image 1 stays bound for tone and hair even when the face is hidden, and raw calendar dates are stripped from scene time.
- **Grounded poses and light.** Pose variation respects chair/bed contact cues, and the scene brief requires a real room name and readable ambient light.

# FlaK 10.0.0 Beta 8

> Your AI. Your rules. Your freedom.

### Characters and photos

- **Natural photo realism.** Restored authentic unretouched skin, natural tone and real phone sensor grain. Removed conflicting smoothing and duplicate hair cues.
- **Selfies and poses.** Close-up front-camera selfies keep the phone out of frame with varied natural postures. Everyday actions keep their pose instead of generic overrides.
- **Rear-view framing.** Rear-angle requests frame correctly on the first try. Private bedroom and bathroom outfits stay intact.
- **Concise replies.** Characters avoid long walls of text in casual chat unless asked for detail.

# FlaK 10.0.0 Beta 7

> Your AI. Your rules. Your freedom.

### Characters and photos

- **Reference quality.** Supported images up to 2048 pixels and 12 MiB can skip re-encoding. Resized PNGs stay in PNG format when the model supports it.

# FlaK 10.0.0 Beta 6

> Your AI. Your rules. Your freedom.

### Characters and photos

- **Character photos.** Large face references retain more original detail. Close portraits prioritise fine hair and skin texture. Shortened prompts keep framing, expression and scene together.

# FlaK 10.0.0 Beta 5

> Your AI. Your rules. Your freedom.

### Characters and photos

- **Selfies.** Direct selfies use close framing and respect requested high and low angles. Close portraits prioritise eye focus.

# FlaK 10.0.0 Beta 4

> Your AI. Your rules. Your freedom.

### Characters and photos

- **Photo zoom.** Double-tap to view large photos at native scale. New photos with face references prioritise skin undertone and hair detail.
- **Chat.** Each reply stays in a single bubble, including earlier conversations.

# FlaK 10.0.0 Beta 3

> Your AI. Your rules. Your freedom.

### Characters and photos

- **Detail and colour.** Restored the skin description selected in blind testing. Seedream separates style and identity. Face selection considers sharpness. Removed mandatory grain.

# FlaK 10.0.0 Beta 2

- **Conversations and camera angles.** Characters vary the rhythm of a conversation. Camera changes preserve outfit, pose and props.

# FlaK 10.0.0 Beta 1

- **Memory and relationships.** Characters can recall older conversations, follow their schedules and regain trust gradually.

# FlaK 9.6.2

> Your AI. Your rules. Your freedom.

### Improved
- **Real skin and photo quality.** Seedream now uses unretouched skin wording with fine pores, faint tonal variation, and slight natural sheen. Venice edit models stay in Seedream's compact phone-photo mode, and High quality caps at crisp 2K instead of smoothed 4K.
- **More natural poses.** Removed twisted and awkward pose defaults, kept tight crops free of full-body poses, and prevented impossible head turns on bent-over rear shots.

### Fixed
- **Natural emotional pace.** Character mood and emotional closeness now evolve gradually over real elapsed time without abrupt jumps.

# FlaK 9.6.1

> Your AI. Your rules. Your freedom.

### Improved
- **Clearer errors.** When a key is refused or its balance is used up, the error card has a «Check key» button that opens your providers. When a model refuses or does not answer, the card says what helps: rephrase the message or choose another model.
- **A cleaner chat.** The «Prompt» button under photos is now hidden. Turn it on in Settings → Developer → «Prompt under photos».

# FlaK 9.6.0

> Your AI. Your rules. Your freedom.

### Improved
- **Cleaner skin and the same face across a series of photos.** «One more photo» no longer redraws her from the previous generated shot. Her face comes from your real reference photos, so her skin does not turn plastic and her face does not drift.
- **The approved skin description is never cut**, even for generators with a short prompt limit.
- **Intimacy at a living pace.** One word no longer sets her alight: how aroused she is follows her state, not a single line.
- **Image settings now apply in chat.** Aspect ratio, resolution and the other parameters from Settings apply to plain pictures in chat too.

### Fixed
- **Names of several words or with digits** («Anna Maria», «Bot 2») in group chats, «@» mentions and photo requests.
- **Her state in Russian.** Time, tiredness and hurt are now said in Russian and in her gender.

# FlaK 9.5.6

> Your AI. Your rules. Your freedom.

### Improved
- **She gets hurt like a real girlfriend.** Cancel a date, not show up, forget the call you promised — she is a little hurt until you apologise.

### Fixed
- **Natural poses in photos.** No more twisted bodies: lying on her front she no longer looks back over her shoulder past what a neck can do; she rests her head on her arms.
- **«You're my…» finished.** She says who, instead of breaking off at a bare possessive.
- **The «Copy prompt» button** sits under the prompt's text.

# FlaK 9.5.5

> Your AI. Your rules. Your freedom.

### Improved
- **She sleeps at night on her own.** If you go quiet in the evening, she falls asleep and wakes up rested in the morning — even when nobody said "good night".
- **A message at night wakes her.** Write in the middle of the night and she answers sleepily and briefly, even in a chat that has not yet learned her day.

### Fixed
- **No stray "arousal".** An ordinary warm "hi" no longer nudges her towards flirting.
- **A playful hint is noticed.** Jokes like "in just an apron 😏" are read as flirting, not as everyday talk.

# FlaK 9.5.4

> Your AI. Your rules. Your freedom.

### Improved
- **She remembers how her time went.** If you quarrelled in the evening and did not make up, in the morning she is still a little hurt, not cheerful as if nothing happened. Making up ends the hurt at once.
- **Sleep like a person.** Once asleep, she sleeps; a message in the night wakes her and she answers sleepily and briefly.
- **Tired at the end of the day.** Late in the evening she is tired after her day, not fresh as in the morning.

### Fixed
- **Right grammatical gender.** A male character is told his state in the masculine.

# FlaK 9.5.3

> Your AI. Your rules. Your freedom.

### Improved
- **Varied poses in photos.** Ask for a few photos in a row and she no longer sits the same way on the sofa every time: her pose changes naturally, while a mirror selfie, a photo with her phone or with a friend stays as asked.
- **Faster replies.** A late check of the answer no longer holds her reply for up to 45 seconds — it appears right away.

### Fixed
- **Clear waiting errors.** The error card says what ran out of time: the model's answer, the preparation, or the scene description for a photo.
- **A broken-off answer is kept.** If an answer stops midway, its text stays and the card says it broke off.

# FlaK 9.5.2

> Your AI. Your rules. Your freedom.

### Improved
- **She lives her own hours.** When you come back after a few hours, she may mention something of hers in passing — "just got home from work", "only just woke up" — like a real person, never a report.

### Fixed
- **No stock openers.** In a new chat during the day she no longer "just woke up and was thinking about you" — she is in the middle of her day.
- **Windows in night photos.** The window shows the evening city — lights, streetlamps, the windows across — not a black pane.
- **Existing chats.** After the update, an old night scene ("I'm asleep") no longer carries into the day.
- **Research.** After a stop, no source is left "being read".

# FlaK 9.5.1

> Your AI. Your rules. Your freedom.

### Improved
- **She keeps track of time.** After a night, "hi" is the morning, not yesterday's "good night" going on; after you say you are leaving, she is no longer with you.
- **More natural conversation.** Her own style and reply length come first, a quarrel does not turn into a scene, and making up really closes a hurt.
- **Photos follow your words.** "Just not in the kitchen", "not at night", "cooking dinner in the kitchen", "together with a friend" — the photo shows what was said.
- **"What's new" in your language.** In English, Ukrainian or Russian, with every version you skipped.

### Fixed
- **Backups and data.** Restoring keeps media and settings; with the app lock on, notifications show nothing of her.
- **Character photos.** Freckles stay, "nude" is a colour, taking off a jacket keeps the jeans, a missing reference file no longer blocks every photo.
- **Chat and voice.** Drafts, edits and long replies are not lost; reading aloud stops with the chat.
- **Agents and research.** A task that could not run says why; a report keeps your own sources.
- **Video.** Her face for a video is chosen by the same rules as for a photo.

# FlaK 9.5.0

> Your AI. Your rules. Your freedom.

### Improved
- **Photos in the conversation.** "More" or "ok" after a photo, or after she promises one, sends a new photo right away.
- **She stays where she is.** A made-up excuse like "went for a walk" no longer moves her somewhere else, and the outfit of a photo that failed does not become hers.
- **"Alternative".** After a generator refuses, you get a dressed version of the same scene and angle, and it is kept when you switch generators.
- **More lifelike photos.** Look and pose follow the mood of the conversation, and rear-angle requests choose neat clothes that suit the place. Photo quality is the same.

### Fixed
- **Clothes in the conversation.** A photo without a separate outfit description is no longer taken as a photo without clothes.
- **Repetition.** She says "I'll change into something comfier" less often.
