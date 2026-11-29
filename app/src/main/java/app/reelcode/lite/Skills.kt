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
- Arabic needs more height: size +10% compared with Latin, line breaks at about 18-22 characters per line (insert \n), max 3 lines per clip.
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
            if (sb.length > 24000) break
            sb.append("\n### SKILL: ").append(s.name).append("\n").append(s.text.take(8000)).append("\n")
        }
        return if (sb.isEmpty()) "" else "\n\nACTIVE SKILLS (the user turned these on; follow them):" + sb
    }
}
