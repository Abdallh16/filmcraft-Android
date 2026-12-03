package app.reelcode.lite

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Video style system. Each style is a kit: a skill (how to direct this kind of video), palettes, fonts, backgrounds, recipes, transitions,
 * caption style, colour look and music mood. The agent picks one per video with choose_style (or the user names one); the kit is injected into
 * the prompt for that project only, and the last styles/palettes used are remembered so the next video does not look like the last one.
 */
object Styles {
    class Style(val id: String, val ar: String, val en: String, val keys: List<String>, val prefix: String, val bgs: List<String>, val trans: List<String>,
                val caption: String, val filter: String, val music: String, val fontAr: List<String>, val fontLat: List<String>,
                val palettes: List<List<String>>, val skill: String)

    /** One named look inside a style (4 documentary looks, 4 dark-psychology looks ...). A video uses exactly one. */
    class Variant(val id: String, val label: String, val dir: String)

    private val VARIANTS: Map<String, List<Variant>> = mapOf(
        "documentary" to listOf(
            Variant("archive", "Archive collage", "paper background (bg-notebook or bg-graph-paper), every photo inside a dc-polaroid frame with tape, dc-newspaper clippings, dc-map-pin for places, torn-paper transitions, sepia grade, typewriter captions"),
            Variant("cinematic", "Cinematic", "full-bleed photos or footage with slow ken-burns 3-8%, thin lower-third caption, dc-film-strip accent at one edge, cinema-fade and slow-push, no paper texture, filter cinema"),
            Variant("board", "Investigation board", "dark navy or cork background, dc-magnifier, dc-map-pin, dc-old-clock, red string arrows between pinned cards, typewriter titles, tight detail shots, one revelation per scene"),
            Variant("timeline", "Timeline explainer", "sc-city-day or sc-desert backdrop plus a horizontal timeline strip, year counters, dc-old-clock, one era per scene, paper-slide transitions, map pins for places")),
        "darkpsych" to listOf(
            Variant("noir", "Noir", "sc-dark-room or sc-city-night, one ds-shadow-figure, ds-eye-watching at the edge, a single red accent, slow push-in, heavy vignette, 2-4 word lines"),
            Variant("mindmaze", "Mind maze", "near-black background, ds-brain, ds-maze, ds-spiral and ds-keyhole-head in cold cyan, thin connecting lines between them, no red at all"),
            Variant("puppet", "Puppet theatre", "sc-stage-dark, ds-puppet-strings hanging above a small figure, dr-masks and ds-smile-mask, red and gold, curtain edges, a spotlit circle"),
            Variant("urban", "Urban paranoia", "sc-city-night, ds-crowd, ds-door, ds-chain, ds-melting-clock, cold blue with one warm window, hand-held drift, reflections")),
        "drama" to listOf(
            Variant("theatre", "Theatre", "sc-stage-dark, dr-spotlight-cone on the character, dr-curtain at the edges, dr-masks in the background, one warm light"),
            Variant("rain", "Rain and city", "sc-city-night, dr-tear and dr-heart-broken, cold blue outside and one warm window, slow zoom toward the character"),
            Variant("home", "Home drama", "sc-room, one figure sitting on st-bench or st-log, warm lamp colours, dr-tear only at the low point, quiet static frames")),
        "stickman" to listOf(
            Variant("sunny", "Sunny outdoor", "sc-meadow-day with stk-ground, st-cloud and st-sun, two figures, one prop each, bright and open"),
            Variant("office", "Office", "sc-desk-office with stk-chair, stk-laptop, stk-boss and stk-phone, cool grey-blue, tight framing"),
            Variant("night", "Night story", "sc-night-hill with st-moon and stars, stk-lonely or stk-think, calm blue, slow and quiet")),
        "religious" to listOf(
            Variant("night", "Night", "sc-mosque-night with rl-lantern and rl-crescent, gold on deep green, slow drift of the lantern"),
            Variant("desert", "Desert", "sc-desert with rl-palm and rl-rehal-quran, warm brown and gold, wide calm frames"),
            Variant("dawn", "Dawn", "bg-rel-dawn with rl-arch framing the text, rl-tasbih, cream and teal, soft light bloom")),
        "flat2d" to listOf(
            Variant("sky", "Sky and city", "bg-flat-sky with fl-hills, fl-city, fl-cloud and fl-sun, bright and open"),
            Variant("workspace", "Workspace", "bg-flat-shapes with fl-desk, fl-laptop, fl-plant and fl-coffee, one character, warm neutral colours")),
        "kinetic" to listOf(
            Variant("slam", "Dark slam", "black background, yellow accent, one giant word per beat, hard cuts"),
            Variant("light", "Light editorial", "white background, black type, one red word per scene, wide margins")),
        "anime" to listOf(
            Variant("action", "Action", "bg-anime-speed, an-speedlines, an-burst, shake and whip, saturated"),
            Variant("emotional", "Emotional", "bg-anime-sky, an-petal and an-glow-orb, soft light, slow drift")),
        "montage" to listOf(
            Variant("fastcut", "Fast cut", "0.8-1.6 s cuts on the beat, mt_fast_title flashes, whip-pan-fast and zoom-punch"),
            Variant("quote", "Quote film", "one strong photo held with letterbox, mt_quote_story, slow push, dust and grain"),
            Variant("listicle", "Listicle", "mt_listicle_item with a number badge, one photo per item, clean cuts")),
        "explainer" to listOf(
            Variant("paper", "Paper and marker", "bg-graph-paper with hd-* marker shapes, hand-drawn arrows, one accent"),
            Variant("chalk", "Chalkboard", "bg-chalkboard with white chalk strokes, dusty texture, warm lamp light")),
        "whiteboard" to listOf(
            Variant("clean", "Clean board", "bg-whiteboard, black marker only, one blue accent"),
            Variant("grid", "Grid board", "bg-whiteboard-grid, blue and black marker, drawn boxes and arrows"))
    )

