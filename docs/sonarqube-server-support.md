# SonarQube Server support and testing

## Support policy

SonarQube for IDE supports connections to these SonarQube Server versions:

* the latest release
* the latest Long-Term Active (LTA) release
* the previous LTA, for a grace period after a newer LTA is released

Versions older than the grace-period LTA are not supported. `VersionUtils` rejects them when a connection is opened.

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

When an LTA changes, update the Orchestrator alias in the workflow and the versions in this document. Keep the job name.
