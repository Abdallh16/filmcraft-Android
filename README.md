# ReelCode

Small Android app: chat with an AI agent that writes an HTML/CSS/JS composition, previews it on a timeline, and renders it to MP4 on the phone (WebView frame capture + MediaCodec hardware encoder).

- No native libraries, no FFmpeg in v1, plain Android views.
- Composition contract: `window.WIDTH/HEIGHT/FPS/DURATION` and `window.seek(t)`.
- Provider: any OpenAI-compatible API (base URL, key and model set in the app).
- Build: GitHub Actions, workflow "Build ReelCode" (manual).
