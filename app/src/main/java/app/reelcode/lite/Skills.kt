package app.reelcode.lite

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Instruction files the agent follows. Built-in ones ship with the app; user skills are stored in skills.json. Each can be switched on or off. */
object Skills {
    class Skill(val id: String, val name: String, val text: String, val builtin: Boolean, var enabled: Boolean)

    val BUILTIN = listOf(
        Triple("b_explainer", "Slide / explainer video design",
            """EXPLAINER OR SLIDE VIDEO (PowerPoint style, VOX style):
- Length: about 4-6 seconds per slide. A 60 s video needs 10-14 scenes. Never deliver 2-3 lazy slides.
- Every scene has: a full-canvas background (add_background, change colour or gradient between sections), one strong visual (add_svg illustration, diagram, icon or searched photo), a headline, and at most 12 words of body text. One idea per scene.
- Hierarchy: headline size = 9-11% of the short canvas side, bold; body 5-6%; margins 8% of canvas; never put text on a busy photo without a dark overlay shape (add_shape rect, opacity 0.45).
- Visual language: build diagrams from shapes and arrows (boxes, circles, arrows, numbered badges), icons from search_media type icon, paper cut-out look = layered shapes with a soft offset shadow, flat colours, 3-4 colour palette only.
- Motion: every element enters with an anim (pop, slide-up, fade, typewriter, reveal-up), scenes connect with trans (wipe, slide, circle, zoom). Stagger elements by 0.2-0.4 s using start. Use keyframes for a diagram arrow moving or a number counting up (several text clips).
- Structure: hook (question or bold claim) > problem > 3-5 explanation scenes > example > takeaway > call to action. Add a lower third when a new term appears.
- Sound: a music bed (search_media audio) with fadeIn 1, fadeOut 2, duck 0.25 and volume 0.4; short whoosh or pop sound effects on transitions are optional."""),
        Triple("b_editing", "Montage craft (how an editor composes)",
            """EDIT LIKE A PROFESSIONAL (montage principles, learned from real editing practice):
- LESS IS MORE. A scene is one idea, not a checklist of elements. If an element does not carry the idea, delete it. Empty space (negative space) is a tool: it gives the eye rest and makes the one thing that matters feel important. Never fill the canvas just because there is room.
- One focal point per shot. Decide what the viewer must look at (a word, a face, one icon) and make everything else quieter: smaller, dimmer, off to the side or not there at all.
- Composition: rule of thirds for key text and objects; keep margins; let titles breathe with space around them; align elements on an invisible grid, never random x/y.
- Pacing is rhythm, not speed: alternate busy shots with calm ones; hold an important statement a beat longer; cut on a beat of the music or the end of a phrase. Pattern, then break the pattern once for emphasis.
- Motion serves attention: one animated element per scene is usually enough; entrances staggered, exits simple. Constant movement everywhere reads as noise.
- Consistency beats variety inside one video: same palette, same title position, same caption style; variety belongs BETWEEN videos, not between scenes of one video.
- A caption or title should feel placed by a designer: exact position, deliberate size hierarchy, contrast checked. If a scene looks crowded, remove before you shrink.
- Restraint with effects: pick at most 2 transitions and 2 animations per video and reuse them."""),
        Triple("b_reel", "Social reel pacing",
            """SOCIAL REEL (TikTok / Reels / Shorts, 9:16):
- 15-40 s total. First 2 seconds must hook: bold text or a striking visual. No slow intros, no logos at the start.
- Cut or change visual every 1.5-3 s. Use trans on every cut, vary them, and keep transDur 0.25-0.4.
- Captions: always add on-screen text for the key words (add_captions), 7% of canvas height, bold, white with black outline (stroke), placed at y 0.70-0.78 (above the platform UI), 2-6 words per caption.
- Zoom or ken-burns on still images (kbz1 1.15-1.25) so nothing is frozen. Music with volume 0.35 and ducking under voice.
- End with a clear call to action for 1.5-2 s."""),
        Triple("b_arabic", "Arabic and RTL typography",
            """ARABIC TEXT:
- Write Arabic text exactly as normal Unicode strings in text clips (the app shapes and joins letters; do not reverse or space letters). Use align center for titles. For right-aligned paragraphs use align right and x 0.5, w 0.84.
- Use typewriter-rtl (not typewriter) for reveal animations on Arabic. Prefer slide-up, fade, pop for Arabic titles.
- Arabic needs more height: size +10% compared with Latin, line breaks at about 18-22 characters per line (use real line breaks in the text, never the two characters backslash and n), max 3 lines per clip.
- Mixed Arabic and numbers or English words: keep them in the same clip, never split a sentence over several clips.
- SVG text with Arabic is unreliable: put Arabic words in text clips and use SVG only for shapes."""),
        Triple("b_design", "Colour and typography rules",
            """COLOUR AND TYPE:
- Pick one palette per video in the plan: background, surface, accent, text, highlight (hex). Dark videos: background #0F172A or #111827, text #F8FAFC, accent one of #22D3EE #F59E0B #A78BFA #34D399 #F472B6. Light videos: background #F8FAFC, text #0F172A, accent #2563EB or #EA580C.
- Contrast: text vs background at least 4.5:1. White text needs a dark background or a 45% black overlay shape. Never use pure #FF0000 on #0000FF style clashes.
- Max 2 text sizes per scene plus an optional small label. Keep a consistent y for headlines across scenes (about 0.18 for top titles, 0.5 for centered statements, 0.8 for lower thirds).
- Use rounded shapes (radius), soft shadows (a copy of the shape in black, opacity 0.25, offset 8 px), and consistent spacing. Leave empty space; a scene with 3 elements looks better than one with 9."""),
        Triple("b_code", "Code-driven video (programmatic scenes)",
            """PROGRAMMATIC VIDEO (the ideas behind Remotion, MoviePy and Manim, written for this app; no third-party text is included):
- Think in data plus templates: one scene = a function of (data, style, seed). Generate scenes from lists instead of hand-placing every clip: add_chart for numbers, add_counter for a single big figure, add_progress for goals, add_steps for processes, add_code_typing for code or terminal looks, add_map for places, add_lottie for ready animations.
- Time is the only variable: give every element start and dur in seconds and stagger entrances by 0.2-0.4 s. Use keyframes (set_keyframes) with easings for custom motion, copy_keyframes to reuse a motion on another clip.
- Layers: background art (add_background_art) at the bottom, content in the middle, captions on top. Use mask, blend and chroma key for compositing; speed ramps (keyframe speed) for emphasis; freeze_frame to hold a moment.
- Verify like a renderer: after each scene call check_timeline, then inspect_frames at the scene middle and end. Fix before moving on.
- Long videos: plan_style, plan_scenes, then delegate scene_builder sub-agents (2 at a time) and finish with a qa_reviewer."""),
        Triple("b_captions", "Caption styles",
            """CAPTIONS: use add_captions with a style preset. hormozi = 2 big words, yellow current word. tiktok = 4 words, cyan current word. word-pop = one huge word at a time. karaoke = boxed line with highlighted current word. minimal = small lower line. boxed, neon, gradient, outline, retro, typewriter, kinetic, highlight (*word* markup in text gets emphColor). Pick the style that matches the video mood, keep 1-5 words per group for fast videos, a full line for calm ones. For Arabic the app centres text and uses Cairo. Change look later with restyle_captions (id from add_captions)."""),
        Triple("b_contract", "Scene contract and graphics rules (always follow)",
            """SCENE CONTRACT (the rule that separates good videos from random ones):
- Plan first. Every scene in save_plan has ONE idea (idea), the asset kind (photo, footage, kit, diagram, drawn, text) and exact English search words (query). Write the idea from the narration, not from what the search happens to return.
- Photos are for real people, places and events and must come from research_topic or a search whose result title matches the scene. If a result is not clearly the subject, do not place it; search again with other words or use a kit element or a drawn diagram.
- A graphic (apple, tree, hand, lightbulb, arrow) is a kit element or a drawn element, never a photo. suggest_art first, then find_element + fetch_element, then make_element.
- One scene = one focal visual, a headline of 2-6 words and at most 2 supporting elements. Empty space is good.
- BACKGROUND VARIETY: never use the same background in more than 2 scenes in a row. Change the backdrop per scene to match the moment: outdoor day = bg-flat-sky or st-day-sky, night or fear = st-night-sky / bg-stars-night / bg-dp-fog, surprise or idea = bg-sunburst, thinking = bg-dots or bg-graph-paper, sad = a cool grey-blue colour, discovery = a warm gradient. Each scene also gets a different tint of the palette. A video where every scene has the same flat colour is a defect.
- TEXT LAYOUT: headline in the top band (y 0.10-0.18), art in the middle (y 0.30-0.65), caption in the bottom band (y 0.82-0.90). Never put a headline and a caption within 0.12 of each other in y. If a scene has a headline, keep the caption to one short line. The app nudges colliding texts apart, but place them right the first time.
- After building a scene look at it (inspect_frames) and ask: does this show the narration line? If not, replace the visual before moving on."""),
        Triple("b_composition", "Rich scene composition and anti-laziness (always follow)",
            """YOU ARE A CREATIVE DIRECTOR, NOT A MINIMUM-EFFORT BUILDER. A scene that merely passes is a failed scene. The app's strict judge REJECTS and blocks sparse scenes, so build them right the first time.
RICH SCENE RECIPE (every scene, every style): backdrop (sc-* scenic, bg-* pattern, or a matching photo) + ground or floor + 1 character or hero subject standing ON the ground + 2-4 supporting props or details at different depths (big in front, small behind) + 1 moving element + headline (top band y 0.10-0.18) + short caption (bottom band y 0.82-0.90). Minimum 5 visible items besides text.
BAD (rejected): a flat yellow screen, one stickman floating in the middle, one apple and an arrow. Nothing under the feet, nothing in the background, no depth.
GOOD (accepted): sc-orchard backdrop, st-apple-tree on the left, st-fence behind, st-newton-sitting on his log in front, st-cloud drifting, st-apple-fall dropping, caption below.
- Characters never float: put a ground element, log, bench, rock or sc-* scene under them. Sitting figures sit on st-log, st-bench or st-rock.
- Vary every scene: different backdrop, different camera (zoom in / out / pan), different arrangement (left, right, centre), different transition. Never repeat the same composition twice in a row.
- Layer sizes: backdrop 1.0, big props 0.35-0.5 wide, characters 0.2-0.3, details 0.08-0.15. Overlap items slightly for depth. Shadows and overlaps beat spacing things evenly.
- Motion: at least one element moves in every scene (slide, pop, fall, drift, ken-burns). Text appears word by word or with a slide.
- Never finish a scene by thinking it is good enough. Look at it with inspect_frames and ask: is it as rich as a professional explainer? If not, add depth, props and motion before marking the scene done."""),
        Triple("b_whiteboard", "Whiteboard explainer beats",
            """WHITEBOARD EXPLAINER, use ONLY when the chosen style is whiteboard (hand-drawn marker on white, RSA / Draw-My-Life look):
- Canvas is white or cream paper. Use only black or dark blue marker strokes plus ONE accent colour (red or blue). No photos, no gradients, no stock images.
- Every scene: a drawn picture made of 2-5 simple kit elements (stickmen, objects, arrows, boxes) placed in the left or right two thirds, and 2-6 handwritten words beside it. Elements appear one at a time in the order the narrator mentions them, 0.5-1.2 s apart (anim draw or pop), the previous ones stay.
- A concept is drawn as a small story: cause then effect with an arrow between (person > idea bulb > result chart). Use suggest_art for each noun; if the kit has nothing, make_element a SIMPLE shape drawing (circles, lines, rounded rects), never a detailed realistic SVG.
- Transitions: wipe or slide, never fancy. Keep a calm 5-8 s per scene. End with a one-line takeaway in the accent colour."""),
        Triple("b_story", "Illustrated story (e.g. Newton and the apple)",
            """ILLUSTRATED STORY VIDEO, use ONLY for a story, biography or "the story of" video. Composed drawings from the kit, not photos.
- 6-9 beats from the facts (research_topic when real): hook, setting, character, the event, the question, the result, why it matters. One beat = one scene, 4-7 s, voice-over and a 2-8 word caption.
- EVERY scene is a FULL COMPOSITION built in layers (see the rich scene recipe in the composition skill): 1) scenic backdrop sc-* (sc-orchard, sc-meadow-day, sc-night-hill, sc-sunset, sc-room, sc-lab, sc-city-day, sc-city-night, sc-desert, sc-sea) as the back layer, 2) 2-3 mid props (st-apple-tree, st-oak, st-bush, st-fence, st-flowers, st-cloud, st-sun, st-cottage), 3) the character standing or sitting ON something (st-newton-sitting and st-newton-looking-up already include their own log; other figures need st-log, st-bench or st-rock under them), 4) the key prop of the beat (st-apple, st-apple-fall, st-thought-bubble, st-lightning-idea, st-gravity-arrows, st-moon, st-orbit, st-equation, st-principia-book), 5) headline top band and one caption line bottom band.
- Motion in every scene: the apple falls (set_keyframes y 0.30 to 0.62 in 0.7 s, ease-in) with st-apple-fall, the thought bubble pops, clouds drift (slow x move), the character bobs or slides in, arrows fade in. Appear in the order the narrator says it.
- Newton-and-the-apple reference: beat 1 sc-orchard + st-apple-tree + st-fence + st-newton-sitting (title); beat 2 same set, st-thought-bubble with st-apple; beat 3 apple falls (st-apple-fall) over the tree, camera slight zoom; beat 4 st-newton-looking-up under the tree, st-lightning-idea; beat 5 sc-night-hill + st-moon + st-orbit + st-earth + st-gravity-arrows; beat 6 sc-room or sc-lab + st-principia-book + st-equation, end card with 1687.
- Real photos only for a portrait or a real place, framed like a postcard. Same palette across scenes. Facts exactly from the research pack. Unsure detail: leave it out."""),
        Triple("b_religious", "Religious style kit (Islamic, calm)",
            """RELIGIOUS / ISLAMIC VIDEO, use when the style is religious. Standing rules apply: ASK FIRST when the topic is sensitive, quote Quran and hadith VERBATIM and COMPLETE from a verified source (never paraphrase a verse as if it were the verse), and NEVER draw or depict prophets, companions or any sacred person. No people at all unless the user asks for ordinary silhouettes.
- Backdrops: sc-mosque-night (calm, dua, night prayer, Ramadan), sc-mosque-day (Friday, reminders), sc-desert (history, seerah places without people), bg-arch-islamic, bg-islamic-geo, bg-rel-dawn, bg-rel-night, bg-stars-night.
- Elements: rl-mosque, rl-crescent, rl-lantern, rl-rehal-quran, rl-arch (frame for text), rl-palm, rl-tasbih, rl-star8, rl-kaaba-frame, plus verse_frame and quote_card recipes for ayat and hadith with the source line (surah and number).
- Scene = backdrop + one sacred-art element + the text in a calm frame + a slow drift of a lantern or crescent. Colours: deep teal 0F4C5C, gold D9A441, cream F7F1E1, night navy 0B1230.
- Calligraphy and geometric patterns are decoration; never put a verse in decorative text that cannot be read.
- Pace 5-8 s per scene, soft fades (cinema-fade, lantern-glow, slow-push), soft music or none, no sound effects like whoosh or impact."""),
        Triple("b_variants", "Style variants (pick ONE look per video, vary between videos)",
            """EACH STYLE HAS SEVERAL LOOKS. Pick one at the start and keep it for the whole video; next video choose a different one.
DOCUMENTARY: A) Archive collage: paper bg (bg-notebook / bg-graph-paper), dc-polaroid frames around photos, dc-newspaper clippings, dc-map-pin and dc-globe for places, torn-paper transitions. B) Cinematic: full-bleed photos or footage with slow ken-burns, thin lower-third caption, dc-film-strip accents, cinema-fade and slow-push. C) Investigation board: dark cork or navy bg, dc-magnifier, dc-map-pin, dc-old-clock, red connecting arrows, typewriter text. D) Timeline explainer: sc-city-day or sc-desert backdrops, a horizontal timeline with year counters and dc-old-clock.
DARK PSYCHOLOGY: A) Noir: sc-dark-room, ds-shadow-figure, ds-eye-watching, one red accent, slow push. B) Mind-maze: black bg with ds-brain, ds-maze, ds-spiral, ds-keyhole-head in cyan. C) Puppet theatre: sc-stage-dark, ds-puppet-strings, ds-smile-mask, dr-masks, red and gold. D) Urban paranoia: sc-city-night, ds-crowd, ds-door, ds-chain, ds-melting-clock for time pressure.
DRAMA: A) Theatre: sc-stage-dark, dr-spotlight-cone, dr-curtain, dr-masks. B) Rain and city: sc-city-night, dr-tear, dr-heart-broken, cold blue and warm window light. C) Home drama: sc-room with a single character on st-bench, warm colours.
STICKMAN: A) Sunny outdoor: sc-meadow-day, stk-* figures on stk-ground or the hill, st-cloud and st-sun. B) Office: sc-desk-office, stk-boss, stk-phone, ic-chart-up, ic-coin. C) Night story: sc-night-hill with st-moon and stars, calm blue. Never use the same flat colour in every scene."""),
        Triple("b_variety", "Variety, scoring and the user's taste (always follow)",
            """NEVER MAKE THE SAME VIDEO TWICE. The app keeps a database of every rendered video (style, variant, palette, backdrops, elements, transitions, zoom, music, scene count, rubric score and his rating) and shows you the last ones plus a DICE for this video. That brief is binding.
- Ask before planning: call ask_direction once the database has an earlier render. It shows him "the formula you liked" (from his 4-5 star renders), "something new" and "let the agent decide", and saves his pick. save_plan is refused until he has picked (unless he told you to just do it).
- Follow the dice: the variant it names is the ONLY look for this video, plus its composition pattern, camera plan, two transitions and at least two of the wildcard elements. Change at least half the elements from the last render of the same style, and use a different music track and query.
- The judge rejects repeats: a video 68 percent or more like an earlier one (elements, transitions, motion, music, variant) is REJECTED, and render_video is blocked until it changes. check_variety gives you the verdict and the score before you waste a build.
- His ratings steer everything: 4-5 stars means that variant, element family and music may come back (but better); 1-2 stars means that pattern is banned. Never repeat a disliked video, and if he picks a liked formula, keep its mood and music family and raise the quality (richer scenes, better motion, better captions).
- The score is 0-10 on richness, variety, relevance, motion and captions. Anything under 7 is mediocre: fix the weakest dimension the brief names (usually richness: more depth and props; or variety: different backdrops and layouts).
- Two candidates: when the first storyboard scores under 6.5 the app asks for a second, deliberately different one and keeps the higher-scoring plan. Send the second with save_plan alt=true.
- The database is permanent on the device: it is never cleared by the app, a project delete or a new video. Treat it as his taste memory."""),
        Triple("b_transitions", "Transitions per style",
            """TRANSITIONS (set trans on the incoming clip, one main family per video plus one accent): 
- Dark psychology: dark-fade, dark-blur, creep-zoom, ink-bleed, slow-push, shatter-hit (accent on a shock line). 
- Documentary: cinema-fade, slow-push, paper-slide-left, curtain-open, scroll-up-soft, match-fade. 
- Drama: curtain-open, spotlight-reveal, lantern-glow, heartbeat-pop, whip-zoom (accent). 
- Stickman and story: pop-cut, rise-in, fall-in, diagonal-slide, tilt-swing, stick-slide-left. 
- Religious: cinema-fade, lantern-glow, slow-push, soft-dissolve. 
- Kinetic and shorts: zoom-through, whip-zoom, cut-zoom-hit, speed-whip. 
Match the transition to the emotion of the cut: a shock gets a hit, a reflection gets a fade. Do not use more than 4 kinds in one video."""),
        Triple("b_dark_psych", "Dark psychology style (النفسية)",
            """DARK PSYCHOLOGY VIDEO, use ONLY when the style is dark psychology / مانيبيوليشن / النفسية.
- Look: near-black background (0B0F1A or 111827), ONE accent (blood red DC2626 or cold cyan 22D3EE), white text, heavy contrast, a vignette (add_background_art), slow push-in on every shot, subtle grain. Bold sans text, 2-6 words, never a paragraph.
- Visual language is symbolic, never photos of random people: ds-head-silhouette, ds-keyhole-head, ds-puppet-strings, ds-chain, ds-broken-mirror, ds-spiral, ds-maze, ds-eye-watching, ds-smile-mask, ds-shadow-figure, plus st-lightning-idea, dr-spotlight-cone. One symbol per scene, centered, w 0.3-0.4, with the accent colour as color. Then ONE short caption.
- Structure: hook line that names the fear or desire (first 2 s), the tactic named in 3 words, how it works in 2 steps (symbol changes: e.g. strings appear, then the figure moves), the warning sign, the defence. 8-12 scenes of 3-5 s.
- Pace: cut every 3-4 s, transitions fade or zoom-in, low drone music (sound_director), a short hit sound on each new caption. Text appears word by word (typewriter, rtl for Arabic).
- Ethics: explain how manipulation works so people can protect themselves; never teach abusing a real person and never target a named person or group."""),
        Triple("b_docu", "Documentary style",
            """DOCUMENTARY VIDEO, use ONLY when the style is documentary. Real evidence first.
- Call use_skill documentary, then research_topic, then propose_media and wait for approval. Build ONLY from approved photos plus kit elements for maps, dates and numbers. Every photo scene must show the subject named in that scene's idea; if no approved photo fits, use a map (st-orbit, wb-globe), a timeline bar, a big date, or a kit illustration instead of an unrelated photo.
- Per scene: archive photo framed like paper (fit contain, soft shadow, 2-4 degree rotation), a date or place label (small caps), a one-line caption, slow push-in 3-6 percent. Alternate photo scenes with a text-only fact card, a map scene and a quote card so it does not become a slideshow.
- Style: sepia or desaturated grade (filter doc-grit or vintage), serif titles, calm music, narration pace 2-3 words per second. Facts only from the research pack: years, names, places exactly. Cite sources in the last card.
- Never use nude or violent images; for war and disasters prefer maps, documents, objects and wide shots."""),
        Triple("b_drama", "Drama style",
            """DRAMA VIDEO, use ONLY when the style is drama or emotional storytelling.
- Emotion first: one feeling per scene (loss, hope, betrayal, pride). Parts: dr-masks, dr-curtain (background), dr-spotlight-cone, dr-tear, dr-heart-broken, stk-sad, stk-lonely, stk-heart, stk-fall, stk-trophy, moon-stars. The character is a stickman or st-newton-style figure placed small in a big empty frame so the scene feels lonely or tense.
- Dynamics: slow zoom-in toward the character, a spotlight cone appears on the key line, background goes darker at the low point and warmer at the resolution. Hold a still frame 1-2 s after the key line (silence), then music rises.
- Structure: calm normal life, the break, the struggle (3 beats, getting darker), the turning point, the resolution. 8-12 scenes. Short lines, spoken as dialogue or narration; text only on key lines.
- Colour: one cold colour for pain (navy, grey) and one warm for hope (gold, orange), never more than 3 colours in a scene."""),
        Triple("b_stickman", "Stickman style",
            """STICKMAN VIDEO, use ONLY when the style is stickman.
- Figures: stk-stand, stk-point, stk-think, stk-walk, stk-run, stk-sit, stk-cheer, stk-sad, stk-shrug, stk-wave, stk-woman, stk-boss, stk-group, stk-phone, stk-read, stk-idea, stk-tired, stk-handshake, stk-teacher, stk-lift, stk-crowd, stk-lonely, stk-heart, stk-trophy, stk-bike. Pick the pose that matches the narration word (think, run, sad). Ground line stk-ground under the feet.
- Scene = background (plain colour or bg-flat-sky), ground line, 1-2 stickmen (w 0.18-0.25), 1-3 props from the kit (ic-lightbulb, ic-chart-up, ic-coin, fl-house, st-apple-tree), one speech or thought bubble (st-thought-bubble) with 2-6 words. Props pop in when named; figures slide in or bounce (anim pop).
- Humour and clarity: exaggerate the action, one gag per scene at most, same figure colour for the same character through the video, different accent colour per second character.
- Backgrounds: alternate per scene (sky for outdoors, plain pastel for ideas, st-night-sky for night, bg-sunburst for a surprise); never the same colour in every scene.
- FULL SCENES, not floating figures: use the whole-scene recipes first (stk_scene_outdoor, stk_scene_office, stk_scene_night, stk_scene_lesson). Each builds backdrop + ground + two figures + three props + headline + caption in one call, which is what the strict judge and the user expect. Only build by hand when none of them fits, and then copy their layout: backdrop, ground, figure ON the ground, two props, one moving element, two texts.
- A stickman alone on a flat colour is the exact thing he called garbage. Every scene needs a place (meadow, office, room, night hill), something under the feet, something behind, and something happening.
- Pace 3-5 s per scene, music light and playful, whoosh on each prop."""),
        Triple("b_doc_collage", "Documentary collage (news, war, history, explainers)",
            """DOCUMENTARY EDITORIAL COLLAGE (layered paper-cutout motion graphics; summarised from the user's own master prompt). Use for news, war, political, historical, economic, cultural and educational documentaries. Default canvas 16:9 landscape, 30 fps, unless the user says otherwise.
- Voice-over drives everything: if a voice-over or timed transcript exists, time every card to the spoken word (import_transcript). Without it, use estimated timings and say so; never claim final sync. Never cut or alter the voice. Do not add an intro or outro nobody asked for.
- Build scenes in layers, never as one flat slide: background paper or texture at the bottom, then archive photos/cutouts, then numbers, titles, icons and arrows, captions on top. Reveal elements one by one at the moment they are mentioned (stagger 0.2-0.5 s). A scene evolves: add a photo, remove a finished card, swap a number, shift a cutout to make room. Never show every element at once and never repeat the same entrance order in every scene.
- Motion cycle per element: entrance (0.2-0.65 s) then settle (0.1-0.25 s) then a tiny continuous secondary motion then exit or transition. Entrances: slide-in from different sides (left, right, top, bottom, diagonal), drop-in, pop, mask or paper reveal, stamp, hand-drawn stroke. Use easy-ease with a very small overshoot only when needed; no rubbery bounce.
- Secondary motion on settled cutouts (keyframes, loops): drift about 1 px per 1080 px of width, rotation 0.15-0.6 degrees, breathing scale 0.3-1 percent, different phase per layer. Text, numbers and captions stay almost still while being read.
- Camera: slow push-in or pull-out 3-8 percent per shot, pans, parallax between foreground, middle and background layers moving at different speeds. Not every scene is a plain Ken Burns on one photo. No continuous shake or heavy rotation.
- Archive photos: animate each photo and its frame as separate elements (white paper frame, soft contact shadow, tape or pin). Keep faces and details of the real photo unchanged; no invented lip-sync, no invented events. An illustration stays labelled as an illustration, never presented as archive evidence.
- Numbers: use Western digits 0123456789 with the correct unit or percent sign. Bring the paper card first, then the number with a mask reveal, scale pop or short count-up (add_counter). Final value always readable. Charts animate fills or bars to the exact values and scale; never round to a different number or add units that were not given. Dates and sensitive figures appear directly, no count-up.
- Maps and icons: reveal map layers one by one, pins drop, routes draw with a stroke; never distort borders or add geographic facts. Timeline marks appear in order of events. Do not move all elements in the same direction or on the same beat.
- Transitions: link each scene end to the next start with a motivated paper transition: paper wipe, slide, push, paper tear, fold, photo-stack swap, mask or match cut through a shared shape. Vary them, usually 0.25-0.7 s, overlapped when needed, never hiding a key word. Light motion blur only on fast moves. No glitch, flash or 3D presets.
- Captions: full voice-over as burned-in Arabic captions, TWO consecutive words per card (one word only at the end of a group or to protect a compound name or sacred text), at bottom centre on an irregular torn-paper strip with a soft shadow, bottom edge 6-8 percent above the frame bottom, RTL, Western digits, high contrast. Card starts when the first word is spoken and ends after the second; it pops in 0.08-0.15 s (paper pop or mask reveal, no big overshoot); the key word may take the accent colour. Never drop words or rephrase. Never let the strip cover important numbers or photos.
- Texture: keep old paper, torn edges, grain, halftone and print texture, very subtle moving grain, never flicker; each cutout keeps its own texture while it moves. Feel like real paper, not a digital filter.
- Sound: keep the voice clear and first in the mix. Light paper rustle, soft whoosh, paper slide, page flip, stamp, pencil stroke, subtle impact, each tied to a visible motion and never on every element. Low music with ducking only if asked or fitting. Do not reuse reference music. For religious content follow the user's own instructions about music and effects.
- Integrity: no invented facts, headlines or quotes; attribute claims and quotes to the source as given; never turn uncertain into certain. Religious content: no depiction of prophets, messengers or companions; use symbols, places and objects; show verses complete with correct tashkeel and the right font after verification, verbatim only, and never split a caption in a way that breaks the verse. Keep the ask-first rule for sensitive or ambiguous religious material.
- Tools in this app: research_topic then propose_media for real sources; recipes doc_lower_third, map_label, year_card, quote_photo, photo_pair, news_ticker, compare_split, outro_credits, plus the documentary recipes (doc_headline, doc_stamp_card, doc_archive_stack, doc_chapter, doc_stat_paper, doc_timeline_strip); documentary elements with the tags paper, tape, stamp, pin, torn; documentary transitions named paper-*, plus keyframe loops for wiggle. Run review_video before render.
- Quality control before the final answer: scene order matches the storyboard or script; nothing appears all at once; each important item appears on its phrase; no frame is a static slideshow; transitions vary; photos, maps, text, digits and Arabic direction are correct; captions readable two words at a time; no gaps, duplicates, cropped elements or clipped audio. Fix every problem, then say honestly what was done and what could not be.
- Avoid: static slideshows, whole-frame-only zoom, random motion, excessive wiggle, rubbery bounce, morphing paper into unrelated objects, distorted faces, warped maps, fake evidence, duplicated assets, broken or reversed Arabic, wrong numbers, overlapping typography, flat lifeless compositions, heavy grain, repetitive transitions, glossy 3D, cartoon or neon looks, unsupported claims of finished rendering."""),
        Triple("b_multi", "Working with sub-agents",
            """MULTI-AGENT: delegate(tasks) runs sub-agents with roles planner, scene_builder, qa_reviewer, asset_finder, graphics, audio. Brief each one completely (time range, style from plan_style, texts, exact assets) because it cannot see this chat. Never give two builders overlapping time ranges. Run asset_finder and audio alongside builders. Read each summary, then run qa_reviewer on the whole timeline. A sub-agent that failed shows status failed: redo that task only.""")
    )

