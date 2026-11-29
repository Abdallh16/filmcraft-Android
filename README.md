# ReelCode

Small Android video editor with an AI agent. A native OpenGL compositor draws the timeline for both the preview and the export (MediaCodec hardware decode and encode). The agent edits the timeline with incremental tools; every edit is undoable.

- Tracks: video, image, text, audio. Image and video clips have separate controls (ken-burns vs trim/speed).
- Keyframes (x, y, scale, rotation, opacity), in-transitions, colour filters, SVG graphics (AndroidSVG, Apache-2.0).
- Exports to Movies/ReelCode in the Gallery.
- Provider: any OpenAI-compatible API (base URL, key and model set in the app). Rate limits (429) are retried with backoff and the turn resumes where it stopped.
- Build: GitHub Actions, workflow "Build ReelCode" (manual).