    fun variants(styleId: String): List<Variant> = VARIANTS[styleId.lowercase()] ?: emptyList()

    val ALL: List<Style> = listOf(
        Style("explainer", "شرح بالرسم اليدوي / PowerPoint", "PowerPoint / hand-drawn explainer",
            listOf("شرح", "explain", "tutorial", "كيف", "how", "تعليم", "lesson", "concept", "مفهوم", "فكرة", "steps", "خطوات", "business", "ملخص", "summary", "تعريف"),
            "ppt_", listOf("bg-graph-paper", "bg-notebook", "bg-chalkboard"), listOf("sketch-wipe", "pencil-slide", "sketch-pop", "doodle-bounce"), "hand-marker", "none",
            "light upbeat, curious, acoustic or soft electronic, 100-115 bpm, low volume under voice",
            listOf("Cairo", "Tajawal", "Almarai"), listOf("Caveat", "Poppins", "Montserrat"),
            listOf(listOf("#FFFBEB", "#FEF3C7", "#1F2937", "#F59E0B"), listOf("#F0F9FF", "#E0F2FE", "#0F172A", "#0EA5E9"), listOf("#14352E", "#1E4D42", "#F8FAFC", "#FDE047")),
            """STYLE: POWERPOINT / HAND-DRAWN EXPLAINER. Clear teaching video: one idea per scene, hand-drawn marker shapes (hd-* elements), graph paper, notebook or chalkboard backgrounds, big readable text, never a photo-heavy look.
- Structure: hook question > the problem > 3-5 explanation scenes (concept, steps, compare, chart) > example > summary checklist. Scenes 4-7 s.
- Recipes: ppt_title, ppt_concept, ppt_steps, ppt_compare, ppt_stat_circle, ppt_marker_list, ppt_sticky_note, ppt_chart_bars, ppt_summary. Mix them: never the same recipe twice in a row and vary the icon on every scene (hd-bulb, hd-brain, hd-gear, hd-target, hd-magnifier, hd-clock, hd-book, hd-lock, hd-eye, hd-scale, hd-puzzle...). The drawing must match the sentence: choose the icon from the line's meaning, not at random.
- Reveal order: the shape draws (reveal-up) first, then the text, then the accent underline or circle on the key word. Transitions: sketch-wipe, pencil-slide, sketch-pop, one family only.
- Colours: keep the 3-colour palette from choose_style; accent colour only on the one thing to remember."""),
        Style("whiteboard", "سبورة بيضاء / Whiteboard", "Whiteboard marker explainer",
            listOf("سبورة", "السبورة", "whiteboard", "white board", "white point", "وايت بورد", "رسم على", "marker", "ماركر", "doodle"),
            "wbr_", listOf("bg-whiteboard", "bg-whiteboard-grid", "bg-whiteboard-frame"), listOf("sketch-wipe", "pencil-slide", "sketch-pop"), "hand-marker", "none",
            "light curious acoustic, soft pizzicato or marimba, 100-110 bpm, low under the voice",
            listOf("Cairo", "Tajawal", "Almarai"), listOf("Caveat", "Poppins"),
            listOf(listOf("#1F2937", "#2563EB", "#FFFFFF", "#F1F5F9"), listOf("#111827", "#DC2626", "#FFFFFF", "#F1F5F9")),
            """STYLE: WHITEBOARD. A teacher drawing on a white board with a marker. Quality rule: no random shapes. Every drawing is a wb-* element from the kit (about 130: nodes, arrows, cycle, pyramid, venn, funnel, hub, timeline, charts, people, money, tech, science, Islamic items) placed by a recipe on a fixed grid.
- Recipes (prefix wbr_): wbr_title, wbr_define, wbr_icon_text, wbr_process, wbr_compare, wbr_cycle, wbr_pyramid, wbr_hub, wbr_venn, wbr_stat, wbr_list, wbr_problem_solution, wbr_quote, wbr_growth, wbr_end. Params are in each recipe description; pass the icon params (icon, i1.. pi, si) with wb-* names.
- If the kit has no fitting drawing: first find_element (real vector from the internet) then fetch_element, else make_element with the marker look (stroke 3.4, round caps, fill {c2} at .38). Both are quality-checked and saved as new catalog elements named wb-... Never paste ad-hoc SVG into a scene.
- One idea per scene. Choose the icon from the MEANING of the line: call suggest_art with the line (Arabic or English) and use the first result that fits; do not repeat the same icon in consecutive scenes and do not repeat a recipe twice in a row.
- Structure: wbr_title > problem or question > 3-5 explanation scenes (define, process, cycle, compare, pyramid, hub, venn, stat) > wbr_list summary > wbr_end. Scenes 4-8 s; text short (max about 8 words per line).
- Reveal order: drawing first, then the text, then the circle or underline on the key word. Colours: ink dark, one blue accent; nothing else."""),
        Style("darkpsych", "علم النفس المظلم / Dark psychology", "Dark psychology",
            listOf("نفس", "psycholog", "مظلم", "dark", "manipulat", "تلاعب", "narcis", "نرجس", "toxic", "سام", "trauma", "صدمة", "mind", "عقل", "behavior", "سلوك", "gaslight", "قلق", "anxiety", "relationship", "علاقة"),
            "dp_", listOf("bg-dp-fog", "bg-dp-beam", "bg-dp-noise", "bg-dp-vertical"), listOf("dark-fade", "dark-blur", "creep-zoom", "dark-iris", "flicker-cut"), "dark-whisper", "dark-psych",
            "dark ambient drone, minimal piano, low tension pulse, 55-70 bpm, no uplifting melody, no vocals",
            listOf("Amiri", "Cairo", "El Messiri"), listOf("Playfair Display", "Oswald", "Bebas Neue"),
            listOf(listOf("#07070B", "#15151F", "#E5E7EB", "#B91C1C"), listOf("#0B0F14", "#1B2430", "#D1D5DB", "#7C3AED"), listOf("#0F0A0A", "#2A1212", "#F5F5F4", "#F59E0B")),
            """STYLE: DARK PSYCHOLOGY. Low-key, slow, unsettling but respectful. Black or deep navy backgrounds, one red or violet accent, fog, beams and silhouettes. No gore, no shock images, no diagnosing real people, no claims that sound like medical advice: present patterns as observations and end with how to protect yourself.
- Recipes: dp_hook, dp_silhouette_line, dp_mask_dual, dp_puppet, dp_maze, dp_chess, dp_tactic, dp_whisper, dp_two_faces, dp_mind_crack, dp_stat_dark, dp_end_dark. Rotate them; each tactic or idea gets a DIFFERENT symbol (eye, mask, puppet, maze, chess, mirror, chain, hourglass, keyhole, door, web, fingerprint, spiral) chosen from its meaning. Never reuse the same drawing on consecutive scenes, never the same layout three times.
- Pace: slow holds 4-6 s, a hard beat only on the key reveal. Text appears word by word or fades, never bounces. Filter dark-psych on photos. Letterbox is optional.
- Transitions: dark-fade, dark-blur, creep-zoom, dark-iris (one family) with one flicker-cut accent at a reveal.
- Music: dark ambient only (use sound_director first); keep it under the voice at 0.25-0.35."""),
        Style("religious", "ديني / إسلامي هادئ", "Religious (Islamic, calm)",
            listOf("قرآن", "quran", "آية", "حديث", "hadith", "دين", "islam", "إسلام", "قصة", "سيرة", "seerah", "صلاة", "دعاء", "dua", "رمضان", "ramadan", "نبي", "صحاب", "faith", "الله", "تفسير"),
            "rel_", listOf("bg-rel-night", "bg-rel-desert", "bg-rel-dawn", "bg-islamic-geo"), listOf("soft-dissolve", "light-bloom", "veil-up", "slow-reveal"), "sacred-calm", "none",
            "no music by default for sacred recitation; if the user wants a bed: very soft ambient pad, no drums, no melody, 50-60 bpm",
            listOf("Amiri", "Tajawal", "El Messiri"), listOf("Playfair Display", "Montserrat"),
            listOf(listOf("#0B1F1A", "#123A30", "#FEF3C7", "#D4A94A"), listOf("#111827", "#1F2A44", "#F8FAFC", "#C9A227"), listOf("#2A1B0E", "#4A2F18", "#FDF2D8", "#E7B04B")),
            """STYLE: RELIGIOUS (ISLAMIC, CALM). Respect first. Rules that always apply: (1) ASK FIRST when the topic, text, narrator, music or imagery is ambiguous or sensitive, and when the user did not give the exact verse or hadith; (2) sacred text is VERBATIM only, complete, with correct tashkeel, from the exact words the user gave or a verified source, never paraphrased, never split mid-verse, verbatim=true on the text; (3) NEVER depict prophets, messengers, companions, or any holy person, not even as stick figures or silhouettes; use symbols, places, objects, calligraphy, light, nature (rel-* elements: mosque, dome, minaret, crescent, lantern, book, rehal, beads, palm, dunes, mountain, sunrise, olive, water drop, prayer rug, oil lamp, path); (4) no music or effects unless the user asked, and no sound effects over recitation.
- Recipes: rel_title, rel_verse_night, rel_verse_arch, rel_reflection, rel_chapter, rel_place_card, rel_lesson, rel_dua_frame, rel_end. Slow, long holds (6-8 s per verse), soft transitions (soft-dissolve, light-bloom, veil-up), gold on deep green, navy or warm brown. Vary backgrounds between night, desert and dawn so a long video never looks like one slide repeated.
- Stories (seerah, prophets' stories): narrate with places, objects and landscapes only, and state the source; do not invent dialogue or details.
- Captions: sacred-calm style, RTL, two to five words per card, never breaking a verse."""),
        Style("stickman", "ستيك مان / رسم بسيط", "Stickman",
            listOf("stick", "ستيك", "كرتون بسيط", "story", "مضحك", "funny", "joke", "قصة قصيرة", "skit", "نكتة", "motivation", "تحفيز", "habit", "عادات"),
            "stk_", listOf("bg-graph-paper", "bg-flat-shapes", "bg-notebook"), listOf("pop-cut", "doodle-bounce", "stick-slide-left", "stick-slide-right"), "stick-plain", "none",
            "playful light pizzicato or ukulele, 110-125 bpm, short comedic stings",
            listOf("Cairo", "Tajawal"), listOf("Caveat", "Poppins"),
            listOf(listOf("#FFFFFF", "#F3F4F6", "#111111", "#2563EB"), listOf("#FEF9C3", "#FDE68A", "#1F2937", "#DC2626"), listOf("#ECFEFF", "#CFFAFE", "#0F172A", "#F97316")),
            """STYLE: STICKMAN. Simple line characters (stk-* poses: stand, point, think, walk, run, sit, cheer, sad, shrug, wave, woman, boss, group, climb, lying, faces) acting out the script on a plain or lightly textured background.
- Recipes: stk_talk, stk_think, stk_dialogue, stk_stat_point, stk_before_after, stk_walk_title, stk_group_point, stk_lesson, stk_boss. Pick the pose from the meaning of each line (sad when it is a problem, cheer for the result, think for a question). Change pose, position and prop every scene; swap characters between left and right; never show the same pose twice in a row.
- Props: stk-laptop, stk-money, stk-door, stk-chair, stk-speech, stk-thought, big heads stk-head-* for reactions. Ground line optional (stk-ground).
- Motion: characters pop or slide in, speech bubbles type in; short scenes 3-5 s, jokes get a beat of silence. Transitions pop-cut, doodle-bounce, stick-slide-*.
- Humour stays kind; no stickman for prophets or holy persons."""),
        Style("flat2d", "2D فلات / رسوم مسطحة", "2D flat illustration",
            listOf("2d", "flat", "فلات", "كرتون", "cartoon", "animation", "انيميشن", "motion graphics", "موشن", "product", "منتج", "startup", "شركة", "city", "مدينة"),
            "flat_", listOf("bg-flat-sky", "bg-flat-shapes", "bg-dots"), listOf("flat-slide-l", "flat-slide-r", "flat-circle", "flat-bounce-up"), "flat-pill", "vivid",
            "bright friendly corporate pop, 100-120 bpm, light percussion",
            listOf("Cairo", "Almarai", "Tajawal"), listOf("Poppins", "Montserrat"),
            listOf(listOf("#E0F2FE", "#BAE6FD", "#2563EB", "#F97316"), listOf("#FEF3C7", "#FDE68A", "#7C3AED", "#10B981"), listOf("#ECFDF5", "#A7F3D0", "#0F766E", "#F43F5E")),
            """STYLE: 2D FLAT ILLUSTRATION. Clean flat shapes, no outlines, 3-4 colours, characters and objects built from fl-* elements (person, woman, building, city, house, tree, cloud, sun, hills, laptop, phone, coffee, car, desk, plant, bulb, chart, money, ground).
- Recipes: flat_title, flat_person_say, flat_city_stat, flat_steps_icons, flat_workspace, flat_story, flat_end. Compose real scenes: ground + character + 1-2 props + sky; change the scene every 4-5 s and the layout each time. The objects must match the line (money for pricing, chart for growth, house for home).
- Motion: slide in from alternating sides, small bounce, parallax drift on clouds and hills with keyframes. Transitions flat-slide-l/r, flat-circle, flat-bounce-up."""),
        Style("kinetic", "تايبوجرافي متحرك / كتابة", "Kinetic typography",
            listOf("typography", "تايبو", "كلمات", "kinetic", "lyric", "quote", "اقتباس", "نص", "words", "speech", "خطاب", "poem", "شعر", "lyrics"),
            "kin_", listOf("bg-kin-diagonal", "bg-kin-grid", "bg-stripes"), listOf("cut-zoom-hit", "slam-up", "whip-left", "whip-right"), "kinetic-slam", "none",
            "driving beat, bold bass, 120-140 bpm, percussive hits on the key words",
            listOf("Cairo", "Almarai", "Tajawal"), listOf("Anton", "Bebas Neue", "Oswald"),
            listOf(listOf("#0A0A0A", "#171717", "#FFFFFF", "#FACC15"), listOf("#FFFFFF", "#F3F4F6", "#111111", "#E11D48"), listOf("#111827", "#1E3A8A", "#FFFFFF", "#22D3EE")),
            """STYLE: KINETIC TYPOGRAPHY. The words are the visuals: huge type, one idea per beat, motion locked to the voice or the beat.
- Recipes: kin_slam, kin_lines, kin_stat_big, kin_quote_bold, kin_rapid, kin_title_wipe, kin_list_pulse. Vary scale (one giant word, then three lines, then a full-screen number), position, direction of entrance and colour of the key word. Never keep the same text position twice in a row.
- Timing: each word or phrase appears when it is spoken (use import_transcript timings when available). Key words get the accent colour or a bar behind them. Short holds, hard cuts or whip transitions (cut-zoom-hit, slam-up, whip-left, whip-right). Arabic text stays RTL with a bold Arabic font (Cairo, Almarai)."""),
        Style("anime", "أنمي", "Anime",
            listOf("anime", "أنمي", "manga", "مانجا", "otaku", "اوتاكو", "japan", "ياباني", "naruto", "shonen", "ناروتو"),
            "ani_", listOf("bg-anime-sky", "bg-anime-speed"), listOf("speed-whip", "flash-in", "shake-in", "whip-left"), "anime-impact", "vivid",
            "energetic japanese-style rock or electronic instrumental, 130-160 bpm for action, soft piano for emotional scenes",
            listOf("Cairo", "Almarai"), listOf("Bebas Neue", "Anton", "Poppins"),
            listOf(listOf("#1E1B4B", "#4C1D95", "#FFFFFF", "#F472B6"), listOf("#0C4A6E", "#0369A1", "#FFFFFF", "#FACC15"), listOf("#7F1D1D", "#B91C1C", "#FFFFFF", "#FDE68A")),
            """STYLE: ANIME. Manga-inspired motion graphics built from shapes (an-* elements: speed lines, burst, sparkles, sakura, aura, glow orb, shout bubble, focus lines). No copyrighted characters or logos: for a named anime use only text, original shapes and the user's or openly licensed art, and say so.
- Recipes: ani_title, ani_impact, ani_dialogue, ani_power_up, ani_quote, ani_ending. Action scenes: speed lines, burst, shake, whip transitions; emotional scenes: slow sakura, soft glow, quiet piano. Vary between the two moods.
- Transitions: speed-whip, flash-in, shake-in. Captions anime-impact. Filter vivid or dream."""),
        Style("montage", "مونتاج / سينمائي", "Montage (fast cuts, quotes, listicle, cinematic)",
            listOf("montage", "مونتاج", "edit", "cinematic", "سينمائي", "trailer", "تريلر", "top", "أفضل", "قائمة", "list", "quote", "story", "broll", "highlights", "before", "after", "قبل", "بعد", "motivation", "تحفيز"),
            "mt_", listOf("bg-mt-grain", "bg-stripes"), listOf("whip-pan-fast", "dip-fast", "zoom-punch", "film-burn", "match-fade"), "cine-lowkey", "cinema",
            "cinematic: slow strings and low pulse for story/quote, punchy drums for fast-cut, 70-130 bpm depending on the edit",
            listOf("Cairo", "Tajawal"), listOf("Bebas Neue", "Montserrat", "Playfair Display"),
            listOf(listOf("#0B0B0B", "#1C1917", "#F5F5F5", "#F59E0B"), listOf("#0F172A", "#1E293B", "#F8FAFC", "#38BDF8"), listOf("#1A0F0F", "#3B1D1D", "#FEF3C7", "#EF4444")),
            """STYLE: MONTAGE. Photo and footage driven edits. Pick the sub-type: (a) fast-cut montage: 0.8-1.6 s cuts on the beat with mt_fast_title flashes, whip-pan-fast and zoom-punch; (b) quote/story: mt_quote_story over one strong photo with letterbox bars; (c) listicle: mt_listicle_item with a number badge, title and photo per item (3-10 items); (d) before/after: mt_before_after_photo; (e) cinematic b-roll: mt_broll_caption with slow push-in, filter cinema, dust, low-key captions (cine-lowkey).
- Sources: search_media / research_topic for real photos and clips (the library reuses what exists); every photo must match its line, never a random stock image. Open with mt_cold_open or a hook, close with mt_end_card.
- Transitions: whip-pan-fast, dip-fast, zoom-punch, film-burn, match-fade; keep one family. Vary shot lengths; no two identical cuts in a row."""),
        Style("documentary", "وثائقي / Documentary", "Documentary",
            listOf("وثائقي", "documentary", "تاريخ", "history", "حرب", "war", "معركة", "news", "خبر", "تحقيق", "archive", "أرشيف", "سيرة", "biography", "حقيقة", "real story", "قضية", "اقتصاد", "economy"),
            "doc_", listOf("bg-notebook", "bg-graph-paper", "bg-mt-grain", "sc-city-day", "sc-desert"), listOf("cinema-fade", "slow-push", "paper-slide-left", "curtain-open", "match-fade"), "cine-lowkey", "doc-grit",
            "solemn cinematic strings or low drums, 65-85 bpm, never happy pop, no vocals over narration",
            listOf("Amiri", "Cairo", "Tajawal"), listOf("Playfair Display", "Oswald", "Montserrat"),
            listOf(listOf("#12100E", "#1C1917", "#F5F5F4", "#D97706"), listOf("#0F172A", "#1E293B", "#F8FAFC", "#38BDF8"), listOf("#1A1512", "#2A211B", "#FEF3C7", "#B45309")),
            """STYLE: DOCUMENTARY. Real evidence first, never a slideshow.
- Call use_skill documentary, then research_topic, then propose_media and wait for approval. Build ONLY from approved photos plus kit elements for maps, dates and numbers.
- Every photo scene must show the subject named in that scene's idea; if no approved photo fits, use a map, a timeline bar, a big date or a kit illustration instead of an unrelated photo.
- Per scene: archive photo framed like paper (fit contain, soft shadow, 2-4 degree rotation), a date or place label, a one-line caption, slow push-in 3-6 percent. Alternate photo scenes with a fact card, a map scene and a quote card.
- Facts only from the research pack: years, names and places exactly. Cite sources in the last card. Never nude or violent images; for war use maps, documents, objects and wide shots."""),
        Style("drama", "دراما / Drama", "Drama",
            listOf("دراما", "drama", "مؤثر", "emotional", "حزن", "sad", "فقدان", "loss", "حب", "love", "عتاب", "فراق", "قصة مؤثرة", "قصة", "story", "tear", "heartbreak"),
            "dr_", listOf("sc-stage-dark", "sc-city-night", "sc-room"), listOf("curtain-open", "spotlight-reveal", "lantern-glow", "heartbeat-pop"), "cine-lowkey", "cinema",
            "emotional piano and soft strings, 60-80 bpm, quiet until the turn then one swell, no drums under dialogue",
            listOf("Amiri", "Cairo", "El Messiri"), listOf("Playfair Display", "Montserrat"),
            listOf(listOf("#0B0F14", "#1B2430", "#F1F5F9", "#E0A94A"), listOf("#0F0A0A", "#2A1212", "#F5F5F4", "#DC2626"), listOf("#101418", "#1F2937", "#E5E7EB", "#F59E0B")),
            """STYLE: DRAMA. One feeling per scene, and the frame carries it.
- Recipes: dr_scene_theatre, dr_scene_rain, dr_scene_home, dr_scene_lonely (use these first; they build the whole composition), plus dr-spotlight-cone, dr-curtain, dr-masks, dr-tear, dr-heart-broken as accents.
- The character is small in a big empty frame so the scene feels lonely or tense. One cold colour for pain, one warm for hope, never more than three colours.
- Dynamics: slow zoom toward the character, the spotlight appears on the key line, the background darkens at the low point and warms at the resolution. Hold a still frame 1-2 s of silence after the key line.
- Structure: calm normal life, the break, the struggle (3 beats getting darker), the turning point, the resolution. Short lines, text only on key lines."""),
    )