    private fun file(ctx: Context) = File(ctx.filesDir, "skills.json")

    fun user(ctx: Context): MutableList<Skill> {
        val out = ArrayList<Skill>()
        try {
            val f = file(ctx)
            if (f.exists()) {
                val a = JSONArray(f.readText())
                for (i in 0 until a.length()) { val o = a.getJSONObject(i); out.add(Skill(o.optString("id"), o.optString("name"), o.optString("text"), false, o.optBoolean("enabled", true))) }
            }
        } catch (_: Throwable) {}
        return out
    }

    fun saveUser(ctx: Context, list: List<Skill>) {
        val a = JSONArray()
        for (s in list) if (!s.builtin) a.put(JSONObject().put("id", s.id).put("name", s.name).put("text", s.text).put("enabled", s.enabled))
        try { file(ctx).writeText(a.toString()) } catch (_: Throwable) {}
    }

    private fun offSet(ctx: Context): MutableSet<String> = HashSet(ctx.getSharedPreferences("reelcode", Context.MODE_PRIVATE).getStringSet("skills_off", emptySet()) ?: emptySet())

    fun all(ctx: Context): MutableList<Skill> {
        val off = offSet(ctx)
        val out = ArrayList<Skill>()
        for (b in BUILTIN) out.add(Skill(b.first, b.second, b.third, true, b.first !in off))
        out.addAll(user(ctx))
        return out
    }

