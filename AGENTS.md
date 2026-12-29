# Trattile

- Read DEVELOPMENT.md and the affected API, platform implementation and tests before changes. Check the active branch and existing edits.
- Keep Android and iOS native. Match the meaning of operations, errors, units and page ownership across both. Keep display, editing, immutable output and host policy separate.
- Use English in code and API documentation. Update README.md and README-EN.md together. Keep scratch notes and local evidence in ignored doc/dev/.
- Use synthetic inputs only. Do not log, transmit, persist or commit handwriting, credentials, signing data, absolute machine paths or build output.
- Validate through public interfaces in isolated consumers. Keep shared devices available to their current users. Use at most one existing Android emulator and one iOS simulator, explicitly addressed. Report build, runtime, physical device and artifact evidence separately.
- Stage only related changes. Use local commits with a concise Chinese subject and a short list of concrete changes. Push, release, tagging and account operations need explicit authorization.