    fun byId(id: String): Style? = ALL.firstOrNull { it.id == id.lowercase() || it.en.lowercase().startsWith(id.lowercase()) }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("reelcode", Context.MODE_PRIVATE)

    fun history(ctx: Context): List<String> = (prefs(ctx).getString("style_hist", "") ?: "").split(",").filter { it.isNotBlank() }

    /** Ranks styles for a topic by keyword hits (score 0 = no signal). */
    fun rank(topic: String): List<Pair<Style, Int>> {
        val t = topic.lowercase()
        return ALL.map { s -> Pair(s, s.keys.count { t.contains(it.lowercase()) }) }.sortedByDescending { it.second }
    }

    /** Chooses (or confirms) the style for this project and returns the kit text. Remembers history so the next video varies. */
    fun choose(ctx: Context, dir: File, idArg: String, topic: String, seed: Long): Pair<Style?, String> {
        val hist = history(ctx)
        var st: Style? = if (idArg.isNotBlank() && idArg.lowercase() != "auto") byId(idArg) else null
        val ranked = rank(topic)
        val note = StringBuilder()
        if (st == null) {
            val top = ranked.firstOrNull()
            if (top == null || top.second == 0) return Pair(null, "no style fits clearly. Styles: " + ALL.joinToString("; ") { it.id + " = " + it.en } + ". Ask the user which one, or pick the closest by the topic and say why.")
            st = top.first
            note.append("auto-picked '${st.id}' from the topic (runners-up: ${ranked.drop(1).filter { it.second > 0 }.take(2).joinToString { it.first.id }.ifEmpty { "none" }}). ")
        }
        if (hist.isNotEmpty() && hist.last() == st.id) note.append("NOTE: the previous video also used '${st.id}'. Use a DIFFERENT palette, background, icons and recipe order from last time so it does not look like a copy. ")
        val vs = variants(st.id)
        val usedV = try { Variety.history(ctx, dir).filter { it.optString("style") == st.id }.take(2).map { it.optString("variant") } } catch (_: Throwable) { emptyList() }
        val vpool = vs.filter { it.id !in usedV }.ifEmpty { vs }
        val v = if (vpool.isEmpty()) null else vpool[Math.floorMod((seed / 19).toInt(), vpool.size)]
        if (v != null) note.append("LOOK VARIANT for this video: '${v.id}' (${v.label}); the other looks are ${vs.filter { it.id != v.id }.joinToString { it.id }}. Use ONLY this one. ")
        val pi = Math.floorMod(seed.toInt() + hist.count { it == st.id }, st.palettes.size)
        val pal = st.palettes[pi]
        val bg = st.bgs[Math.floorMod((seed / 7).toInt() + hist.size, st.bgs.size)]
        val font = (if (topic.any { it in '\u0600'..'\u06FF' }) st.fontAr else st.fontLat).let { it[Math.floorMod((seed / 3).toInt(), it.size)] }
        val o = JSONObject().put("id", st.id).put("palette", JSONArray(pal)).put("bg", bg).put("font", font).put("variant", v?.id ?: "").put("topic", topic.take(200)).put("t", System.currentTimeMillis())
        try { File(dir, "video_style.json").writeText(o.toString()) } catch (_: Throwable) {}
        val nh = (hist + st.id).takeLast(6)
        prefs(ctx).edit().putString("style_hist", nh.joinToString(",")).apply()
        return Pair(st, kitText(st, pal, bg, font, note.toString(), v))
    }