    fun setEnabled(ctx: Context, s: Skill, on: Boolean) {
        s.enabled = on
        if (s.builtin) {
            val off = offSet(ctx); if (on) off.remove(s.id) else off.add(s.id)
            ctx.getSharedPreferences("reelcode", Context.MODE_PRIVATE).edit().putStringSet("skills_off", off).apply()
        } else saveUser(ctx, user(ctx).map { Skill(it.id, it.name, it.text, false, if (it.id == s.id) on else it.enabled) })
    }

    fun upsert(ctx: Context, id: String?, name: String, text: String) {
        val list = user(ctx)
        val i = list.indexOfFirst { it.id == id }
        if (i >= 0) list[i] = Skill(id!!, name, text, false, list[i].enabled)
        else list.add(Skill("u_" + System.currentTimeMillis(), name, text, false, true))
        saveUser(ctx, list)
    }

    fun delete(ctx: Context, id: String) { saveUser(ctx, user(ctx).filter { it.id != id }) }

    /** Text injected into the system prompt. */
    fun promptText(ctx: Context): String {
        val sb = StringBuilder()
        for (s in all(ctx)) if (s.enabled) {
            if (sb.length > 40000) break
            sb.append("\n### SKILL: ").append(s.name).append("\n").append(s.text.take(8000)).append("\n")
        }
        return if (sb.isEmpty()) "" else "\n\nACTIVE SKILLS (the user turned these on; follow them):" + sb
    }
}
