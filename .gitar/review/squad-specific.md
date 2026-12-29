# Core review focus

- Check public API/RPC changes for compatibility with client repositories such as `sonarlint-intellij`, `sonarlint-eclipse`, `sonarlint-language-server`, and `sonarlint-visualstudio`, when accessible. Identify required consumer updates and missing coordination for intentional breaking changes.
- Check that significant API/RPC additions, deprecations, breaking changes, and API integration requirements are documented in `API_CHANGES.md`, following existing entries; omit changes with no public API impact.
- When reviewing new features, consider whether automated tests cover the main user journeys, relevant failure and recovery paths, and supported configurations affected by the change. Focus on scenarios that could regress unnoticed even if all existing tests pass. Check existing coverage first. Describe the missing scenario and expected behaviour, and avoid generic requests for additional tests.