    private fun kitText(st: Style, pal: List<String>, bg: String, font: String, note: String, v: Variant? = null): String =
        "STYLE KIT '${st.id}' (${st.en}). $note\n" + (if (v == null) "" else "LOOK VARIANT '${v.id}' (${v.label}), use this one for the whole video: ${v.dir}\n") +
        "PALETTE: background ${pal[0]} -> ${pal[1]}, main ${pal[2]}, accent ${pal[3]}. Pass these as the recipe params bg, bg2, c1, c2 (and bgel = $bg) so every scene matches. Font: $font (set_font once). Backgrounds: ${st.bgs.joinToString()}. Transitions: ${st.trans.joinToString()}. Caption style: ${st.caption}. Look (filter on photos): ${st.filter}. Music mood: ${st.music}.\nRecipes: " +
            st.prefix + "* (list_registry shows the exact names).\n" + st.skill

    /** Kit text injected into the prompt every turn once a style has been chosen for this project. */
    fun promptText(dir: File): String { return try {
        val f = File(dir, "video_style.json")
        if (!f.exists()) "" else {
            val j = JSONObject(f.readText()); val st = byId(j.optString("id")) ?: return ""
            val pal = j.getJSONArray("palette").let { a -> (0 until a.length()).map { a.getString(it) } }
            val vv = variants(st.id).firstOrNull { it.id == j.optString("variant") }
            "\n\nCHOSEN VIDEO STYLE (stay inside it, one style per video):\n" + kitText(st, pal, j.optString("bg"), j.optString("font"), "", vv)
        }
    } catch (_: Throwable) { "" } }

