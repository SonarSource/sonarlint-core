# SonarQube Server support and testing

## Support policy

SonarQube for IDE supports connections to these SonarQube Server versions:

* the latest release
* the latest Long-Term Active (LTA) release
* the previous LTA, for a grace period after a newer LTA is released

A version means the whole series, including every patch. 2026.5 means every 2026.5.x release. Versions from the grace-period LTA series upward are accepted. Versions older than that series are not supported, and `VersionUtils` rejects them when a connection is opened. QA runs the latest patch of a series.

Today:

| Role | Version |
| --- | --- |
| Grace-period LTA, and minimum supported version | 2025.1 |
| Latest LTA | 2026.5 |
| Latest release | the current SonarQube Server release |

When the grace period for the previous LTA ends, that version is no longer supported. Raise the minimum version in `VersionUtils` and move the grace-period QA axis to the next previous LTA. The latest LTA axis moves to the new LTA.

SonarQube Cloud and SonarQube Community Build follow their own jobs and are not part of this LTA policy.

## Testing policy

The QA matrix in `.github/workflows/build.yml` runs connected-mode analysis against the three SonarQube Server axes above. Orchestrator aliases select the version. Job names do not include a version number, so the next LTA change does not leave a job named after an old release.

| Axis | Job | Orchestrator version | Today |
| --- | --- | --- | --- |
| Grace-period LTA | `SonarQubeServerGracePeriodLta` | `LATEST_RELEASE[2025.1]` | 2025.1 |
| Latest LTA | `SonarQubeServerLatestLta` | `LATEST_RELEASE[2026.5]` | 2026.5 |
| Latest release | `SonarQubeServerLatest` | `LATEST_RELEASE` | latest release |

`SonarQubeServerGracePeriodLta` and `SonarQubeServerLatestLta` run the same connected analysis tests: `SonarQubeDeveloperEditionTests`, `SonarQubeDeveloperEditionAnalysisTests`, and `SonarQubeEnterpriseEditionTests`. That includes JavaScript analysis. A server plugin that fails to start fails the build.

`SonarQubeServerDogfood`, the SonarQube Cloud jobs, and `SonarQubeCommunityBuildLatest` keep their current test scope. Nightly integration tests run `SonarQubeServerLatest`.

When an LTA changes, update the Orchestrator alias in the workflow, the versions in this document, and the current LTA in `VersionUtils`: `getCurrentLts()` and `getCurrentCommunityBuildLts()`. Keep the job name. Those two values are still 2025.1 and 25.1, so the soon-unsupported warning does not yet name 2026.5. Updating the constants is a follow-up.