    fun currentId(dir: File): String = try { JSONObject(File(dir, "video_style.json").readText()).optString("id") } catch (_: Throwable) { "" }

    fun noteRecipe(dir: File, name: String) {
        try {
            val f = File(dir, "recipes_used.json"); val a = if (f.exists()) JSONArray(f.readText()) else JSONArray()
            a.put(name); f.writeText(a.toString())
        } catch (_: Throwable) {}
    }

    fun resetUsage(dir: File) { try { File(dir, "recipes_used.json").delete() } catch (_: Throwable) {} }

    /** Anti-repeat lint: same template over and over, visuals not from the chosen style, same picture reused. Returns text appended to check/review results. */
    fun lint(dir: File, root: JSONObject): String {
        val out = ArrayList<String>()
        val used = try { val f = File(dir, "recipes_used.json"); if (f.exists()) JSONArray(f.readText()).let { a -> (0 until a.length()).map { a.getString(it) } } else emptyList() } catch (_: Throwable) { emptyList() }
        val sid = currentId(dir); val st = byId(sid)
        if (used.size >= 4 && st == null) out.add("no video style was chosen: call choose_style (auto or by name) so the scenes share one kit instead of generic templates")
        if (used.size >= 3) {
            var run = 1; var worst = 1; var wn = ""
            for (i in 1 until used.size) { if (used[i] == used[i - 1]) { run++; if (run > worst) { worst = run; wn = used[i] } } else run = 1 }
            if (worst >= 3) out.add("recipe '$wn' was used $worst times in a row: scenes look like the same template. Switch recipe, icon and layout")
            if (used.size >= 5) { val top = used.groupingBy { it }.eachCount().maxByOrNull { it.value }!!; if (top.value * 100 / used.size > 45) out.add("recipe '${top.key}' makes up ${top.value * 100 / used.size}% of the scenes (${top.value}/${used.size}): vary the layouts") }
            if (st != null) { val off = used.filter { !it.startsWith(st.prefix) && !it.startsWith("doc_") && it !in setOf("title_card", "outro_cta", "lower_name", "photo_caption", "outro_credits") }
                if (off.size * 2 > used.size) out.add("most recipes (${off.distinct().take(4).joinToString()}) are not from the chosen style '${st.id}' (${st.prefix}*): use the style's own recipes, elements and transitions") }
        }
        try {
            val tr = root.getJSONArray("tracks"); val cnt = HashMap<String, Int>(); var total = 0
            for (i in 0 until tr.length()) { val t = tr.getJSONObject(i); val cs = t.getJSONArray("clips")
                for (j in 0 until cs.length()) { val c = cs.getJSONObject(j); val k = clipKind(t, c); if (k != "image" && k != "video") continue
                    if (c.optDouble("w", 1.0) >= 0.9 && c.optDouble("layer", 0.0) <= -5) continue
                    val s = c.optString("src"); if (s.isEmpty()) continue; cnt[s] = (cnt[s] ?: 0) + 1; total++ } }
            val rep = cnt.filter { it.value >= 3 && total >= 6 }
            if (rep.isNotEmpty()) out.add("the same picture is used ${rep.values.max()} times (${rep.keys.first().substringAfterLast('/')}): use different, relevant visuals for each line")
        } catch (_: Throwable) {}
        return if (out.isEmpty()) "" else "\nANTI-REPEAT LINT (fix these):\n" + out.joinToString("\n") { "- $it" } + "\n"
    }

    fun describeAll(): String = ALL.joinToString("\n") { "- ${it.id}: ${it.en} (${it.ar}); recipes ${it.prefix}*" }
}
